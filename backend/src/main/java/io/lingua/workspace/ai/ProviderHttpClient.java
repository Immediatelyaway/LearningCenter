package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class ProviderHttpClient {
    private final ObjectMapper json;
    private final ProviderAddress addresses;

    static long retryAfter(String header, Instant now) {
        if (header == null) return 0;
        try {
            String text = header.strip();
            long seconds = text.matches("[0-9]+") ? Long.parseLong(text)
                    : ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now.getEpochSecond();
            return Math.max(0, seconds);
        } catch (java.time.DateTimeException | NumberFormatException invalid) {
            return 0;
        }
    }

    static final class RateLimited extends ApiException {
        private final long wait;
        RateLimited(long wait) {
            super(HttpStatus.BAD_GATEWAY,"AI_RATE_LIMITED","供应商暂时限制了请求频率");
            this.wait = wait;
        }
        @Override public long retryAfterSeconds() { return wait; }
    }

    static final class RemoteStatus extends ApiException {
        private final int remote;
        private final long wait;

        RemoteStatus(int code) { this(code, 0); }
        RemoteStatus(int code, long wait) {
            super(HttpStatus.BAD_GATEWAY,"AI_REMOTE_ERROR","供应商返回 HTTP " + code);
            this.remote = code;
            this.wait = wait;
        }

        @Override public long retryAfterSeconds() { return wait; }
        boolean mayRejectStreaming() { return remote==400 || remote==422 || remote==501; }
        boolean payloadTooLarge() { return remote == 413; }
        boolean retryable() { return Set.of(408, 425, 500, 502, 503, 504).contains(remote); }
    }

    ProviderHttpClient(ObjectMapper json, ProviderAddress addresses) {
        this.json = json;
        this.addresses = addresses;
    }

    JsonNode request(ProviderService.Connection config, String path, HttpEntity body) {
        return request(config, path, body, (Runnable) null);
    }

    JsonNode request(ProviderService.Connection config, String path, HttpEntity body, Runnable checkCancelled) {
        return request(config, path, body, checkCancelled, "application/json", response -> readJson(response.getEntity()));
    }

    JsonNode chatStream(ProviderService.Connection config, HttpEntity body, Runnable checkCancelled, Consumer<String> delta) {
        return request(config, "/chat/completions", body, checkCancelled, "text/event-stream, application/json", response -> {
            var entity = response.getEntity();
            String type = entity.getContentType();
            if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream")) {
                var result = readJson(entity);
                String text = OpenAiClient.contentText(result.path("choices").path(0).path("message").path("content"));
                if (text != null) delta.accept(text);
                return result;
            }
            try (var input = entity.getContent()) {
                return ProviderChatStream.read(json, input, delta);
            }
        });
    }

    private JsonNode request(ProviderService.Connection config, String path, HttpEntity body, Runnable checkCancelled,
                             String accept, HttpClientResponseHandler<JsonNode> read) {
        if (checkCancelled == null) return exchange(config, path, body, call -> {}, accept, read);
        checkCancelled.run();
        var inFlight = new AtomicReference<HttpUriRequestBase>();
        var request = new FutureTask<>(() -> exchange(config, path, body, inFlight::set, accept, read));
        Thread.ofVirtual().name("provider-request").start(request);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.timeoutMs());
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                try {
                    return request.get(Math.max(1, Math.min(TimeUnit.NANOSECONDS.toMillis(remaining), 450)),
                            TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    checkCancelled.run();
                    if (remaining <= 0) throw remoteError("AI_RESPONSE_TIMEOUT", "模型响应超时");
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            checkCancelled.run();
            throw remoteError("AI_CONNECTION_FAILED", "连接供应商被中断");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException error) throw error;
            if (failed.getCause() instanceof Error error) throw error;
            throw remoteError("AI_CONNECTION_FAILED", "连接供应商失败");
        } finally {
            if (!request.isDone()) {
                request.cancel(true);
                var call = inFlight.get();
                if (call != null) call.cancel();
            }
        }
    }

    private JsonNode exchange(ProviderService.Connection config, String path, HttpEntity body,
                              Consumer<HttpUriRequestBase> observe, String accept,
                              HttpClientResponseHandler<JsonNode> read) {
        URI base = addresses.parse(config.baseUrl());
        InetAddress[] approved = addresses.resolve(base);
        var timeout = Timeout.ofMilliseconds(config.timeoutMs());
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(timeout)
                        .setSocketTimeout(timeout).build())
                .setDnsResolver(new DnsResolver() {
                    @Override
                    public InetAddress[] resolve(String host) throws UnknownHostException {
                        if (!base.getHost().equalsIgnoreCase(host)) throw new UnknownHostException();
                        return approved.clone();
                    }

                    @Override
                    public String resolveCanonicalHostname(String host) throws UnknownHostException {
                        resolve(host);
                        return host;
                    }
                }).build();
        try (var client = HttpClients.custom().setConnectionManager(manager).disableRedirectHandling()
                .disableAutomaticRetries().disableCookieManagement().build()) {
            URI target = URI.create(base + path);
            for (int attempt = 0; ; attempt++) {
                HttpUriRequestBase call = body == null ? new HttpGet(target) : new HttpPost(target);
                call.setConfig(RequestConfig.custom().setResponseTimeout(timeout).setConnectionRequestTimeout(timeout).build());
                call.addHeader("Accept", accept);
                if (config.key() != null) call.addHeader("Authorization", "Bearer " + config.key());
                if (body != null) call.setEntity(body);
                observe.accept(call);
                if (Thread.currentThread().isInterrupted()) {
                    call.cancel();
                    throw remoteError("AI_CONNECTION_FAILED", "连接供应商被中断");
                }
                try {
                    return client.execute(call, response -> {
                        int status = response.getCode();
                        var header = response.getFirstHeader("Retry-After");
                        long wait = retryAfter(header == null ? null : header.getValue(), Instant.now());
                        if (status == 401 || status == 403) throw remoteError("AI_AUTH_FAILED", "供应商拒绝认证，请检查密钥");
                        if (status == 429) {
                            String error = errorBody(response.getEntity());
                            if (error.contains("insufficient_quota") || error.contains("billing_hard_limit_reached")) {
                                throw remoteError("AI_QUOTA_EXHAUSTED","供应商额度已耗尽，请检查账户额度或账单设置");
                            }
                            throw new RateLimited(wait);
                        }
                        if ("/audio/transcriptions".equals(path) && (status == 404 || status == 405 || status == 501)) {
                            throw remoteError("ASR_ENDPOINT_UNAVAILABLE", "供应商的语音转写接口不可用（HTTP " + status
                                    + "）。请检查 /audio/transcriptions 和模型名称，或选择本地 Whisper 转写。");
                        }
                        if (status == 400 || status == 422 || status == 501) {
                            String error = errorBody(response.getEntity());
                            if (error.contains("response_format") || error.contains("json_object") || error.contains("json mode")) {
                                throw remoteError("AI_JSON_MODE_UNSUPPORTED","供应商不接受 JSON 模式参数");
                            }
                        }
                        if (status < 200 || status >= 300 || response.getEntity() == null) {
                            throw new RemoteStatus(status, wait);
                        }
                        return read.handleResponse(response);
                    });
                } catch (java.net.SocketTimeoutException e) {
                    throw remoteError("AI_RESPONSE_TIMEOUT", "模型响应超时");
                } catch (IOException e) {
                    if (body != null || attempt >= config.maxRetries()) {
                        throw remoteError("AI_CONNECTION_FAILED", "连接供应商失败或响应超时");
                    }
                }
            }
        } catch (IOException e) {
            throw remoteError("AI_CONNECTION_FAILED", "连接供应商失败");
        }
    }

    private JsonNode readJson(HttpEntity entity) throws IOException {
        try (var content = entity.getContent()) {
            byte[] bytes = content.readNBytes(2_000_001);
            if (bytes.length > 2_000_000) throw remoteError("AI_RESPONSE_TOO_LARGE", "供应商响应过大");
            JsonNode result;
            try { result = json.readTree(bytes); }
            catch (JsonProcessingException invalid) { throw remoteError("AI_RESPONSE_INVALID","供应商返回的内容无法解析"); }
            if (result == null || !result.isContainerNode()) {
                throw remoteError("AI_RESPONSE_INVALID", "供应商返回的内容无法解析");
            }
            return result;
        }
    }

    private String errorBody(HttpEntity entity) {
        if (entity == null) return "";
        try (var body = entity.getContent()) {
            return new String(body.readNBytes(8192),StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static ApiException remoteError(String code, String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
