package io.lingua.workspace.vocabulary;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Incremental public dictionary import, shared by MySQL and the desktop H2 library. */
@Component
@ConditionalOnProperty(name = "workspace.dictionary.import-phrases", matchIfMissing = true)
class PhraseDictionaryImporter implements ApplicationRunner, DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(PhraseDictionaryImporter.class);
    private static final int BATCH = 500;
    private static final String ALL = "PHRASE_ALL";

    // Bump a source's version when replacing its TSV. Import the curated entries first.
    record Source(String name, String version, String url, String license) {}
    private static final Source ORIGINAL = new Source("映语原创短语", "1", null, "映语原创");
    private static final Source ECDICT = new Source("ECDICT 英语短语", "39cfb967-1",
            "https://github.com/skywind3000/ECDICT", "MIT");
    private record Phrase(String lemma, String meaning, String category) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private volatile Thread worker;
    enum State { IMPORTING, READY, FAILED }
    private volatile State state = State.IMPORTING;

    State state() {
        return state;
    }

    PhraseDictionaryImporter(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        // The first dictionary request must see the filters, even while the data is still loading.
        Map<String, Long> categories;
        try {
            categories = ensureCategories();
        } catch (RuntimeException ex) {
            state = State.FAILED;
            log.error("Could not register phrase categories. Will retry on the next launch.", ex);
            return;
        }
        // The desktop shell waits for Spring startup with a deadline. Never block it on a large import.
        worker = Thread.ofVirtual().name("phrase-dictionary").start(() -> {
            var supplement = new ClassPathResource("dictionary/phrase-supplement.tsv");
            if (supplement.exists()) load(ORIGINAL, supplement, categories);
            if (!Thread.currentThread().isInterrupted()) {
                load(ECDICT, new ClassPathResource("dictionary/phrases.tsv"), categories);
                if (state == State.IMPORTING) state = State.READY;
            }
        });
    }

    @Override
    public void destroy() {
        if (worker != null) worker.interrupt();
    }

    private void load(Source source, Resource resource, Map<String, Long> categories) {
        try {
            importPhrases(source, resource, categories);
        } catch (IOException | RuntimeException ex) {
            state = State.FAILED;
            log.error("Could not finish importing {}. Will resume on the next launch.", source.name(), ex);
        }
    }

    void importPhrases(Source source, Resource resource, Map<String, Long> categories) throws IOException {
        String lookup = "SELECT id FROM vocabulary_source WHERE name=? AND version=?";
        var ids = jdbc.queryForList(lookup, Long.class, source.name(), source.version());
        if (ids.isEmpty()) {
            jdbc.update("""
                    INSERT IGNORE INTO vocabulary_source(name,version,source_url,license,metadata_json)
                    VALUES (?,?,?,?,'{"rows":0}')
                    """, source.name(), source.version(), source.url(), source.license());
            ids = jdbc.queryForList(lookup, Long.class, source.name(), source.version());
        }
        long sourceId = ids.getFirst();
        int offset = progress(sourceId, false);
        if (offset < 0) return;
        try (var reader = new BufferedReader(new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            for (int i = 0; i < offset; i++) {
                if (reader.readLine() == null) throw new IOException("Phrase source shorter than saved offset");
            }
            while (!Thread.currentThread().isInterrupted()) {
                var batch = new LinkedHashMap<String, Phrase>();
                int start = offset;
                for (; offset < start + BATCH; offset++) {
                    String line = reader.readLine();
                    if (line == null) break;
                    String[] columns = line.split("\\t", -1);
                    if (columns.length != 3 || columns[0].isBlank() || columns[1].isBlank()
                            || ALL.equals(columns[2]) || !categories.containsKey(columns[2])) {
                        throw new IOException("Invalid phrase at line " + (offset + 1));
                    }
                    batch.putIfAbsent(DictionaryService.normalize(columns[0]),
                            new Phrase(columns[0], columns[1], columns[2]));
                }
                int next = offset < start + BATCH ? -1 : offset;
                // Lock the source row, not the dictionary. Concurrent instances cannot replay a batch.
                boolean installed = transactions.execute(status -> {
                    if (progress(sourceId, true) != start) return false;
                    if (!batch.isEmpty()) append(batch, sourceId, categories);
                    jdbc.update("UPDATE vocabulary_source SET metadata_json=? WHERE id=?",
                            "{\"rows\":" + next + "}", sourceId);
                    return true;
                });
                if (!installed) return;
                if (next < 0) {
                    log.info("Imported {} ({} rows)", source.name(), offset);
                    return;
                }
            }
        }
    }

    private int progress(long source, boolean lock) {
        return jdbc.queryForObject("SELECT metadata_json->>'$.rows' FROM vocabulary_source WHERE id=?"
                + (lock ? " FOR UPDATE" : ""), Integer.class, source);
    }

    Map<String, Long> ensureCategories() {
        var names = new LinkedHashMap<String, String>();
        names.put(ALL, "英语短语");
        names.put("PHRASE_VERB", "短语动词");
        names.put("PHRASE_DAILY", "日常表达");
        names.put("PHRASE_GENERAL", "常用搭配");
        names.put("PHRASE_TERM", "专业术语");
        var ids = new LinkedHashMap<String, Long>();
        jdbc.query("SELECT code,id FROM vocabulary_category", rs -> {
            if (names.containsKey(rs.getString(1))) ids.put(rs.getString(1), rs.getLong(2));
        });
        names.forEach((code, name) -> ids.computeIfAbsent(code, key -> {
            jdbc.update("INSERT IGNORE INTO vocabulary_category(code,name,group_name) VALUES (?,?,'短语与搭配')", key, name);
            return jdbc.queryForObject("SELECT id FROM vocabulary_category WHERE code=?", Long.class, key);
        }));
        return ids;
    }

    private void append(Map<String, Phrase> batch, long sourceId, Map<String, Long> categories) {
        // Use multi-row inserts even when the MySQL driver has rewriteBatchedStatements disabled.
        var entries = new ArrayList<Object>();
        batch.forEach((key, phrase) -> Collections.addAll(entries, phrase.lemma(), key, sourceId));
        insert("INSERT IGNORE INTO dictionary_entry(language,lemma,normalized_lemma,source_id,metadata_json)",
                "('en',?,?,?,'{\"entryType\":\"phrase\"}')", 3, entries);

        var senses = new ArrayList<Object>();
        var tags = new ArrayList<Object>();
        // Preserve existing definitions, source attribution and IDs (including user and AI entries).
        // Give H2 the whole composite key. A separate language predicate scans the entire dictionary.
        jdbc.query("""
                SELECT e.id,e.normalized_lemma,e.source_id,
                    EXISTS(SELECT 1 FROM dictionary_sense s WHERE s.entry_id=e.id) AS has_sense
                FROM dictionary_entry e WHERE (e.language,e.normalized_lemma) IN (
                """ + String.join(",", Collections.nCopies(batch.size(), "('en',?)")) + ")", rs -> {
            long id = rs.getLong(1);
            var phrase = batch.get(rs.getString(2));
            if (rs.getLong(3) == sourceId && !rs.getBoolean(4)) {
                Collections.addAll(senses, id, phrase.meaning(), sourceId);
            }
            Collections.addAll(tags, id, categories.get(ALL), sourceId, id, categories.get(phrase.category()), sourceId);
        }, batch.keySet().toArray());
        insert("INSERT INTO dictionary_sense(entry_id,part_of_speech,definition_native,definition_learning,sort_order,source_id)",
                "(?,'phr.',?,'',1,?)", 3, senses);
        insert("INSERT IGNORE INTO dictionary_entry_category(entry_id,category_id,source_id)", "(?,?,?)", 3, tags);
    }

    private void insert(String sql, String row, int width, List<Object> params) {
        if (params.isEmpty()) return;
        jdbc.update(sql + " VALUES " + String.join(",", Collections.nCopies(params.size() / width, row)), params.toArray());
    }
}
