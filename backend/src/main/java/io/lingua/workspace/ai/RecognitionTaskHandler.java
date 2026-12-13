package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class RecognitionTaskHandler implements TaskHandler {
    private final ObjectMapper json;
    private final JdbcClient jdbc;
    private final MediaAccessService media;
    private final SubtitleService subtitles;
    private final RecognitionService recognition;
    private final TestRecognitionEngine test;
    private final WhisperAsrAdapter whisper;
    private final SubtitleTranslation translation;
    private final boolean testEnabled;

    RecognitionTaskHandler(ObjectMapper json, JdbcClient jdbc, MediaAccessService media, SubtitleService subtitles,
                           RecognitionService recognition, TestRecognitionEngine test, WhisperAsrAdapter whisper,
                           SubtitleTranslation translation,
                           @Value("${workspace.ai.test-engine:false}") boolean testEnabled) {
        this.json = json;
        this.jdbc = jdbc;
        this.media = media;
        this.subtitles = subtitles;
        this.recognition = recognition;
        this.test = test;
        this.whisper = whisper;
        this.translation = translation;
        this.testEnabled = testEnabled;
    }

    @Override
    public Set<String> types() { return Set.of(RecognitionService.TYPE); }

    @Override
    public JsonNode handle(TaskExecution execution) throws Exception {
        var task = execution.task();
        String engine = task.input().path("engine").asText();
        boolean local = engine.equals(WhisperAsrAdapter.ENGINE);
        if (!(local && whisper.configured() || engine.equals("TEST") && testEnabled)) {
            throw ApiException.badRequest("RECOGNITION_ENGINE_UNAVAILABLE", "所选识别引擎未配置");
        }
        long track = task.input().path("trackId").asLong();
        var request = json.treeToValue(task.input().path("request"), RecognitionEngine.Request.class);
        long end = task.input().path("endMs").asLong();
        long total = end - request.startMs();
        var context = new RecognitionEngine.Context(Long.toString(task.id()), media.original(task.userId(), task.resourceId()),
                request.startMs(), end, execution::checkCancelled, recognition.config(task.userId(), task.id()));
        if (local) runWhisper(execution, request, context, track, total);
        else runTest(execution, request, context, track, total);
        execution.emit("STAGE_CHANGED", "FINALIZING", 99, total, total, null, json.createObjectNode());
        return json.createObjectNode().put("trackId", Long.toString(track)).put("engine", engine);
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
                execution.atomic(() -> {
                    var segment = subtitles.recordRecognitionSegment(user, track, SubtitleDocument.Segment.recognized(
                            value.id(), value.startMs(), value.endMs(), value.learningText(), value.nativeText(),
                            value.sources(), value.confirmed() ? "final" : "partial", value.revision()));
                    execution.emit("SEGMENT_UPSERT", stage, (int) (processed * 99 / total), processed, total, confirmed,
                            json.valueToTree(segment));
                });
            }
        });
    }

    private void runWhisper(TaskExecution execution, RecognitionEngine.Request request, RecognitionEngine.Context context,
                            long track, long total) throws InterruptedException {
        if (!whisper.model().equals(context.modelSnapshot().path("whisperModel").asText())) {
            throw ApiException.conflict("ASR_MODEL_CHANGED", "部署的 Whisper 模型已变更，请重新发起识别");
        }
        long user = execution.task().userId();
        var checkpoint = execution.checkpoint();
        long position = checkpoint.path("nextAudioMs").asLong(context.startMs());
        int count = checkpoint.path("segmentCount").asInt();
        JsonNode translator = context.modelSnapshot().path("TRANSLATION");
        int asrShare = translator.isMissingNode() ? 98 : 85;
        execution.emit("STAGE_CHANGED", "ASR", (int) ((position - context.startMs()) * asrShare / total),
                position - context.startMs(), total, count, json.createObjectNode());
        while (position < context.endMs()) {
            long next = Math.min(position + 90_000, context.endMs());
            var result = whisper.transcribe(context.authorizedMedia(), position, next, request.learningLanguage(),
                    context.checkCancelled());
            int previousCount = count;
            count += result.size();
            int windowCount = count;
            long processed = next - context.startMs();
            int progress = (int) (processed * asrShare / total);
            execution.atomic(() -> {
                for (int i = 0; i < result.size(); i++) {
                    var row = result.get(i);
                    var value = SubtitleDocument.Segment.recognized(row.id(), row.startMs(), row.endMs(), row.text(),
                            "", List.of(row.source()), "final", 1);
                    publish(execution, user, track, "ASR", progress, row.endMs() - context.startMs(), total,
                            previousCount + i + 1, value);
                }
                execution.checkpoint(json.createObjectNode().put("nextAudioMs", next).put("segmentCount", windowCount));
                execution.emit("PROGRESS", "ASR", progress, processed, total, windowCount, json.createObjectNode());
            });
            position = next;
        }
        if (count == 0) throw ApiException.badRequest("ASR_NO_SPEECH", "未识别到可用语音，请检查音轨或选择其他时段");
        if (!translator.isMissingNode()) translate(execution, user, track, total, count, request, translator);
    }

    private void translate(TaskExecution execution, long user, long track, long total, int count,
                           RecognitionEngine.Request request, JsonNode model) {
        execution.emit("STAGE_CHANGED", "TRANSLATION", 85, total, total, count, json.createObjectNode());
        int pageSize = 12;
        for (int page = 1; (page - 1L) * pageSize < count; page++) {
            execution.checkCancelled();
            var original = subtitles.segments(user, track, null, null, page, pageSize);
            var missing = original.items().stream().filter(row -> row.nativeText().isBlank()).toList();
            if (missing.isEmpty()) continue;
            var translated = translation.translate(user, model, request, missing);
            int progress = 85 + (int) (13L * Math.min(count, page * (long) pageSize) / count);
            execution.atomic(() -> {
                for (int i = 0; i < missing.size(); i++) {
                    var row = missing.get(i);
                    var value = SubtitleDocument.Segment.recognized(row.id(), row.startMs(), row.endMs(), row.learningText(),
                            translated.get(i), row.sources(), "final", row.revision() + 1);
                    publish(execution, user, track, "TRANSLATION", progress, total, total, count, value);
                }
            });
        }
    }

    private void publish(TaskExecution execution, long user, long track, String stage, int progress,
                         long processed, long total, int count, SubtitleDocument.Segment value) {
        var segment = subtitles.recordRecognitionSegment(user, track, value);
        execution.emit("SEGMENT_UPSERT", stage, progress, processed, total, count, json.valueToTree(segment));
    }

    @Override
    public void onSuccess(TaskService.Task task, JsonNode result) {
        subtitles.finishRecognition(task.userId(), task.input().path("trackId").asLong(), true);
    }

    @Override
    public void onFailure(TaskService.Task task, String status) {
        jdbc.sql("""
                UPDATE subtitle_track SET status='PARTIAL',revision=revision+1
                WHERE id=? AND user_id=? AND status='DRAFT'
                """).params(task.input().path("trackId").asLong(), task.userId()).update();
    }
}
