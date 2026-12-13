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
    private static final int MAX_ATTEMPTS = 3;
    private static final Pattern REASONING_PREFIX = Pattern.compile("(?is)\\A\\s*<(think|analysis)>.*?</\\1\\s*>");
    private static final Set<String> TEMPORARY = Set.of("AI_CONNECTION_FAILED", "AI_RATE_LIMITED", "AI_RESPONSE_INVALID");
    private static final Set<String> STRUCTURED_ERRORS = Set.of("AI_MODEL_FORMAT_INVALID","AI_RESPONSE_INVALID","AGENT_RESPONSE_INVALID");

    record Attempt(boolean jsonMode, boolean repair) {
        String prompt(String original) {
            return repair ? original + "\n\nCorrection: Return only one complete JSON object matching the required fields and allowed values. Do not include reasoning, Markdown fences, or commentary." : original;
        }
    }

    record Retry(int nextAttempt, ApiException failure) {}

    private ModelCalls() {}

    static <T> T run(ProviderService.Connection connection, boolean structured, Runnable checkCancelled,
                     Consumer<Retry> onRetry, Function<Attempt,T> request) {
        boolean jsonMode = structured;
        boolean repair = false;
        int transportRetries = 0;
        for (int attempt = 1; ; attempt++) {
            checkCancelled.run();
            try {
                return request.apply(new Attempt(jsonMode,repair));
            } catch (ApiException failure) {
                checkCancelled.run();
                if (attempt >= MAX_ATTEMPTS) throw failure;
                long delay = 0;
                if (jsonMode && "AI_JSON_MODE_UNSUPPORTED".equals(failure.code())) {
                    jsonMode = false;
                } else if (structured && STRUCTURED_ERRORS.contains(failure.code())) {
                    repair = true;
                } else if (temporary(failure) && transportRetries < connection.maxRetries()) {
                    transportRetries++;
                    delay = "AI_RATE_LIMITED".equals(failure.code()) ? 1000L * transportRetries : 300L * transportRetries;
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
        for (long left = milliseconds; left > 0; left -= 150) {
            checkCancelled.run();
            try {
                Thread.sleep(Math.min(left,150));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                checkCancelled.run();
                throw new ApiException(HttpStatus.BAD_GATEWAY,"AI_CONNECTION_FAILED","模型重试已中断");
            }
        }
    }

    static JsonNode object(ObjectMapper json, String raw, Predicate<JsonNode> valid, String message) {
        String text = raw.strip().replaceFirst("^\\uFEFF", "");
        var exact = parse(json,text);
        if (exact != null) {
            if (exact.isObject() && valid.test(exact)) return exact;
            if (exact.isTextual()) {
                var decoded = parse(json,exact.asText());
                if (decoded != null && decoded.isObject() && valid.test(decoded)) return decoded;
            }
            throw formatError(message);
        }

        // Some compatible endpoints surround the final JSON with a reasoning block, prose or a fence.
        // Only accept a single complete top-level object and preserve the contents of its JSON strings.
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
                if (parsed == null || !parsed.isObject() || !valid.test(parsed) || candidate != null) throw formatError(message);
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
