package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class TranslationClientsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void libreTranslateUsesLanguageBatchAndInstanceCredentials() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requestBody = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        server.createContext("/api/languages", exchange -> respond(exchange, "[{\"code\":\"en\"}]"));
        server.createContext("/api/translate", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"translatedText\":[\"早安\",\"晚安\"]}");
        });
        server.start();
        try {
            var client = new LibreTranslateClient(json, new ProviderHttpClient(json, new ProviderAddress("127.0.0.1", "")));
            var connection = new ProviderService.Connection("http://127.0.0.1:" + server.getAddress().getPort() + "/api",
                    "fixture-key", 2000, 0);
            client.verifyLanguages(connection);
            var output = client.translate(connection, "en-US", "zh-TW", List.of("Good morning", "Good night"));
            assertThat(output).isEqualTo(json.createArrayNode().add("早安").add("晚安"));
            var payload = json.readTree(requestBody.get());
            assertThat(payload.path("source").asText()).isEqualTo("en");
            assertThat(payload.path("target").asText()).isEqualTo("zt");
            assertThat(payload.path("q")).isEqualTo(json.createArrayNode().add("Good morning").add("Good night"));
            assertThat(payload.path("api_key").asText()).isEqualTo("fixture-key");
            assertThat(authorization.get()).isNull();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void myMemoryRequestsOnlySubtitleTextAndLanguagesAndDecodesEntities() {
        var http = mock(ProviderHttpClient.class);
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), eq("5"), eq("5000"))).thenReturn(1L);
        var response = json.createObjectNode().put("responseStatus", 200);
        response.putObject("responseData").put("translatedText", "你好 &amp; 再见");
        var connection = new ProviderService.Connection("https://api.mymemory.translated.net", null, 8000, 0);
        when(http.request(eq(connection), eq("/get?q=A%26B+%3F&langpair=en%7Czh-CN"), isNull())).thenReturn(response);
        var client = new MyMemoryTranslationClient(http, redis, true);
        assertThat(client.translate("en", "zh-CN", List.of("A&B ?"), () -> {})).containsExactly("你好 & 再见");
    }

    @Test
    void exhaustedLocalQuotaDoesNotSendSubtitles() {
        var http = mock(ProviderHttpClient.class);
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), anyString(), anyString())).thenReturn(0L);
        var client = new MyMemoryTranslationClient(http, redis, true);
        assertThatThrownBy(() -> client.translate("en", "zh-CN", List.of("sample"), () -> {}))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("FREE_TRANSLATION_QUOTA"));
        verifyNoInteractions(http);
    }

    @Test
    void splitKeepsUtf8CharactersWholeAndRespectsByteLimit() {
        String value = "测试😀".repeat(110);
        var parts = MyMemoryTranslationClient.split(value);
        assertThat(parts).hasSizeGreaterThan(1)
                .allSatisfy(part -> assertThat(part.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(500));
        assertThat(String.join("", parts)).isEqualTo(value);
        assertThat(MyMemoryTranslationClient.split("a".repeat(497) + " dog")).containsExactly("a".repeat(497), "dog");
    }

    private static void respond(HttpExchange exchange, String response) throws IOException {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
