package io.lingua.workspace.learningplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lingua.workspace.common.ApiException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class ActivityServiceIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");

    @Test
    void retryIsIdempotentAndActivityRemainsPrivateEvenAfterDeletingTheVideo() {
        var data = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(data).load().migrate();
        var jdbc = JdbcClient.create(data);
        var service = new ActivityService(jdbc, new JdbcTemplate(data));
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(data));
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname) VALUES
                (201,'activities','activities@example.invalid','x','Test account'),
                (202,'different','different@example.invalid','x','Test account')
                """).update();
        jdbc.sql("INSERT INTO library_folder(id,user_id,name) VALUES (301,201,'Root')").update();
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,size_bytes,media_status) VALUES
                (401,201,301,'Lesson','one.mp4',1,'READY'),(402,201,301,'Another','two.mp4',1,'READY'),
                (403,201,301,'Processing','three.mp4',1,'PROCESSING')
                """).update();

        var now = Instant.now();
        long end = now.toEpochMilli() - 1_000;
        String zone = now.atZone(ZoneOffset.UTC).getHour() == 0 ? "Asia/Shanghai" : "UTC";
        int year = now.atZone(ZoneId.of(zone)).getYear();
        var watched = new ActivityService.Input(List.of(new ActivityService.Range(end - 4_000, end)));
        var overlapping = new ActivityService.Input(List.of(new ActivityService.Range(end - 1_000, end)));
        transaction.executeWithoutResult(unused -> service.save(201, 401, watched));
        transaction.executeWithoutResult(unused -> service.save(201, 401, watched));
        transaction.executeWithoutResult(unused -> service.save(201, 401, overlapping));
        transaction.executeWithoutResult(unused -> service.save(201, 402, overlapping));
        assertThatThrownBy(() -> transaction.executeWithoutResult(unused -> service.save(202, 401, watched)))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.status().value()).isEqualTo(404));
        assertThatThrownBy(() -> transaction.executeWithoutResult(unused -> service.save(201, 403, watched)))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.status().value()).isEqualTo(404));
        assertThat(service.videoSummary(201, 401).watchedMs()).isEqualTo(4_000);
        assertThat(service.videoSummary(201, 401).recentRanges()).containsExactly(new ActivityService.Range(end-4_000, end));
        assertThat(service.videoSummary(201, 402).watchedMs()).isEqualTo(1_000);
        assertThat(service.videoSummary(201, 403).watchedMs()).isZero();
        assertThatThrownBy(() -> service.videoSummary(202, 401))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.status().value()).isEqualTo(404));
        jdbc.sql("DELETE FROM video WHERE id=401").update();

        assertThat(jdbc.sql("SELECT COUNT(*) FROM learning_activity").query(Long.class).single()).isEqualTo(3);
        assertThat(service.summary(201, year, zone).watchedMs()).isEqualTo(4_000);
        assertThat(service.summary(201, year, zone).videoCount()).isEqualTo(2);
        assertThat(service.summary(202, year, zone).days()).isEmpty();
    }
}
