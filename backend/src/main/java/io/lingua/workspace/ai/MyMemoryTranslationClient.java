package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.common.ApiException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
class MyMemoryTranslationClient {
    static final String PROTOCOL = "MYMEMORY";
    private static final int SEGMENT_BYTES = 500;
    private static final int DAILY_CHARACTERS = 5000;
    private static final ProviderService.Connection PUBLIC_API =
            new ProviderService.Connection("https://api.mymemory.translated.net", null, 8000, 0);
    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            if current + tonumber(ARGV[1]) > tonumber(ARGV[2]) then return 0 end
            redis.call('INCRBY', KEYS[1], ARGV[1])
            if current == 0 then redis.call('EXPIRE', KEYS[1], 86400) end
            return 1
            """, Long.class);

    private final ProviderHttpClient http;
    private final StringRedisTemplate redis;
    private final boolean enabled;

    MyMemoryTranslationClient(ProviderHttpClient http, StringRedisTemplate redis,
                              @Value("${workspace.ai.free-translation-enabled:true}") boolean enabled) {
        this.http = http;
        this.redis = redis;
        this.enabled = enabled;
    }

    boolean enabled() { return enabled; }

    List<String> translate(String from, String to, List<String> lines, Runnable checkCancelled) {
        requireEnabled();
        String langpair = encode(from + "|" + to);
        var output = new ArrayList<String>();
        for (String line : lines) {
            var chunks = new ArrayList<String>();
            for (String part : split(line)) {
                checkCancelled.run();
                consume(part.codePointCount(0, part.length()));
                JsonNode body;
                try {
                    body = http.request(PUBLIC_API, "/get?q=" + encode(part) + "&langpair=" + langpair, null);
                } catch (ApiException error) {
                    if ("AI_RATE_LIMITED".equals(error.code())) throw exhausted();
                    throw error;
                }
                int status = body.path("responseStatus").asInt(-1);
                if (status == 429 || body.path("quotaFinished").asBoolean(false)
                        || "1".equals(body.path("quotaFinished").asText())) {
                    throw exhausted();
                }
                var translated = body.path("responseData").path("translatedText");
                String text = translated.isTextual() ? HtmlUtils.htmlUnescape(translated.asText()).strip() : "";
                if (status != 200 || text.isBlank()) {
                    throw new ApiException(HttpStatus.BAD_GATEWAY, "FREE_TRANSLATION_FAILED",
                            "免费翻译暂不可用或不支持该语言。识别原文已保留");
                }
                chunks.add(text);
            }
            output.add(String.join(" ", chunks));
        }
        return List.copyOf(output);
    }

    void requireEnabled() {
        if (!enabled) throw ApiException.badRequest("FREE_TRANSLATION_DISABLED", "当前部署未启用免费翻译");
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private TranslationBudget desktopBudget;

    private void consume(int count) {
        if (desktopBudget != null) {
            if (!desktopBudget.reserve(count, DAILY_CHARACTERS)) throw exhausted();
            return;
        }
        Long allowed = redis.execute(CONSUME, List.of("lingua:translation:mymemory:daily"), String.valueOf(count),
                String.valueOf(DAILY_CHARACTERS));
        if (!Long.valueOf(1).equals(allowed)) throw exhausted();
    }

    static List<String> split(String value) {
        var parts = new ArrayList<String>();
        String text = value.strip();
        int start = 0;
        while (start < text.length()) {
            int end = start;
            int bytes = 0;
            int lastBreak = -1;
            while (end < text.length()) {
                int cp = text.codePointAt(end);
                int width = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
                if (bytes + width > SEGMENT_BYTES) break;
                end += Character.charCount(cp);
                bytes += width;
                if (Character.isWhitespace(cp)) lastBreak = end;
            }
            if (end < text.length() && lastBreak > start) end = lastBreak;
            String part = text.substring(start, end).strip();
            if (!part.isEmpty()) parts.add(part);
            start = end;
        }
        return parts;
    }

    private String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private static ApiException exhausted() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "FREE_TRANSLATION_QUOTA",
                "免费翻译额度已用尽，识别原文和已完成译文已保留。额度恢复后可重试");
    }
}
