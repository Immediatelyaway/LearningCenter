package io.lingua.workspace.vocabulary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class DictionarySearchIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired DictionaryService dictionary;
    @Autowired WordbookService wordbook;
    @Autowired JdbcClient jdbc;

    @Test
    void resumesPhraseImportsAndPreservesExistingEntries(@Autowired JdbcTemplate db,
                                                        @Autowired TransactionTemplate tx) throws IOException {
        var importer = new PhraseDictionaryImporter(db, tx);
        var categories = importer.ensureCategories();
        assertThat(importer.ensureCategories()).isEqualTo(categories);
        var source = new PhraseDictionaryImporter.Source("短语测试", "1", null, "测试");
        var rows = new StringBuilder("Good  morning\t不应覆盖原释义\tPHRASE_DAILY\n");
        for (int i = 0; i < 499; i++) rows.append("phrase ").append(i).append("\t测试\tPHRASE_TERM\n");
        var invalid = new ByteArrayResource((rows + "broken\n").getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> importer.importPhrases(source, invalid, categories)).isInstanceOf(IOException.class);
        assertThat(db.queryForObject("SELECT metadata_json->>'$.rows' FROM vocabulary_source WHERE name='短语测试'",
                Integer.class)).isEqualTo(500);
        var complete = new ByteArrayResource((rows + "steer clear of\t避开\tPHRASE_VERB\n").getBytes(StandardCharsets.UTF_8));
        importer.importPhrases(source, complete, categories);
        importer.importPhrases(source, invalid, categories); // completed versions never read the TSV again
        assertThat(dictionary.search("", "en", "PHRASE_ALL", "SMART", 1, 10).total()).isEqualTo(501);
        assertThat(dictionary.search("good morning", "en", "PHRASE_DAILY", "EXACT", 1, 10).items())
                .singleElement().satisfies(entry -> {
                    assertThat(entry.id()).isEqualTo("8");
                    assertThat(entry.senses()).extracting(DictionaryService.Sense::definitionNative).containsExactly("早上好");
                });
        assertThat(dictionary.search("steer clear of", "en", "PHRASE_VERB", "EXACT", 1, 10).items())
                .singleElement().satisfies(entry -> {
                    assertThat(entry.entryType()).isEqualTo("phrase");
                    assertThat(entry.source().name()).isEqualTo("短语测试");
                    assertThat(entry.senses()).extracting(DictionaryService.Sense::definitionNative).containsExactly("避开");
                });
    }

    @Test
    void findsHeadwordsAndVariantsThroughIndexedSearch() {
        var exact = dictionary.search("ＣＨＡＬＬＥＮＧＥＳ", "en", null, "EXACT", 1, 24);
        assertThat(exact.total()).isEqualTo(1);
        assertThat(exact.items()).extracting(DictionaryService.Entry::lemma).containsExactly("challenge");
        assertThat(dictionary.search("enco", "en", null, "SMART", 1, 24).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("encounter");
        assertThat(dictionary.search("enco%", "en", null, "PREFIX", 1, 24).items()).isEmpty();
        assertThat(dictionary.corpusLexemes("challenged", "en")).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.lemma()).isEqualTo("challenge");
            assertThat(lexeme.forms()).contains("challenges", "challenged");
        });
    }

    @Test
    @Transactional
    void matchesOnlyKnownVerbInflectionsWithTheSamePhraseTail() {
        for (String lemma : java.util.List.of("look", "run", "steer", "look forward to", "run out of", "steer away from",
                "look back", "looking back", "looking back again", "context menu")) {
            jdbc.sql("""
                    INSERT INTO dictionary_entry(language,lemma,normalized_lemma,source_id,metadata_json)
                    VALUES ('en',:lemma,:lemma,1,JSON_OBJECT())
                    """).param("lemma", lemma).update();
        }
        jdbc.sql("""
                INSERT INTO dictionary_form(entry_id,form,normalized_form,form_type,source_id)
                SELECT id,'looking','looking','i',1 FROM dictionary_entry WHERE normalized_lemma='look'
                UNION ALL SELECT id,'ran','ran','过去式',1 FROM dictionary_entry WHERE normalized_lemma='run'
                UNION ALL SELECT id,'steered','steered','past',1 FROM dictionary_entry WHERE normalized_lemma='steer'
                UNION ALL SELECT id,'steered','steered','d',1 FROM dictionary_entry WHERE normalized_lemma='steer'
                UNION ALL SELECT id,'steers','steers','3',1 FROM dictionary_entry WHERE normalized_lemma='steer'
                """).update();
        assertThat(dictionary.search("LOOKING　forward to", "en", null, "EXACT", 1, 5).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("look forward to");
        assertThat(dictionary.search("ran out of", "en", null, "SMART", 1, 5).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("run out of");
        for (String form : java.util.List.of("steered away from", "steers away from")) {
            assertThat(dictionary.search(form, "en", null, "EXACT", 1, 5).items())
                    .extracting(DictionaryService.Entry::lemma).containsExactly("steer away from");
        }
        assertThat(dictionary.search("looking back", "en", null, "SMART", 1, 5).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("looking back", "look back", "looking back again");
        assertThat(dictionary.identity(null, "en", "ran out of").lemma()).isEqualTo("run out of");
        assertThat(dictionary.search("ran out", "en", null, "EXACT", 1, 5).total()).isZero();
        assertThat(dictionary.search("contexts menu", "en", null, "EXACT", 1, 5).total()).isZero();
        assertThat(dictionary.search("ran out of", "en", "CET4", "EXACT", 1, 5).total()).isZero();
    }

    @Test
    void resolvesLemmaKeysAcrossBatchBoundariesAndKeepsLanguagesSeparate() {
        var words = new java.util.ArrayList<>(java.util.List.of("challenge", "challenged"));
        while (words.size() < 500) words.add("missing" + words.size());
        words.add("evidence");
        var candidates = dictionary.corpusLemmaCandidates(words, "en");
        assertThat(candidates.get("challenged")).containsExactly("challenge");
        assertThat(candidates.get("evidence")).containsExactly("evidence");
        assertThat(dictionary.categoriesForLemmas(words, "en")).containsOnlyKeys("challenge", "evidence");
        assertThat(dictionary.chineseDefinitionsForLemmas(words, "en")).containsOnlyKeys("challenge", "evidence");
        assertThat(dictionary.corpusLemmaCandidates(words, "fr")).isEmpty();
        assertThat(dictionary.categoriesForLemmas(words, "fr")).isEmpty();
        assertThat(dictionary.chineseDefinitionsForLemmas(words, "fr")).isEmpty();
    }

    @Test
    void findsChineseExplanationsAndKeepsCategoryAndPagination() {
        var meaning = dictionary.search("有助于证实", "en", "CET6", "SMART", 1, 1);
        assertThat(meaning.items()).singleElement().satisfies(entry -> {
            assertThat(entry.lemma()).isEqualTo("evidence");
            assertThat(entry.senses().getFirst().source().name()).isEqualTo("项目原创示例词库");
        });
        assertThat(meaning.total()).isEqualTo(1);
        assertThat(dictionary.search("有助于证实", "en", "CET6", "MEANING", 2, 1).total()).isEqualTo(1);
        assertThat(dictionary.search("有助于证实", "en", "CET6", "MEANING", 2, 1).items()).isEmpty();
        assertThat(dictionary.search("有助于证实", "en", "PRIMARY", "SMART", 1, 24).items()).isEmpty();
        assertThat(dictionary.search("峰", "en", null, "MEANING", 1, 24).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("summit");
    }

    @Test
    void findsSavedDictionaryEntriesByQueryOrCategory() {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(810,'search-fixture','search-fixture@example.test','test-fixture-hash','Search fixture')
                """).update();
        var saved = wordbook.add(810, new WordbookService.Save("6", null, null, null, null));
        var queried = wordbook.list(810, new WordbookService.Filters("evidence", null, null, null, null, null, null), 1, 24);
        var categorized = wordbook.list(810, new WordbookService.Filters(null, "CET6", null, null, null, null, null), 1, 24);
        assertThat(queried.items()).extracting(WordbookService.Word::id).containsExactly(saved.id());
        assertThat(categorized.items()).extracting(WordbookService.Word::id).containsExactly(saved.id());
        assertThat(wordbook.readingIndex(810)).singleElement().satisfies(row -> {
            assertThat(row.lemma()).isEqualTo("evidence");
            assertThat(row.definition()).isNotBlank();
        });
    }

    @Test
    void resolvesAndRestoresOnlyTheCurrentAccountsFavoriteWithoutLosingItsDetails() {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(811,'favorite-fixture','favorite-fixture@example.test','test-fixture-hash','Favorite fixture')
                """).update();
        jdbc.sql("INSERT INTO user_tag(id,user_id,name,color) VALUES(811,811,'收藏撤销','#000000')").update();
        var context = new WordbookService.ContextInput(null, null, null, 0L, "A new challenge", "一项新挑战");
        var saved = wordbook.add(811, new WordbookService.Save("1", null, null, "自定义释义", context));
        var before = wordbook.edit(811, Long.parseLong(saved.id()),
                new WordbookService.Edit("复习备注", null, "LEARNING", null, java.util.List.of("811")));
        assertThat(wordbook.favoriteId(811, null, "ＣＨＡＬＬＥＮＧＥＳ", "en")).contains(saved.id());
        assertThat(wordbook.favoriteId(811, "1", null, null)).contains(saved.id());
        assertThat(wordbook.favoriteId(812, "1", null, null)).isEmpty();
        assertThat(wordbook.highlights(811).get("en")).contains("challenge", "challenges");
        assertThat(wordbook.readingIndex(811)).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(saved.id());
            assertThat(row.definition()).isEqualTo("自定义释义");
            assertThat(row.forms()).contains("challenges", "challenged");
        });
        assertThat(wordbook.readingIndex(812)).isEmpty();
        wordbook.delete(811, Long.parseLong(saved.id()));
        assertThat(wordbook.favoriteId(811, "1", null, null)).isEmpty();
        assertThat(wordbook.favorites(811, java.util.List.of("1"))).isEmpty();
        assertThat(wordbook.highlights(811)).isEmpty();
        assertThat(wordbook.readingIndex(811)).isEmpty();
        var filters = new WordbookService.Filters(null, null, null, null, null, null, null);
        assertThat(wordbook.list(811, filters, 1, 24).items()).isEmpty();
        var restored = wordbook.add(811, new WordbookService.Save("1", null, null, null, null));
        assertThat(restored).isEqualTo(before);
        wordbook.batch(811, new WordbookService.Batch(java.util.List.of(saved.id()), "DELETE", null));
        assertThat(wordbook.list(811, filters, 1, 24).items()).isEmpty();
        assertThat(wordbook.add(811, new WordbookService.Save("1", null, null, null, null))).isEqualTo(before);
    }

    @Test
    void referenceMembershipIsPreservedButExcludedFromSearchAndPracticeTags() {
        jdbc.sql("""
                INSERT INTO dictionary_entry(language,lemma,normalized_lemma,source_id,frequency_rank,metadata_json)
                VALUES ('en','right','right',1,244,JSON_OBJECT()),('en','CPU','cpu',1,11006,JSON_OBJECT())
                """).update();
        jdbc.sql("INSERT INTO vocabulary_category(code,name) VALUES('DOMAIN_COMPUTING','计算机')").update();
        jdbc.sql("""
                INSERT INTO dictionary_entry_category(entry_id,category_id,source_id,study_visible)
                SELECT e.id,c.id,1,e.normalized_lemma='cpu'
                FROM dictionary_entry e JOIN vocabulary_category c ON c.code='DOMAIN_COMPUTING'
                WHERE e.normalized_lemma IN ('right','cpu');
                """).update();
        jdbc.sql("""
                INSERT INTO dictionary_entry_category(entry_id,category_id,source_id,study_visible)
                SELECT e.id,c.id,1,FALSE FROM dictionary_entry e JOIN vocabulary_category c ON c.code='IELTS'
                WHERE e.normalized_lemma='right';
                """).update();
        assertThat(dictionary.search("right","en","IELTS,DOMAIN_COMPUTING","EXACT",1,24).total()).isZero();
        assertThat(dictionary.search("right","en",null,"EXACT",1,24).items()).singleElement()
                .satisfies(entry -> assertThat(entry.categories()).isEmpty());
        assertThat(dictionary.search("cpu","en","DOMAIN_COMPUTING","EXACT",1,24).items())
                .extracting(DictionaryService.Entry::lemma).containsExactly("CPU");
        var tags = dictionary.categoriesForLemmas(java.util.List.of("right","cpu"),"en");
        assertThat(tags).doesNotContainKey("right");
        assertThat(tags.get("cpu")).extracting(DictionaryService.Category::code).containsExactly("DOMAIN_COMPUTING");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM dictionary_entry_category ec JOIN dictionary_entry e ON e.id=ec.entry_id WHERE e.normalized_lemma='right'")
                .query(Long.class).single()).isEqualTo(2);
    }
}
