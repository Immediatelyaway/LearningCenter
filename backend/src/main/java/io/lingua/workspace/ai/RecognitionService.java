package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.task.TaskService;
import java.util.ArrayList;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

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
    private final MyMemoryTranslationClient freeTranslation;
    private final WhisperAsrAdapter whisper;
    private final RecognitionAudio recognitionAudio;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LinkedRecognitionMedia linkedMedia;

    java.nio.file.Path linkedSource(long user, long video) {
        var record = library.requireVideo(user,video);
        if (linkedMedia == null || record.get("localFileKey") == null) {
            throw ApiException.badRequest("LOCAL_MEDIA_REQUIRED","请重新关联视频。");
        }
        return linkedMedia.require(user, record.get("localFileKey").toString(), ((Number)record.get("sizeBytes")).longValue());
    }

    RecognitionService(JdbcClient jdbc, ObjectMapper json, TaskService tasks, SubtitleService subtitles,
                       ProviderService providers, LibraryService library, WhisperAsrAdapter whisper,
                       MyMemoryTranslationClient freeTranslation, RecognitionAudio recognitionAudio,
                       @Value("${workspace.ai.test-engine:false}") boolean testEnabled) {
        this.jdbc = jdbc;
        this.json = json;
        this.tasks = tasks;
        this.subtitles = subtitles;
        this.providers = providers;
        this.library = library;
        this.testEnabled = testEnabled;
        this.whisper = whisper;
        this.recognitionAudio = recognitionAudio;
        this.freeTranslation = freeTranslation;
    }

    Map<String, Object> capabilities(long user) {
        var modes = new ArrayList<String>();
        boolean providerAsr = providers.hasAsrModel(user);
        if (testEnabled || whisper.configured() || providerAsr) modes.add("ASR");
        modes.add("ASR_OCR");
        return Map.ofEntries(
                Map.entry("testEngineEnabled", testEnabled), Map.entry("available", !modes.isEmpty()),
                Map.entry("whisperEnabled", whisper.configured()), Map.entry("whisperModel", whisper.model()),
                Map.entry("providerAsrEnabled", providerAsr), Map.entry("modes", modes),
                Map.entry("freeTranslationEnabled", freeTranslation.enabled()),
                Map.entry("audioExcerptEnabled", true), Map.entry("agentEnabled", true), Map.entry("agentModelConfigured", providers.hasAgentModel(user)),
                Map.entry("localOllamaUrl", providers.localOllamaUrl()));
    }

    @Transactional
    public Accepted start(long user, long video, String key, RecognitionEngine.Request raw) {
        return start(user, video, key, raw, null);
    }

    @Transactional
    public Accepted startWithAudio(long user, long video, String key, RecognitionEngine.Request raw, MultipartFile audio) {
        return start(user, video, key, raw, audio);
    }

    private Accepted start(long user, long video, String key, RecognitionEngine.Request raw, MultipartFile audio) {
        boolean excerpt = audio != null;
        var request = normalize(raw);
        JsonNode submitted = decode(json.valueToTree(request).toString());
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        var prior = tasks.findByKey(user, TYPE, key);
        if (prior.isPresent()) {
            var task = prior.get();
            if (task.resourceId() != video || task.input().path("audioExcerpt").asBoolean() != excerpt
                    || !task.input().path("request").equals(submitted)) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "该幂等键已用于不同请求");
            }
            return accepted(task);
        }
        var media = library.requireVideo(user, video);
        boolean linked = media.get("localFileKey") != null;
        boolean online = !linked && media.get("online") != null;
        int trimMs = 0;
        if (request.options().containsKey("clipTrimMs")) {
            String trim = request.options().get("clipTrimMs");
            if (media.get("online")==null || !excerpt || !trim.matches("[0-9]{1,7}") || (trimMs = Integer.parseInt(trim)) >= 3_600_000)
                throw ApiException.badRequest("INVALID_RECOGNITION_RANGE", "请检查音频开头的跳过时长");
        }
        if (online && !excerpt) {
            throw ApiException.badRequest("ONLINE_SOURCE_REQUIRED","请在视频详情中选择「在线识别」并授权分享标签页音频，或直接导入字幕。");
        }
        boolean direct = linked && !excerpt && linkedMedia != null
                && (WhisperAsrAdapter.ENGINE.equals(request.options().get("engine"))
                || "VIDEO".equals(media.get("mediaKind")) && AgentRecognitionEngine.ENGINE.equals(request.options().get("engine")));
        if (direct) linkedSource(user, video);
        if (linked && !excerpt && !direct) {
            throw ApiException.badRequest("LOCAL_MEDIA_RECOGNITION","请用桌面版提供所选时段的音轨。");
        }
        if (excerpt && !linked && !online) {
            throw ApiException.badRequest("LOCAL_MEDIA_REQUIRED","音频片段只用于本地链接或在线视频。");
        }
        boolean audioOnly = excerpt || "AUDIO".equals(media.get("mediaKind"));
        String engine = request.options().getOrDefault("engine", WhisperAsrAdapter.ENGINE);
        boolean localSpeech = WhisperAsrAdapter.ENGINE.equals(engine);
        boolean remoteSpeech = WhisperAsrAdapter.PROVIDER_ENGINE.equals(engine);
        boolean agent = AgentRecognitionEngine.ENGINE.equals(engine);
        if (excerpt && (!(localSpeech || remoteSpeech || agent) || request.mode() != RecognitionEngine.Mode.ASR)) {
            throw ApiException.badRequest("RECOGNITION_MODE_UNAVAILABLE","音频片段适用于语音识别。");
        }
        boolean localCaptions = request.options().containsKey("localCaptionProfile");
        if (localCaptions && (!direct || !localSpeech || audioOnly)) {
            throw ApiException.badRequest("INVALID_AGENT_OPTIONS", "本地画面校对仅适用于桌面关联视频");
        }
        boolean textOnly = request.options().containsKey("agentTextOnly");
        if (textOnly && (!direct || !agent || audioOnly || !"true".equals(request.options().get("agentTextOnly")))) {
            throw ApiException.badRequest("INVALID_AGENT_OPTIONS", "请检查本地文字校对设置");
        }
        boolean agentRemoteSpeech = agent && audioOnly && request.asrModelId() != null && !request.asrModelId().isBlank();
        boolean conventional = localSpeech || remoteSpeech;
        boolean real = conventional || agent;
        String agentModel = request.options().get("agentModelId");
        boolean agentTranslate = Boolean.parseBoolean(request.options().get("agentTranslate"));
        String proofreadModel = request.options().get("proofreadModelId");
        String asrModel = remoteSpeech && (request.asrModelId() == null || request.asrModelId().isBlank())
                ? providers.bindings(user).get("ASR") : request.asrModelId();
        if (!(agent || "TEST".equals(engine) && testEnabled || localSpeech && whisper.configured() || remoteSpeech)) {
            throw ApiException.badRequest("RECOGNITION_ENGINE_UNAVAILABLE", "所选识别引擎未配置");
        }
        if (request.mode() == RecognitionEngine.Mode.OCR || request.ocrModelId() != null) {
            throw ApiException.badRequest("RECOGNITION_MODE_UNAVAILABLE", "请选择智能体或语音识别");
        }
        if (conventional && (request.mode() != RecognitionEngine.Mode.ASR
                || !remoteSpeech && request.asrModelId() != null)
                || proofreadModel != null && !(localSpeech || remoteSpeech)) {
            throw ApiException.badRequest("RECOGNITION_MODE_UNAVAILABLE", "所选引擎不支持此识别方式");
        }
        var strength = agent ? AgentRecognitionEngine.profile(request.options().get("agentStrength")) : null;
        if (agent) {
            if (strength == AgentRecognitionEngine.Profile.ULTRA && !whisper.configured()) {
                throw ApiException.badRequest("WHISPER_REQUIRED","极高档需要启用 Whisper 复核。");
            }
            if (textOnly || strength == AgentRecognitionEngine.Profile.FAST && whisper.configured()) audioOnly = true;
            if (audioOnly && !whisper.configured() && !agentRemoteSpeech) {
                throw ApiException.badRequest("RECOGNITION_ENGINE_UNAVAILABLE", "请启用本地 Whisper 或选择带时间戳的语音模型");
            }
            boolean supportedMode = request.mode() == RecognitionEngine.Mode.ASR_OCR
                    || audioOnly && request.mode() == RecognitionEngine.Mode.ASR;
            if (!supportedMode || request.asrModelId() != null && !agentRemoteSpeech
                    || request.translationModelId() != null
                    || request.options().containsKey("translationSource")) {
                throw ApiException.badRequest("RECOGNITION_MODE_UNAVAILABLE", audioOnly ? "音频智能体仅使用语音转写和文本模型" : "智能体由基座模型负责画面识别和翻译");
            }
            if (agentModel == null || agentModel.isBlank()) {
                throw ApiException.badRequest("AGENT_MODEL_REQUIRED", audioOnly ? "请选择支持文本生成的基座模型" : "请选择支持文本和图片输入的基座模型");
            }
            if (agentTranslate && (raw.nativeLanguage() == null || request.nativeLanguage().equalsIgnoreCase(request.learningLanguage()))) {
                throw ApiException.badRequest("INVALID_TRANSLATION_TARGET", "请选择与识别语言不同的翻译目标语言");
            }
        }
        if (remoteSpeech && (asrModel == null || asrModel.isBlank())) {
            throw ApiException.badRequest("ASR_MODEL_REQUIRED", "请在 AI 供应商中选择带时间戳的语音模型");
        }
        var active = tasks.active(user, video, TYPE);
        // Only the same idempotency key above can acknowledge an already submitted recording.
        if (excerpt && active.isPresent())
            throw ApiException.conflict("RECOGNITION_BUSY", "该视频已有识别任务。本次音频尚未提交，请保留窗口，等待原任务结束后再试。");
        if (active.isPresent()) return accepted(active.get());
        long duration = media.get("durationMs") instanceof Number value ? value.longValue() : 0;
        if (!"READY".equals(media.get("mediaStatus")) || (duration <= 0 && !excerpt && !direct)) {
            throw ApiException.conflict("MEDIA_NOT_READY", "请等待媒体处理完成");
        }
        long end = request.endMs() == null ? duration : request.endMs();
        if ((duration > 0 && end > duration) || end <= request.startMs()) {
            throw ApiException.badRequest("INVALID_RECOGNITION_RANGE", "识别时间范围超出媒体时长或无有效区间");
        }
        if (excerpt && (request.endMs() == null || end - request.startMs() > 3_600_000 - trimMs
                || online && (end > 604_800_000 || end - request.startMs() < 1000))) {
            throw ApiException.badRequest("INVALID_RECOGNITION_RANGE","请指定有效时段，单次最多 60 分钟。");
        }
        ObjectNode modelConfig = json.createObjectNode();
        boolean requestedFree = MyMemoryTranslationClient.PROTOCOL.equals(request.options().get("translationSource"));
        if (requestedFree) {
            freeTranslation.requireEnabled();
            if (!real || raw.nativeLanguage() == null || request.nativeLanguage().equalsIgnoreCase(request.learningLanguage())) {
                throw ApiException.badRequest("INVALID_TRANSLATION_TARGET", "请选择与识别语言不同的翻译目标语言");
            }
            modelConfig.putObject("TRANSLATION").put("apiProtocol", MyMemoryTranslationClient.PROTOCOL);
        }
        if (localSpeech || agent && !agentRemoteSpeech && whisper.configured()) modelConfig.put("whisperModel", whisper.model());
        if (localCaptions) {
            modelConfig.put("localCaptionProfile",AgentRecognitionEngine.profile(request.options().get("localCaptionProfile")).name());
        }
        if (agent) {
            if (strength == AgentRecognitionEngine.Profile.ULTRA) modelConfig.put("verificationWhisper", whisper.model());
            var settings = modelConfig.putObject("agent").put("strength", strength.name()).put("translate", agentTranslate)
                    .put("audioOnly", audioOnly);
            if (textOnly) settings.put("localScreen",true);
            if (excerpt) settings.put("excerptOffsetMs", request.startMs() - trimMs);
            if (agentRemoteSpeech && whisper.configured()) settings.put("fallbackWhisperModel", whisper.model());
        }
        ObjectNode credentialRefs = json.createObjectNode();
        for (String purpose : List.of("ASR", "TRANSLATION", "ASSISTANT", "AGENT")) {
            String explicit = switch (purpose) {
                case "ASR" -> asrModel;
                case "ASSISTANT" -> proofreadModel;
                case "AGENT" -> agent ? agentModel : null;
                default -> request.translationModelId();
            };
            if (explicit == null || explicit.isBlank()) continue;
            String capability = audioOnly && "AGENT".equals(purpose) ? "ASSISTANT" : purpose;
            var model = providers.snapshot(user, ProviderService.numericId(explicit), capability);
            if (real && !ProviderService.supportsSubtitleProtocol(model.protocol(), purpose)) {
                throw ApiException.badRequest("AI_PROTOCOL_UNAVAILABLE", "所选供应商协议不支持此字幕任务");
            }
            if ("TRANSLATION".equals(purpose) && LibreTranslateClient.PROTOCOL.equals(model.protocol())
                    && LibreTranslateClient.language(request.learningLanguage()).equals(LibreTranslateClient.language(request.nativeLanguage()))) {
                throw ApiException.badRequest("INVALID_TRANSLATION_TARGET", "请选择与识别语言不同的翻译目标语言");
            }
            modelConfig.putObject(purpose).put("id", model.id()).put("modelIdentifier", model.modelIdentifier())
                    .put("providerId", model.providerId()).put("providerName", model.providerName()).put("apiProtocol", model.protocol())
                    .put("baseUrl", model.baseUrl()).put("providerRevision", model.configVersion())
                    .put("keyVersion", model.keyVersion());
            credentialRefs.putObject(purpose).put("providerId", model.providerId()).put("keyVersion", model.keyVersion());
        }
        String label = agent ? "智能体识别" : !real ? "测试识别" : proofreadModel != null ? "智能校对"
                : remoteSpeech ? "供应商语音识别" : "语音识别";
        ObjectNode input = json.createObjectNode().put("title", label + " · " + media.get("title"))
                .put("engine", engine).put("endMs", end).put("segmentNamespace", true)
                .put("mediaKind", "AUDIO".equals(media.get("mediaKind")) ? "AUDIO" : "VIDEO");
        if (direct) input.put("linkedVideo",true);
        if (excerpt) input.put("audioExcerpt", true);
        input.set("request", submitted);
        var task = tasks.enqueue(user, video, TYPE, input, key);
        long track = subtitles.prepareRecognition(user, video, task.id(), label,
                request.nativeLanguage(), request.learningLanguage(),
                request.options().get("replaceTrackId"), request.options().get("replaceRevision"), request.options().get("replaceDraftTaskId"));
        if (excerpt) recognitionAudio.save(task.id(), audio);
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
                || (request.options() != null && request.options().keySet().stream().anyMatch(k -> !List.of("engine", "proofreadModelId", "replaceDraftTaskId", "replaceTrackId", "replaceRevision", "translationSource", "agentModelId", "agentStrength", "agentTranslate", "localCaptionProfile", "agentTextOnly", "clipTrimMs").contains(k) || request.options().get(k) == null))) {
            throw ApiException.badRequest("INVALID_RECOGNITION_REQUEST", "请检查识别来源、范围及输出选项");
        }
        Map<String, String> options = request.options() == null ? Map.of() : request.options();
        if (options.containsKey("translationSource") && (!MyMemoryTranslationClient.PROTOCOL.equals(options.get("translationSource"))
                || request.translationModelId() != null && !request.translationModelId().isBlank())) {
            throw ApiException.badRequest("INVALID_TRANSLATION_SOURCE", "免费翻译与已配置的翻译模型只能选择一个");
        }
        boolean agent = AgentRecognitionEngine.ENGINE.equals(options.get("engine"));
        if (!agent && options.keySet().stream().anyMatch(key -> key.startsWith("agent"))
                || options.containsKey("agentTranslate") && !List.of("true", "false").contains(options.get("agentTranslate"))) {
            throw ApiException.badRequest("INVALID_AGENT_OPTIONS", "请检查智能体识别设置");
        }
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
