package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.media.MediaAccessService;
import io.lingua.workspace.subtitle.SubtitleDocument;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.task.TaskExecution;
import io.lingua.workspace.task.TaskHandler;
import io.lingua.workspace.task.TaskService;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RecognitionTaskHandler implements TaskHandler {
    private final ObjectMapper json;
    private final MediaAccessService media;
    private final SubtitleService subtitles;
    private final RecognitionService recognition;
    private final RecognitionAudio recognitionAudio;
    private final TestRecognitionEngine test;
    private final WhisperAsrAdapter whisper;
    private final TesseractSubtitleAdapter ocr;
    private final SubtitleTranslation translation;
    private final ProviderService providers;
    private final boolean testEnabled;
    private final AgentRecognitionEngine agent;

    RecognitionTaskHandler(ObjectMapper json, MediaAccessService media, SubtitleService subtitles,
                           RecognitionService recognition, RecognitionAudio recognitionAudio, TestRecognitionEngine test, WhisperAsrAdapter whisper,
                           TesseractSubtitleAdapter ocr, SubtitleTranslation translation, ProviderService providers, AgentRecognitionEngine agent,
                           @Value("${workspace.ai.test-engine:false}") boolean testEnabled) {
        this.json = json;
        this.media = media;
        this.subtitles = subtitles;
        this.recognition = recognition;
        this.recognitionAudio = recognitionAudio;
        this.test = test;
        this.whisper = whisper;
        this.ocr = ocr;
        this.translation = translation;
        this.providers = providers;
        this.testEnabled = testEnabled;
        this.agent = agent;
    }

    @Override
    public Set<String> types() { return Set.of(RecognitionService.TYPE); }

    @Override
    public JsonNode handle(TaskExecution execution) throws Exception {
        var task = execution.task();
        String engine = task.input().path("engine").asText();
        boolean speech = engine.equals(WhisperAsrAdapter.ENGINE);
        boolean picture = engine.equals(TesseractSubtitleAdapter.ENGINE);
        boolean remote = engine.equals(WhisperAsrAdapter.PROVIDER_ENGINE);
        boolean intelligent = engine.equals(AgentRecognitionEngine.ENGINE);
        if (!(intelligent || remote || speech && whisper.configured() || picture && ocr.configured() || engine.equals("TEST") && testEnabled)) {
            throw ApiException.badRequest("RECOGNITION_ENGINE_UNAVAILABLE", "所选识别引擎未配置");
        }
        long track = task.input().path("trackId").asLong();
        var request = json.treeToValue(task.input().path("request"), RecognitionEngine.Request.class);
        long end = task.input().path("endMs").asLong();
        long total = end - request.startMs();
        boolean excerpt = task.input().path("audioExcerpt").asBoolean();
        var source = excerpt ? recognitionAudio.require(task.id())
                : task.input().path("linkedVideo").asBoolean() ? recognition.linkedSource(task.userId(), task.resourceId())
                : media.original(task.userId(), task.resourceId());
        var context = new RecognitionEngine.Context(Long.toString(task.id()), source,
                request.startMs(), end, execution::checkCancelled, recognition.config(task.userId(), task.id()));
        if (intelligent) runAgent(execution, request, context, track, total);
        else if (speech || picture || remote) runRecognition(execution, request, context, track, total, picture, remote, excerpt ? request.startMs() : null);
        else runTest(execution, request, context, track, total);
        execution.emit("STAGE_CHANGED", "FINALIZING", 99, total, total, null, json.createObjectNode());
        return json.createObjectNode().put("trackId", Long.toString(track)).put("engine", engine);
    }

    private void runAgent(TaskExecution execution, RecognitionEngine.Request request, RecognitionEngine.Context context,
                          long track, long total) throws InterruptedException {
        var task = execution.task();
        var model = context.modelSnapshot().path("AGENT");
        var config = context.modelSnapshot().path("agent");
        var profile = AgentRecognitionEngine.profile(config.path("strength").asText("BALANCED"));
        boolean audioOnly = config.path("audioOnly").asBoolean();
        var checkpoint = execution.checkpoint();
        String fallback = config.path("fallbackWhisperModel").asText("");
        RecognitionEngine.Context speechContext = checkpoint.path("localSpeech").asBoolean()
                ? localSpeech(context, fallback) : context;
        long position = checkpoint.path("nextAgentMs").asLong(context.startMs());
        int count = checkpoint.path("segmentCount").asInt();
        while (position < context.endMs()) {
            execution.checkCancelled();
            long next = Math.min(position + profile.windowMs(audioOnly), context.endMs());
            var connection = providers.subtitleConnection(task.userId(), model, audioOnly ? "ASSISTANT" : "AGENT");
            long complete = position - context.startMs();
            int prior = count;
            List<SubtitleDocument.Segment> rows;
            try {
                rows = agent.recognizeWindow(request, speechContext, position, next, profile, connection,
                    model.path("modelIdentifier").asText(), config.path("translate").asBoolean(), task.userId(), task.id(), stage -> {
                        int progress = (int) (complete * 98 / total);
                        var trace = json.createObjectNode().put("startMs", context.startMs() + complete)
                                .put("endMs", next).put("strength", profile.name());
                        if (!"AGENT_EVIDENCE".equals(stage)) trace.put("model", model.path("modelIdentifier").asText());
                        if ("TRANSLATION".equals(stage)) trace.put("targetLanguage", request.nativeLanguage());
                        execution.emit("STAGE_CHANGED", stage, progress, complete, total, prior, trace);
                    });
            } catch (ApiException failure) {
                // Only a missing transcription route permits local recovery. Never change the chat model.
                if (!"ASR_ENDPOINT_UNAVAILABLE".equals(failure.code()) || !audioOnly || speechContext != context
                        || fallback.isBlank() || !context.modelSnapshot().path("ASR").isObject()) throw failure;
                execution.checkCancelled();
                speechContext = localSpeech(context, fallback);
                execution.emit("STAGE_CHANGED", "ASR_LOCAL_FALLBACK", (int) (complete * 98 / total), complete,
                        total, prior, json.createObjectNode().put("model", fallback).put("startMs", position));
                continue; // Repeat this uncommitted window at the same absolute offset, then stay local.
            }
            boolean localFallback = speechContext != context;
            count += rows.size();
            int confirmed = count;
            long processed = next - context.startMs();
            int progress = (int) (processed * 98 / total);
            execution.atomic(() -> {
                int written = prior;
                for (var row : rows) {
                    var withTaskKey = new SubtitleDocument.Segment(taskSegmentId(execution, row.id()), row.startMs(), row.endMs(),
                            row.learningText(), row.nativeText(), row.sources(), row.speaker(), row.confidence(),
                            row.status(), row.revision(), row.wordTimings(), row.evidenceRefs(), row.metadata(), null);
                    publish(execution, task.userId(), track, "AGENT_RECOGNITION", progress, processed, total, ++written, withTaskKey);
                }
                execution.checkpoint(json.createObjectNode().put("nextAgentMs", next).put("segmentCount", confirmed)
                        .put("localSpeech", localFallback));
                execution.emit("PROGRESS", "AGENT_RECOGNITION", progress, processed, total, confirmed, json.createObjectNode());
            });
            position = next;
        }
        if (count == 0) throw ApiException.badRequest("AGENT_NO_SUBTITLES", "选定范围内未识别到有依据的字幕或对白");
    }

    private RecognitionEngine.Context localSpeech(RecognitionEngine.Context source, String model) {
        if (model.isBlank() || !whisper.configured() || !model.equals(whisper.model())) {
            throw ApiException.conflict("ASR_MODEL_CHANGED", "本地 Whisper 配置已变更，请重新发起识别");
        }
        ObjectNode snapshot = source.modelSnapshot().deepCopy();
        snapshot.remove("ASR");
        snapshot.put("whisperModel", model);
        return new RecognitionEngine.Context(source.taskId(), source.authorizedMedia(), source.startMs(), source.endMs(),
                source.checkCancelled(), snapshot);
    }

    private void runTest(TaskExecution execution, RecognitionEngine.Request request, RecognitionEngine.Context context,
                         long track, long total) throws Exception {
        long user = execution.task().userId();
        execution.emit("STAGE_CHANGED", "PREPARING", 0, 0L, total, 0, json.createObjectNode());
        test.recognize(request, context, new RecognitionEngine.Sink() {
            private String stage = "PREPARING";

            @Override
            public void stage(String value) {
                stage = value;
                execution.emit("STAGE_CHANGED", stage, null, null, total, null, json.createObjectNode());
            }

            @Override
            public void segment(RecognitionEngine.Segment value, long processed, int confirmed) {
                String original = SpeechText.dialogue(value.learningText());
                if (original.isEmpty()) return;
                String translation = SpeechText.dialogue(value.nativeText());
                execution.atomic(() -> {
                    var segment = subtitles.recordRecognitionSegment(user, track, execution.task().id(), SubtitleDocument.Segment.recognized(
                            taskSegmentId(execution, value.id()), value.startMs(), value.endMs(), original, translation,
                            value.sources(), value.confirmed() ? "final" : "partial", value.revision()));
                    execution.emit("SEGMENT_UPSERT", stage, (int) (processed * 99 / total), processed, total, confirmed,
                            json.valueToTree(segment));
                });
            }
        });
    }

    private void runRecognition(TaskExecution execution, RecognitionEngine.Request request, RecognitionEngine.Context context,
                                long track, long total, boolean picture, boolean remote, Long excerptOffset) throws InterruptedException {
        if (!picture && !remote && !whisper.model().equals(context.modelSnapshot().path("whisperModel").asText())) {
            throw ApiException.conflict("ASR_MODEL_CHANGED", "部署的 Whisper 模型已变更，请重新发起识别");
        }
        long user = execution.task().userId();
        var checkpoint = execution.checkpoint();
        long position = checkpoint.path("nextAudioMs").asLong(context.startMs());
        int count = checkpoint.path("segmentCount").asInt();
        JsonNode translator = context.modelSnapshot().path("TRANSLATION");
        JsonNode proofreader = context.modelSnapshot().path("ASSISTANT");
        JsonNode audioModel = context.modelSnapshot().path("ASR");
        JsonNode ocrModel = context.modelSnapshot().path("tesseract");
        var scan = picture ? TesseractSubtitleAdapter.Scan.parse(ocrModel.path("region").asText("BOTTOM"),
                ocrModel.path("fps").asText("2")) : null;
        if (picture && ocrModel.has("language") && !ocrModel.path("language").asText().equals(ocr.language(request.learningLanguage()))) {
            throw ApiException.conflict("OCR_MODEL_CHANGED", "已部署的 OCR 语言包发生变化，请重新发起识别");
        }
        int textStages = (translator.isMissingNode() ? 0 : 1) + (proofreader.isMissingNode() ? 0 : 1);
        int scanShare = 98 - textStages * 13;
        String stage = picture ? "OCR" : "ASR";
        execution.emit("STAGE_CHANGED", stage, (int) ((position - context.startMs()) * scanShare / total),
                position - context.startMs(), total, count, json.createObjectNode());
        while (position < context.endMs()) {
            long next = Math.min(position + (picture ? 30_000 : 90_000), context.endMs());
            List<RecognitionEngine.RawSegment> result;
            if (picture) {
                result = ocr.recognize(context.authorizedMedia(), position, next, request.learningLanguage(),
                        scan, context.checkCancelled());
            } else if (remote) {
                var connection = providers.subtitleConnection(user, audioModel, "ASR");
                result = whisper.transcribeProvider(context.authorizedMedia(), position, next, request.learningLanguage(),
                        context.checkCancelled(), connection, audioModel.path("modelIdentifier").asText(),
                        OpenAiClient.UsageContext.snapshot(user, execution.task().id(), audioModel, "ASR"), excerptOffset);
            } else {
                result = whisper.transcribe(context.authorizedMedia(), position, next, request.learningLanguage(),
                        context.checkCancelled(), excerptOffset);
            }
            int previousCount = count;
            count += result.size();
            int windowCount = count;
            long processed = next - context.startMs();
            int progress = (int) (processed * scanShare / total);
            execution.atomic(() -> {
                for (int i = 0; i < result.size(); i++) {
                    var row = result.get(i);
                    var value = SubtitleDocument.Segment.recognized(taskSegmentId(execution, row.id()), row.startMs(), row.endMs(), row.text(),
                            "", List.of(row.source()), "final", 1);
                    publish(execution, user, track, stage, progress, row.endMs() - context.startMs(), total,
                            previousCount + i + 1, value);
                }
                execution.checkpoint(json.createObjectNode().put("nextAudioMs", next).put("segmentCount", windowCount));
                execution.emit("PROGRESS", stage, progress, processed, total, windowCount, json.createObjectNode());
            });
            position = next;
        }
        if (count == 0) {
            throw picture ? ApiException.badRequest("OCR_NO_TEXT", "所选画面区域未识别到可用字幕，请尝试其他区域或时段")
                    : ApiException.badRequest("ASR_NO_SPEECH", "未识别到可用语音，请检查音轨或选择其他时段");
        }
        if (!proofreader.isMissingNode()) processText(execution, user, track, total, count,
                request, proofreader, scanShare, true);
        if (!translator.isMissingNode()) processText(execution, user, track, total, count,
                request, translator, 85, false);
    }

    private void processText(TaskExecution execution, long user, long track, long total, int count,
                             RecognitionEngine.Request request, JsonNode model, int start, boolean proofread) {
        String stage = proofread ? "CORRECTION" : "TRANSLATION";
        execution.emit("STAGE_CHANGED", stage, start, total, total, count, json.createObjectNode());
        int pageSize = MyMemoryTranslationClient.PROTOCOL.equals(model.path("apiProtocol").asText()) ? 1 : 12;
        for (int page = 1; (page - 1L) * pageSize < count; page++) {
            execution.checkCancelled();
            var original = subtitles.generatedSegments(user, track, execution.task().id(), page, pageSize);
            var missing = original.stream().filter(row -> proofread ? row.revision() == 1 : row.nativeText().isBlank()).toList();
            if (missing.isEmpty()) continue;
            var processed = proofread ? translation.proofread(user, execution.task().id(), model, request, missing, execution::checkCancelled)
                    : translation.translate(user, execution.task().id(), model, request, missing, execution::checkCancelled);
            int progress = start + (int) (13L * Math.min(count, page * (long) pageSize) / count);
            execution.atomic(() -> {
                for (int i = 0; i < missing.size(); i++) {
                    var row = missing.get(i);
                    String spoken = SpeechText.dialogue(processed.get(i));
                    var value = SubtitleDocument.Segment.recognized(row.id(), row.startMs(), row.endMs(),
                            proofread && !spoken.isEmpty() ? spoken : row.learningText(), proofread ? row.nativeText() : spoken,
                            row.sources(), "final", row.revision() + 1);
                    publish(execution, user, track, stage, progress, total, total, count, value);
                }
            });
        }
    }

    private void publish(TaskExecution execution, long user, long track, String stage, int progress,
                         long processed, long total, int count, SubtitleDocument.Segment value) {
        var segment = subtitles.recordRecognitionSegment(user, track, execution.task().id(), value);
        execution.emit("SEGMENT_UPSERT", stage, progress, processed, total, count, json.valueToTree(segment));
    }

    private String taskSegmentId(TaskExecution execution, String localId) {
        // Historical attempts use the original keys when resuming a stored checkpoint.
        return execution.task().input().path("segmentNamespace").asBoolean() ? "task-" + execution.task().id() + "-" + localId : localId;
    }

    @Override
    public void onSuccess(TaskService.Task task, JsonNode result) {
        subtitles.finishRecognition(task.userId(), task.input().path("trackId").asLong(), task.id());
        if (task.input().path("audioExcerpt").asBoolean()) recognitionAudio.discard(task.id());
    }

    @Override
    public void onFailure(TaskService.Task task, String status) {
        subtitles.failRecognition(task.userId(), task.input().path("trackId").asLong(), task.id());
        if (task.input().path("audioExcerpt").asBoolean()) recognitionAudio.discard(task.id());
    }
}
