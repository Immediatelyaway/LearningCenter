package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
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

import static io.lingua.workspace.ai.WorkspaceLearningAnalysis.Step.PRACTICE_ROUNDS;
import static io.lingua.workspace.ai.WorkspaceLearningAnalysis.Step.STUDY_MATERIALS;
import static io.lingua.workspace.ai.WorkspaceLearningAnalysis.Step.STUDY_PROGRESS;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@SpringBootTest
class WorkspaceLearningAnalysisIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired WorkspaceLearningAnalysis analysis;

    @Test
    void combinesThreeScopedEvidenceSourcesAndSeparatesScoredFromSelfAssessedAnswers() {
        user(801);
        user(802);
        video(801, 811, "续播片段", 90_000, false, 0);
        video(801, 812, "已完成片段", 110_000, true, 2);
        video(801, 813, "较早片段", 120_000, true, 60);
        video(802, 821, "其他账户的私有视频", 90_000, true, 0);

        jdbc.sql("""
                INSERT INTO study_note(user_id,video_id,position_ms,content)
                VALUES (801,811,90000,'用户笔记'),(802,821,90000,'其他账户的笔记')
                """).update();
        jdbc.sql("""
                INSERT INTO user_word(user_id,language,lemma,normalized_lemma,mastery_status)
                VALUES (801,'en','watch','watch','LEARNING'),(802,'en','scope','scope','LEARNING')
                """).update();
        jdbc.sql("""
                INSERT INTO favorite_line(user_id,source_key,source_video_id,snapshot_json)
                VALUES (801,'sentence:811',811,JSON_OBJECT()),(802,'sentence:821',821,JSON_OBJECT())
                """).update();
        round(801, true, "{\"a\":\"correct\",\"b\":\"incorrect\",\"c\":\"known\",\"d\":\"unknown\",\"e\":\"revealed\"}");
        round(801, false, "{\"a\":\"correct\"}");
        round(802, true, "{\"a\":\"correct\"}");

        var evidence = new LinkedHashMap<WorkspaceLearningAnalysis.Step, ObjectNode>();
        var report = analysis.report(801, 14, evidence::put);
        assertThat(evidence.keySet()).containsExactly(STUDY_PROGRESS, STUDY_MATERIALS, PRACTICE_ROUNDS);
        assertThat(evidence.get(STUDY_PROGRESS).path("videoCount").asInt()).isEqualTo(2);
        assertThat(evidence.get(STUDY_PROGRESS).path("markedCompleted").asInt()).isEqualTo(1);
        assertThat(evidence.get(STUDY_MATERIALS).path("newNotes").asInt()).isEqualTo(1);
        assertThat(evidence.get(STUDY_MATERIALS).path("newWordFavorites").asInt()).isEqualTo(1);
        assertThat(evidence.get(STUDY_MATERIALS).path("newLineFavorites").asInt()).isEqualTo(1);
        assertThat(evidence.get(PRACTICE_ROUNDS).path("roundsWithActivity").asInt()).isEqualTo(2);
        assertThat(evidence.get(PRACTICE_ROUNDS).path("submittedRounds").asInt()).isEqualTo(1);
        assertThat(evidence.get(PRACTICE_ROUNDS).path("correct").asInt()).isEqualTo(1);
        assertThat(evidence.get(PRACTICE_ROUNDS).path("incorrect").asInt()).isEqualTo(1);
        assertThat(evidence.get(PRACTICE_ROUNDS).path("unknown").asInt()).isEqualTo(1);
        assertThat(report.details().path("videos").path(0).path("positionMs").asLong()).isEqualTo(90_000);
        assertThat(report.details().toString()).doesNotContain("私有视频", "较早片段", "其他账户的笔记");
        assertThat(report.answer()).contains("1/2", "1:30", "/practice", "观看时长");
    }

    @Test
    void recognizesAnalysisRatherThanPlainRecentVideoListing() {
        assertThat(WorkspaceLearningAnalysis.requested("分析我的最近学习情况")).isTrue();
        assertThat(WorkspaceLearningAnalysis.requested("最近学得怎么样？")).isTrue();
        assertThat(WorkspaceLearningAnalysis.requested("我最近学过哪些视频")).isFalse();
        assertThat(WorkspaceLearningAnalysis.requested("请不要分析我最近的学习情况")).isFalse();
        assertThat(WorkspaceLearningAnalysis.days("分析我过去 7 天的学习情况")).isEqualTo(7);
        assertThat(WorkspaceLearningAnalysis.days("分析一下我的近期学习情况")).isEqualTo(14);
    }

    private void user(long id) {
        jdbc.sql("""
                INSERT INTO sys_user (id,username,email,password_hash,nickname)
                VALUES (:id,:name,:email,'test-fixture-hash',:name)
                """).param("id", id).param("name", "learning" + id).param("email", "learning" + id + "@example.invalid").update();
        jdbc.sql("INSERT INTO library_folder(id,user_id,name,root_flag) VALUES(:id,:id,'资料库',TRUE)").param("id", id).update();
    }

    private void video(long user, long id, String title, long position, boolean completed, int daysAgo) {
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES(:id,:user,:user,:title,'sample.mp4',150000,100000,'READY')
                """).param("id", id).param("user", user).param("title", title).update();
        jdbc.sql("""
                INSERT INTO study_progress(user_id,video_id,position_ms,completed,last_studied_at)
                VALUES(:user,:id,:position,:completed,TIMESTAMPADD(DAY,:days,CURRENT_TIMESTAMP(3)))
                """).param("user", user).param("id", id).param("position", position).param("completed", completed)
                .param("days", -daysAgo).update();
    }

    private void round(long user, boolean submitted, String statuses) {
        jdbc.sql("""
                INSERT INTO practice_round(user_id,title,judge_mode,requested,question_count,settings,questions,state,submitted)
                VALUES (:user,'练习','IMMEDIATE',5,5,JSON_OBJECT(),JSON_ARRAY(),JSON_OBJECT('statuses',CAST(:statuses AS JSON)),:submitted)
                """).param("user", user).param("statuses", statuses).param("submitted", submitted).update();
    }
}
