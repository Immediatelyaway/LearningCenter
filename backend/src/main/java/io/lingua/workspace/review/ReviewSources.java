package io.lingua.workspace.review;

import io.lingua.workspace.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class ReviewSources {
    public enum Kind { WORD, CONTEXT, SENTENCE }
    record AddItem(Kind kind, Long wordId, Long contextId, Long segmentId, Long segmentRevision) {}
    public record Snapshot(Kind kind, String prompt, String definition, String learningText, String nativeText,
                    String language, String videoId, String videoTitle, String trackId, String segmentKey,
                    Long startMs, Long endMs, List<String> categories) {}
    record Source(String key, Long wordId, Long contextId, Long videoId, Snapshot snapshot) {}

    private static final String WORD_COLUMNS = """
            w.id AS word_id, w.lemma, w.language, w.entry_id,
            COALESCE(NULLIF(TRIM(w.custom_definition),''),(
                SELECT COALESCE(NULLIF(ds.definition_native,''),ds.definition_learning)
                  FROM dictionary_sense ds WHERE ds.entry_id=w.entry_id ORDER BY ds.sort_order,ds.id LIMIT 1
            ),'') AS definition
            """;

    private final JdbcClient jdbc;

    ReviewSources(JdbcClient jdbc) { this.jdbc = jdbc; }

    Source capture(long user, AddItem input) {
        if (input == null || input.kind() == null) throw invalid();
        return switch (input.kind()) {
            case WORD -> word(user, required(input.wordId()));
            case CONTEXT -> context(user, required(input.contextId()));
            case SENTENCE -> sentence(user, required(input.segmentId()), required(input.segmentRevision()), false);
        };
    }

    Source favoriteSentence(long user, long segmentId, long revision) {
        return sentence(user, required(segmentId), required(revision), true);
    }

    private Source word(long user, long wordId) {
        var row = jdbc.sql("SELECT " + WORD_COLUMNS + " FROM user_word w WHERE w.user_id=? AND w.id=? AND w.unfavorited_at IS NULL")
                .params(user, wordId).query(this::mapWord).optional().orElseThrow(ApiException::notFound);
        var snapshot = new Snapshot(Kind.WORD, row.lemma(), row.definition(), "", "", row.language(), null, null,
                null, null, null, null, categories(row.entryId()));
        return new Source("word:" + wordId, wordId, null, null, snapshot);
    }

    private Source context(long user, long contextId) {
        var row = jdbc.sql("SELECT " + WORD_COLUMNS + """
                ,c.video_id,c.track_id,c.segment_key,c.start_ms,c.learning_text,c.native_text,
                v.title AS video_title,
                CASE WHEN s.start_ms=c.start_ms AND BINARY s.learning_text=BINARY c.learning_text THEN s.end_ms END AS end_ms
                FROM user_word_context c JOIN user_word w ON w.id=c.user_word_id
                LEFT JOIN video v ON v.id=c.video_id AND v.user_id=w.user_id
                LEFT JOIN subtitle_track t ON t.id=c.track_id AND t.user_id=w.user_id AND t.video_id=v.id
                LEFT JOIN subtitle_segment s ON s.id=c.segment_id AND s.track_id=t.id
                WHERE w.user_id=? AND c.id=? AND w.unfavorited_at IS NULL
                """).params(user, contextId).query((rs, n) -> new ContextRow(mapWord(rs, n),
                        rs.getObject("video_id", Long.class), rs.getString("video_title"), rs.getString("track_id"),
                        rs.getString("segment_key"), rs.getLong("start_ms"), rs.getObject("end_ms", Long.class),
                        rs.getString("learning_text"), rs.getString("native_text")))
                .optional().orElseThrow(ApiException::notFound);
        var word = row.word();
        var snapshot = new Snapshot(Kind.CONTEXT, word.lemma(), word.definition(), row.learningText(),
                row.nativeText(), word.language(), asId(row.videoId()), row.videoTitle(), row.trackId(), row.segmentKey(),
                row.startMs(), row.endMs(), categories(word.entryId()));
        return new Source("context:" + contextId, word.id(), contextId, row.videoId(), snapshot);
    }

    private Source sentence(long user, long segmentId, long revision, boolean allowPartial) {
        return jdbc.sql("""
                SELECT v.id AS video_id,v.title,t.id AS track_id,t.learning_language,s.external_segment_key,
                       s.start_ms,s.end_ms,s.learning_text,s.native_text,s.revision
                FROM subtitle_segment s JOIN subtitle_track t ON t.id=s.track_id
                JOIN video v ON v.id=t.video_id AND v.user_id=t.user_id
                WHERE v.user_id=? AND s.id=? AND v.deleted_at IS NULL AND s.status='final'
                  AND (t.status='READY' OR (? AND t.status='PARTIAL'))
                """).params(user, segmentId, allowPartial).query((rs, n) -> {
                    if (rs.getLong("revision") != revision) {
                        throw ApiException.conflict("REVIEW_SOURCE_CHANGED", "字幕已更新，请刷新后添加");
                    }
                    long video = rs.getLong("video_id");
                    var snapshot = new Snapshot(Kind.SENTENCE, "", "", rs.getString("learning_text"), rs.getString("native_text"),
                            rs.getString("learning_language"), asId(video), rs.getString("title"), rs.getString("track_id"),
                            rs.getString("external_segment_key"), rs.getLong("start_ms"), rs.getLong("end_ms"), List.of());
                    return new Source("sentence:" + segmentId, null, null, video, snapshot);
                }).optional().orElseThrow(ApiException::notFound);
    }

    private List<String> categories(Long entryId) {
        if (entryId == null) return List.of();
        return jdbc.sql("""
                SELECT DISTINCT c.code FROM dictionary_study_category ec
                JOIN vocabulary_category c ON c.id=ec.category_id
                WHERE ec.entry_id=? ORDER BY c.code
                """).param(entryId).query(String.class).list();
    }

    private WordRow mapWord(ResultSet rs, int n) throws SQLException {
        return new WordRow(rs.getLong("word_id"), rs.getString("lemma"), rs.getString("language"),
                rs.getObject("entry_id", Long.class), rs.getString("definition"));
    }

    private record WordRow(long id, String lemma, String language, Long entryId, String definition) {}
    private record ContextRow(WordRow word, Long videoId, String videoTitle, String trackId, String segmentKey,
                              long startMs, Long endMs, String learningText, String nativeText) {}

    private static String asId(Long id) { return id == null ? null : id.toString(); }
    private static long required(Long id) { if (id == null || id <= 0) throw invalid(); return id; }
    private static ApiException invalid() { return ApiException.badRequest("INVALID_REVIEW_ITEM", "请选择可用的复习来源"); }
}
