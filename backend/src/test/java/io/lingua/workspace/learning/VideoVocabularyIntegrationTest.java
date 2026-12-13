package io.lingua.workspace.learning;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.vocabulary.WordbookService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static io.lingua.workspace.learning.VideoVocabularyService.Mastery.LEARNING;
import static io.lingua.workspace.learning.VideoVocabularyService.Mastery.MASTERED;
import static io.lingua.workspace.learning.VideoVocabularyService.Mastery.UNASSESSED;
import static io.lingua.workspace.learning.VideoVocabularyService.Mastery.UNLEARNED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
class VideoVocabularyIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired SubtitleService subtitles;
    @Autowired WordbookService wordbook;
    @Autowired VideoVocabularyService vocabulary;
    @Autowired MockMvc http;

    @Test
    void reportsPrivateTokenCoverageFromTheCurrentTrackAndLiveWordbook() throws Exception {
        createUser(701);
        createUser(702);
        video(701);
        assertThat(vocabulary.analyze(701, 701).status()).isEqualTo(VideoVocabularyService.Status.NO_READY_TRACK);
        assertThat(vocabulary.distribution(701, 701).status()).isEqualTo(VideoVocabularyService.Status.NO_READY_TRACK);
        assertThat(vocabulary.practiceWords(701, 701).words()).isEmpty();

        long selected = track("Original", "en-US");
        assertThat(track("French", "fr")).isEqualTo(selected);
        cue(selected, "first", 1000, "Challenges, challenge, unknown unknown 12.");
        cue(selected, "second", 3000, "Free tested.");

        changeMastery(701, "challenge", "MASTERED");
        changeMastery(701, "free", "LEARNING");
        changeMastery(701, "tested", "UNLEARNED");
        changeMastery(702, "unknown", "MASTERED");

        var result = vocabulary.analyze(701, 701);
        assertThat(result.trackId()).isEqualTo(Long.toString(selected));
        assertThat(result.totalTokens()).isEqualTo(6);
        assertThat(result.uniqueWords()).isEqualTo(4);
        assertThat(result.tokenCounts())
                .containsEntry(MASTERED, 2L).containsEntry(UNASSESSED, 2L)
                .containsEntry(LEARNING, 1L).containsEntry(UNLEARNED, 1L);
        assertThat(result.preview()).containsExactly(
                new VideoVocabularyService.Word("unknown", 2, 1000, UNASSESSED),
                new VideoVocabularyService.Word("free", 1, 3000, LEARNING),
                new VideoVocabularyService.Word("tested", 1, 3000, UNLEARNED));

        assertThatThrownBy(() -> vocabulary.analyze(702, 701)).isInstanceOf(ApiException.class);
        changeMastery(701, "unknown", "MASTERED");
        assertThat(vocabulary.analyze(701, 701).tokenCounts()).containsEntry(MASTERED, 4L).containsEntry(UNASSESSED, 0L);
        jdbc.sql("""
                INSERT INTO vocabulary_category(code,name,group_name)
                VALUES ('TOPIC_TEST','测试主题','主题'),('CEFR_B1','CEFR B1','词汇级别')
                """).update();
        jdbc.sql("""
                INSERT INTO dictionary_entry_category(entry_id,category_id,source_id)
                SELECT e.id,c.id,e.source_id FROM dictionary_entry e JOIN vocabulary_category c
                WHERE e.language='en' AND e.normalized_lemma='challenge' AND c.code IN ('TOPIC_TEST','CEFR_B1')
                """).update();
        cue(selected, "many-words", 4000, "Amber basil cedar daisy elm fern ginger hazel iris jade kale lily mint");
        var distribution = vocabulary.distribution(701, 701);
        assertThat(distribution.trackId()).isEqualTo(Long.toString(selected));
        assertThat(distribution.totalTokens()).isEqualTo(19);
        assertThat(distribution.uniqueWords()).isEqualTo(17);
        assertThat(distribution.words()).hasSize(17).anySatisfy(word -> {
            assertThat(word.lemma()).isEqualTo("challenge");
            assertThat(word.occurrences()).isEqualTo(2);
            assertThat(word.startMs()).isEqualTo(1000);
            assertThat(word.tagCodes()).contains("TOPIC_TEST", "CEFR_B1");
        }).anySatisfy(word -> {
            assertThat(word.lemma()).isEqualTo("unknown");
            assertThat(word.tagCodes()).isEmpty();
        });
        assertThat(distribution.tags()).contains(
                new VideoVocabularyService.Tag("TOPIC_TEST", "测试主题", "主题", VideoVocabularyService.TagKind.TOPIC, 1),
                new VideoVocabularyService.Tag("CEFR_B1", "CEFR B1", "词汇级别", VideoVocabularyService.TagKind.LEVEL, 1));
        assertThatThrownBy(() -> vocabulary.distribution(702, 701)).isInstanceOf(ApiException.class);
        var practice = vocabulary.practiceWords(701, 701);
        assertThat(practice.trackId()).isEqualTo(Long.toString(selected));
        assertThat(practice.words()).filteredOn(word -> word.lemma().equals("challenge")).hasSize(1).allSatisfy(word -> {
            assertThat(word.startMs()).isEqualTo(1000);
            assertThat(word.tagCodes()).contains("TOPIC_TEST", "CEFR_B1");
            assertThat(word.definitionNative()).contains("挑战");
        });
        assertThatThrownBy(() -> vocabulary.practiceWords(702, 701)).isInstanceOf(ApiException.class);
        byte[] frenchCue = "1\n00:00:01,500 --> 00:00:02,500\nAutrement.\n".getBytes(StandardCharsets.UTF_8);
        http.perform(multipart("/api/v1/videos/701/subtitles/import")
                .file(new MockMultipartFile("file", "French.srt", "text/plain", frenchCue))
                .param("learningLanguage", "fr").param("nativeLanguage", "zh-CN")
                .with(user("701").roles("USER")).with(csrf()))
                .andExpect(status().isCreated());
        assertThat(subtitles.list(701, 701)).singleElement().satisfies(track -> {
            assertThat(track.id()).isEqualTo(Long.toString(selected));
            assertThat(track.learningLanguage()).isEqualTo("fr");
        });
        assertThat(vocabulary.analyze(701, 701).status()).isEqualTo(VideoVocabularyService.Status.UNSUPPORTED_LANGUAGE);
        assertThat(vocabulary.distribution(701, 701).status()).isEqualTo(VideoVocabularyService.Status.UNSUPPORTED_LANGUAGE);
        assertThat(vocabulary.practiceWords(701, 701).words()).isEmpty();
        jdbc.sql("UPDATE video SET deleted_at=CURRENT_TIMESTAMP WHERE id=701").update();
        assertThatThrownBy(() -> vocabulary.analyze(701, 701)).isInstanceOf(ApiException.class);
    }

    private long track(String title, String language) {
        return Long.parseLong(subtitles.createManual(701, 701,
                new SubtitleDocument.Track(title, "zh-CN", language, "MANUAL", 5000L)).id());
    }

    private void cue(long track, String id, long startMs, String text) {
        subtitles.createSegment(701, track, SubtitleDocument.Segment.recognized(
                id, startMs, startMs + 1000, text, "", List.of("MANUAL"), "final", 1));
    }

    private void changeMastery(long user, String lemma, String status) {
        var word = wordbook.add(user, new WordbookService.Save(null, lemma, "en", null, null));
        wordbook.edit(user, Long.parseLong(word.id()), new WordbookService.Edit(null, null, status, null, null));
    }

    private void createUser(long id) {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(:id,:username,:email,'test-fixture-hash',:username)
                """).param("id", id).param("username", "vocabulary" + id)
                .param("email", "vocabulary" + id + "@example.invalid").update();
    }

    private void video(long owner) {
        jdbc.sql("INSERT INTO library_folder(id,user_id,name,root_flag) VALUES(701,:user,'资料库',TRUE)")
                .param("user", owner).update();
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES(701,:user,701,'Vocabulary','sample.mp4',5000,12345,'READY')
                """).param("user", owner).update();
    }
}
