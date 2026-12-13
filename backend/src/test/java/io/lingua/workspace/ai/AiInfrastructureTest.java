package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.lingua.workspace.common.ApiException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AiInfrastructureTest {
    @Test
    void credentialsAreEncryptedWithRandomNoncesAndBoundToAccount() {
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var stored = cipher.encrypt(7, "fixture-secret");
        assertThat(stored).isNotEqualTo(cipher.encrypt(7, "fixture-secret"));
        assertThat(cipher.decrypt(7, stored)).isEqualTo("fixture-secret");
        assertThatThrownBy(() -> cipher.decrypt(8, stored)).isInstanceOf(ApiException.class);
    }

    @Test
    void openAiClientListsModelsAndTestsTextWithoutFollowingRedirects() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var redirects = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer fixture");
            byte[] body = "{\"data\":[{\"id\":\"sample-text\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/v1/chat/completions", exchange -> {
            assertThat(exchange.getRequestMethod()).isEqualTo("POST");
            assertThat(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).contains("sample-text");
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/redirect/models", exchange -> {
            exchange.getResponseHeaders().set("Location", "/unapproved-hop");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/unapproved-hop", exchange -> {
            redirects.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var json = new ObjectMapper();
            var adapter = new OpenAiClient(json, new ProviderHttpClient(json, new ProviderAddress("127.0.0.1", "")));
            var config = new ProviderService.Connection(origin + "/v1", "fixture", 2000, 0);
            assertThat(adapter.models(config).path(0).path("id").asText()).isEqualTo("sample-text");
            assertThat(adapter.text(config, "sample-text", "Only OK")).isEqualTo("OK");
            assertThatThrownBy(() -> adapter.models(new ProviderService.Connection(origin + "/redirect", null, 2000, 0)))
                    .isInstanceOf(ApiException.class);
            assertThat(redirects.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sendsOnlyInlineImagesAndMeasuresProviderReturnedCounters() throws Exception {
        var json = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var submitted = new AtomicReference<JsonNode>();
        var response = json.createObjectNode();
        response.putArray("choices").addObject().putObject("message").put("content", "{\"color\":\"red\"}");
        response.putObject("usage").put("prompt_tokens",43).put("completion_tokens",6).put("total_tokens",49);
        server.createContext("/v1/chat/completions", exchange -> {
            submitted.set(json.readTree(exchange.getRequestBody()));
            byte[] body = json.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        try {
            var usage = mock(ModelUsage.class);
            var adapter = new OpenAiClient(json, new ProviderHttpClient(json, new ProviderAddress("127.0.0.1", "")), usage);
            var config = new ProviderService.Connection("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", null, 2500, 0);
            var measure = new OpenAiClient.UsageContext(7, null, 10L, "Fixture", "CONNECTION_TEST");
            adapter.testVision(config, "multimodal", measure);
            verify(usage).record(measure, "multimodal", response);
            var message = submitted.get().path("messages").path(0).path("content");
            assertThat(message.path(0).path("text").asText()).contains("dominant color");
            assertThat(message.path(2).path("image_url").path("url").asText()).startsWith("data:image/jpeg;base64,/9j/");
            assertThat(ModelUsage.tokens(response)).isEqualTo(new ModelUsage.Tokens(43L, 6L, 49L));
            assertThat(ModelUsage.tokens(json.readTree("""
                    {"usage":{"input_tokens":12,"output_tokens":3}}
                    """))).isEqualTo(new ModelUsage.Tokens(12L, 3L, 15L));
            assertThat(ModelUsage.tokens(json.readTree("""
                    {"usage":{"type":"duration","seconds":7}}
                    """))).isEqualTo(new ModelUsage.Tokens(null, null, null));
            assertThatThrownBy(() -> adapter.vision(config, "multimodal", "read", List.of(
                    new OpenAiClient.VisionImage("frame", "https://example.invalid/frame.jpg")), measure, null))
                    .isInstanceOf(ApiException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void canCancelAnInFlightProviderRequestWithoutWaitingForTheProvider() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            started.countDown();
            try { release.await(8, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        try {
            var json = new ObjectMapper();
            var adapter = new OpenAiClient(json, new ProviderHttpClient(json, new ProviderAddress("127.0.0.1", "")));
            var config = new ProviderService.Connection("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", null, 5000, 0);
            assertThatThrownBy(() -> adapter.text(config, "slow", "fixture", null, () -> {
                if (started.getCount() == 0) throw new IllegalStateException("fixture cancellation");
            })).isInstanceOf(IllegalStateException.class).hasMessage("fixture cancellation");
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void providerAddressRejectsPrivateNetworksByDefault() throws Exception {
        var addresses = new ProviderAddress("", "");
        assertThatThrownBy(() -> addresses.parse("http://127.0.0.1/v1")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> addresses.resolve(addresses.parse("https://127.0.0.1/v1")))
                .isInstanceOf(ApiException.class);
        assertThat(ProviderAddress.isPublic(InetAddress.getByName("100.64.0.1"))).isFalse();
        assertThat(ProviderAddress.isPublic(InetAddress.getByName("2001:db8::1"))).isFalse();
        assertThat(ProviderAddress.isPublic(InetAddress.getByName("1.1.1.1"))).isTrue();
    }
}
