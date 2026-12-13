package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.springframework.http.HttpStatus;

final class ProviderChatStream {
    private static final int MAX_RESPONSE = 2_000_000;

    private ProviderChatStream() {}

    static JsonNode read(ObjectMapper json, InputStream input, Consumer<String> delta) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(new FilterInputStream(input) {
            private int remaining = MAX_RESPONSE;

            @Override public int read() throws IOException {
                if (remaining == 0) throw invalid("供应商响应过大");
                int value = in.read();
                if (value >= 0) remaining--;
                return value;
            }

            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (remaining == 0) throw invalid("供应商响应过大");
                int count = in.read(bytes, offset, Math.min(remaining, length));
                if (count > 0) remaining -= count;
                return count;
            }
        }, StandardCharsets.UTF_8));
        var frame = new StringBuilder();
        var text = new StringBuilder();
        var response = json.createObjectNode();
        boolean finished = false;
        for (String line; (line = reader.readLine()) != null;) {
            if (line.startsWith("data:")) {
                if (!frame.isEmpty()) frame.append('\n');
                String data = line.substring(5);
                frame.append(data.startsWith(" ") ? data.substring(1) : data);
            }
            if (!line.isEmpty() || frame.isEmpty()) continue;
            String data = frame.toString().strip();
            frame.setLength(0);
            if ("[DONE]".equals(data)) { finished = true; break; }
            var event = parse(json, data);
            if (event.hasNonNull("error")) throw invalid("模型在生成时返回错误");
            if (event.path("usage").isObject()) response.set("usage", event.path("usage"));
            var choice = event.path("choices").path(0);
            if ("content_filter".equals(choice.path("finish_reason").asText()) || !choice.path("delta").path("refusal").asText("").isBlank()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY,"AI_MODEL_REFUSED","供应商未生成这次请求的回答");
            }
            var piece = choice.path("delta").path("content");
            if (piece.isTextual() && !piece.asText().isEmpty()) {
                text.append(piece.asText());
                delta.accept(piece.asText());
            }
            if (choice.hasNonNull("finish_reason")) finished = true;
        }
        if (!finished && !"[DONE]".equals(frame.toString().strip())) throw invalid("模型的流式响应意外中断");
        response.putArray("choices").addObject().putObject("message").put("content", text.toString());
        return response;
    }

    private static JsonNode parse(ObjectMapper json, String data) {
        try {
            var parsed = json.readTree(data);
            if (parsed != null && parsed.isObject()) return parsed;
        } catch (JsonProcessingException ignored) {
            // The remote event body may contain unsolicited text. Keep it out of error messages.
        }
        throw invalid("供应商返回了无法解析的流式响应");
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, "AI_RESPONSE_INVALID", message);
    }
}
