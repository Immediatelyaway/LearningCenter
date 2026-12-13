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
        assertThat(rounds.list(owner, 1, null).items()).containsExactly(created.summary());
        assertThat(rounds.list(other, 1, null).items()).isEmpty();
        assertThatThrownBy(() -> rounds.get(other, id)).isInstanceOf(ApiException.class);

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
        assertThat(rounds.get(owner, id).state()).isEqualTo(submittedState);
        assertThatThrownBy(() -> rounds.save(owner, id, new PracticeRoundController.Save(submitted.revision(), inProgress)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("PRACTICE_CHANGED"));
    }

    @Test
    void dictionaryDrawStoresOnlyMatchingWordsAsAnOrdinaryPrivateRound() {
        var owner = user("773");
        var other = user("774");
        var settings = new PracticeDrawService.Settings(List.of("DICTIONARY"), List.of(), List.of(),
                List.of("IELTS"), false, List.of("en-zh"), null);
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

    private Principal user(String id) {
        jdbc.sql("""
                INSERT INTO sys_user (id,username,email,password_hash,nickname)
                VALUES (:id,:name,:email,'test-fixture-hash',:name)
                """).param("id", Long.parseLong(id)).param("name", "practice" + id)
                .param("email", "practice" + id + "@example.invalid").update();
        return () -> id;
    }
}
