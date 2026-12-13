package io.lingua.workspace.corpus;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import io.lingua.workspace.vocabulary.DictionaryService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CorpusSearchService {
    public enum Mode { WORD, LEMMA, PHRASE }

    public record Search(String q, Mode mode, String language, String folderId, List<String> tagIds,
                         String videoId, Integer page, Integer size) {}

    public record Match(int start, int end, Long wordStartMs, Long wordEndMs) {}

    public record Context(String videoId, String title, String folderId, String folderPath, String trackId, long trackRevision,
                          String segmentId, String resourceId, long segmentRevision, String learningLanguage, long startMs, long endMs,
                          String learningText, String nativeText, List<Match> matches, boolean playable) {}

    public record Result(List<Context> items, long total, long occurrences, int videoCount, long coveredVideos,
                         int page, int size, Mode mode, List<String> lemmas) {}

    private record Folder(String parentId, String name) {}
    private record Scope(String prefix, String filter, Map<String, Object> parameters) {}
    private record Candidate(long id, String videoId, String text) {}
    private record Row(long id, String videoId, String title, String folderId, String trackId, long trackRevision,
                       String segmentId, long segmentRevision, String language, long startMs, long endMs, String learningText,
                       String nativeText, String metadata, boolean playable) {}

    private static final int BATCH_SIZE = 512;
    private static final String FROM_READY_TRACKS = """
            FROM video v JOIN subtitle_track t ON t.id=v.corpus_track_id AND t.video_id=v.id AND t.user_id=v.user_id
            """;
    private static final String TRACK_FILTER = """
            WHERE v.user_id=:user AND v.deleted_at IS NULL AND t.status='READY'
              AND (LOWER(t.learning_language)=:language OR LOWER(t.learning_language) LIKE CONCAT(:language,'-%'))
            """;
    private static final String FOLDER_SCOPE = """
            WITH RECURSIVE scoped_folder AS (
              SELECT id FROM library_folder WHERE id=:folder AND user_id=:user AND deleted_at IS NULL
              UNION ALL
              SELECT child.id FROM library_folder child JOIN scoped_folder parent ON child.parent_id=parent.id
                WHERE child.user_id=:user AND child.deleted_at IS NULL
            )
            """;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final DictionaryService dictionary;
    private final CorpusTokenizer tokenizer = new CorpusTokenizer();

    public CorpusSearchService(JdbcClient jdbc, ObjectMapper mapper, DictionaryService dictionary) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.dictionary = dictionary;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Result search(long user, Search input) {
        if (input.q() == null || input.q().length() > 200) throw invalid("请输入 1–200 个字符的单词或短语");
        List<String> phrase = tokenizer.split(input.q()).stream().map(CorpusTokenizer.Token::form).toList();
        if (phrase.isEmpty() || phrase.size() > 16) throw invalid("请输入 1–16 个词");
        Mode mode = input.mode() == null ? (phrase.size() == 1 ? Mode.LEMMA : Mode.PHRASE) : input.mode();
        if (mode != Mode.PHRASE && phrase.size() != 1) throw invalid("多词检索请使用短语模式");

        String language = SubtitleDocument.language(input.language(), "en");
        var baseLanguage = Locale.forLanguageTag(language).getLanguage();
        Set<String> forms = new LinkedHashSet<>(phrase);
        List<String> lemmas = new ArrayList<>();
        if (mode == Mode.LEMMA) {
            for (var lexeme : dictionary.corpusLexemes(phrase.getFirst(), baseLanguage)) {
                lemmas.add(lexeme.lemma());
                addSurfaceForm(forms, lexeme.lemma());
                lexeme.forms().forEach(form -> addSurfaceForm(forms, form));
            }
        }
        Scope scope = scope(user, language.toLowerCase(Locale.ROOT), input);
        long covered = jdbc.sql(scope.prefix() + "SELECT COUNT(*) " + FROM_READY_TRACKS + TRACK_FILTER + scope.filter() + """
                AND EXISTS (SELECT 1 FROM subtitle_segment s WHERE s.track_id=t.id AND s.status='final'
                    AND LENGTH(s.learning_text)>0)
                """).params(scope.parameters()).query(Long.class).single();
        int page = input.page() == null ? 1 : Math.max(1, input.page());
        int size = input.size() == null ? 20 : Math.clamp(input.size(), 1, 100);
        if (covered == 0) return new Result(List.of(), 0, 0, 0, 0, page, size, mode, List.copyOf(lemmas));

        return collect(user, scope, page, size, mode, phrase, forms, List.copyOf(lemmas), covered);
    }

    private Result collect(long user, Scope scope, int page, int size, Mode mode, List<String> phrase,
                           Set<String> forms, List<String> lemmas, long covered) {
        long first = (page - 1L) * size;
        long total = 0;
        long occurrences = 0;
        long cursor = Long.MAX_VALUE;
        Map<Long, List<CorpusTokenizer.Span>> selected = new HashMap<>();
        var seen = new HashSet<String>();
        List<Candidate> candidates;
        do {
            candidates = batch(scope, cursor);
            for (Candidate candidate : candidates) {
                var spans = tokenizer.matches(candidate.text(), phrase, forms);
                if (spans.isEmpty()) continue;
                if (total >= first && selected.size() < size) selected.put(candidate.id(), spans);
                total++;
                occurrences += spans.size();
                seen.add(candidate.videoId());
            }
            if (!candidates.isEmpty()) cursor = candidates.getLast().id();
        } while (candidates.size() == BATCH_SIZE);

        return new Result(contexts(user, scope, selected), total, occurrences, seen.size(), covered, page, size, mode, lemmas);
    }

    private List<Candidate> batch(Scope scope, long cursor) {
        return jdbc.sql(scope.prefix() + """
                SELECT s.id,v.id AS video_id,s.learning_text
                """ + FROM_READY_TRACKS + """
                JOIN subtitle_segment s ON s.track_id=t.id
                """ + TRACK_FILTER + scope.filter() + """
                AND s.status='final' AND LENGTH(s.learning_text)>0 AND s.id<:cursor
                ORDER BY s.id DESC LIMIT :batch
                """).params(scope.parameters()).param("cursor", cursor).param("batch", BATCH_SIZE)
                .query((rs, index) -> new Candidate(rs.getLong("id"), rs.getString("video_id"), rs.getString("learning_text"))).list();
    }

    private List<Context> contexts(long user, Scope scope, Map<Long, List<CorpusTokenizer.Span>> selected) {
        if (selected.isEmpty()) return List.of();
        var folders = loadFolders(user);
        return jdbc.sql(scope.prefix() + """
                SELECT s.id,v.id AS video_id,v.title,v.folder_id,t.id AS track_id,t.revision AS track_revision,
                       t.learning_language,s.external_segment_key,s.revision,s.start_ms,s.end_ms,s.learning_text,
                       s.native_text,s.metadata_json,(v.media_status='READY') AS playable
                """ + FROM_READY_TRACKS + """
                JOIN subtitle_segment s ON s.track_id=t.id
                """ + TRACK_FILTER + scope.filter() + """
                AND s.status='final' AND s.id IN (:selected) ORDER BY s.id DESC
                """).params(scope.parameters()).param("selected", selected.keySet())
                .query((rs, index) -> {
                    Row row = row(rs);
                    return context(row, selected.get(row.id()), folders);
                }).list();
    }

    private Scope scope(long user, String language, Search input) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("user", user);
        parameters.put("language", language);
        String prefix = "";
        StringBuilder filter = new StringBuilder();
        if (input.folderId() != null && !input.folderId().isBlank()) {
            long folder = resourceId(input.folderId());
            jdbc.sql("SELECT id FROM library_folder WHERE id=:folder AND user_id=:user AND deleted_at IS NULL")
                    .param("folder", folder).param("user", user).query(Long.class).optional().orElseThrow(ApiException::notFound);
            parameters.put("folder", folder);
            prefix = FOLDER_SCOPE;
            filter.append(" AND v.folder_id IN (SELECT id FROM scoped_folder)");
        }
        if (input.videoId() != null && !input.videoId().isBlank()) {
            parameters.put("video", resourceId(input.videoId()));
            filter.append(" AND v.id=:video");
        }
        if (input.tagIds() != null && !input.tagIds().isEmpty()) {
            if (input.tagIds().size() > 30) throw invalid("不能使用超过 30 个标签筛选");
            var tagIds = input.tagIds().stream().map(CorpusSearchService::resourceId).distinct().toList();
            parameters.put("tags", tagIds);
            parameters.put("tagCount", tagIds.size());
            filter.append("""
                     AND :tagCount=(SELECT COUNT(*) FROM video_tag vt JOIN user_tag g ON g.id=vt.tag_id
                         WHERE vt.video_id=v.id AND g.user_id=:user AND vt.tag_id IN (:tags))
                    """);
        }
        return new Scope(prefix, filter + "\n", parameters);
    }

    private void addSurfaceForm(Set<String> forms, String form) {
        var tokens = tokenizer.split(form);
        if (tokens.size() == 1) forms.add(tokens.getFirst().form());
    }

    private Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getLong("id"), rs.getString("video_id"), rs.getString("title"), rs.getString("folder_id"),
                rs.getString("track_id"), rs.getLong("track_revision"), rs.getString("external_segment_key"),
                rs.getLong("revision"), rs.getString("learning_language"), rs.getLong("start_ms"), rs.getLong("end_ms"),
                rs.getString("learning_text"), rs.getString("native_text"), rs.getString("metadata_json"), rs.getBoolean("playable"));
    }

    private Context context(Row row, List<CorpusTokenizer.Span> spans, Map<String, Folder> folders) {
        JsonNode timings;
        try {
            timings = mapper.readTree(row.metadata()).path("wordTimings");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored subtitle metadata", e);
        }
        List<Match> matches = spans.stream().map(span -> timedMatch(span, timings)).toList();
        return new Context(row.videoId(), row.title(), row.folderId(), folderPath(row.folderId(), folders), row.trackId(),
                row.trackRevision(), row.segmentId(), Long.toString(row.id()), row.segmentRevision(), row.language(), row.startMs(),
                row.endMs(), row.learningText(), row.nativeText(), matches, row.playable());
    }

    private Match timedMatch(CorpusTokenizer.Span span, JsonNode timings) {
        // Use only a timing actually attached to these exact UTF-16 token boundaries.
        for (JsonNode word : timings) {
            if (word.path("charStart").asInt(-1) == span.start() && word.path("charEnd").asInt(-1) == span.end()
                    && word.path("startMs").canConvertToLong() && word.path("endMs").canConvertToLong()) {
                return new Match(span.start(), span.end(), word.path("startMs").asLong(), word.path("endMs").asLong());
            }
        }
        return new Match(span.start(), span.end(), null, null);
    }

    private Map<String, Folder> loadFolders(long user) {
        Map<String, Folder> folders = new HashMap<>();
        jdbc.sql("SELECT id,parent_id,name FROM library_folder WHERE user_id=:user AND deleted_at IS NULL")
                .param("user", user)
                .query(rs -> {
                    while (rs.next()) folders.put(rs.getString(1), new Folder(rs.getString(2), rs.getString(3)));
                    return folders;
                });
        return folders;
    }

    private String folderPath(String id, Map<String, Folder> folders) {
        List<String> path = new ArrayList<>();
        var seen = new HashSet<String>();
        for (Folder folder; seen.add(id) && (folder = folders.get(id)) != null; id = folder.parentId()) {
            path.add(folder.name());
        }
        Collections.reverse(path);
        return String.join(" / ", path);
    }

    private static long resourceId(String supplied) {
        try {
            long id = Long.parseLong(supplied);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Report malformed identifiers using the same error as out-of-range identifiers.
        }
        throw invalid("无效的资源 ID");
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest("INVALID_CORPUS_QUERY", message);
    }
}
