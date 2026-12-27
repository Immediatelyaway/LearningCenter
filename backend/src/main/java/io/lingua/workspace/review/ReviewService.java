package io.lingua.workspace.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewService {
    enum Status { ACTIVE, PAUSED }
    record Answer(ReviewScheduler.Rating rating, Long revision) {}
    record StatusChange(Status status, Long revision) {}
    record Filter(String category, Long videoId, Integer page, Integer size, String term) {
        Filter(String category, Long videoId, Integer page, Integer size) {
            this(category, videoId, page, size, "");
        }
        Filter {
            term = term == null ? "" : term.strip().toLowerCase(java.util.Locale.ROOT);
            if (term.length() > 200) throw ApiException.badRequest("INVALID_REVIEW_FILTER", "搜索内容不能超过 200 个字符");
        }
        int limit() { return size == null ? 20 : Math.clamp(size, 1, 100); }
        long offset() { return (Math.max(1L, page == null ? 1L : page) - 1) * limit(); }
    }
    record Card(String id, ReviewSources.Snapshot snapshot, boolean videoAvailable, boolean playable, boolean localPlayable,
                Instant dueAt, Instant lastReviewedAt, Status status, long revision, ReviewScheduler.State state,
                java.util.Map<ReviewScheduler.Rating,Integer> intervals) {}
    record Event(String id, String itemId, ReviewSources.Snapshot snapshot, ReviewScheduler.Rating rating,
                 Instant reviewedAt, Instant nextDueAt, long revision, ReviewScheduler.State state) {}
    record Cards(List<Card> items, long total, long reviewedToday) {}
    record History(List<Event> items, long total) {}
    record VideoSource(String id, String title) {}
    record Export(List<Card> cards, List<Event> history) {}

    private static final String CARD_COLUMNS = """
            i.*,
            v.id IS NOT NULL AS video_available,
            """ + ReviewSources.PLAYBACK_COLUMNS;
    private static final String CARDS = """
            FROM review_item i LEFT JOIN video v
              ON v.id=i.source_video_id AND v.user_id=i.user_id AND v.deleted_at IS NULL
            WHERE i.user_id=:user
            """;
    private static final String EVENTS = """
            FROM review_event e JOIN review_item i ON i.id=e.review_item_id AND i.user_id=e.user_id
            WHERE i.user_id=:user
            """;
    private static final String EVENT_COLUMNS = "e.*,i.snapshot_json";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ReviewScheduler scheduler;
    private final ReviewSources sources;

    ReviewService(JdbcClient jdbc, ObjectMapper json, ReviewScheduler scheduler, ReviewSources sources) {
        this.jdbc = jdbc; this.json = json; this.scheduler = scheduler; this.sources = sources;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Card add(long user, ReviewSources.AddItem input) {
        var source = sources.capture(user, input);
        store(user, source);
        return jdbc.sql("SELECT " + CARD_COLUMNS + CARDS + " AND i.item_key=:key")
                .param("user", user).param("key", source.key()).query(this::card).single();
    }

    void store(long user, ReviewSources.Source source) {
        jdbc.sql("""
                INSERT INTO review_item(user_id,user_word_id,context_id,source_video_id,item_key,snapshot_json,
                    scheduler_version,state_json,due_at)
                VALUES(:user,:word,:context,:video,:key,:snapshot,:version,:state,:due)
                ON DUPLICATE KEY UPDATE id=review_item.id
                """).param("user", user).param("word", source.wordId()).param("context", source.contextId())
                .param("video", source.videoId()).param("key", source.key()).param("snapshot", encode(source.snapshot()))
                .param("version", ReviewScheduler.VERSION).param("state", encode(ReviewScheduler.State.initial()))
                .param("due", Timestamp.from(now())).update();
    }

    @Transactional(readOnly = true)
    public Cards cards(long user, Filter filter, boolean dueOnly, String timeZone) {
        return cards(user, filter, dueOnly, timeZone, null);
    }

    @Transactional(readOnly = true)
    public Cards cards(long user, Filter filter, boolean dueOnly, String timeZone, Status status) {
        Instant current = now();
        ZoneId zone = zone(timeZone);
        var today = current.atZone(zone).toLocalDate();
        long reviewedToday = jdbc.sql("""
                SELECT COUNT(*) FROM review_event WHERE user_id=? AND reviewed_at>=? AND reviewed_at<?
                """).params(user, Timestamp.from(today.atStartOfDay(zone).toInstant()),
                        Timestamp.from(today.plusDays(1).atStartOfDay(zone).toInstant())).query(Long.class).single();
        String scope = CARDS + filterClause(filter) + (dueOnly ? " AND i.status='ACTIVE' AND i.due_at<=:now"
                : status == null ? "" : " AND i.status=:status");
        String order = dueOnly ? "CASE WHEN i.last_reviewed_at IS NULL THEN 1 ELSE 0 END," : "i.status,";
        var countQuery = filter(jdbc.sql("SELECT COUNT(*) " + scope), user, filter);
        var pageQuery = filter(jdbc.sql("SELECT " + CARD_COLUMNS + scope
                + " ORDER BY " + order + "i.due_at,i.id LIMIT :limit OFFSET :offset"), user, filter);
        if (dueOnly) {
            countQuery.param("now", Timestamp.from(current));
            pageQuery.param("now", Timestamp.from(current));
        } else if (status != null) {
            countQuery.param("status", status.name());
            pageQuery.param("status", status.name());
        }
        return new Cards(pageQuery.param("limit", filter.limit()).param("offset", filter.offset()).query(this::card).list(),
                countQuery.query(Long.class).single(), reviewedToday);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Event answer(long user, long id, String idempotencyKey, Answer answer) {
        if (answer == null || answer.rating() == null || !validRevision(answer.revision()) || idempotencyKey == null
                || !idempotencyKey.matches("[A-Za-z0-9_-]{1,100}")) {
            throw ApiException.badRequest("INVALID_REVIEW_ANSWER", "请选择评分并提交当前复习卡版本");
        }
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        var replay = eventForKey(user, idempotencyKey);
        if (replay != null) {
            if (!replay.itemId().equals(Long.toString(id)) || replay.rating() != answer.rating()
                    || replay.revision() != answer.revision() + 1) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "该提交标识已用于另一条评分");
            }
            return replay;
        }
        var before = lock(user, id);
        Instant reviewed = now();
        if (before.revision() != answer.revision() || before.status() != Status.ACTIVE || before.dueAt().isAfter(reviewed)) {
            throw changed();
        }
        var next = scheduler.schedule(before.state(), answer.rating(), reviewed);
        String nextState = encode(next.state());
        jdbc.sql("""
                UPDATE review_item SET scheduler_version=?,state_json=?,due_at=?,last_reviewed_at=?,revision=revision+1
                WHERE id=? AND user_id=?
                """).params(ReviewScheduler.VERSION, nextState, Timestamp.from(next.dueAt()), Timestamp.from(reviewed), id, user).update();
        jdbc.sql("""
                INSERT INTO review_event(user_id,review_item_id,rating,reviewed_at,idempotency_key,item_revision,
                    previous_state_json,next_state_json,next_due_at)
                VALUES(?,?,?,?,?,?,?,?,?)
                """).params(user, id, answer.rating().name(), Timestamp.from(reviewed), idempotencyKey,
                        before.revision() + 1, encode(before.state()), nextState, Timestamp.from(next.dueAt())).update();
        if (before.wordId() != null) {
            jdbc.sql("""
                    UPDATE user_word SET last_reviewed_at=?
                    WHERE id=? AND user_id=? AND unfavorited_at IS NULL AND (last_reviewed_at IS NULL OR last_reviewed_at<?)
                    """).params(Timestamp.from(reviewed), before.wordId(), user, Timestamp.from(reviewed)).update();
        }
        return Objects.requireNonNull(eventForKey(user, idempotencyKey));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Card status(long user, long id, StatusChange change) {
        if (change == null || change.status() == null || !validRevision(change.revision())) {
            throw ApiException.badRequest("INVALID_REVIEW_STATUS", "请选择复习卡状态");
        }
        var old = lock(user, id);
        if (old.status() != change.status()) {
            if (old.revision() != change.revision()) throw changed();
            jdbc.sql("UPDATE review_item SET status=?,revision=revision+1 WHERE id=? AND user_id=?")
                    .params(change.status().name(), id, user).update();
        }
        return jdbc.sql("SELECT " + CARD_COLUMNS + CARDS + " AND i.id=:id")
                .param("user", user).param("id", id).query(this::card).single();
    }

    @Transactional(readOnly = true)
    public History history(long user, Filter filter) {
        return history(user, filter, null, null, null);
    }

    @Transactional(readOnly = true)
    public History history(long user, Filter filter, LocalDate day, String timeZone, ReviewScheduler.Rating rating) {
        String scope = EVENTS + filterClause(filter);
        var parameters = new java.util.HashMap<String,Object>();
        if (day != null) {
            if (day.getYear()<1900 || day.getYear()>9998) {
                throw ApiException.badRequest("INVALID_REVIEW_FILTER", "日期超出范围");
            }
            ZoneId zone = zone(timeZone);
            scope += " AND e.reviewed_at>=:start AND e.reviewed_at<:end";
            parameters.put("start", Timestamp.from(day.atStartOfDay(zone).toInstant()));
            parameters.put("end", Timestamp.from(day.plusDays(1).atStartOfDay(zone).toInstant()));
        }
        if (rating != null) {
            scope += " AND e.rating=:rating";
            parameters.put("rating", rating.name());
        }
        long total = filter(jdbc.sql("SELECT COUNT(*) " + scope), user, filter)
                .params(parameters).query(Long.class).single();
        var rows = filter(jdbc.sql("SELECT " + EVENT_COLUMNS + " " + scope
                + " ORDER BY e.reviewed_at DESC,e.id DESC LIMIT :limit OFFSET :offset"), user, filter)
                .params(parameters).param("limit", filter.limit()).param("offset", filter.offset()).query(this::event).list();
        return new History(rows,total);
    }

    public List<VideoSource> videoSources(long user) {
        return jdbc.sql("""
                SELECT i.source_video_id,MAX(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(i.snapshot_json,'$.videoTitle')),'null')) title
                FROM review_item i WHERE i.user_id=? AND i.source_video_id IS NOT NULL
                GROUP BY i.source_video_id ORDER BY title,i.source_video_id
                """).param(user).query((rs, n) -> new VideoSource(rs.getString(1), rs.getString(2))).list();
    }

    @Transactional(readOnly = true)
    public Export export(long user) {
        var cards = jdbc.sql("SELECT " + CARD_COLUMNS + CARDS + " ORDER BY i.id")
                .param("user", user).query(this::card).list();
        var history = jdbc.sql("SELECT " + EVENT_COLUMNS + " " + EVENTS + " ORDER BY e.reviewed_at,e.id")
                .param("user", user).query(this::event).list();
        return new Export(cards, history);
    }

    private Locked lock(long user, long id) {
        return jdbc.sql("""
                SELECT user_word_id,due_at,status,revision,state_json FROM review_item
                WHERE id=? AND user_id=? FOR UPDATE
                """).params(id, user).query((rs, n) -> new Locked(rs.getObject("user_word_id", Long.class),
                        time(rs, "due_at"), Status.valueOf(rs.getString("status")), rs.getLong("revision"),
                        decode(rs.getString("state_json"), ReviewScheduler.State.class)))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Event eventForKey(long user, String key) {
        return jdbc.sql("SELECT " + EVENT_COLUMNS + " " + EVENTS + " AND e.idempotency_key=:key")
                .param("user", user).param("key", key).query(this::event).optional().orElse(null);
    }

    private Card card(ResultSet rs, int n) throws SQLException {
        var snapshot = snapshot(rs);
        boolean ranged = ReviewSources.hasTimeRange(snapshot);
        var state = decode(rs.getString("state_json"), ReviewScheduler.State.class);
        return new Card(rs.getString("id"), snapshot, rs.getBoolean("video_available"),
                ranged && rs.getBoolean("media_available"), ranged && rs.getBoolean("local_available"), time(rs, "due_at"),
                time(rs, "last_reviewed_at"), Status.valueOf(rs.getString("status")), rs.getLong("revision"),
                state, scheduler.intervals(state));
    }

    private Event event(ResultSet rs, int n) throws SQLException {
        return new Event(rs.getString("id"), rs.getString("review_item_id"), snapshot(rs),
                ReviewScheduler.Rating.valueOf(rs.getString("rating")), time(rs, "reviewed_at"), time(rs, "next_due_at"),
                rs.getLong("item_revision"), decode(rs.getString("next_state_json"), ReviewScheduler.State.class));
    }

    private ReviewSources.Snapshot snapshot(ResultSet rs) throws SQLException {
        return decode(rs.getString("snapshot_json"), ReviewSources.Snapshot.class);
    }
    private String filterClause(Filter filter) {
        String category = filter.category();
        if (category != null && !category.matches("[A-Z0-9_]{1,32}")) {
            throw ApiException.badRequest("INVALID_REVIEW_FILTER", "词表分类参数无效");
        }
        return (category == null ? "" : " AND JSON_CONTAINS(i.snapshot_json,JSON_QUOTE(:category),'$.categories')")
                + (filter.videoId() == null ? "" : " AND i.source_video_id=:video")
                + (filter.term().isEmpty() ? "" : """
                   AND (LOCATE(:term,LOWER(i.snapshot_json->>'$.prompt'))>0
                     OR LOCATE(:term,LOWER(i.snapshot_json->>'$.definition'))>0
                     OR LOCATE(:term,LOWER(i.snapshot_json->>'$.learningText'))>0
                     OR LOCATE(:term,LOWER(i.snapshot_json->>'$.nativeText'))>0
                     OR LOCATE(:term,LOWER(i.snapshot_json->>'$.videoTitle'))>0)
                   """);
    }
    private JdbcClient.StatementSpec filter(JdbcClient.StatementSpec query, long user, Filter filter) {
        query.param("user", user);
        if (filter.category() != null) query.param("category", filter.category());
        if (filter.videoId() != null) query.param("video", filter.videoId());
        if (!filter.term().isEmpty()) query.param("term", filter.term());
        return query;
    }
    private record Locked(Long wordId, Instant dueAt, Status status, long revision, ReviewScheduler.State state) {}
    private static boolean validRevision(Long revision) {
        return revision != null && revision > 0 && revision < Long.MAX_VALUE;
    }
    private static ApiException changed() {
        return ApiException.conflict("REVIEW_ITEM_CHANGED", "这张卡片已更新，请刷新复习列表");
    }
    static ZoneId zone(String name) {
        try { return name == null ? ZoneId.of("UTC") : ZoneId.of(name); }
        catch (DateTimeException e) { throw ApiException.badRequest("INVALID_TIME_ZONE", "时区参数无效"); }
    }
    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MILLIS); }
    private static Instant time(ResultSet rs, String column) throws SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法保存复习卡", e); }
    }
    private <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法读取复习卡", e); }
    }
}
