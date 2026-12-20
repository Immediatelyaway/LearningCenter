package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class OpenAiClient {
    private static final String JPEG_DATA_URL = "data:image/jpeg;base64,";
    private static final int MAX_IMAGE_BYTES = 512 * 1024;
    private static final int MAX_BODY_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_FRAMES = 24;
    private static final int MAX_CHAT_IMAGES_BYTES = 2 * 1024 * 1024;
    private static final Set<String> CHAT_IMAGE_TYPES = Set.of("image/jpeg","image/png","image/webp","image/gif");

    record VisionImage(String label, String dataUrl) {}
    record ChatImage(String label, byte[] bytes) {}
    record UsageContext(long userId, Long taskId, Long providerId, String providerName, String purpose) {
        static UsageContext snapshot(long user, Long task, JsonNode model, String purpose) {
            long provider = model.path("providerId").asLong(0);
            return new UsageContext(user, task, provider > 0 ? provider : null,
                    model.path("providerName").asText(null), purpose);
        }
    }

    private final ObjectMapper json;
    private final ProviderHttpClient http;
    private final ModelUsage usage;

    OpenAiClient(ObjectMapper json, ProviderHttpClient http) {
        this(json, http, null);
    }

    @Autowired
    OpenAiClient(ObjectMapper json, ProviderHttpClient http, ModelUsage usage) {
        this.json = json;
        this.http = http;
        this.usage = usage;
    }

    JsonNode models(ProviderService.Connection config) {
        return http.request(config, "/models", null).path("data");
    }

    String text(ProviderService.Connection config, String model, String prompt) {
        return text(config, model, prompt, null, null);
    }

    String text(ProviderService.Connection config, String model, String prompt, UsageContext measure, Runnable checkCancelled) {
        return chat(config, model, prompt, measure, checkCancelled, false);
    }

    String chatImages(ProviderService.Connection config, String model, String prompt, List<ChatImage> images,
                      UsageContext measure, Runnable checkCancelled) {
        return chat(config,model,imageContent(prompt,images),measure,checkCancelled,false);
    }

    String structured(ProviderService.Connection config, String model, String prompt, List<ChatImage> images,
                      UsageContext measure, Runnable checkCancelled, boolean jsonMode) {
        return chat(config,model,images.isEmpty() ? prompt : imageContent(prompt,images),measure,checkCancelled,jsonMode);
    }

    private JsonNode imageContent(String prompt, List<ChatImage> images) {
        if (images.size() > 5 || prompt.length() > 160_000) throw invalidVisionInput();
        var content = json.createArrayNode();
        content.addObject().put("type","text").put("text",prompt);
        long total = 0;
        for (var image : images) {
            var bytes = image.bytes();
            if (bytes == null || image.label() == null || image.label().length() > 200) throw invalidVisionInput();
            String type = AgentDocuments.mediaType(bytes);
            total += bytes.length;
            if (!CHAT_IMAGE_TYPES.contains(type) || total > MAX_CHAT_IMAGES_BYTES) throw invalidVisionInput();
            content.addObject().put("type","text").put("text","Attached image: " + image.label());
            String url = "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
            content.addObject().put("type","image_url").putObject("image_url").put("url",url);
        }
        return content;
    }

    String vision(ProviderService.Connection config, String model, String prompt, List<VisionImage> images,
                  UsageContext measure, Runnable checkCancelled) {
        return vision(config,model,prompt,images,measure,checkCancelled,false);
    }

    String vision(ProviderService.Connection config, String model, String prompt, List<VisionImage> images,
                  UsageContext measure, Runnable checkCancelled, boolean jsonMode) {
        return vision(config,model,prompt,images,measure,checkCancelled,jsonMode,MAX_IMAGE_BYTES);
    }

    // A single rasterized document page needs more resolution than each video frame.
    String documentPage(ProviderService.Connection config, String model, String prompt, VisionImage page,
                        UsageContext measure, Runnable checkCancelled, boolean jsonMode) {
        try {
            return vision(config,model,prompt,List.of(page),measure,checkCancelled,jsonMode,3 * 1024 * 1024);
        } catch (ApiException ex) {
            if (!"AI_VISION_INPUT_INVALID".equals(ex.code())) throw ex;
            throw ApiException.badRequest("DOCUMENT_IMAGE_INVALID","请提供不超过 3 MiB 的完整 JPEG 页面。");
        }
    }

    private String vision(ProviderService.Connection config, String model, String prompt, List<VisionImage> images,
                          UsageContext measure, Runnable checkCancelled, boolean jsonMode, int maxImageBytes) {
        if (images.size() > MAX_FRAMES || prompt.length() > 160_000) throw invalidVisionInput();
        var content = json.createArrayNode();
        content.addObject().put("type", "text").put("text", prompt + "\nReply with one valid JSON object and no other text.");
        int imageBytes = 0;
        for (var image : images) {
            String url = image.dataUrl();
            if (url == null || !url.startsWith(JPEG_DATA_URL)
                    || url.length() > JPEG_DATA_URL.length() + (maxImageBytes + 2) / 3 * 4
                    || image.label() == null || image.label().length() > 250) throw invalidVisionInput();
            try {
                byte[] jpeg = Base64.getDecoder().decode(url.substring(JPEG_DATA_URL.length()));
                if (jpeg.length < 4 || jpeg.length > maxImageBytes || (jpeg[0] & 0xff) != 0xff || (jpeg[1] & 0xff) != 0xd8
                        || (maxImageBytes != MAX_IMAGE_BYTES && ((jpeg[2] & 0xff) != 0xff
                        || (jpeg[jpeg.length-2] & 0xff) != 0xff || (jpeg[jpeg.length-1] & 0xff) != 0xd9))) {
                    throw invalidVisionInput();
                }
                imageBytes += jpeg.length;
            } catch (IllegalArgumentException invalid) {
                throw invalidVisionInput();
            }
            if (imageBytes > MAX_BODY_IMAGE_BYTES) throw invalidVisionInput();
            content.addObject().put("type", "text").put("text", image.label());
            content.addObject().put("type", "image_url").putObject("image_url").put("url", url);
        }
        return chat(config, model, content, measure, checkCancelled,jsonMode);
    }

    private String chat(ProviderService.Connection config, String model, Object content, UsageContext measure,
                        Runnable checkCancelled, boolean jsonMode) {
        var body = chatBody(model, content, measure);
        if (jsonMode) body.putObject("response_format").put("type","json_object");
        var response = measured(measure, model, checkCancelled, () -> http.request(config, "/chat/completions",
                new StringEntity(body.toString(), ContentType.APPLICATION_JSON), checkCancelled));
        return chatText(response);
    }

    String streamChat(ProviderService.Connection config, String model, String prompt, List<ChatImage> images,
                      UsageContext measure, Runnable checkCancelled, Consumer<String> delta) {
        var body = chatBody(model, images.isEmpty() ? prompt : imageContent(prompt, images), measure).put("stream", true);
        if ("api.openai.com".equalsIgnoreCase(URI.create(config.baseUrl()).getHost())) {
            body.putObject("stream_options").put("include_usage", true);
        }
        var response = measured(measure, model, checkCancelled, () -> http.chatStream(config,
                new StringEntity(body.toString(), ContentType.APPLICATION_JSON), checkCancelled, delta));
        return chatText(response);
    }

    record GraphReply(String text, int tokens) {}
    GraphReply graph(ProviderService.Connection config,String model,JsonNode step,List<ChatImage> images,
                     UsageContext usage,Runnable cancel,Consumer<String> delta) {
        String prompt=step.path("messages").path(1).path("content").asText();
        var body=chatBody(model,images.isEmpty()?prompt:imageContent(prompt,images),usage);
        ((com.fasterxml.jackson.databind.node.ObjectNode)body.path("messages").path(0))
                .put("content",TutorPolicy.SYSTEM+"\n"+step.path("messages").path(0).path("content").asText());
        body.put("stream",true).put("max_tokens",Math.clamp(step.path("maxOutput").asInt(),64,16000));
        if (step.hasNonNull("temperature")) body.put("temperature",step.path("temperature").asDouble());
        if (step.path("tools").isArray()) {
            body.set("tools",step.path("tools"));
            body.put("stream",false).put("parallel_tool_calls",false);
            var result=measured(usage,model,cancel,()->http.request(config, "/chat/completions",
                    new StringEntity(body.toString(),ContentType.APPLICATION_JSON),cancel));
            var calls=result.path("choices").path(0).path("message").path("tool_calls");
            int tokens=result.path("usage").path("total_tokens").asInt();
            if(calls.isEmpty())return new GraphReply(chatText(result),tokens);
            if(calls.size()!=1)return new GraphReply("{}",tokens);
            var function=calls.path(0).path("function");
            var action=json.createObjectNode().put("tool",function.path("name").asText());
            try {
                action.set("args",json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(function.path("arguments").asText()));
            } catch (java.io.IOException invalid) {return new GraphReply("{}",tokens);}
            return new GraphReply(action.toString(),tokens);
        }
        var response=measured(usage,model,cancel,()->http.chatStream(config,
                new StringEntity(body.toString(), ContentType.APPLICATION_JSON),cancel,delta));
        return new GraphReply(chatText(response),response.path("usage").path("total_tokens").asInt());
    }

    private com.fasterxml.jackson.databind.node.ObjectNode chatBody(String model, Object content, UsageContext usage) {
        if (usage != null && usage.purpose() != null && usage.purpose().startsWith("WORKSPACE_")) {
            return json.valueToTree(Map.of("model",model,"messages",List.of(
                    Map.of("role","system","content",TutorPolicy.SYSTEM), Map.of("role","user","content",content))));
        }
        return json.valueToTree(Map.of("model", model, "messages", List.of(Map.of("role", "user", "content", content))));
    }

    private String chatText(JsonNode response) {
        var choice = response.path("choices").path(0);
        if ("content_filter".equals(choice.path("finish_reason").asText()) || !choice.path("message").path("refusal").asText("").isBlank()) {
            throw remoteError("AI_MODEL_REFUSED","供应商未生成这次请求的回答");
        }
        String result = contentText(choice.path("message").path("content"));
        if (result == null || result.isBlank()) throw remoteError("AI_RESPONSE_INVALID", "供应商未返回预期的文本响应");
        return result;
    }

    static String contentText(JsonNode content) {
        if (content.isTextual()) return content.asText();
        if (!content.isArray()) return null;
        var text = new StringBuilder();
        for (var part : content) {
            if ("text".equals(part.path("type").asText()) && part.path("text").isTextual()) text.append(part.path("text").asText());
        }
        return text.toString();
    }

    JsonNode transcribe(ProviderService.Connection config, String model, String language, Path audio) {
        return transcribe(config, model, language, audio, null, null);
    }

    JsonNode transcribe(ProviderService.Connection config, String model, String language, Path audio,
                        UsageContext measure, Runnable checkCancelled) {
        return measured(measure, model, checkCancelled, () -> http.request(config, "/audio/transcriptions",
                transcription(model, language).addBinaryBody("file", audio.toFile(), ContentType.create("audio/wav"),
                        "audio.wav").build(), checkCancelled));
    }

    void testTranscription(ProviderService.Connection config, String model) {
        testTranscription(config, model, null);
    }

    void testTranscription(ProviderService.Connection config, String model, UsageContext measure) {
        byte[] sample = new byte[44 + 32_000];
        ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(sample.length - 8)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                .putShort((short) 2).putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(32_000);
        JsonNode result = measured(measure, model, null, () -> http.request(config, "/audio/transcriptions",
                transcription(model, "en").addBinaryBody("file", sample, ContentType.create("audio/wav"),
                        "connection-test.wav").build()));
        WhisperAsrAdapter.parse(result, 0, 1000);
    }

    void testVision(ProviderService.Connection config, String model, UsageContext measure) {
        String sample;
        try (var bytes = new ByteArrayOutputStream()) {
            var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                graphics.setColor(java.awt.Color.RED);
                graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            } finally {
                graphics.dispose();
            }
            if (!ImageIO.write(image, "jpeg", bytes)) throw new IOException("JPEG writer unavailable");
            sample = JPEG_DATA_URL + Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("Cannot create vision test image", error);
        }
        String result = vision(config, model, """
                What is the dominant color of the image? Return a JSON object with one key "color".
                Choose the color value in English from red, green, blue, black or white.
                """, List.of(new VisionImage("Test image", sample)), measure, null).strip();
        int newline = result.indexOf('\n');
        if (result.startsWith("```") && result.endsWith("```") && newline > 0) {
            result = result.substring(newline + 1, result.length() - 3).strip();
        }
        try {
            JsonNode decoded = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(result);
            if (decoded != null && "red".equalsIgnoreCase(decoded.path("color").asText().strip())) return;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {}
        throw remoteError("AI_VISION_TEST_FAILED", "模型未能识别测试图片并返回约定的 JSON，请检查模型是否支持图像输入");
    }

    private JsonNode measured(UsageContext measure, String model, Runnable checkCancelled, Supplier<JsonNode> call) {
        if (checkCancelled != null) checkCancelled.run();
        JsonNode response = null;
        try {
            response = call.get();
        } finally {
            if (usage != null) usage.record(measure, model, response);
        }
        if (checkCancelled != null) checkCancelled.run();
        return response;
    }

    private static ApiException invalidVisionInput() {
        return ApiException.badRequest("AI_VISION_INPUT_INVALID", "视频取样图片超出模型请求范围或格式无效");
    }

    private MultipartEntityBuilder transcription(String model, String language) {
        return MultipartEntityBuilder.create().addTextBody("model", model).addTextBody("language", language)
                .addTextBody("response_format", "verbose_json").addTextBody("timestamp_granularities[]", "segment");
    }

    private static ApiException remoteError(String code, String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
