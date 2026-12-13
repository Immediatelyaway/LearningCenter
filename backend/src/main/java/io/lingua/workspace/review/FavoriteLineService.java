package io.lingua.workspace.review;

import io.lingua.workspace.media.MediaAccessService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FavoriteLineService {
    record Line(String id, String segmentId, String contextId, ReviewSources.Snapshot snapshot,
                Instant createdAt, boolean videoAvailable, boolean playable, String coverUrl) {}
    record Page(List<Line> items, long total) {}

    private static final String COLUMNS = """
            SELECT f.*,v.id IS NOT NULL AS video_available,
                cover.id AS cover_id,cover.storage_key AS cover_key,
                v.id IS NOT NULL AND v.media_status='READY' AND EXISTS (
                    SELECT 1 FROM media_asset m WHERE m.video_id=v.id AND m.user_id=f.user_id AND m.status='READY'
                        AND (m.asset_type='PLAYBACK' OR (m.asset_type='ORIGINAL' AND m.mime_type='video/mp4'))
                ) AS media_available
            """;
    private static final String OWNED = """
            FROM favorite_line f LEFT JOIN video v
              ON v.id=f.source_video_id AND v.user_id=f.user_id AND v.deleted_at IS NULL
            LEFT JOIN media_asset cover ON cover.video_id=v.id AND cover.user_id=f.user_id
                AND cover.asset_type='COVER' AND cover.status='READY'
            WHERE f.user_id=:user
            """;
    private static final String TEXT_FILTER = """
              AND (LOWER(f.snapshot_json->>'$.learningText') LIKE :term ESCAPE '!'
                   OR LOWER(f.snapshot_json->>'$.nativeText') LIKE :term ESCAPE '!')
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ReviewSources sources;

    FavoriteLineService(JdbcClient jdbc, ObjectMapper json, ReviewSources sources) {
        this.jdbc = jdbc;
        this.json = json;
        this.sources = sources;
    }

    @Transactional
    public Line addSegment(long user, long segmentId, Long revision) {
        if (revision == null || revision <= 0) {
            throw ApiException.badRequest("INVALID_FAVORITE_SOURCE", "请提交当前字幕版本");
        }
        return save(user, segmentId, null, sources.favoriteSentence(user, segmentId, revision));
    }

    @Transactional
    public Line addContext(long user, long contextId) {
        return save(user, null, contextId, sources.capture(user,
                new ReviewSources.AddItem(ReviewSources.Kind.CONTEXT, null, contextId, null, null)));
    }

    private Line save(long user, Long segmentId, Long contextId, ReviewSources.Source source) {
        jdbc.sql("""
                INSERT INTO favorite_line(user_id,source_key,source_video_id,segment_id,context_id,snapshot_json)
                VALUES(:user,:key,:video,:segment,:context,:snapshot)
                ON DUPLICATE KEY UPDATE id=favorite_line.id
                """).param("user", user).param("key", source.key()).param("video", source.videoId())
                .param("segment", segmentId).param("context", contextId).param("snapshot", encode(source.snapshot()))
                .update();
        return jdbc.sql(COLUMNS + OWNED + " AND f.source_key=:key").param("user", user).param("key", source.key())
                .query(this::map).single();
    }

    @Transactional(readOnly = true)
    public List<String> videoSegments(long user, long videoId) {
        boolean exists = jdbc.sql("SELECT EXISTS(SELECT 1 FROM video WHERE id=? AND user_id=? AND deleted_at IS NULL)")
                .params(videoId, user).query(Boolean.class).single();
        if (!exists) throw ApiException.notFound();
        return jdbc.sql("""
                SELECT segment_id FROM favorite_line
                WHERE user_id=? AND source_video_id=? AND segment_id IS NOT NULL
                """).params(user, videoId).query((rs, n) -> rs.getString(1)).list();
    }

    public List<String> contexts(long user, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100) {
            throw ApiException.badRequest("INVALID_FAVORITE_CONTEXTS", "请选择 1 至 100 个视频语境");
        }
        return jdbc.sql("SELECT context_id FROM favorite_line WHERE user_id=:user AND context_id IN (:ids)")
                .param("user", user).param("ids", ids).query((rs, n) -> rs.getString(1)).list();
    }

    @Transactional(readOnly = true)
    public Page list(long user, String q, int page, int size) {
        int limit = Math.clamp(size, 1, 100);
        long offset = Math.max(page - 1L, 0) * limit;
        String text = q == null ? "" : q.strip().toLowerCase(java.util.Locale.ROOT);
        if (text.length() > 200) throw ApiException.badRequest("FAVORITE_QUERY_TOO_LONG", "搜索文字请控制在 200 字以内");
        String from = OWNED + (text.isEmpty() ? "" : TEXT_FILTER);
        var count = jdbc.sql("SELECT COUNT(*) " + from).param("user", user);
        var rows = jdbc.sql(COLUMNS + from + " ORDER BY f.created_at DESC,f.id DESC LIMIT :limit OFFSET :offset")
                .param("user", user).param("limit", limit).param("offset", offset);
        if (!text.isEmpty()) {
            String term = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            count.param("term", term);
            rows.param("term", term);
        }
        return new Page(rows.query(this::map).list(), count.query(Long.class).single());
    }

    public void remove(long user, long id) {
        jdbc.sql("DELETE FROM favorite_line WHERE user_id=? AND id=?").params(user, id).update();
    }

    public void removeSource(long user, String sourceKey) {
        jdbc.sql("DELETE FROM favorite_line WHERE user_id=? AND source_key=?").params(user, sourceKey).update();
    }

    private Line map(ResultSet rs, int row) throws SQLException {
        ReviewSources.Snapshot snapshot;
        try {
            snapshot = json.readValue(rs.getString("snapshot_json"), ReviewSources.Snapshot.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Invalid favorite line snapshot", error);
        }
        return new Line(rs.getString("id"), rs.getString("segment_id"), rs.getString("context_id"), snapshot,
                rs.getTimestamp("created_at").toInstant(), rs.getBoolean("video_available"),
                rs.getBoolean("media_available") && snapshot.startMs() != null && snapshot.endMs() != null
                        && snapshot.endMs() > snapshot.startMs(),
                MediaAccessService.coverUrl(rs.getString("cover_id"), rs.getString("cover_key")));
    }

    private String encode(ReviewSources.Snapshot snapshot) {
        try {
            return json.writeValueAsString(snapshot);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Unable to encode favorite line snapshot", error);
        }
    }
}
