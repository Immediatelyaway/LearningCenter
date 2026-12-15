package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.lingua.workspace.common.ApiException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class ModelCallsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void validatesOneObjectWithoutCoercingUntrustedOrAmbiguousPlans() {
        assertThat(plan("<think>Old suggestion {\"tool\":\"UPLOAD_VIDEO\"}</think>\n输出如下\n```json\n{\"tool\":\"STUDY_NOTES\",\"query\":\"带双引号 \\\" 和花括号 } 的标题\"}\n```\n完成")
                .path("query").asText()).isEqualTo("带双引号 \" 和花括号 } 的标题");
        for (String invalid : List.of("", "[ {\"tool\":\"STUDY_NOTES\"} ]", "{\"tool\":\"STUDY_NOTES\"}{\"tool\":\"UPLOAD_VIDEO\"}",
                "{\"tool\":\"UPLOAD_VIDEO\",\"tool\":\"STUDY_NOTES\"}", "{\"tool\":\"STUDY_NOTES\"", "{\"tool\":\"RUN_SHELL\"}")) {
            assertThatThrownBy(() -> plan(invalid)).isInstanceOfSatisfying(ApiException.class,
                    failure -> assertThat(failure.code()).isEqualTo("AI_MODEL_FORMAT_INVALID"));
        }
    }

    @Test
    void sendsJsonModeDowngradesForAnIncompatibleServerAndRepairsATruncatedPlan() throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var retries = new CopyOnWriteArrayList<ModelCalls.Retry>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange -> {
            requests.add(json.readTree(exchange.getRequestBody()));
            int status = requests.size() == 1 ? 400 : 200;
            var response = json.createObjectNode();
            if (status == 400) response.putObject("error").put("param","response_format");
            else {
                var message = response.putArray("choices").addObject().putObject("message");
                if (requests.size() == 2) message.put("content","{\"tool\":");
                else message.putArray("content").addObject().put("type","text").put("text","The plan:\n```json\n{\"tool\":\"STUDY_NOTES\"}\n```");
            }
            byte[] body = response.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.start();
        try {
            var connection = new ProviderService.Connection("http://127.0.0.1:" + server.getAddress().getPort() + "/v1",null,2000,0);
            var ai = new OpenAiClient(json,new ProviderHttpClient(json,new ProviderAddress("127.0.0.1","")));
            var result = ModelCalls.run(connection,true,() -> {},retries::add,attempt ->
                    plan(ai.structured(connection,"fixture",attempt.prompt("Return JSON"),List.of(),null,() -> {},attempt.jsonMode())));
            assertThat(result.path("tool").asText()).isEqualTo("STUDY_NOTES");
            assertThat(requests).hasSize(3);
            assertThat(requests.getFirst().path("response_format").path("type").asText()).isEqualTo("json_object");
            assertThat(requests.stream().skip(1)).noneMatch(body -> body.has("response_format"));
            assertThat(requests.getLast().path("messages").path(0).path("content").asText()).contains("Correction:");
            assertThat(retries).extracting(retry -> retry.failure().code()).containsExactly("AI_JSON_MODE_UNSUPPORTED","AI_MODEL_FORMAT_INVALID");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void observesConfiguredTransportLimitAndStopsOnPermanentErrors() {
        var connection = new ProviderService.Connection("https://example.test/v1",null,1000,1);
        var events = new CopyOnWriteArrayList<ModelCalls.Retry>();
        assertThatThrownBy(() -> ModelCalls.run(connection,false,() -> {},events::add,attempt -> {
            throw new ProviderHttpClient.RemoteStatus(503);
        })).isInstanceOf(ApiException.class);
        assertThat(events).extracting(ModelCalls.Retry::nextAttempt).containsExactly(2);
        for (int status : List.of(400,404,422)) {
            events.clear();
            assertThatThrownBy(() -> ModelCalls.run(connection,true,() -> {},events::add,attempt -> {
                throw new ProviderHttpClient.RemoteStatus(status);
            })).isInstanceOf(ApiException.class);
            assertThat(events).isEmpty();
        }
    }

    @Test
    void stopsRepairAfterThreeAttemptsEvenWhenTheModelKeepsReturningTheWrongTool() {
        var connection = new ProviderService.Connection("https://example.test/v1",null,1000,2);
        var retries = new CopyOnWriteArrayList<ModelCalls.Retry>();
        assertThatThrownBy(() -> ModelCalls.run(connection,true,() -> {},retries::add,attempt ->
                plan("{\"tool\":\"RUN_SHELL\"}")))
                .isInstanceOfSatisfying(ApiException.class,failure -> assertThat(failure.code()).isEqualTo("AI_MODEL_FORMAT_INVALID"));
        assertThat(retries).extracting(ModelCalls.Retry::nextAttempt).containsExactly(2,3);
    }

    @Test
    void recognitionSurvivesSeveralProviderWindowsAndKeepsFormatRepairBudget() {
        var connection = new ProviderService.Connection("https://example.test",null,1000,2);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        String value = ModelCalls.recognition(connection,true,()->{},attempt -> {
            int n = calls.incrementAndGet();
            if (n<5) throw new ProviderHttpClient.RateLimited(1);
            if (n==5) throw ModelCalls.formatError("invalid");
            assertThat(attempt.repair()).isTrue();
            return "ok";
        });
        assertThat(value).isEqualTo("ok");
        assertThat(calls.get()).isEqualTo(6);
    }

    @Test
    void respectsRetryAfterAndCancelsBackoffWithoutResending() {
        var now = java.time.Instant.parse("2026-12-15T12:00:00Z");
        assertThat(ProviderHttpClient.retryAfter("Tue, 15 Dec 2026 12:01:30 GMT", now)).isEqualTo(90);
        assertThat(ProviderHttpClient.retryAfter(" 35 ", now)).isEqualTo(35);
        assertThat(ProviderHttpClient.retryAfter("invalid", now)).isZero();
        var connection = new ProviderService.Connection("https://example.test",null,1000,2);
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(()->ModelCalls.recognition(connection,false,()->{
            if(checks.incrementAndGet()==3)throw new java.util.concurrent.CancellationException();
        },attempt->{throw new ProviderHttpClient.RateLimited(60);})).isInstanceOf(java.util.concurrent.CancellationException.class);
    }

    private JsonNode plan(String text) {
        return ModelCalls.object(json,text,value -> "STUDY_NOTES".equals(value.path("tool").asText()),"invalid plan");
    }
}
