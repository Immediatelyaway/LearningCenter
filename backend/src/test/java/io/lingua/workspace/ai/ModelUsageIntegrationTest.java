package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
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

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class ModelUsageIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired ModelUsage usage;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;

    @Test
    void aggregatesByAccountAndProviderAndRetainsUsageAfterProviderRemoval() throws Exception {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(801,'model-usage-one','model-one@example.test','hash','Fixture one'),
                      (802,'model-usage-two','model-two@example.test','hash','Fixture two')
                """).update();
        jdbc.sql("""
                INSERT INTO ai_provider(id,user_id,name,provider_type,api_protocol,base_url,timeout_ms,extra_config_json)
                VALUES(400,801,'Current name','CUSTOM','OPENAI_COMPATIBLE','https://example.test/v1',5000,JSON_OBJECT())
                """).update();
        var first = new OpenAiClient.UsageContext(801, 1L, 400L, "Snapshot name", "AGENT_RECOGNITION");
        var second = new OpenAiClient.UsageContext(802, 2L, 401L, "Other account", "AGENT_REVIEW");
        var result = json.readTree("""
                {"usage":{"prompt_tokens":31,"completion_tokens":4,"total_tokens":35}}
                """);
        usage.record(first, "vision-sample", result);
        usage.record(first, "vision-sample", json.readTree("{}"));
        usage.record(second, "vision-sample", result);
        usage.record(second, "vision-sample", json.readTree("{\"usage\":{\"total_tokens\":15}}"));
        var summary = usage.summary(801, 7);
        assertThat(summary).isEqualTo(new ModelUsage.Summary(7, 2, 1, 1, 1, 31, 4, 35,
                List.of(new ModelUsage.Model("400", "Current name", "vision-sample", 2, 1, 1, 1, 31, 4, 35))));
        var totalOnly = usage.summary(802, 7);
        assertThat(totalOnly.requests()).isEqualTo(2);
        assertThat(totalOnly.measuredRequests()).isEqualTo(2);
        assertThat(totalOnly.inputMeasuredRequests()).isEqualTo(1);
        assertThat(totalOnly.outputMeasuredRequests()).isEqualTo(1);
        assertThat(totalOnly.totalTokens()).isEqualTo(50);
        jdbc.sql("DELETE FROM ai_provider WHERE id=400").update();
        assertThat(usage.summary(801, 7).models()).singleElement().satisfies(model -> {
            assertThat(model.providerName()).isEqualTo("Snapshot name");
            assertThat(model.totalTokens()).isEqualTo(35);
        });
        jdbc.sql("UPDATE ai_model_usage SET occurred_at=DATE_SUB(NOW(), INTERVAL 8 DAY) WHERE user_id=801").update();
        assertThat(usage.summary(801, 7).models()).isEmpty();
        assertThat(usage.summary(801, 30).totalTokens()).isEqualTo(35);
    }
}
