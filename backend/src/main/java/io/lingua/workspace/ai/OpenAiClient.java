package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class OpenAiClient {
    private final ObjectMapper json;
    private final ProviderHttpClient http;

    OpenAiClient(ObjectMapper json, ProviderHttpClient http) {
        this.json = json;
        this.http = http;
    }

    JsonNode models(ProviderService.Connection config) {
        return http.request(config, "/models", null).path("data");
    }

    String text(ProviderService.Connection config, String model, String prompt) {
        JsonNode body = json.valueToTree(Map.of("model", model, "messages", new Object[]{
                Map.of("role", "user", "content", prompt)
        }));
        JsonNode result = http.request(config, "/chat/completions", new StringEntity(body.toString(), ContentType.APPLICATION_JSON)).path("choices").path(0).path("message").path("content");
        if (!result.isTextual()) throw remoteError("AI_RESPONSE_INVALID", "供应商未返回预期的文本响应");
        return result.asText();
    }

    JsonNode transcribe(ProviderService.Connection config, String model, String language, Path audio) {
        return http.request(config, "/audio/transcriptions", transcription(model, language)
                .addBinaryBody("file", audio.toFile(), ContentType.create("audio/wav"), "audio.wav").build());
    }

    void testTranscription(ProviderService.Connection config, String model) {
        byte[] sample = new byte[44 + 32_000];
        ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(sample.length - 8)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                .putShort((short) 2).putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(32_000);
        JsonNode result = http.request(config, "/audio/transcriptions", transcription(model, "en")
                .addBinaryBody("file", sample, ContentType.create("audio/wav"), "connection-test.wav").build());
        WhisperAsrAdapter.parse(result, 0, 1000);
    }

    private MultipartEntityBuilder transcription(String model, String language) {
        return MultipartEntityBuilder.create().addTextBody("model", model).addTextBody("language", language)
                .addTextBody("response_format", "verbose_json").addTextBody("timestamp_granularities[]", "segment");
    }

    private static ApiException remoteError(String code, String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
