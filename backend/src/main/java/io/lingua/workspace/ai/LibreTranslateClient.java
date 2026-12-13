package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.stereotype.Component;

@Component
class LibreTranslateClient {
    static final String PROTOCOL = "LIBRETRANSLATE";
    static final String MODEL_ID = "workspace-libretranslate";

    private final ObjectMapper json;
    private final ProviderHttpClient http;

    LibreTranslateClient(ObjectMapper json, ProviderHttpClient http) {
        this.json = json;
        this.http = http;
    }

    JsonNode translate(ProviderService.Connection connection, String from, String to, List<String> lines) {
        var body = json.createObjectNode().put("source", language(from)).put("target", language(to))
                .put("format", "text");
        body.set("q", json.valueToTree(lines));
        if (connection.key() != null) body.put("api_key", connection.key());
        var translated = http.request(withoutBearer(connection), "/translate",
                new StringEntity(body.toString(), ContentType.APPLICATION_JSON)).path("translatedText");
        return lines.size() == 1 && translated.isTextual() ? json.createArrayNode().add(translated.asText()) : translated;
    }

    void verifyLanguages(ProviderService.Connection connection) {
        JsonNode languages = http.request(withoutBearer(connection), "/languages", null);
        if (!languages.isArray() || languages.isEmpty()) {
            throw ApiException.badRequest("AI_RESPONSE_INVALID", "LibreTranslate 未返回可用的语言列表");
        }
    }

    static String language(String tag) {
        var locale = Locale.forLanguageTag(tag);
        if ("zh".equals(locale.getLanguage()) && ("Hant".equals(locale.getScript())
                || (locale.getScript().isEmpty() && Set.of("HK", "MO", "TW").contains(locale.getCountry())))) {
            return "zt";
        }
        if ("pt".equals(locale.getLanguage()) && "BR".equals(locale.getCountry())) return "pb";
        return locale.getLanguage();
    }

    private ProviderService.Connection withoutBearer(ProviderService.Connection connection) {
        return new ProviderService.Connection(connection.baseUrl(), null, connection.timeoutMs(), connection.maxRetries());
    }
}
