package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.security.Principal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@SpringBootTest
class PracticeRoundIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired PracticeRoundController rounds;
    @Autowired PracticeItems history;

    @Test
    void keepsPrivateSnapshotsAndRejectsStaleWritesAndPostSubmissionChanges() throws Exception {
        Principal owner = user("771");
        Principal other = user("772");
        var config = json.readTree("""
                {"sources":["VIDEO_WORDS"],"videoIds":[],"topicCodes":[],"levelCodes":[],"favoritesOnly":false,"modes":["self"]}
                """);
        var questions = json.readTree("""
                [{"id":"self:word:orbit","mode":"self","prompt":"orbit","item":{"id":"word:orbit","english":"orbit","chinese":"轨道","kind":"word"},"options":[],"answer":"轨道"}]
                """);
        var created = rounds.create(owner, new PracticeRoundController.Create("复习", "AFTER_SUBMIT", 2, config, questions));
        var id = Long.parseLong(created.summary().id());
        assertThat(created.state().get("finished").isBoolean()).isTrue();
        assertThat(created.questions()).isEqualTo(questions);
        assertThat(rounds.list(owner, 1, null, false).items()).containsExactly(created.summary());
        assertThat(rounds.list(other, 1, null, false).items()).isEmpty();
        assertThatThrownBy(() -> rounds.get(other, id)).isInstanceOf(ApiException.class);

        var mark = new PracticeRoundController.Bookmark(true);
        assertThatThrownBy(() -> rounds.bookmark(other, id, 1, mark)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> rounds.bookmark(owner, id, 2, mark)).isInstanceOf(ApiException.class);
        rounds.bookmark(owner, id, 1, mark);
        rounds.bookmark(owner, id, 1, mark);
        assertThat(rounds.list(owner, 1, null, true).items()).isEmpty();
        rounds.bookmark(owner, id, 0, mark);
        assertThat(rounds.list(owner, 1, null, true).items()).hasSize(1);
        assertThat(rounds.list(other, 1, null, true).items()).isEmpty();

        var inProgress = json.readTree("""
                {"position":0,"responses":{"self:word:orbit":"known"},"statuses":{"self:word:orbit":"submitted"},"finished":false}
                """);
        var saved = rounds.save(owner, id, new PracticeRoundController.Save(created.revision(), inProgress));
        assertThat(rounds.get(owner, id).state()).isEqualTo(inProgress);
        assertThatThrownBy(() -> rounds.save(owner, id, new PracticeRoundController.Save(created.revision(), inProgress)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("PRACTICE_CHANGED"));
        assertThatThrownBy(() -> rounds.save(other, id, new PracticeRoundController.Save(saved.revision(), inProgress))).isInstanceOf(ApiException.class);

        var submittedState = json.readTree("""
                {"position":0,"responses":{"self:word:orbit":"known"},"statuses":{"self:word:orbit":"known"},"finished":true}
                """);
        var submitted = rounds.save(owner, id, new PracticeRoundController.Save(saved.revision(), submittedState));
        assertThat(submitted.summary().submitted()).isTrue();
        assertThat(submitted.summary().favorite()).isTrue();
        assertThat(submitted.favoriteQuestions()).containsExactly(1);
        assertThat(history.list(771, "WORDS", "correct", "orbit", true, 1).total()).isEqualTo(1);
        assertThat(history.list(772, "", "", "", false, 1).total()).isZero();
        assertThatThrownBy(() -> history.hide(772, id, 1)).isInstanceOf(ApiException.class);
        history.hide(771, id, 1);
        assertThat(history.list(771, "", "", "", false, 1).total()).isZero();
        assertThat(rounds.get(owner,id)).isEqualTo(submitted);
        rounds.bookmark(owner, id, 1, new PracticeRoundController.Bookmark(false));
        assertThat(rounds.get(owner, id).favoriteQuestions()).isEmpty();
        assertThat(rounds.get(owner, id).state()).isEqualTo(submittedState);
        assertThatThrownBy(() -> rounds.save(owner, id, new PracticeRoundController.Save(submitted.revision(), inProgress)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("PRACTICE_CHANGED"));
        assertThatThrownBy(() -> rounds.delete(other, id)).isInstanceOf(ApiException.class);
        rounds.delete(owner, id);
        assertThatThrownBy(() -> rounds.get(owner, id)).isInstanceOf(ApiException.class);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM practice_bookmark WHERE round_id=?").param(id)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void dictionaryDrawStoresOnlyMatchingWordsAsAnOrdinaryPrivateRound() {
        var owner = user("773");
        var other = user("774");
        var settings = new PracticeDrawService.Settings(List.of("DICTIONARY"), List.of(), List.of(),
                List.of("IELTS"), false, List.of("en-zh"), null, false);
        var saved = rounds.draw(owner, new PracticeDrawService.Draw("雅思自测", "IMMEDIATE", 100, settings));
        assertThat(saved.summary().requested()).isEqualTo(100);
        assertThat(saved.summary().questionCount()).isPositive().isLessThan(100);
        var prompts = new java.util.HashSet<String>();
        saved.questions().forEach(question -> {
            assertThat(prompts.add(question.path("prompt").asText())).isTrue();
            assertThat(question.path("options").valueStream().map(com.fasterxml.jackson.databind.JsonNode::asText))
                    .contains(question.path("answer").asText());
            assertThat(jdbc.sql("""
                    SELECT COUNT(*) FROM dictionary_study_category c
                    JOIN vocabulary_category vc ON vc.id=c.category_id
                    JOIN dictionary_entry e ON e.id=c.entry_id
                    WHERE e.lemma=:word AND vc.code='IELTS'
                    """).param("word",question.path("prompt").asText()).query(Long.class).single()).isPositive();
        });
        long id = Long.parseLong(saved.summary().id());
        assertThat(rounds.get(owner, id)).isEqualTo(saved);
        assertThatThrownBy(() -> rounds.get(other, id)).isInstanceOf(ApiException.class);
    }

    @Test
    void drawsListeningQuestionsFromScopedPlayableEnglishWithoutRequiringTranslation() {
        var owner = user("775");
        var other = user("776");
        addListeningVideo(775, 181, "en", true, false);
        addListeningVideo(775, 182, "en", false, false);
        addListeningVideo(775, 183, "en-US", true, true);
        addListeningVideo(775, 184, "fr", true, false);
        addListeningVideo(776, 185, "en", true, false);

        var settings = new PracticeDrawService.Settings(List.of("VIDEO_LINES", "DICTIONARY"), List.of(), List.of(),
                List.of(), false, List.of("listen-word", "listen-line"), java.util.Map.of("listen-word", 2, "listen-line", 1), false);
        var saved = rounds.draw(owner, new PracticeDrawService.Draw("听写", "AFTER_SUBMIT", 3, settings));
        assertThat(saved.questions()).hasSize(3);
        var wordQuestions = saved.questions().valueStream().filter(q -> q.path("mode").asText().equals("listen-word")).toList();
        assertThat(wordQuestions).hasSize(2).allSatisfy(q -> {
            assertThat(q.path("prompt").asText()).isEqualTo("听发音，写出单词");
            assertThat(q.path("answer").asText()).isNotBlank();
            assertThat(q.path("options")).isEmpty();
        });
        var line = saved.questions().valueStream().filter(q -> q.path("mode").asText().equals("listen-line")).findFirst().orElseThrow();
        assertThat(line.path("answer").asText()).isEqualTo("Please listen carefully.");
        assertThat(line.path("item").path("chinese").asText()).isEmpty();
        assertThat(line.path("item").path("origin").path("videoId").asText()).isEqualTo("181");
        assertThat(line.path("item").path("origin").path("endMs").asLong()).isEqualTo(2400);
        assertThat(rounds.get(owner, Long.parseLong(saved.summary().id()))).isEqualTo(saved);

        for (var unavailable : List.of("182", "183", "184", "185")) {
            assertThatThrownBy(() -> rounds.draw(owner, lineDraw(unavailable, false))).isInstanceOf(ApiException.class);
        }
        var linked = rounds.draw(owner, lineDraw("183", true));
        assertThat(linked.questions().get(0).path("item").path("origin").path("videoId").asText()).isEqualTo("183");
        assertThatThrownBy(() -> rounds.get(other, Long.parseLong(saved.summary().id()))).isInstanceOf(ApiException.class);
    }

    private PracticeDrawService.Draw lineDraw(String video, boolean desktop) {
        return new PracticeDrawService.Draw("原声听写", "IMMEDIATE", 1,
                new PracticeDrawService.Settings(List.of("VIDEO_LINES"), List.of(video), List.of(), List.of(),
                        false, List.of("listen-line"), null, desktop));
    }

    private void addListeningVideo(long user, long id, String language, boolean hasAudio, boolean local) {
        jdbc.sql("INSERT IGNORE INTO library_folder(id,user_id,name,root_flag) VALUES (:user,:user,'资料库',TRUE)")
                .param("user", user).update();
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,size_bytes,duration_ms,media_status,audio_channels,local_file_key)
                VALUES (:id,:user,:user,:title,'clip.mp4',100,4000,'READY',:channels,:local)
                """).param("id", id).param("user", user).param("title", "Clip " + id)
                .param("channels", hasAudio ? 1 : 0).param("local", local ? "fixture-local-key" : null).update();
        if (!local) jdbc.sql("""
                INSERT INTO media_asset(user_id,video_id,asset_type,storage_key,mime_type,size_bytes)
                VALUES (:user,:id,'ORIGINAL',:storage,'video/mp4',100)
                """).param("user", user).param("id", id).param("storage", "practice/" + id).update();
        jdbc.sql("""
                INSERT INTO subtitle_track(id,user_id,video_id,title,native_language,learning_language,source,status,metadata_json)
                VALUES (:id,:user,:id,'听力','zh-CN',:language,'MANUAL','READY','{}')
                """).param("id", id).param("user", user).param("language", language).update();
        jdbc.sql("""
                INSERT INTO subtitle_segment(track_id,external_segment_key,start_ms,end_ms,learning_text,native_text,status,revision,sources_json,metadata_json)
                VALUES (:id,'clip',800,2400,'Please listen carefully.','','final',1,'[]','{}')
                """).param("id", id).update();
    }

    private Principal user(String id) {
        jdbc.sql("""
                INSERT INTO sys_user (id,username,email,password_hash,nickname)
                VALUES (:id,:name,:email,'test-fixture-hash',:name)
                """).param("id", Long.parseLong(id)).param("name", "practice" + id)
                .param("email", "practice" + id + "@example.invalid").update();
        return () -> id;
    }
}
