package io.lingua.workspace.vocabulary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DictionaryService {
    private static final String ENTRY_FIELDS = """
            SELECT e.id,e.language,e.lemma,e.normalized_lemma,e.phonetic_uk,e.phonetic_us,e.audio_uk,e.audio_us,e.metadata_json,
                   s.name AS source_name,s.version AS source_version,s.license AS source_license,s.source_url
            """;
    private static final String ENTRY_JOIN = " FROM dictionary_entry e JOIN vocabulary_source s ON s.id=e.source_id";
    public record Category(String code, String name, String description) {}
    public record Sense(String partOfSpeech, String definitionNative, String definitionLearning) {}
    public record Form(String form, String type) {}
    public record Example(String learningText, String nativeText) {}
    public record Source(String name, String version, String license, String url) {}
    public record Entry(String id, String lemma, String language, String phoneticUk, String phoneticUs, String audioUk,
                        String audioUs, List<Sense> senses, List<Form> forms, List<Example> examples,
                        List<Category> categories, List<String> collocations, Source source) {}
    public record Entries(List<Entry> items, long total) {}
    public record CorpusLexeme(String lemma, List<String> forms) {}
    private record Keyed<T>(String entryId, T item) {}
    record Identity(Long id, String lemma, String language, String normalizedLemma) {}

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public DictionaryService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<Category> categories() {
        return jdbc.sql("SELECT code,name,description FROM vocabulary_category ORDER BY id")
                .query((rs, row) -> new Category(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    @Transactional(readOnly = true)
    public Entries search(String query, String language, String category, String match, int page, int size) {
        String q = normalize(query);
        language = SubtitleDocument.language(language, "en");
        if (!"PREFIX".equals(match) && !"EXACT".equals(match)) throw invalid("词库查询方式无效");
        String predicate = " WHERE e.language=:language";
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("language", language);
        if (!q.isEmpty()) {
            String lookup = match.equals("EXACT") ? "= :query" : "LIKE CONCAT(:query,'%') ESCAPE '!'";
            predicate += " AND (e.normalized_lemma " + lookup + " OR EXISTS (SELECT 1 FROM dictionary_form f"
                    + " WHERE f.entry_id=e.id AND f.normalized_form " + lookup + "))";
            parameters.put("query", match.equals("EXACT") ? q : escapeLike(q));
        }
        if (category != null && !category.isBlank()) {
            predicate += """
                    AND EXISTS (SELECT 1 FROM dictionary_entry_category ec JOIN vocabulary_category c
                        ON c.id=ec.category_id WHERE ec.entry_id=e.id AND c.code=:category)
                    """;
            parameters.put("category", category);
        }
        int limit = listLimit(size);
        String sort = " ORDER BY e.normalized_lemma,e.id";
        if (!q.isEmpty()) sort = " ORDER BY (e.normalized_lemma=:exact) DESC,e.normalized_lemma,e.id";
        JdbcClient.StatementSpec request = jdbc.sql(ENTRY_FIELDS + ENTRY_JOIN + predicate + sort + " LIMIT :size OFFSET :offset")
                .params(parameters).param("size", limit).param("offset", offset(page, limit));
        if (!q.isEmpty()) request.param("exact", q);
        List<Entry> candidates = request.query(this::mapEntry).list();
        long total = jdbc.sql("SELECT COUNT(*) " + ENTRY_JOIN + predicate).params(parameters).query(Long.class).single();
        return new Entries(withDetails(candidates), total);
    }

    public List<CorpusLexeme> corpusLexemes(String word, String language) {
        String normalized = normalize(word);
        var rows = jdbc.sql("""
                SELECT e.normalized_lemma, f.normalized_form
                FROM dictionary_entry e LEFT JOIN dictionary_form f ON f.entry_id=e.id
                WHERE e.language=:language AND (e.normalized_lemma=:word OR EXISTS (
                    SELECT 1 FROM dictionary_form matched WHERE matched.entry_id=e.id AND matched.normalized_form=:word
                ))
                ORDER BY (e.normalized_lemma=:word) DESC,e.normalized_lemma,f.normalized_form
                """).param("language", language).param("word", normalized)
                .query((rs, row) -> new Keyed<>(rs.getString(1), rs.getString(2))).list();
        var grouped = new LinkedHashMap<String, LinkedHashSet<String>>();
        for (var row : rows) {
            var forms = grouped.computeIfAbsent(row.entryId(), key -> new LinkedHashSet<>());
            if (row.item() != null) forms.add(row.item());
        }
        return grouped.entrySet().stream()
                .map(entry -> new CorpusLexeme(entry.getKey(), List.copyOf(entry.getValue()))).toList();
    }

    public Map<String, List<String>> corpusLemmaCandidates(Collection<String> forms, String language) {
        var tokens = forms.stream().distinct().toList();
        Map<String, List<String>> candidates = new LinkedHashMap<>();
        final int batchSize = 500;
        for (int start = 0; start < tokens.size(); start += batchSize) {
            var batch = tokens.subList(start, Math.min(tokens.size(), start + batchSize));
            var rows = jdbc.sql("""
                    SELECT e.normalized_lemma AS form, e.normalized_lemma AS lemma
                    FROM dictionary_entry e WHERE e.language=:language AND e.normalized_lemma IN (:forms)
                    UNION DISTINCT
                    SELECT f.normalized_form, e.normalized_lemma
                    FROM dictionary_form f JOIN dictionary_entry e ON e.id=f.entry_id
                    WHERE e.language=:language AND f.normalized_form IN (:forms)
                    ORDER BY form, lemma
                    """).param("language", language).param("forms", batch)
                    .query((rs, row) -> new Keyed<>(rs.getString(1), rs.getString(2))).list();
            rows.forEach(row -> candidates.computeIfAbsent(row.entryId(), key -> new ArrayList<>()).add(row.item()));
        }
        return candidates;
    }

    public Entry entry(long id) {
        List<Entry> entries = entries(List.of(Long.toString(id)));
        if (entries.isEmpty()) throw ApiException.notFound();
        return entries.getFirst();
    }

    List<Entry> entries(List<String> ids) {
        if (ids.isEmpty()) return List.of();
        List<Long> keys = ids.stream().distinct().map(Long::parseLong).toList();
        List<Entry> entries = jdbc.sql(ENTRY_FIELDS + ENTRY_JOIN + " WHERE e.id IN (:ids)").param("ids", keys)
                .query(this::mapEntry).list();
        return withDetails(entries);
    }

    Identity identity(Long id, String language, String lemma) {
        if (id != null) {
            return jdbc.sql("SELECT id,lemma,language,normalized_lemma FROM dictionary_entry WHERE id=:id")
                    .param("id", id).query(this::mapIdentity).optional().orElseThrow(ApiException::notFound);
        }
        String normalized = normalize(lemma);
        if (normalized.isEmpty()) throw invalid("请输入词条或短语");
        String canonicalLanguage = SubtitleDocument.language(language, "en");
        return jdbc.sql("""
                SELECT e.id,e.lemma,e.language,e.normalized_lemma FROM dictionary_entry e
                WHERE e.language=:language AND (e.normalized_lemma=:lemma OR EXISTS
                    (SELECT 1 FROM dictionary_form f WHERE f.entry_id=e.id AND f.normalized_form=:lemma))
                ORDER BY (e.normalized_lemma=:lemma) DESC,e.id LIMIT 1
                """).param("language", canonicalLanguage).param("lemma", normalized).query(this::mapIdentity)
                .optional().orElseGet(() -> new Identity(null, lemma.strip(), canonicalLanguage, normalized));
    }

    private Identity mapIdentity(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Identity(rs.getLong("id"), rs.getString("lemma"), rs.getString("language"), rs.getString("normalized_lemma"));
    }

    private Entry mapEntry(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Entry(rs.getString("id"), rs.getString("lemma"), rs.getString("language"), rs.getString("phonetic_uk"),
                rs.getString("phonetic_us"), rs.getString("audio_uk"), rs.getString("audio_us"), List.of(), List.of(),
                List.of(), List.of(), collocations(rs.getString("metadata_json")), new Source(rs.getString("source_name"), rs.getString("source_version"),
                rs.getString("source_license"), rs.getString("source_url")));
    }

    private List<String> collocations(String metadata) {
        try {
            var values = mapper.readTree(metadata).path("collocations");
            List<String> results = new java.util.ArrayList<>();
            values.forEach(value -> {
                if (value.isTextual()) results.add(value.asText());
            });
            return results;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid dictionary metadata", e);
        }
    }

    private List<Entry> withDetails(List<Entry> entries) {
        if (entries.isEmpty()) return entries;
        List<Long> ids = entries.stream().map(e -> Long.parseLong(e.id())).toList();
        var senses = group(jdbc.sql("""
                SELECT entry_id,part_of_speech,definition_native,definition_learning
                FROM dictionary_sense WHERE entry_id IN (:ids) ORDER BY sort_order,id
                """).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Sense(rs.getString(2), rs.getString(3), rs.getString(4)))).list());
        var forms = group(jdbc.sql("""
                SELECT DISTINCT entry_id,form,form_type FROM dictionary_form WHERE entry_id IN (:ids) ORDER BY form
                """).param("ids", ids).query((rs, row) -> new Keyed<>(rs.getString(1), new Form(rs.getString(2), rs.getString(3)))).list());
        var examples = group(jdbc.sql("""
                SELECT entry_id,learning_text,native_text FROM dictionary_example WHERE entry_id IN (:ids) ORDER BY id
                """).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Example(rs.getString(2), rs.getString(3)))).list());
        var categories = group(jdbc.sql("""
                SELECT DISTINCT ec.entry_id,c.id,c.code,c.name,c.description FROM dictionary_entry_category ec
                JOIN vocabulary_category c ON ec.category_id=c.id WHERE ec.entry_id IN (:ids) ORDER BY c.id
                """).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Category(rs.getString(3), rs.getString(4), rs.getString(5)))).list());
        return entries.stream().map(e -> new Entry(e.id(), e.lemma(), e.language(), e.phoneticUk(), e.phoneticUs(), e.audioUk(),
                e.audioUs(), senses.getOrDefault(e.id(), List.of()), forms.getOrDefault(e.id(), List.of()),
                examples.getOrDefault(e.id(), List.of()), categories.getOrDefault(e.id(), List.of()), e.collocations(), e.source())).toList();
    }

    private <T> Map<String, List<T>> group(List<Keyed<T>> entries) {
        return entries.stream().collect(java.util.stream.Collectors.groupingBy(Keyed::entryId,
                java.util.stream.Collectors.mapping(Keyed::item, java.util.stream.Collectors.toList())));
    }

    static String normalize(String value) {
        if (value == null) return "";
        if (value.length() > 200) throw invalid("词条不能超过 200 个字符");
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replace('’', '\'')
                .strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
        if (normalized.length() > 200) throw invalid("规范化后的词条不能超过 200 个字符");
        return normalized;
    }

    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    static int listLimit(int size) {
        return Math.max(1, Math.min(100, size));
    }

    static long offset(int page, int limit) {
        return (Math.max(1L, page) - 1) * limit;
    }

    static ApiException invalid(String message) {
        return ApiException.badRequest("INVALID_VOCABULARY", message);
    }
}
