package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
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
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class ProviderHttpClient {
    private final ObjectMapper json;
    private final ProviderAddress addresses;

    ProviderHttpClient(ObjectMapper json, ProviderAddress addresses) {
        this.json = json;
        this.addresses = addresses;
    }

    JsonNode request(ProviderService.Connection config, String path, HttpEntity body) {
        return request(config, path, body, (Runnable) null);
    }

    JsonNode request(ProviderService.Connection config, String path, HttpEntity body, Runnable checkCancelled) {
        if (checkCancelled == null) return exchange(config, path, body, call -> {});
        checkCancelled.run();
        var inFlight = new AtomicReference<HttpUriRequestBase>();
        var request = new FutureTask<>(() -> exchange(config, path, body, inFlight::set));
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
                    if (remaining <= 0) throw remoteError("AI_CONNECTION_FAILED", "连接供应商失败或响应超时");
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
                              Consumer<HttpUriRequestBase> observe) {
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
                call.addHeader("Accept", "application/json");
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
                        if (status == 401 || status == 403) throw remoteError("AI_AUTH_FAILED", "供应商拒绝认证，请检查密钥");
                        if (status == 429) throw remoteError("AI_RATE_LIMITED", "供应商请求额度或频率已达上限");
                        if (status < 200 || status >= 300 || response.getEntity() == null) {
                            throw remoteError("AI_REMOTE_ERROR", "供应商返回 HTTP " + status);
                        }
                        try (var content = response.getEntity().getContent()) {
                            byte[] bytes = content.readNBytes(2_000_001);
                            if (bytes.length > 2_000_000) throw remoteError("AI_RESPONSE_TOO_LARGE", "供应商响应过大");
                            JsonNode result = json.readTree(bytes);
                            if (result == null || !result.isContainerNode()) {
                                throw remoteError("AI_RESPONSE_INVALID", "供应商返回的内容无法解析");
                            }
                            return result;
                        }
                    });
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

    private static ApiException remoteError(String code, String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
