package io.lingua.workspace.subtitle;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class SubtitleMigrationIntegrationTest {
    @Container
    static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @Test
    void archivesOldTracksAndResumesLegacyDraftsAlongsideTheCanonicalTrack() {
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        Flyway.configure().dataSource(source).target("22").load().migrate();
        JdbcClient jdbc = JdbcClient.create(source);
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(1,'legacy','legacy@example.invalid','fixture','Legacy')
                """).update();
        jdbc.sql("""
                INSERT INTO library_folder(id,user_id,parent_id,name,root_flag)
                VALUES(1,1,NULL,'Library',TRUE)
                """).update();
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES(1,1,1,'Video','legacy.mp4',5000,12345,'READY'),
                      (2,1,1,'Archived only','archived.mp4',5000,12345,'READY')
                """).update();
        jdbc.sql("""
                INSERT INTO async_task(id,user_id,resource_id,type,status,input_json)
                VALUES(100,1,1,'AI_RECOGNITION','RUNNING',JSON_OBJECT('trackId','30'))
                """).update();
        jdbc.sql("""
                INSERT INTO subtitle_track(id,user_id,video_id,title,native_language,learning_language,source,status,task_id,metadata_json)
                VALUES(10,1,1,'Primary','zh-CN','en','MANUAL','READY',NULL,JSON_OBJECT()),
                      (20,1,1,'Alternate','zh-CN','en','IMPORT','READY',NULL,JSON_OBJECT()),
                      (30,1,1,'Recognized','zh-CN','en','AI','DRAFT',100,JSON_OBJECT()),
                      (40,1,2,'Already archived','zh-CN','en','AI','ARCHIVED',NULL,JSON_OBJECT())
                """).update();
        jdbc.sql("""
                INSERT INTO subtitle_segment(id,track_id,external_segment_key,start_ms,end_ms,learning_text,native_text,
                                             status,revision,sources_json,metadata_json)
                VALUES(10,10,'working',0,500,'Primary text','', 'final',1,JSON_ARRAY('MANUAL'),JSON_OBJECT()),
                      (20,20,'imported',0,600,'Alternate text','', 'final',1,JSON_ARRAY('IMPORT'),JSON_OBJECT()),
                      (30,30,'generated',0,700,'Draft output','', 'final',1,JSON_ARRAY('ASR'),JSON_OBJECT())
                """).update();
        jdbc.sql("UPDATE video SET corpus_track_id=10 WHERE id=1").update();
        jdbc.sql("INSERT INTO study_progress(user_id,video_id,active_track_id) VALUES(1,1,20),(1,2,40)").update();
        jdbc.sql("""
                INSERT INTO study_note(user_id,video_id,position_ms,content,segment_id)
                VALUES(1,1,0,'Saved note',20)
                """).update();

        Flyway.configure().dataSource(source).load().migrate();

        assertThat(jdbc.sql("SELECT id FROM subtitle_track WHERE video_id=1 AND canonical_slot=1")
                .query(Long.class).single()).isEqualTo(10);
        assertThat(jdbc.sql("SELECT id FROM subtitle_track WHERE video_id=1 AND status='ARCHIVED' ORDER BY id")
                .query(Long.class).list()).containsExactly(20L, 30L);
        assertThat(jdbc.sql("SELECT learning_text FROM subtitle_segment WHERE track_id=20")
                .query(String.class).single()).isEqualTo("Alternate text");
        assertThat(jdbc.sql("SELECT active_track_id FROM study_progress WHERE video_id=1").query(Long.class).single())
                .isEqualTo(10);
        assertThat(jdbc.sql("SELECT EXISTS(SELECT 1 FROM study_note WHERE content='Saved note' AND segment_id IS NULL)")
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT task_id FROM subtitle_track WHERE id=10").query(Long.class).single()).isEqualTo(100);
        assertThat(jdbc.sql("SELECT input_json->>'$.trackId' FROM async_task WHERE id=100").query(String.class).single())
                .isEqualTo("10");
        assertThat(jdbc.sql("SELECT learning_text FROM subtitle_recognition_segment WHERE task_id=100")
                .query(String.class).single()).isEqualTo("Draft output");
        assertThat(jdbc.sql("SELECT status FROM subtitle_track WHERE video_id=2 AND id=40")
                .query(String.class).single()).isEqualTo("ARCHIVED");
        assertThat(jdbc.sql("SELECT EXISTS(SELECT 1 FROM study_progress WHERE video_id=2 AND active_track_id IS NULL)")
                .query(Boolean.class).single()).isTrue();
        assertThatThrownBy(() -> jdbc.sql("UPDATE subtitle_track SET status='READY' WHERE id=20").update())
                .isInstanceOf(DuplicateKeyException.class);
    }
}
