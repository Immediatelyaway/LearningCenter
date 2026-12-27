package io.lingua.workspace.vocabulary;

import io.lingua.workspace.media.MediaAccessService;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.TableOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static io.lingua.workspace.vocabulary.DictionaryService.invalid;

@Service
public class WordbookService {
    private static final Set<String> MASTERY = Set.of("UNLEARNED", "LEARNING", "MASTERED");
    private static final String OWNED = " FROM user_word w WHERE w.user_id=:user AND w.unfavorited_at IS NULL ";
    private static final String CHRONOLOGY = " ORDER BY w.created_at DESC,w.id DESC";

    public record ContextInput(String videoId, String trackId, String segmentId, Long startMs, String learningText,
                               String nativeText) {}
    public record Save(String entryId, String lemma, String language, String customDefinition, ContextInput context) {}
    public record Edit(String note, String customDefinition, String masteryStatus, Instant lastReviewedAt, List<String> tagIds) {}
    public record Batch(List<String> ids, String operation, String masteryStatus) {}
    public record Filters(String q, String category, String masteryStatus, String tagId, String videoId, String from,
                          String to) {}
    public record Context(String id, String videoId, String videoTitle, String trackId, String segmentId,
                          long startMs, String learningText, String nativeText, String mediaKind, String coverUrl) {}
    public record Word(String id, String entryId, String lemma, String language, String masteryStatus,
                       String customDefinition, String note, Instant createdAt, Instant lastReviewedAt,
                       List<String> tagIds, List<Context> contexts, DictionaryService.Entry entry) {}
    public record Page(List<Word> items, long total) {}
    public record ReadingTerm(String id, String language, String lemma, String definition, List<String> forms) {}
    private record Criteria(String sql, Map<String, Object> params) {}
    private record DateBound(Instant instant, boolean exclusive) {}
    private record Captured(Long resourceId, long startMs, String learningText, String nativeText) {}
    private record Ref<T>(String wordId, T value) {}

    private final JdbcClient jdbc;
    private final DictionaryService dictionary;

    public WordbookService(JdbcClient jdbc, DictionaryService dictionary) {
        this.jdbc = jdbc;
        this.dictionary = dictionary;
    }

    @Transactional(readOnly = true)
    public Page list(long user, Filters filters, int page, int size) {
        return list(user, filters, page, size, null);
    }

    @Transactional(readOnly = true)
    public Page list(long user, Filters filters, int page, int size, String sort) {
        Criteria criteria = criteria(user, filters);
        int limit = DictionaryService.listLimit(size);
        long total = jdbc.sql("SELECT COUNT(*)" + OWNED + criteria.sql()).params(criteria.params()).query(Long.class).single();
        var order = TableOrder.by(sort, Map.of("lemma", "w.normalized_lemma", "mastery", "FIELD(w.mastery_status, 'UNLEARNED', 'LEARNING', 'MASTERED')",
                "created", "w.created_at"), "w.created_at DESC,w.id DESC", "w.id DESC");
        List<Word> words = jdbc.sql("SELECT w.*" + OWNED + criteria.sql() + " ORDER BY " + order + " LIMIT :size OFFSET :offset")
                .params(criteria.params()).param("size", limit).param("offset", DictionaryService.offset(page, limit))
                .query(this::word).list();
        return new Page(withDetails(user, words), total);
    }

    @Transactional(readOnly = true)
    public List<String> favorites(long user, List<String> entryIds) {
        if (entryIds.isEmpty()) return List.of();
        if (entryIds.size() > 100) throw invalid("最多查询 100 个词库词条");
        var ids = entryIds.stream().map(WordbookService::id).distinct().toList();
        return jdbc.sql("""
                SELECT e.id FROM dictionary_entry e JOIN user_word w
                  ON w.user_id=:user AND w.language=e.language AND w.normalized_lemma=e.normalized_lemma
                WHERE w.unfavorited_at IS NULL AND e.id IN (:ids)
                """)
                .param("user", user).param("ids", ids).query(Long.class).list().stream().map(String::valueOf).toList();
    }

    @Transactional(readOnly = true)
    public Optional<String> favoriteId(long user, String entryId, String lemma, String language) {
        var identity = dictionary.identity(optionalId(entryId), language, lemma);
        return jdbc.sql("SELECT id" + OWNED + " AND w.language=:language AND w.normalized_lemma=:lemma")
                .param("user", user).param("language", identity.language()).param("lemma", identity.normalizedLemma())
                .query(Long.class).optional().map(String::valueOf);
    }

    @Transactional(readOnly = true)
    public Map<String, List<String>> highlights(long user) {
        var terms = new LinkedHashMap<String, List<String>>();
        jdbc.sql("""
                SELECT w.language, w.normalized_lemma AS term FROM user_word w WHERE w.user_id=:user AND w.unfavorited_at IS NULL
                UNION DISTINCT
                SELECT w.language, f.normalized_form FROM user_word w
                JOIN dictionary_form f ON f.entry_id=w.entry_id WHERE w.user_id=:user AND w.unfavorited_at IS NULL
                """).param("user", user).query(rs -> {
                    while (rs.next()) terms.computeIfAbsent(rs.getString("language"), ignored -> new ArrayList<>())
                            .add(rs.getString("term"));
                    return terms;
                });
        return terms;
    }

    @Transactional(readOnly = true)
    public List<ReadingTerm> readingIndex(long user) {
        // Match in the reader, without uploading the document or loading all saved contexts and notes.
        var forms = group(jdbc.sql("""
                SELECT DISTINCT w.id,f.normalized_form FROM user_word w JOIN dictionary_form f ON f.entry_id=w.entry_id
                WHERE w.user_id=:user AND w.unfavorited_at IS NULL
                """).param("user", user).query((rs, row) -> new Ref<>(rs.getString(1), rs.getString(2))).list());
        return jdbc.sql("""
                SELECT w.id,w.language,w.lemma,LEFT(COALESCE(NULLIF(w.custom_definition,''),
                    (SELECT COALESCE(NULLIF(s.definition_native,''),s.definition_learning)
                     FROM dictionary_sense s WHERE s.entry_id=w.entry_id ORDER BY s.sort_order,s.id LIMIT 1),'') ,160) AS definition
                """ + OWNED + CHRONOLOGY).param("user", user)
                .query((rs, row) -> new ReadingTerm(rs.getString("id"), rs.getString("language"), rs.getString("lemma"),
                        rs.getString("definition"), forms.getOrDefault(rs.getString("id"), List.of()))).list();
    }

    @Transactional(readOnly = true)
    public Word detail(long user, long id) {
        return withDetails(user, List.of(owned(user, id, false))).getFirst();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Word add(long user, Save input) {
        var identity = dictionary.identity(optionalId(input.entryId()), input.language(), input.lemma());
        String definition = text(input.customDefinition(), 12000);
        jdbc.sql("""
                INSERT INTO user_word(user_id,entry_id,language,lemma,normalized_lemma,custom_definition)
                VALUES(:user,:entry,:language,:lemma,:key,:definition) AS incoming
                ON DUPLICATE KEY UPDATE entry_id=COALESCE(user_word.entry_id,incoming.entry_id),unfavorited_at=NULL
                """).param("user", user).param("entry", identity.id()).param("language", identity.language())
                .param("lemma", identity.lemma()).param("key", identity.normalizedLemma()).param("definition", definition).update();
        long wordId = jdbc.sql("SELECT id" + OWNED + " AND w.language=:language AND w.normalized_lemma=:key")
                .param("user", user).param("language", identity.language()).param("key", identity.normalizedLemma())
                .query(Long.class).single();
        if (input.context() != null) saveContext(user, wordId, input.context());
        return detail(user, wordId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Word addContext(long user, long id, ContextInput input) {
        owned(user, id, true);
        saveContext(user, id, input);
        return detail(user, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Word edit(long user, long id, Edit input) {
        Word before = owned(user, id, true);
        String note = input.note() == null ? before.note() : text(input.note(), 12000);
        String customDefinition = input.customDefinition() == null ? before.customDefinition() : text(input.customDefinition(), 12000);
        String mastery = input.masteryStatus() == null ? before.masteryStatus() : mastery(input.masteryStatus());
        Instant reviewed = input.lastReviewedAt() == null ? before.lastReviewedAt() : input.lastReviewedAt();
        jdbc.sql("""
                UPDATE user_word SET note=:note,custom_definition=:definition,mastery_status=:mastery,last_reviewed_at=:reviewed
                WHERE id=:id AND user_id=:user
                """).param("id", id).param("user", user).param("note", note).param("definition", customDefinition)
                .param("mastery", mastery).param("reviewed", reviewed == null ? null : Timestamp.from(reviewed)).update();
        if (input.tagIds() != null) replaceTags(user, id, input.tagIds());
        return detail(user, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long user, long id) {
        owned(user, id, true);
        jdbc.sql("UPDATE user_word SET unfavorited_at=CURRENT_TIMESTAMP(3) WHERE id=:id AND user_id=:user")
                .param("id", id).param("user", user).update();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void batch(long user, Batch input) {
        if (input.ids() == null || input.ids().isEmpty() || input.ids().size() > 100) throw invalid("请选择 1–100 条收藏");
        List<Long> ids = input.ids().stream().map(WordbookService::id).distinct().sorted().toList();
        long ownedCount = jdbc.sql("SELECT id FROM user_word WHERE user_id=:user AND unfavorited_at IS NULL AND id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids", ids).param("user", user).query(Long.class).list().size();
        if (ownedCount != ids.size()) throw ApiException.notFound();
        switch (input.operation() == null ? "" : input.operation()) {
            case "DELETE" -> jdbc.sql("UPDATE user_word SET unfavorited_at=CURRENT_TIMESTAMP(3) WHERE user_id=:user AND id IN (:ids)")
                    .param("user", user).param("ids", ids).update();
            case "MASTERY" -> jdbc.sql("UPDATE user_word SET mastery_status=:status WHERE user_id=:user AND id IN (:ids)")
                    .param("user", user).param("ids", ids).param("status", mastery(input.masteryStatus())).update();
            default -> throw invalid("单词本批量操作无效");
        }
    }

    @Transactional(readOnly = true)
    public void export(long user, Filters filters, java.util.function.Consumer<Word> sink) {
        Criteria criteria = criteria(user, filters);
        List<Word> next;
        long offset = 0;
        do {
            next = jdbc.sql("SELECT w.*" + OWNED + criteria.sql() + CHRONOLOGY + " LIMIT 100 OFFSET :offset")
                    .params(criteria.params()).param("offset", offset).query(this::word).list();
            withDetails(user, next).forEach(sink);
            offset += next.size();
        } while (next.size() == 100);
    }

    private Criteria criteria(long user, Filters input) {
        StringBuilder sql = new StringBuilder();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("user", user);
        if (input.q() != null && !input.q().isBlank()) {
            sql.append("""
                    AND (w.normalized_lemma LIKE CONCAT('%',:q,'%') ESCAPE '!'
                         OR COALESCE(w.note,'') LIKE CONCAT('%',:q,'%') ESCAPE '!'
                         OR COALESCE(w.custom_definition,'') LIKE CONCAT('%',:q,'%') ESCAPE '!')
                    """);
            params.put("q", DictionaryService.escapeLike(DictionaryService.normalize(input.q())));
        }
        if (input.category() != null && !input.category().isBlank()) {
            sql.append("""
                    AND EXISTS (SELECT 1 FROM dictionary_study_category ec JOIN vocabulary_category c
                    ON ec.category_id=c.id WHERE ec.entry_id=w.entry_id AND c.code=:category)
                    """);
            params.put("category", input.category());
        }
        if (input.masteryStatus() != null && !input.masteryStatus().isBlank()) {
            sql.append(" AND w.mastery_status=:mastery");
            params.put("mastery", mastery(input.masteryStatus()));
        }
        if (input.tagId() != null && !input.tagId().isBlank()) {
            sql.append(" AND EXISTS (SELECT 1 FROM word_tag wt WHERE wt.user_word_id=w.id AND wt.tag_id=:tag)");
            params.put("tag", id(input.tagId()));
        }
        if (input.videoId() != null && !input.videoId().isBlank()) {
            sql.append(" AND EXISTS (SELECT 1 FROM user_word_context wc WHERE wc.user_word_id=w.id AND wc.video_id=:video)");
            params.put("video", id(input.videoId()));
        }
        DateBound from = dateBound(input.from(), false);
        DateBound to = dateBound(input.to(), true);
        if (from != null && to != null && (from.instant().isAfter(to.instant())
                || to.exclusive() && from.instant().equals(to.instant()))) throw invalid("收藏日期范围无效");
        if (from != null) {
            sql.append(" AND w.created_at>=:from");
            params.put("from", Timestamp.from(from.instant()));
        }
        if (to != null) {
            sql.append(to.exclusive() ? " AND w.created_at<:to" : " AND w.created_at<=:to");
            params.put("to", Timestamp.from(to.instant()));
        }
        return new Criteria(sql.toString(), params);
    }

    private DateBound dateBound(String input, boolean upper) {
        if (input == null || input.isBlank()) return null;
        try {
            if (input.length() == 10) {
                LocalDate date = LocalDate.parse(input);
                if (upper) date = date.plusDays(1);
                return new DateBound(date.atStartOfDay(ZoneOffset.UTC).toInstant(), upper);
            }
            return new DateBound(Instant.parse(input), false);
        } catch (DateTimeParseException e) {
            throw invalid("收藏日期须使用 ISO 日期或时间");
        }
    }

    private void saveContext(long user, long word, ContextInput input) {
        Long videoId = optionalId(input.videoId());
        Long trackId = optionalId(input.trackId());
        String segmentKey = input.segmentId();
        if (videoId == null && (trackId != null || segmentKey != null) || trackId == null && segmentKey != null) {
            throw invalid("字幕来源必须关联对应的视频及轨道");
        }
        Long duration = null;
        if (videoId != null) {
            duration = jdbc.sql("""
                    SELECT COALESCE(duration_ms,-1) FROM video WHERE id=:id AND user_id=:user AND deleted_at IS NULL FOR SHARE
                    """).param("user", user).param("id", videoId).query(Long.class).optional().orElseThrow(ApiException::notFound);
        }
        if (trackId != null) jdbc.sql("SELECT id FROM subtitle_track WHERE user_id=:user AND video_id=:video AND canonical_slot=1 AND id=:track FOR SHARE")
                .param("user", user).param("video", videoId).param("track", trackId)
                .query(Long.class).optional().orElseThrow(ApiException::notFound);
        // The vocabulary tab can be backed by a track that is not currently displayed.
        if (trackId!=null && segmentKey==null && input.startMs()!=null &&
                Objects.toString(input.learningText(),"").isBlank() && Objects.toString(input.nativeText(),"").isBlank()) {
            segmentKey=jdbc.sql("""
                    SELECT external_segment_key FROM subtitle_segment
                    WHERE track_id=? AND start_ms=? AND status='final' ORDER BY id LIMIT 1
                    """).params(trackId,input.startMs()).query(String.class).optional()
                    .orElseThrow(()->invalid("未找到单词所在字幕，请刷新视频词汇后重试"));
        }
        Captured snapshot;
        if (segmentKey != null) {
            snapshot = jdbc.sql("""
                    SELECT id,start_ms,learning_text,native_text FROM subtitle_segment WHERE track_id=:track AND external_segment_key=:key
                    """).param("track", trackId).param("key", segmentKey)
                    .query((rs, row) -> new Captured(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)))
                    .optional().orElseThrow(ApiException::notFound);
        } else {
            String learning = text(Objects.toString(input.learningText(), ""), 12000);
            String nativeText = text(Objects.toString(input.nativeText(), ""), 12000);
            long start = input.startMs() == null ? 0 : input.startMs();
            if (start < 0 || duration != null && duration >= 0 && start > duration) throw invalid("来源时间点超出视频范围");
            if (learning.isBlank() && nativeText.isBlank()) throw invalid("来源原句和译文至少填写一项");
            snapshot = new Captured(null, start, learning, nativeText);
        }
        String key = contextKey(videoId, trackId, segmentKey, snapshot);
        jdbc.sql("""
                INSERT INTO user_word_context(user_word_id,video_id,track_id,segment_id,segment_key,start_ms,
                                              learning_text,native_text,context_key)
                VALUES(:word,:video,:track,:segment,:segmentKey,:start,:learning,:native,:context)
                ON DUPLICATE KEY UPDATE id=user_word_context.id
                """).param("word", word).param("video", videoId).param("track", trackId)
                .param("segment", snapshot.resourceId()).param("segmentKey", segmentKey).param("start", snapshot.startMs())
                .param("learning", snapshot.learningText()).param("native", snapshot.nativeText()).param("context", key).update();
    }

    private String contextKey(Long video, Long track, String segment, Captured snapshot) {
        String identity = segment == null
                ? (video + "/" + track + "/" + snapshot.startMs() + "/" + snapshot.learningText().length() + ":"
                + snapshot.learningText() + snapshot.nativeText()) : video + "/" + track + "/" + segment;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void replaceTags(long user, long word, List<String> requested) {
        if (requested.size() > 50) throw invalid("收藏标签最多 50 个");
        List<Long> ids = requested.stream().map(WordbookService::id).distinct().toList();
        if (!ids.isEmpty()) {
            if (jdbc.sql("SELECT COUNT(*) FROM user_tag WHERE user_id=:user AND id IN (:tags)").param("user", user)
                    .param("tags", ids).query(Long.class).single() != ids.size()) throw ApiException.notFound();
        }
        jdbc.sql("DELETE FROM word_tag WHERE user_word_id=:word").param("word", word).update();
        if (!ids.isEmpty()) jdbc.sql("""
                INSERT INTO word_tag(user_word_id,tag_id) SELECT :word,id FROM user_tag WHERE user_id=:user AND id IN (:tags)
                """).param("word", word).param("user", user).param("tags", ids).update();
    }

    private Word owned(long user, long id, boolean lock) {
        return jdbc.sql("SELECT w.*" + OWNED + " AND w.id=:id" + (lock ? " FOR UPDATE" : ""))
                .param("user", user).param("id", id).query(this::word).optional().orElseThrow(ApiException::notFound);
    }

    private Word word(ResultSet rs, int row) throws SQLException {
        Timestamp reviewed = rs.getTimestamp("last_reviewed_at");
        return new Word(rs.getString("id"), rs.getString("entry_id"), rs.getString("lemma"), rs.getString("language"),
                rs.getString("mastery_status"), rs.getString("custom_definition"), rs.getString("note"),
                rs.getTimestamp("created_at").toInstant(), reviewed == null ? null : reviewed.toInstant(),
                List.of(), List.of(), null);
    }

    private List<Word> withDetails(long user, List<Word> words) {
        if (words.isEmpty()) return words;
        List<Long> ids = words.stream().map(w -> Long.parseLong(w.id())).toList();
        var entries = dictionary.entries(words.stream().map(Word::entryId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(DictionaryService.Entry::id, e -> e));
        var contexts = group(jdbc.sql("""
                SELECT c.user_word_id,c.id,v.id AS video_id,v.title,v.media_kind,c.track_id,c.segment_key,c.start_ms,c.learning_text,c.native_text,
                       m.id AS cover_id,m.storage_key AS cover_key
                FROM user_word_context c LEFT JOIN video v ON v.id=c.video_id AND v.user_id=:user AND v.deleted_at IS NULL
                LEFT JOIN media_asset m ON m.video_id=v.id AND m.user_id=:user AND m.asset_type='COVER' AND m.status='READY'
                WHERE c.user_word_id IN (:ids) ORDER BY c.created_at,c.id
                """).param("user", user).param("ids", ids)
                .query((rs, row) -> new Ref<>(rs.getString(1), new Context(rs.getString("id"), rs.getString("video_id"),
                        rs.getString("title"), rs.getString("track_id"), rs.getString("segment_key"), rs.getLong("start_ms"),
                        rs.getString("learning_text"), rs.getString("native_text"), rs.getString("media_kind"),
                        MediaAccessService.coverUrl(rs.getString("cover_id"), rs.getString("cover_key"))))).list());
        var tags = group(jdbc.sql("SELECT user_word_id,tag_id FROM word_tag WHERE user_word_id IN (:ids) ORDER BY tag_id")
                .param("ids", ids).query((rs, row) -> new Ref<>(rs.getString(1), rs.getString(2))).list());
        return words.stream().map(w -> new Word(w.id(), w.entryId(), w.lemma(), w.language(), w.masteryStatus(),
                w.customDefinition(), w.note(), w.createdAt(), w.lastReviewedAt(), tags.getOrDefault(w.id(), List.of()),
                contexts.getOrDefault(w.id(), List.of()), entries.get(w.entryId()))).toList();
    }

    private <T> Map<String, List<T>> group(List<Ref<T>> values) {
        return values.stream().collect(Collectors.groupingBy(Ref::wordId, Collectors.mapping(Ref::value, Collectors.toList())));
    }

    private String text(String value, int length) {
        if (value != null && value.length() > length) throw invalid("文本内容过长");
        return value;
    }

    private String mastery(String value) {
        if (value == null || !MASTERY.contains(value)) throw invalid("掌握状态无效");
        return value;
    }

    private static Long optionalId(String value) {
        return value == null || value.isBlank() ? null : id(value);
    }

    private static long id(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Convert malformed resource identifiers to the vocabulary input error.
        }
        throw invalid("资源标识无效");
    }
}
