package io.lingua.workspace.learningplan;

import io.lingua.workspace.common.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanService {
    public enum Status { PLANNED, COMPLETED, CANCELLED }

    public record Plan(String id, String parentId, String title, String notes, LocalDate startDate, LocalDate dueDate,
                       Status status, List<Video> videos, Instant createdAt, Instant updatedAt) {}
    public record Video(String id, String title, Long durationMs, boolean available, String mediaKind) {}
    public record Detail(Plan plan, List<Plan> children, Plan parent, boolean cancelledAncestor, boolean canAddChild) {}

    private static final int MAX_PLAN_DEPTH = 8;
    private static final String PLAN_DETAILS = """
            SELECT p.id, p.parent_id, p.title, p.notes, p.start_date, p.due_date, p.status, p.created_at, p.updated_at,
                   pv.video_id, COALESCE(v.title,pv.saved_title) AS video_title,
                   CASE WHEN v.id IS NULL THEN pv.saved_duration_ms ELSE v.duration_ms END AS video_duration_ms,
                   (v.id IS NOT NULL) AS video_available, v.media_kind
            FROM learning_plan p
            LEFT JOIN learning_plan_video pv ON pv.plan_id=p.id
            LEFT JOIN video v ON v.id=pv.video_id AND v.user_id=p.user_id AND v.deleted_at IS NULL
            """;
    private static final String ANCESTORS = """
            WITH RECURSIVE ancestors AS (
                SELECT id,parent_id FROM learning_plan WHERE user_id=:user AND %s
                UNION DISTINCT
                SELECT p.id,p.parent_id FROM learning_plan p
                JOIN ancestors a ON a.parent_id=p.id WHERE p.user_id=:user
            )
            """;
    private static final String PLAN_ORDER = " ORDER BY p.due_date,p.id,pv.display_order";

    private final JdbcClient jdbc;

    public PlanService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Plan> calendar(long user, LocalDate from, LocalDate to) {
        validRange(from, to);
        var plans = views(ANCESTORS.formatted("start_date <= :to AND due_date >= :from") + PLAN_DETAILS + """
                JOIN ancestors a ON a.id=p.id
                WHERE p.user_id=:user
                """ + PLAN_ORDER, Map.of("user", user, "from", from, "to", to));
        scopeVideos(plans);
        return plans;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(long user, long id) {
        var branch = new ArrayList<>(branch(user, id));
        var children = children(user, id);
        branch.addAll(children);
        var byId = scopeVideos(branch);
        var plan = byId.get(Long.toString(id));
        if (plan == null) throw ApiException.notFound();
        boolean active = plan.status() != Status.CANCELLED;
        if (plan.parentId() == null) return new Detail(plan, children, null, false, active);

        var parent = byId.get(plan.parentId());
        var statuses = ancestorStatuses(user, id(plan.parentId()));
        boolean cancelledAncestor = statuses.contains(Status.CANCELLED);
        boolean canAddChild = active && !cancelledAncestor && statuses.size() + 1 < MAX_PLAN_DEPTH;
        return new Detail(plan, children, parent, cancelledAncestor, canAddChild);
    }

    @Transactional
    public Plan create(long user, PlanController.Create input) {
        var start = Objects.requireNonNullElse(input.startDate(), input.dueDate());
        validRange(start, input.dueDate());
        lockOwner(user);
        Long parent = input.parentId() == null ? null : id(input.parentId());
        if (parent != null) {
            var parents = ancestorStatuses(user, parent);
            if (parents.size() >= MAX_PLAN_DEPTH) throw invalid("子计划最多可嵌套 8 层（含主计划）。");
            requireActiveBranch(parents);
        }
        var videos = references(user, input.videoIds(), List.of());
        if (parent != null) requireParentVideos(videos, find(user, parent));
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO learning_plan(user_id,parent_id,title,notes,start_date,due_date)
                VALUES (:user,:parent,:title,:notes,:start,:due)
                """).param("user", user).param("parent", parent).param("title", title(input.title()))
                .param("notes", Objects.requireNonNullElse(input.notes(), "")).param("start", start).param("due", input.dueDate())
                .update(key, "id");
        long plan = Objects.requireNonNull(key.getKey()).longValue();
        storeVideos(plan, videos);
        return find(user, plan);
    }

    @Transactional
    public Plan update(long user, long id, PlanController.Update input) {
        lockOwner(user);
        var existing = find(user, id);
        var status = Objects.requireNonNullElse(input.status(), existing.status());
        if (existing.status() == Status.CANCELLED && status != Status.CANCELLED) {
            throw ApiException.conflict("LEARNING_PLAN_CANCELLED", "这项计划已取消。");
        }
        if (status == Status.PLANNED && existing.status() != Status.PLANNED && existing.parentId() != null) {
            requireActiveBranch(ancestorStatuses(user, id(existing.parentId())));
        }
        var start = Objects.requireNonNullElse(input.startDate(), existing.startDate());
        var due = Objects.requireNonNullElse(input.dueDate(), existing.dueDate());
        validRange(start, due);
        var videos = input.videoIds() == null ? null : references(user, input.videoIds(), existing.videos());
        if (videos != null) {
            if (existing.parentId() != null) requireParentVideos(videos, find(user, id(existing.parentId())));
            var removed = videoIds(existing.videos());
            removed.removeAll(videoIds(videos));
            if (!removed.isEmpty() && children(user, id).stream().flatMap(child -> child.videos().stream())
                    .anyMatch(video -> removed.contains(video.id()))) {
                throw ApiException.conflict("LEARNING_PLAN_VIDEO_IN_CHILD", "部分视频仍被子计划使用，请先在子计划中移除这些视频。");
            }
        }
        jdbc.sql("""
                UPDATE learning_plan SET title=:title,notes=:notes,start_date=:start,due_date=:due,status=:status,updated_at=CURRENT_TIMESTAMP(3)
                WHERE id=:id AND user_id=:user
                """).param("title", input.title() == null ? existing.title() : title(input.title()))
                .param("notes", Objects.requireNonNullElse(input.notes(), existing.notes())).param("start", start).param("due", due)
                .param("status", status.name()).param("id", id).param("user", user).update();
        if (videos != null) {
            jdbc.sql("DELETE FROM learning_plan_video WHERE plan_id=:plan").param("plan", id).update();
            storeVideos(id, videos);
        }
        if (status == Status.CANCELLED) cancelDescendants(user, id);
        return find(user, id);
    }

    @Transactional
    public void delete(long user, long id) {
        lockOwner(user);
        int removed = jdbc.sql("DELETE FROM learning_plan WHERE user_id=:user AND id=:id")
                .param("user", user).param("id", id).update();
        if (removed == 0) throw ApiException.notFound();
    }

    private void lockOwner(long user) {
        // Serialize plan changes so a child cannot enter a branch during cancellation or deletion.
        jdbc.sql("SELECT id FROM sys_user WHERE id=:user FOR UPDATE").param("user", user)
                .query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    private List<Status> ancestorStatuses(long user, long id) {
        var statuses = jdbc.sql(ANCESTORS.formatted("id=:id") + """
                SELECT p.status FROM ancestors a JOIN learning_plan p ON p.id=a.id WHERE p.user_id=:user
                """).param("user", user).param("id", id).query((rs, row) -> Status.valueOf(rs.getString("status"))).list();
        if (statuses.isEmpty()) throw ApiException.notFound();
        return statuses;
    }

    private void requireActiveBranch(List<Status> statuses) {
        if (statuses.contains(Status.CANCELLED)) {
            throw ApiException.conflict("LEARNING_PLAN_PARENT_CANCELLED", "所属计划已取消。");
        }
    }

    private void cancelDescendants(long user, long id) {
        jdbc.sql("""
                WITH RECURSIVE descendants AS (
                    SELECT id FROM learning_plan WHERE user_id=:user AND parent_id=:id
                    UNION ALL
                    SELECT p.id FROM learning_plan p
                    JOIN descendants d ON d.id=p.parent_id WHERE p.user_id=:user
                )
                UPDATE learning_plan p JOIN descendants d ON d.id=p.id
                SET p.status='CANCELLED' WHERE p.user_id=:user AND p.status='PLANNED'
                """).param("user", user).param("id", id).update();
    }

    private List<Video> references(long user, List<String> requested, List<Video> previous) {
        if (requested == null || requested.isEmpty()) return List.of();
        var ids = new LinkedHashSet<Long>();
        for (String value : requested) ids.add(id(value));
        var byId = new LinkedHashMap<String, Video>();
        // Keep existing references valid after video removal without accepting new references to removed videos.
        for (var video : previous) byId.put(video.id(), video);
        var accessibleVideos = jdbc.sql("""
                SELECT id,title,duration_ms,media_kind FROM video WHERE user_id=:user AND deleted_at IS NULL AND id IN (:ids)
                """).param("user", user).param("ids", ids).query((rs, row) ->
                new Video(rs.getString("id"), rs.getString("title"), rs.getObject("duration_ms", Long.class), true, rs.getString("media_kind"))).list();
        for (var video : accessibleVideos) byId.put(video.id(), video);
        var selected = new ArrayList<Video>();
        for (long number : ids) {
            var video = byId.get(Long.toString(number));
            if (video == null) throw ApiException.notFound();
            selected.add(video);
        }
        return selected;
    }

    private void storeVideos(long plan, List<Video> videos) {
        for (int index = 0; index < videos.size(); index++) {
            var video = videos.get(index);
            jdbc.sql("""
                    INSERT INTO learning_plan_video(plan_id,video_id,display_order,saved_title,saved_duration_ms)
                    VALUES (:plan,:video,:position,:title,:duration)
                    """).param("plan", plan).param("video", id(video.id())).param("position", index)
                    .param("title", video.title()).param("duration", video.durationMs()).update();
        }
    }

    private static HashSet<String> videoIds(List<Video> videos) {
        var ids = new HashSet<String>();
        for (var video : videos) ids.add(video.id());
        return ids;
    }

    private void requireParentVideos(List<Video> videos, Plan parent) {
        if (!videoIds(parent.videos()).containsAll(videoIds(videos))) {
            throw invalid("子计划只能选择父计划中的视频。");
        }
    }

    private Map<String, Plan> scopeVideos(List<Plan> plans) {
        var byId = new HashMap<String, Plan>();
        for (var plan : plans) byId.put(plan.id(), plan);
        // Older plans may reference videos outside their branch. Keep those saved references while exposing only the valid subset.
        for (var plan : plans) {
            for (String id = plan.parentId(); id != null; ) {
                var parent = byId.get(id);
                var allowed = videoIds(parent.videos());
                plan.videos().removeIf(video -> !allowed.contains(video.id()));
                id = parent.parentId();
            }
        }
        return byId;
    }

    private List<Plan> children(long user, long id) {
        return views(PLAN_DETAILS + " WHERE p.user_id=:user AND p.parent_id=:id " + PLAN_ORDER,
                Map.of("user", user, "id", id));
    }

    private List<Plan> branch(long user, long id) {
        return views(ANCESTORS.formatted("id=:id") + PLAN_DETAILS + " JOIN ancestors a ON a.id=p.id WHERE p.user_id=:user " + PLAN_ORDER,
                Map.of("user", user, "id", id));
    }

    private Plan find(long user, long id) {
        var plan = scopeVideos(branch(user, id)).get(Long.toString(id));
        if (plan == null) throw ApiException.notFound();
        return plan;
    }

    private List<Plan> views(String sql, Map<String, ?> parameters) {
        return jdbc.sql(sql).params(parameters).query(rs -> {
            var hydrated = new LinkedHashMap<String, Plan>();
            while (rs.next()) {
                var planId = rs.getString("id");
                Plan plan = hydrated.get(planId);
                if (plan == null) {
                    plan = new Plan(planId, rs.getString("parent_id"), rs.getString("title"), rs.getString("notes"),
                            rs.getObject("start_date", LocalDate.class), rs.getObject("due_date", LocalDate.class), Status.valueOf(rs.getString("status")),
                            new ArrayList<>(), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
                    hydrated.put(planId, plan);
                }
                var videoId = rs.getString("video_id");
                if (videoId != null) plan.videos().add(new Video(videoId, rs.getString("video_title"),
                        rs.getObject("video_duration_ms", Long.class), rs.getBoolean("video_available"), rs.getString("media_kind")));
            }
            return List.copyOf(hydrated.values());
        });
    }

    private static long id(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed > 0) return parsed;
        } catch (NumberFormatException ignored) {
            // Invalid and out-of-range IDs use the same client error.
        }
        throw invalid("计划或视频编号无效。");
    }

    private static String title(String value) {
        if (value.isBlank()) throw invalid("请输入计划名称。");
        return value.strip();
    }

    private static void validDate(LocalDate date) {
        if (date.getYear() < 1000 || date.getYear() > 9999) throw invalid("请输入有效的计划日期。");
    }

    private static void validRange(LocalDate start, LocalDate end) {
        validDate(start);
        validDate(end);
        if (start.isAfter(end)) throw invalid("开始日期须早于或等于结束日期。");
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest("INVALID_LEARNING_PLAN", message);
    }
}
