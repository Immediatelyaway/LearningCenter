package io.lingua.workspace.study;

import io.lingua.workspace.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StudyService {
    private static final String PROGRESS_OF_VIDEO = " FROM study_progress WHERE user_id=:user AND video_id=:video";
    private static final String NOTE_FIELDS = "SELECT n.id,n.video_id,n.segment_id,COALESCE(s.start_ms,n.position_ms) AS position_ms,n.content,n.created_at,n.updated_at FROM study_note n LEFT JOIN subtitle_segment s ON s.id=n.segment_id ";
    private static final String PROGRESS_FIELDS = """
            video_id,position_ms,playback_rate,volume,active_track_id,last_studied_at,completed
            """;

    public record ProgressInput(Long positionMs, Double playbackRate, Double volume, String activeTrackId, Boolean completed, Long onlineDurationMs) {
        public ProgressInput(Long positionMs, Double playbackRate, Double volume, String activeTrackId, Boolean completed) {
            this(positionMs,playbackRate,volume,activeTrackId,completed,null);
        }
    }
    public record Progress(String videoId, long positionMs, double playbackRate, double volume, String activeTrackId,
                           Instant lastStudiedAt, boolean completed) {}
    public record Recent(String videoId, String title, Long durationMs, String mediaKind, String coverUrl,
                         String localFileKey, long sizeBytes, long positionMs, double playbackRate,
                         double volume, String activeTrackId, Instant lastStudiedAt, boolean completed, long practiceCount) {}
    public record RecentPage(List<Recent> items, long total) {}
    public record NoteInput(Long positionMs, String content, String segmentId) {
        public NoteInput(Long positionMs, String content) { this(positionMs, content, null); }
    }
    public record Note(String id, String videoId, long positionMs, String content, String segmentId, Instant createdAt, Instant updatedAt) {}
    private record Video(Long durationMs) {}

    private final JdbcClient jdbc;

    public StudyService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Progress progress(long user, long video) {
        video(user, video, false);
        return jdbc.sql("SELECT " + PROGRESS_FIELDS + PROGRESS_OF_VIDEO).param("user", user).param("video", video)
                .query(this::mapProgress).optional()
                .orElseGet(() -> new Progress(Long.toString(video), 0, 1, 1, null, null, false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Progress saveProgress(long user, long video, ProgressInput input) {
        Video resource = video(user, video, true);
        double playbackRate = decimal(input.playbackRate(), 1, .5, 2, "采用 0.5–2 倍播放速度");
        double volume = decimal(input.volume(), 1, 0, 1, "音量数值应在 0–1 之间");
        // Only a linked platform player can supply a missing playback duration.
        // Do not touch imports, locally attached copies or a previously known duration.
        Long observed=input.onlineDurationMs();
        if (resource.durationMs()==null && observed!=null && observed>0 && observed<=604800000L
                && (input.positionMs()==null || input.positionMs()<=observed)) {
            jdbc.sql("""
                UPDATE video SET duration_ms=:ms WHERE id=:id AND user_id=:user AND local_file_key IS NULL
                  AND duration_ms IS NULL AND EXISTS(SELECT 1 FROM online_video WHERE video_id=:id)
                """).param("ms",observed).param("id",video).param("user",user).update();
        }
        long position = position(input.positionMs(), resource.durationMs());
        Long track = input.activeTrackId() == null || input.activeTrackId().isBlank() ? null : id(input.activeTrackId());
        if (track != null) {
            boolean trackExists = jdbc.sql("""
                    SELECT id FROM subtitle_track WHERE id=:track AND user_id=:user AND video_id=:video AND canonical_slot=1
                    """).param("track", track).param("user", user).param("video", video).query(Long.class).optional().isPresent();
            if (!trackExists) throw ApiException.notFound();
        }
        jdbc.sql("""
                INSERT INTO study_progress(user_id,video_id,position_ms,playback_rate,volume,active_track_id,completed)
                VALUES(:user,:video,:position,:rate,:volume,:track,:completed) AS updated
                ON DUPLICATE KEY UPDATE position_ms=updated.position_ms,playback_rate=updated.playback_rate,
                  volume=updated.volume,active_track_id=updated.active_track_id,completed=study_progress.completed OR updated.completed,
                  last_studied_at=CURRENT_TIMESTAMP(3)
                """).param("user", user).param("video", video).param("position", position)
                .param("rate", playbackRate).param("volume", volume).param("track", track)
                .param("completed", Boolean.TRUE.equals(input.completed())).update();
        return progress(user, video);
    }

    public RecentPage recent(long user, int page, int size) {
        return recent(user, page, size, false);
    }

    public RecentPage recent(long user, int page, int size, boolean inProgress) {
        int limit = Math.max(1, Math.min(size, 100));
        long offset = (Math.max(1, page) - 1L) * limit;
        String predicate = """
                FROM study_progress p JOIN video v ON p.video_id=v.id AND p.user_id=v.user_id
                WHERE p.user_id=:user AND v.deleted_at IS NULL
                """ + (inProgress ? " AND p.completed=FALSE AND v.media_status='READY'" : "");
        List<Recent> items = jdbc.sql("""
                SELECT p.*, v.title, v.duration_ms, v.media_kind, v.local_file_key, v.size_bytes,
                       (SELECT COUNT(DISTINCT c.user_word_id) FROM user_word_context c
                         JOIN user_word w ON w.id=c.user_word_id WHERE c.video_id=v.id
                         AND w.user_id=v.user_id AND w.unfavorited_at IS NULL)
                       + (SELECT COUNT(*) FROM favorite_line f WHERE f.source_video_id=v.id
                         AND f.user_id=v.user_id AND f.cancelled_at IS NULL) AS practice_count,
                       (SELECT MIN(a.id) FROM media_asset a WHERE a.video_id=v.id AND a.user_id=v.user_id
                        AND a.asset_type='COVER' AND a.status='READY') AS cover_id
                """ + predicate + " ORDER BY p.last_studied_at DESC,p.video_id DESC LIMIT :size OFFSET :offset")
                .param("user", user).param("size", limit).param("offset", offset)
                .query((rs, row) -> {
                    Progress p = mapProgress(rs, row);
                    String cover = rs.getString("cover_id");
                    return new Recent(p.videoId(), rs.getString("title"), rs.getObject("duration_ms", Long.class), rs.getString("media_kind"),
                            cover == null ? null : "/api/v1/media/" + cover + "/content", rs.getString("local_file_key"), rs.getLong("size_bytes"),
                            p.positionMs(), p.playbackRate(),
                            p.volume(), p.activeTrackId(), p.lastStudiedAt(), p.completed(),rs.getLong("practice_count"));
                }).list();
        long total = jdbc.sql("SELECT COUNT(*) " + predicate).param("user", user).query(Long.class).single();
        return new RecentPage(items, total);
    }

    public List<Note> notes(long user, long video) {
        video(user, video, false);
        return jdbc.sql(NOTE_FIELDS + " WHERE n.user_id=:user AND n.video_id=:video ORDER BY n.position_ms,n.id")
                .param("user", user).param("video", video).query(this::mapNote).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Note createNote(long user, long video, NoteInput input) {
        Video resource = video(user, video, true);
        if (input.segmentId() != null) {
            long segment;
            try { segment = Long.parseLong(input.segmentId()); }
            catch (NumberFormatException error) { throw invalid("字幕标识无效"); }
            long start = jdbc.sql("""
                    SELECT s.start_ms FROM subtitle_segment s JOIN subtitle_track t ON t.id=s.track_id
                    WHERE s.id=:segment AND t.user_id=:user AND t.video_id=:video AND t.status<>'ARCHIVED'
                    """).param("segment", segment).param("user", user).param("video", video)
                    .query(Long.class).optional().orElseThrow(ApiException::notFound);
            jdbc.sql("""
                    INSERT INTO study_note(user_id,video_id,position_ms,content,segment_id)
                    VALUES(:user,:video,:position,:content,:segment) AS incoming
                    ON DUPLICATE KEY UPDATE content=incoming.content,position_ms=incoming.position_ms
                    """).param("user", user).param("video", video).param("position", start)
                    .param("content", content(input.content())).param("segment", segment).update();
            long id = jdbc.sql("SELECT id FROM study_note WHERE user_id=? AND segment_id=?")
                    .params(user, segment).query(Long.class).single();
            return note(user, id);
        }
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO study_note(user_id,video_id,position_ms,content) VALUES(:user,:video,:position,:content)")
                .param("user", user).param("video", video).param("position", position(input.positionMs(), resource.durationMs()))
                .param("content", content(input.content())).update(keys);
        return note(user, Objects.requireNonNull(keys.getKey()).longValue());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Note editNote(long user, long id, NoteInput input) {
        Note prior = note(user, id);
        Video resource = video(user, Long.parseLong(prior.videoId()), true);
        long position = input.positionMs() == null ? prior.positionMs() : position(input.positionMs(), resource.durationMs());
        String content = input.content() == null ? prior.content() : content(input.content());
        jdbc.sql("UPDATE study_note SET position_ms=:position,content=:content WHERE user_id=:user AND id=:id")
                .param("id", id).param("user", user).param("position", position).param("content", content).update();
        return note(user, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteNote(long user, long id) {
        Note item = note(user, id);
        video(user, Long.parseLong(item.videoId()), true);
        jdbc.sql("DELETE FROM study_note WHERE id=:id AND user_id=:user").param("id", id).param("user", user).update();
    }

    private Note note(long user, long id) {
        return jdbc.sql(NOTE_FIELDS + """
                JOIN video v ON v.id=n.video_id AND v.user_id=n.user_id WHERE n.user_id=:user AND n.id=:id AND v.deleted_at IS NULL
                """).param("user", user).param("id", id).query(this::mapNote)
                .optional().orElseThrow(ApiException::notFound);
    }

    private Video video(long user, long video, boolean lock) {
        return jdbc.sql("SELECT duration_ms FROM video WHERE id=:id AND user_id=:user AND deleted_at IS NULL"
                        + (lock ? " FOR UPDATE" : ""))
                .param("user", user).param("id", video)
                .query((rs, row) -> new Video(rs.getObject("duration_ms", Long.class)))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Progress mapProgress(ResultSet rs, int row) throws SQLException {
        return new Progress(rs.getString("video_id"), rs.getLong("position_ms"), rs.getDouble("playback_rate"),
                rs.getDouble("volume"), rs.getString("active_track_id"), rs.getTimestamp("last_studied_at").toInstant(),
                rs.getBoolean("completed"));
    }

    private Note mapNote(ResultSet rs, int row) throws SQLException {
        return new Note(rs.getString("id"), rs.getString("video_id"), rs.getLong("position_ms"), rs.getString("content"), rs.getString("segment_id"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private long position(Long supplied, Long duration) {
        if (supplied == null) return 0;
        if (supplied < 0 || duration != null && supplied > duration) throw invalid("时间点超出视频范围");
        return supplied;
    }

    private double decimal(Double value, double defaultValue, double min, double max, String error) {
        if (value == null) return defaultValue;
        if (!Double.isFinite(value) || value < min || value > max) throw invalid(error);
        return value;
    }

    private String content(String value) {
        if (value == null || value.isBlank() || value.length() > 12000) throw invalid("学习笔记应为 1–12000 个字符");
        return value;
    }

    private long id(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw invalid("字幕轨道标识无效");
        }
    }

    private ApiException invalid(String message) {
        return ApiException.badRequest("INVALID_STUDY", message);
    }
}
