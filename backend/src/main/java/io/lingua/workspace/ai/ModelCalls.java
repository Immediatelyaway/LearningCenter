package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

final class ModelCalls {
    private static final int MAX_REPAIRS = 2;
    private static final long MAX_WAIT_MS = 15 * 60_000L;
    private static final Pattern REASONING_PREFIX = Pattern.compile("(?is)\\A\\s*<(think|analysis)>.*?</\\1\\s*>");
    private static final Set<String> TEMPORARY = Set.of("AI_DNS_ERROR", "AI_RESPONSE_TIMEOUT", "AI_CONNECTION_FAILED", "AI_RATE_LIMITED", "AI_RESPONSE_INVALID");
    private static final Set<String> STRUCTURED_ERRORS = Set.of("AI_MODEL_FORMAT_INVALID","AI_RESPONSE_INVALID","AGENT_RESPONSE_INVALID","TRANSLATION_FORMAT_INVALID");

    record Attempt(boolean jsonMode, boolean repair) {
        String prompt(String original) {
            return repair ? original + "\n\nCorrection: Return only one complete JSON object matching the required fields and allowed values. Do not include reasoning, Markdown fences, or commentary." : original;
        }
    }

    record Retry(int nextAttempt, ApiException failure) {}

    private ModelCalls() {}

    static <T> T run(ProviderService.Connection connection, boolean structured, Runnable checkCancelled,
                     Consumer<Retry> onRetry, Function<Attempt,T> request) {
        return run(connection, structured, checkCancelled, onRetry, request, false);
    }

    // Background recognition can wait through several provider windows. Keep the
    // shorter provider-configured retry budget for interactive and streaming calls.
    static <T> T recognition(ProviderService.Connection connection, boolean structured,
                             Runnable cancel, Function<Attempt,T> request) {
        return run(connection, structured, cancel == null ? () -> {} : cancel, ignored -> {}, request, true);
    }

    private static <T> T run(ProviderService.Connection connection, boolean structured, Runnable checkCancelled,
                             Consumer<Retry> onRetry, Function<Attempt,T> request, boolean background) {
        boolean jsonMode = structured;
        boolean repair = false;
        int transportRetries = 0, repairs = 0;
        long waited = 0;
        int limit = background && connection.maxRetries() > 0 ? 10 : connection.maxRetries();
        for (int attempt = 1; ; attempt++) {
            checkCancelled.run();
            try {
                return request.apply(new Attempt(jsonMode,repair));
            } catch (ApiException failure) {
                checkCancelled.run();
                long delay = 0;
                if (jsonMode && "AI_JSON_MODE_UNSUPPORTED".equals(failure.code())) {
                    // Capability negotiation does not consume a content repair attempt.
                    jsonMode = false;
                } else if (structured && STRUCTURED_ERRORS.contains(failure.code())) {
                    if (++repairs > MAX_REPAIRS) throw failure;
                    repair = true;
                } else if (temporary(failure) && transportRetries < limit) {
                    long base = "AI_RATE_LIMITED".equals(failure.code()) ? 5000L : 1000L;
                    long budget = background ? MAX_WAIT_MS : 12_000L;
                    if (failure.retryAfterSeconds() > budget / 1000) throw failure;
                    delay = failure.retryAfterSeconds() > 0 ? failure.retryAfterSeconds() * 1000
                            : Math.min(120_000L, base << transportRetries);
                    delay += java.util.concurrent.ThreadLocalRandom.current().nextLong(250);
                    if ((waited += delay) > budget) throw failure;
                    transportRetries++;
                } else {
                    throw failure;
                }
                onRetry.accept(new Retry(attempt + 1,failure));
                pause(delay,checkCancelled);
            }
        }
    }

    private static boolean temporary(ApiException failure) {
        return TEMPORARY.contains(failure.code())
                || failure instanceof ProviderHttpClient.RemoteStatus remote && remote.retryable();
    }

    private static void pause(long milliseconds, Runnable checkCancelled) {
        for (long left = milliseconds; left > 0; left -= 500) {
            checkCancelled.run();
            try {
                Thread.sleep(Math.min(left,500));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                checkCancelled.run();
                throw new ApiException(HttpStatus.BAD_GATEWAY,"AI_CONNECTION_FAILED","模型重试已中断");
            }
        }
    }

    static JsonNode object(ObjectMapper json, String raw, Predicate<JsonNode> valid, String message) {
        return payload(json,raw,node -> node.isObject() && valid.test(node),message);
    }

    // Only explicitly array-aware data readers may opt into arrays. Tool plans stay object-only.
    static JsonNode payload(ObjectMapper json, String raw, Predicate<JsonNode> valid, String message) {
        if (raw == null || raw.isBlank()) throw formatError(message);
        String text = raw.strip().replaceFirst("^\\uFEFF", "");
        var exact = parse(json,text);
        if (exact != null) {
            if (valid.test(exact)) return exact;
            if (exact.isTextual()) {
                var decoded = parse(json,exact.asText());
                if (decoded != null && valid.test(decoded)) return decoded;
            }
            throw formatError(message);
        }

        // Some compatible endpoints surround the final JSON with a reasoning block, prose or a fence.
        // Only accept a single complete top-level value and preserve the contents of its JSON strings.
        text = REASONING_PREFIX.matcher(text).replaceFirst("").stripLeading();
        if (text.startsWith("<think>") || text.startsWith("<analysis>")) throw formatError(message);
        JsonNode candidate = null;
        int start = -1, depth = 0;
        boolean quoted = false, escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (depth == 0) {
                if (ch != '{' && ch != '[') continue;
                start = i;
                depth = 1;
            } else if (quoted) {
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') quoted = false;
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '{' || ch == '[') {
                depth++;
            } else if ((ch == '}' || ch == ']') && --depth == 0) {
                var parsed = parse(json,text.substring(start,i + 1));
                if (parsed == null || !valid.test(parsed) || candidate != null) throw formatError(message);
                candidate = parsed;
            }
        }
        if (candidate == null || depth != 0) throw formatError(message);
        return candidate;
    }

    private static JsonNode parse(ObjectMapper json, String text) {
        try {
            return json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(text);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    static ApiException formatError(String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY,"AI_MODEL_FORMAT_INVALID",message);
    }
}
