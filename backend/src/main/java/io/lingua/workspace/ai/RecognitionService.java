package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.task.TaskService;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RecognitionService {
    static final String TYPE = "AI_RECOGNITION";
    record Accepted(String taskId, String trackId, String status) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final TaskService tasks;
    private final SubtitleService subtitles;
    private final ProviderService providers;
    private final LibraryService library;
    private final boolean testEnabled;
    private final WhisperAsrAdapter whisper;

    RecognitionService(JdbcClient jdbc, ObjectMapper json, TaskService tasks, SubtitleService subtitles,
                       ProviderService providers, LibraryService library, WhisperAsrAdapter whisper,
                       @Value("${workspace.ai.test-engine:false}") boolean testEnabled) {
        this.jdbc = jdbc;
        this.json = json;
        this.tasks = tasks;
        this.subtitles = subtitles;
        this.providers = providers;
        this.library = library;
        this.testEnabled = testEnabled;
        this.whisper = whisper;
    }

    Map<String, Object> capabilities() {
        return Map.of("testEngineEnabled", testEnabled, "available", testEnabled || whisper.configured(),
                "whisperEnabled", whisper.configured(), "whisperModel", whisper.model(),
                "modes", testEnabled ? List.of("ASR", "OCR", "ASR_OCR")
                        : whisper.configured() ? List.of("ASR") : List.of());
    }

    @Transactional
    public Accepted start(long user, long video, String key, RecognitionEngine.Request raw) {
        var request = normalize(raw);
        JsonNode submitted = decode(json.valueToTree(request).toString());
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        var prior = tasks.findByKey(user, TYPE, key);
        if (prior.isPresent()) {
            var task = prior.get();
            if (task.resourceId() != video || !task.input().path("request").equals(submitted)) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "该幂等键已用于不同请求");
            }
            return accepted(task);
        }
        var media = library.requireVideo(user, video);
        String engine = request.options().getOrDefault("engine", WhisperAsrAdapter.ENGINE);
        boolean local = WhisperAsrAdapter.ENGINE.equals(engine);
        if (!("TEST".equals(engine) && testEnabled || local && whisper.configured())) {
            throw ApiException.badRequest("RECOGNITION_ENGINE_UNAVAILABLE", "所选识别引擎未配置");
        }
        if (local && (request.mode() != RecognitionEngine.Mode.ASR || request.asrModelId() != null
                || request.ocrModelId() != null)) {
            throw ApiException.badRequest("ASR_MODE_UNAVAILABLE", "本地 Whisper 提供音轨识别");
        }
        var active = tasks.active(user, video, TYPE);
        if (active.isPresent()) return accepted(active.get());
        if (!"READY".equals(media.get("mediaStatus")) || !(media.get("durationMs") instanceof Number duration)) {
            throw ApiException.conflict("MEDIA_NOT_READY", "请等待视频处理完成");
        }
        long end = request.endMs() == null ? duration.longValue() : request.endMs();
        if (end > duration.longValue() || end <= request.startMs()) {
            throw ApiException.badRequest("INVALID_RECOGNITION_RANGE", "识别时间范围超出视频时长或无有效区间");
        }
        ObjectNode modelConfig = json.createObjectNode();
        if (local) modelConfig.put("whisperModel", whisper.model());
        ObjectNode credentialRefs = json.createObjectNode();
        for (String purpose : List.of("ASR", "OCR", "TRANSLATION")) {
            String explicit = switch (purpose) {
                case "ASR" -> request.mode() == RecognitionEngine.Mode.OCR ? null : request.asrModelId();
                case "OCR" -> request.mode() == RecognitionEngine.Mode.ASR ? null : request.ocrModelId();
                default -> request.translationModelId();
            };
            if (explicit == null || explicit.isBlank()) continue;
            var model = providers.snapshot(user, ProviderService.numericId(explicit), purpose);
            if (local && !model.protocol().equals("OPENAI_COMPATIBLE")) {
                throw ApiException.badRequest("AI_PROTOCOL_UNAVAILABLE", "字幕翻译需要 OpenAI 兼容文本模型");
            }
            modelConfig.putObject(purpose).put("id", model.id()).put("modelIdentifier", model.modelIdentifier())
                    .put("providerId", model.providerId()).put("apiProtocol", model.protocol())
                    .put("baseUrl", model.baseUrl()).put("providerRevision", model.configVersion())
                    .put("keyVersion", model.keyVersion());
            credentialRefs.putObject(purpose).put("providerId", model.providerId()).put("keyVersion", model.keyVersion());
        }
        String label = local ? "语音识别" : "测试识别";
        ObjectNode input = json.createObjectNode().put("title", label + " · " + media.get("title"))
                .put("engine", engine).put("endMs", end);
        input.set("request", submitted);
        var task = tasks.enqueue(user, video, TYPE, input, key);
        long track = subtitles.createDraft(user, video, task.id(), local ? "Whisper 语音识别" : "AI 识别（测试引擎）",
                request.nativeLanguage(), request.learningLanguage());
        input.put("trackId", Long.toString(track));
        jdbc.sql("UPDATE async_task SET input_json=? WHERE id=? AND user_id=?").params(input.toString(), task.id(), user).update();
        jdbc.sql("""
                INSERT INTO ai_config_snapshot(user_id,task_id,config_version,model_config_json,credential_ref)
                VALUES (?,?,1,?,?)
                """).params(user, task.id(), modelConfig.toString(), credentialRefs.toString()).update();
        return new Accepted(Long.toString(task.id()), Long.toString(track), task.status());
    }

    JsonNode config(long user, long task) {
        return jdbc.sql("SELECT model_config_json FROM ai_config_snapshot WHERE user_id=? AND task_id=?")
                .params(user, task).query(String.class).optional().map(this::decode).orElseThrow(ApiException::notFound);
    }

    private Accepted accepted(TaskService.Task task) {
        return new Accepted(Long.toString(task.id()), task.input().path("trackId").asText(), task.status());
    }

    private RecognitionEngine.Request normalize(RecognitionEngine.Request request) {
        if (request.startMs() < 0 || request.mode() == null
                || (request.outputPolicy() != null && !request.outputPolicy().equals("NEW_TRACK"))
                || (request.options() != null && request.options().keySet().stream().anyMatch(k -> !k.equals("engine")))) {
            throw ApiException.badRequest("INVALID_RECOGNITION_REQUEST", "请检查识别来源、范围及输出选项");
        }
        Map<String, String> options = request.options() == null ? Map.of() : request.options();
        return new RecognitionEngine.Request(language(request.nativeLanguage(), "zh-CN"),
                language(request.learningLanguage(), "en"), request.mode(), request.asrModelId(), request.ocrModelId(),
                request.translationModelId(), request.startMs(), request.endMs(), "NEW_TRACK", options);
    }

    private String language(String tag, String fallback) {
        if (tag == null) return fallback;
        try {
            var result = new Locale.Builder().setLanguageTag(tag).build();
            if (tag.length() <= 35 && !result.getLanguage().isBlank()) return result.toLanguageTag();
        } catch (IllformedLocaleException ignored) {}
        throw ApiException.badRequest("INVALID_LANGUAGE", "语言须使用 BCP 47 标签");
    }

    private JsonNode decode(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Stored recognition snapshot is invalid"); }
    }
}
