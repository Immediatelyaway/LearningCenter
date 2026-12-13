package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.common.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class ModelUsage {
    private static final Logger LOG = LoggerFactory.getLogger(ModelUsage.class);
    // A single response cannot have a billion tokens. Discard malformed or oversized counters.
    private static final long TOKEN_LIMIT = 1_000_000_000L;

    record Model(String providerId, String providerName, String modelIdentifier, long requests, long measuredRequests,
                 long inputMeasuredRequests, long outputMeasuredRequests,
                 long inputTokens, long outputTokens, long totalTokens) {}
    record Summary(int days, long requests, long measuredRequests, long inputMeasuredRequests, long outputMeasuredRequests,
                   long inputTokens, long outputTokens,
                   long totalTokens, List<Model> models) {}
    record Tokens(Long input, Long output, Long total) {}

    private final JdbcClient jdbc;

    ModelUsage(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void record(OpenAiClient.UsageContext context, String model, JsonNode response) {
        if (context == null) return;
        var counts = tokens(response);
        try {
            jdbc.sql("""
                    INSERT INTO ai_model_usage(user_id,task_id,provider_id,provider_name,model_identifier,purpose,
                                               input_tokens,output_tokens,total_tokens)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """).param(context.userId()).param(context.taskId()).param(context.providerId())
                    .param(context.providerName()).param(model).param(context.purpose())
                    .param(counts.input()).param(counts.output()).param(counts.total()).update();
        } catch (DataAccessException error) {
            LOG.warn("Could not record model usage for user {} and task {}", context.userId(), context.taskId());
        }
    }

    Summary summary(long user, int days) {
        if (days < 1 || days > 90) throw ApiException.badRequest("INVALID_USAGE_RANGE", "统计天数应为 1 至 90");
        var since = Timestamp.from(Instant.now().minus(days, ChronoUnit.DAYS));
        var rows = jdbc.sql("""
                SELECT u.provider_id,COALESCE(MAX(p.name),MAX(u.provider_name), '未命名供应商') AS provider_name,
                       u.model_identifier,COUNT(*) AS requests,COUNT(u.total_tokens) AS measured_requests,
                       COUNT(u.input_tokens) AS input_measured_requests,COUNT(u.output_tokens) AS output_measured_requests,
                       COALESCE(SUM(u.input_tokens),0) AS input_tokens,
                       COALESCE(SUM(u.output_tokens),0) AS output_tokens,
                       COALESCE(SUM(u.total_tokens),0) AS total_tokens
                FROM ai_model_usage u LEFT JOIN ai_provider p ON p.id=u.provider_id AND p.user_id=u.user_id
                WHERE u.user_id=? AND u.occurred_at>=?
                GROUP BY u.provider_id,u.model_identifier
                ORDER BY total_tokens DESC,requests DESC,u.model_identifier,u.provider_id
                """).params(user, since).query((rs, n) -> new Model(rs.getString("provider_id"),
                        rs.getString("provider_name"), rs.getString("model_identifier"), rs.getLong("requests"),
                        rs.getLong("measured_requests"), rs.getLong("input_measured_requests"),
                        rs.getLong("output_measured_requests"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), rs.getLong("total_tokens"))).list();
        return new Summary(days, rows.stream().mapToLong(Model::requests).sum(),
                rows.stream().mapToLong(Model::measuredRequests).sum(),
                rows.stream().mapToLong(Model::inputMeasuredRequests).sum(),
                rows.stream().mapToLong(Model::outputMeasuredRequests).sum(), rows.stream().mapToLong(Model::inputTokens).sum(),
                rows.stream().mapToLong(Model::outputTokens).sum(), rows.stream().mapToLong(Model::totalTokens).sum(), rows);
    }

    static Tokens tokens(JsonNode response) {
        if (response == null) return new Tokens(null, null, null);
        var usage = response.path("usage");
        Long input = count(usage.path("prompt_tokens"));
        if (input == null) input = count(usage.path("input_tokens"));
        Long output = count(usage.path("completion_tokens"));
        if (output == null) output = count(usage.path("output_tokens"));
        Long total = count(usage.path("total_tokens"));
        if (total == null && input != null && output != null) total = input + output;
        return new Tokens(input, output, total);
    }

    private static Long count(JsonNode field) {
        if (!field.isIntegralNumber() || !field.canConvertToLong()) return null;
        long value = field.longValue();
        return value >= 0 && value <= TOKEN_LIMIT ? value : null;
    }
}
