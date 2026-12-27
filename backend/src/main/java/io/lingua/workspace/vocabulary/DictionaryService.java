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
import java.util.regex.Pattern;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DictionaryService {
    private static final String ENTRY_FIELDS = """
            SELECT e.id,e.language,e.lemma,e.normalized_lemma,e.phonetic_uk,e.phonetic_us,e.phonetic_unspecified,
                   e.audio_uk,e.audio_us,e.metadata_json,
                   s.name AS source_name,s.version AS source_version,s.license AS source_license,s.source_url
            """;
    private static final String ENTRY_JOIN = " FROM dictionary_entry e JOIN vocabulary_source s ON s.id=e.source_id";
    private static final String SOURCE_FIELDS = "s.name AS source_name,s.version AS source_version,s.license AS source_license,s.source_url";
    private static final String CATEGORY_FILTER = """
            AND e.id IN (SELECT ec.entry_id FROM dictionary_entry_category ec
                JOIN vocabulary_category c ON c.id=ec.category_id WHERE ec.study_visible=TRUE AND c.code IN (:categories))
            """;
    private static final Pattern HAN_TEXT = Pattern.compile("\\p{IsHan}+");
    private static final Pattern ENGLISH_PHRASE = Pattern.compile("([a-z]+)( [a-z][a-z' -]*)");

    public record Category(String code, String name, String description, String groupName) {}
    public record Sense(String partOfSpeech, String definitionNative, String definitionLearning, Source source) {}
    public record Form(String form, String type) {}
    public record Example(String learningText, String nativeText) {}
    public record Source(String name, String version, String license, String url) {}
    public record Entry(String id, String lemma, String language, String phoneticUk, String phoneticUs, String audioUk,
                        String audioUs, List<Sense> senses, List<Form> forms, List<Example> examples,
                        List<Category> categories, List<String> collocations, Source source, String phoneticUnspecified,
                        String entryType, List<String> spellings) {}
    public record Entries(List<Entry> items, long total) {}
    public record CorpusLexeme(String lemma, List<String> forms) {}
    private record Keyed<T>(String entryId, T item) {}
    private record RankedHit(String id, long total) {}
    record Identity(Long id, String lemma, String language, String normalizedLemma) {}

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public DictionaryService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<Category> categories() {
        return jdbc.sql("SELECT code,name,description,group_name FROM vocabulary_category ORDER BY id")
                .query((rs, row) -> new Category(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    }

    @Transactional(readOnly = true)
    public Entries search(String query, String language, String category, String match, int page, int size) {
        String q = normalize(query);
        language = SubtitleDocument.language(language, "en");
        if (!List.of("PREFIX", "EXACT", "SMART", "MEANING").contains(match)) throw invalid("词库查询方式无效");
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("language", language);
        String predicate = " WHERE e.language=:language";
        if (category != null && !category.isBlank()) {
            predicate += " " + CATEGORY_FILTER;
            var categories = java.util.Arrays.stream(category.split(",")).map(String::strip)
                    .filter(code -> !code.isEmpty()).distinct().toList();
            if (categories.isEmpty() || categories.size() > 100) throw invalid("请选择 1–100 个词表");
            parameters.put("categories", categories);
        }
        int limit = listLimit(size);
        long offset = offset(page, limit);
        if (!q.isEmpty()) return searchRanked(q, match, predicate, parameters, limit, offset);

        List<Entry> candidates = jdbc.sql(ENTRY_FIELDS + ENTRY_JOIN + predicate
                + " ORDER BY e.normalized_lemma,e.id LIMIT :size OFFSET :offset")
                .params(parameters).param("size", limit).param("offset", offset).query(this::mapEntry).list();
        long total = jdbc.sql("SELECT COUNT(*) FROM dictionary_entry e" + predicate)
                .params(parameters).query(Long.class).single();
        return new Entries(withDetails(candidates), total);
    }

    public record PracticeWord(String id, String lemma, String definition, String audioUs, String audioUk) {}

    @Transactional(readOnly = true)
    public List<PracticeWord> practiceSample(List<String> topics, List<String> levels, int size) {
        return practicePool(topics, levels, size, true, true);
    }

    private static String practiceGroup(String group) {
        return """
                JOIN (SELECT DISTINCT ec.entry_id FROM dictionary_entry_category ec
                      JOIN vocabulary_category c ON c.id=ec.category_id
                      WHERE ec.study_visible=TRUE AND c.code IN (:%1$s)) picked_%1$s
                  ON picked_%1$s.entry_id=e.id
                """.formatted(group);
    }

    // The manual picker needs the complete filtered set to count usable, distinct materials.
    @Transactional(readOnly = true)
    public List<PracticeWord> practicePool(List<String> topics, List<String> levels, int size, boolean words, boolean phrases) {
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("han", "\\p{Han}");
        String scoped = words && phrases ? "" : " AND LOCATE(' ', e.normalized_lemma)" + (phrases ? ">0" : "=0");
        if (!topics.isEmpty()) {
            scoped += CATEGORY_FILTER;
            parameters.put("categories", topics);
        }
        if (!levels.isEmpty()) {
            scoped += CATEGORY_FILTER.replace(":categories", ":levels");
            parameters.put("levels", levels);
        }
        if (size == 0) {
            parameters.remove("han");
            // Materialize each distinct set once. H2 can otherwise repeat a large
            // IN subquery for every sense in a full dictionary count.
            String groups = (topics.isEmpty() ? "" : practiceGroup("categories"))
                    + (levels.isEmpty() ? "" : practiceGroup("levels"));
            String kind = words && phrases ? "" : " AND LOCATE(' ', e.normalized_lemma)" + (phrases ? ">0" : "=0");
            var result = new LinkedHashMap<String,PracticeWord>();
            jdbc.sql("""
                    SELECT e.id,e.lemma,e.audio_us,e.audio_uk,s.definition_native
                    FROM dictionary_entry e %s JOIN dictionary_sense s ON s.entry_id=e.id
                    WHERE e.language='en' AND s.definition_native <> ''
                    """.formatted(groups) + kind + " ORDER BY e.id,s.sort_order,s.id")
                    .params(parameters).query((RowCallbackHandler) rs -> {
                        String id = rs.getString(1);
                        String definition = rs.getString(5);
                        if (!result.containsKey(id) && HAN_TEXT.matcher(definition).find()) {
                            result.put(id, new PracticeWord(id,rs.getString(2),definition.strip(),rs.getString(3),rs.getString(4)));
                        }
                    });
            return new ArrayList<>(result.values());
        }
        return jdbc.sql("""
                SELECT e.id,e.lemma,e.audio_us,e.audio_uk,
                    (SELECT ds.definition_native FROM dictionary_sense ds WHERE ds.entry_id=e.id
                        AND REGEXP_LIKE(ds.definition_native,:han) ORDER BY ds.sort_order,ds.id LIMIT 1) AS meaning
                FROM dictionary_entry e WHERE e.language='en'
                """ + scoped + " HAVING meaning IS NOT NULL ORDER BY RAND() LIMIT :size")
                .params(parameters).param("size", size)
                .query((rs, row) -> new PracticeWord(rs.getString("id"), rs.getString("lemma"), rs.getString("meaning"),
                        rs.getString("audio_us"), rs.getString("audio_uk")))
                .list();
    }

    private Entries searchRanked(String query, String match, String predicate, Map<String, Object> parameters,
                                 int limit, long offset) {
        parameters.put("query", query);
        boolean meaning = "MEANING".equals(match) || "SMART".equals(match) && HAN_TEXT.matcher(query).find();
        boolean exact = "EXACT".equals(match);
        if (!meaning && !exact) parameters.put("prefix", escapeLike(query) + "%");
        String matches = meaning ? meaningMatches(query, parameters) : wordMatches(exact, query, parameters);
        String from = " FROM (" + matches + ") h STRAIGHT_JOIN dictionary_entry e ON e.id=h.entry_id" + predicate;
        // Rank and count the lightweight hit rows before loading entry metadata and related records.
        var hits = jdbc.sql("SELECT e.id,COUNT(*) OVER() AS total" + from
                + " ORDER BY h.relevance,e.frequency_rank IS NULL,e.frequency_rank,e.normalized_lemma,e.id LIMIT :limit OFFSET :offset")
                .params(parameters).param("limit", limit).param("offset", offset)
                .query((rs, row) -> new RankedHit(rs.getString(1), rs.getLong(2))).list();
        if (hits.isEmpty()) {
            long total = offset == 0 ? 0 : jdbc.sql("SELECT COUNT(*)" + from).params(parameters).query(Long.class).single();
            return new Entries(List.of(), total);
        }
        var ids = hits.stream().map(RankedHit::id).toList();
        Map<String, Entry> entries = new LinkedHashMap<>();
        entries(ids).forEach(entry -> entries.put(entry.id(), entry));
        return new Entries(ids.stream().map(entries::get).toList(), hits.getFirst().total());
    }

    private static String wordMatches(boolean exact, String query, Map<String, Object> parameters) {
        String operator = exact ? "= :query" : "LIKE :prefix ESCAPE '!'";
        String inflectedPhrase = "";
        var phrase = ENGLISH_PHRASE.matcher(query);
        if ("en".equals(parameters.get("language")) && phrase.matches()) {
            // Only a known verb inflection may change the first word. Match the entire remaining
            // phrase literally by the (language, normalized_lemma) key, never by a suffix scan.
            parameters.put("verbForm", phrase.group(1));
            parameters.put("phraseTail", phrase.group(2));
            inflectedPhrase = """
                    UNION ALL
                    SELECT p.id AS entry_id, 2 AS relevance
                    FROM dictionary_form f STRAIGHT_JOIN dictionary_entry v ON v.id=f.entry_id
                    STRAIGHT_JOIN dictionary_entry p ON p.language=v.language
                        AND p.normalized_lemma=CONCAT(v.normalized_lemma,:phraseTail)
                    WHERE f.normalized_form=:verbForm AND v.language=:language
                        AND v.normalized_lemma<>:verbForm AND LOCATE(' ',v.normalized_lemma)=0
                        AND f.form_type IN ('p','d','i','3','past','participle','present',
                            '过去式','过去分词','现在分词','第三人称单数')
                    """;
        }
        return """
                SELECT entry_id, MIN(relevance) AS relevance FROM (
                    SELECT e.id AS entry_id, IF(e.normalized_lemma=:query,0,3) AS relevance
                    FROM dictionary_entry e WHERE e.language=:language AND e.normalized_lemma %s
                    UNION ALL
                    SELECT f.entry_id, IF(f.normalized_form=:query,1,4) AS relevance
                    FROM dictionary_form f WHERE f.normalized_form %s
                    %s
                ) AS candidates GROUP BY entry_id
                """.formatted(operator, operator, inflectedPhrase);
    }

    private static String meaningMatches(String query, Map<String, Object> parameters) {
        String han = HAN_TEXT.matcher(query).results().map(java.util.regex.MatchResult::group)
                .max(java.util.Comparator.comparingInt(text -> text.codePointCount(0, text.length()))).orElse("");
        String fullText = "";
        if (han.codePointCount(0, han.length()) >= 2) {
            parameters.put("phrase", '"' + han + '"');
            fullText = " AND MATCH(definition_native) AGAINST (:phrase IN BOOLEAN MODE)";
        }
        // Confirm the literal match after ngram lookup. Short or mixed-script queries still support substrings.
        return """
                SELECT entry_id, MIN(CASE WHEN definition_native=:query THEN 0
                    WHEN LOCATE(:query, definition_native)=1 THEN 1 ELSE 2 END) AS relevance
                FROM dictionary_sense WHERE LOCATE(:query, definition_native)>0
                """ + fullText + " GROUP BY entry_id";
    }

    public List<CorpusLexeme> corpusLexemes(String word, String language) {
        String normalized = normalize(word);
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("language", language);
        parameters.put("query", normalized);
        var rows = jdbc.sql("""
                SELECT e.normalized_lemma, f.normalized_form
                FROM dictionary_entry e LEFT JOIN dictionary_form f ON f.entry_id=e.id
                JOIN (%s) h ON h.entry_id=e.id WHERE e.language=:language
                ORDER BY h.relevance,e.normalized_lemma,f.normalized_form
                """.formatted(wordMatches(true, normalized, parameters))).params(parameters)
                .query((rs, row) -> new Keyed<>(rs.getString(1), rs.getString(2))).list();
        var grouped = new LinkedHashMap<String, LinkedHashSet<String>>();
        for (var row : rows) {
            var forms = grouped.computeIfAbsent(row.entryId(), key -> new LinkedHashSet<>());
            if (row.item() != null) forms.add(row.item());
        }
        return grouped.entrySet().stream()
                .map(entry -> new CorpusLexeme(entry.getKey(), List.copyOf(entry.getValue()))).toList();
    }

    // A row-value IN list lets desktop H2 and MySQL probe the full dictionary_lemma index.
    private static List<Object[]> lemmaKeys(String language, List<String> lemmas) {
        return lemmas.stream().map(lemma -> new Object[]{language, lemma}).toList();
    }

    public Map<String, List<String>> corpusLemmaCandidates(Collection<String> forms, String language) {
        var tokens = forms.stream().distinct().toList();
        Map<String, List<String>> candidates = new LinkedHashMap<>();
        final int batchSize = 500;
        for (int start = 0; start < tokens.size(); start += batchSize) {
            var batch = tokens.subList(start, Math.min(tokens.size(), start + batchSize));
            var rows = jdbc.sql("""
                    SELECT e.normalized_lemma AS form, e.normalized_lemma AS lemma
                    FROM dictionary_entry e WHERE (e.language,e.normalized_lemma) IN (:lookup)
                    UNION DISTINCT
                    SELECT f.normalized_form, e.normalized_lemma
                    FROM dictionary_form f JOIN dictionary_entry e ON e.id=f.entry_id
                    WHERE e.language=:language AND f.normalized_form IN (:forms)
                    ORDER BY form, lemma
                    """).param("lookup", lemmaKeys(language, batch)).param("language", language).param("forms", batch)
                    .query((rs, row) -> new Keyed<>(rs.getString(1), rs.getString(2))).list();
            rows.forEach(row -> candidates.computeIfAbsent(row.entryId(), key -> new ArrayList<>()).add(row.item()));
        }
        return candidates;
    }

    public Map<String, List<Category>> categoriesForLemmas(Collection<String> lemmas, String language) {
        var terms = lemmas.stream().distinct().toList();
        Map<String, List<Category>> categories = new LinkedHashMap<>();
        final int batchSize = 500;
        for (int start = 0; start < terms.size(); start += batchSize) {
            var batch = terms.subList(start, Math.min(terms.size(), start + batchSize));
            // Keep the tuple predicate in a derived table. H2 2.3 cannot plan it alongside
            // the dictionary_study_category view for batches containing more than one word.
            var rows = jdbc.sql("""
                    SELECT DISTINCT e.normalized_lemma,c.id,c.code,c.name,c.description,c.group_name
                    FROM (SELECT id,normalized_lemma FROM dictionary_entry
                        WHERE (language,normalized_lemma) IN (:lookup)) e
                    JOIN dictionary_study_category ec ON ec.entry_id=e.id
                    JOIN vocabulary_category c ON c.id=ec.category_id
                    ORDER BY c.id
                    """).param("lookup", lemmaKeys(language, batch))
                    .query((rs, row) -> new Keyed<>(rs.getString(1),
                            new Category(rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))))
                    .list();
            rows.forEach(row -> categories.computeIfAbsent(row.entryId(), key -> new ArrayList<>()).add(row.item()));
        }
        return categories;
    }

    public Map<String, String> chineseDefinitionsForLemmas(Collection<String> lemmas, String language) {
        var terms = List.copyOf(lemmas);
        Map<String, String> definitions = new LinkedHashMap<>();
        final int batchSize = 500;
        for (int start = 0; start < terms.size(); start += batchSize) {
            var batch = terms.subList(start, Math.min(terms.size(), start + batchSize));
            jdbc.sql("""
                    SELECT e.normalized_lemma,d.definition_native
                    FROM dictionary_entry e JOIN dictionary_sense d ON d.entry_id=e.id
                    WHERE (e.language,e.normalized_lemma) IN (:lookup)
                      AND d.definition_native <> ''
                    ORDER BY e.normalized_lemma,d.sort_order,d.id
                    """).param("lookup", lemmaKeys(language, batch))
                    .query((RowCallbackHandler) rs -> {
                        String lemma = rs.getString(1);
                        String definition = rs.getString(2);
                        if (!definitions.containsKey(lemma) && HAN_TEXT.matcher(definition).find()) {
                            definitions.put(lemma, definition.strip());
                        }
                    });
        }
        return definitions;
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
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("language", canonicalLanguage);
        parameters.put("query", normalized);
        return jdbc.sql("""
                SELECT e.id,e.lemma,e.language,e.normalized_lemma FROM dictionary_entry e
                JOIN (%s) h ON h.entry_id=e.id WHERE e.language=:language
                ORDER BY h.relevance,e.id LIMIT 1
                """.formatted(wordMatches(true, normalized, parameters))).params(parameters).query(this::mapIdentity)
                .optional().orElseGet(() -> new Identity(null, lemma.strip(), canonicalLanguage, normalized));
    }

    private Identity mapIdentity(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Identity(rs.getLong("id"), rs.getString("lemma"), rs.getString("language"), rs.getString("normalized_lemma"));
    }

    private Entry mapEntry(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        try {
            var metadata = mapper.readTree(rs.getString("metadata_json"));
            return new Entry(rs.getString("id"), rs.getString("lemma"), rs.getString("language"), rs.getString("phonetic_uk"),
                    rs.getString("phonetic_us"), rs.getString("audio_uk"), rs.getString("audio_us"), List.of(), List.of(),
                    List.of(), List.of(), strings(metadata.path("collocations")), mapSource(rs), rs.getString("phonetic_unspecified"),
                    metadata.path("entryType").asText(null), strings(metadata.path("spellings")));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid dictionary metadata", e);
        }
    }

    private static List<String> strings(com.fasterxml.jackson.databind.JsonNode node) {
        List<String> values = new ArrayList<>();
        node.forEach(value -> { if (value.isTextual()) values.add(value.asText()); });
        return values;
    }

    private static Source mapSource(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Source(rs.getString("source_name"), rs.getString("source_version"),
                rs.getString("source_license"), rs.getString("source_url"));
    }

    private List<Entry> withDetails(List<Entry> entries) {
        if (entries.isEmpty()) return entries;
        List<Long> ids = entries.stream().map(e -> Long.parseLong(e.id())).toList();
        var senses = group(jdbc.sql("""
                SELECT d.entry_id,d.part_of_speech,d.definition_native,d.definition_learning,%s
                FROM dictionary_sense d JOIN vocabulary_source s ON s.id=d.source_id
                WHERE d.entry_id IN (:ids) ORDER BY d.sort_order,d.id
                """.formatted(SOURCE_FIELDS)).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Sense(rs.getString(2), rs.getString(3), rs.getString(4), mapSource(rs)))).list());
        var forms = group(jdbc.sql("""
                SELECT DISTINCT entry_id,form,form_type FROM dictionary_form WHERE entry_id IN (:ids) ORDER BY form
                """).param("ids", ids).query((rs, row) -> new Keyed<>(rs.getString(1), new Form(rs.getString(2), rs.getString(3)))).list());
        var examples = group(jdbc.sql("""
                SELECT entry_id,learning_text,native_text FROM dictionary_example WHERE entry_id IN (:ids) ORDER BY id
                """).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Example(rs.getString(2), rs.getString(3)))).list());
        var categories = group(jdbc.sql("""
                SELECT DISTINCT ec.entry_id,c.id,c.code,c.name,c.description,c.group_name FROM dictionary_entry_category ec
                JOIN vocabulary_category c ON ec.category_id=c.id WHERE ec.study_visible=TRUE AND ec.entry_id IN (:ids) ORDER BY c.id
                """).param("ids", ids)
                .query((rs, row) -> new Keyed<>(rs.getString(1), new Category(rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)))).list());
        return entries.stream().map(e -> new Entry(e.id(), e.lemma(), e.language(), e.phoneticUk(), e.phoneticUs(), e.audioUk(),
                e.audioUs(), senses.getOrDefault(e.id(), List.of()), forms.getOrDefault(e.id(), List.of()), examples.getOrDefault(e.id(), List.of()),
                categories.getOrDefault(e.id(), List.of()), e.collocations(), e.source(), e.phoneticUnspecified(), e.entryType(), e.spellings())).toList();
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
