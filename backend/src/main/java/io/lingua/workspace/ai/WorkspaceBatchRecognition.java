package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.media.MediaAccessService;
import io.lingua.workspace.task.TaskExecution;
import io.lingua.workspace.task.TaskService;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WorkspaceBatchRecognition {
    static final int LIMIT = 100;

    private static final String SUBTREE = """
            WITH RECURSIVE scope(id) AS (
                SELECT id FROM library_folder WHERE user_id=:user AND id=:folder AND deleted_at IS NULL
                UNION ALL
                SELECT f.id FROM library_folder f JOIN scope s ON f.parent_id=s.id
                 WHERE f.user_id=:user AND f.deleted_at IS NULL
            )
            """;
    private static final String ELIGIBILITY = """
            CASE
              WHEN EXISTS (SELECT 1 FROM async_task a WHERE a.user_id=v.user_id AND a.resource_id=v.id
                            AND a.type='AI_RECOGNITION' AND a.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED'))
                THEN 'ACTIVE'
              WHEN EXISTS (SELECT 1 FROM subtitle_track t WHERE t.user_id=v.user_id AND t.video_id=v.id AND t.status<>'ARCHIVED'
                            AND (t.status='PARTIAL' OR EXISTS (SELECT 1 FROM subtitle_segment s WHERE s.track_id=t.id)))
                THEN 'HAS_SUBTITLES'
              WHEN v.local_file_key IS NOT NULL THEN 'LOCAL_LINK'
              WHEN v.media_status<>'READY' OR COALESCE(v.duration_ms,0)<=0 THEN 'MEDIA_NOT_READY'
              ELSE 'ELIGIBLE'
            END
            """;
    private static final String SCOPED_VIDEOS = """
            FROM video v JOIN scope s ON v.folder_id=s.id
            WHERE v.user_id=:user AND v.deleted_at IS NULL
            """;

    private enum Eligibility {
        ELIGIBLE("可以提交"), ACTIVE("已有识别任务在排队或运行"),
        HAS_SUBTITLES("已有字幕、部分结果或草稿"), MEDIA_NOT_READY("视频尚未处理完成"),
        LOCAL_LINK("本地链接请在桌面版的资源详情页识别"), OUT_OF_SCOPE("视频不可用，或已移出已确认的目录");

        final String label;
        Eligibility(String label) { this.label = label; }
    }

    record Outcome(String text, ObjectNode details) {}
    private record Video(long id, String title, String coverUrl, long durationMs) {}
    private record Started(RecognitionService.Accepted accepted, Eligibility skipped) {}

    private final JdbcClient db;
    private final ObjectMapper json;
    private final LibraryService library;
    private final ProviderService providers;
    private final RecognitionService recognition;
    private final TaskService tasks;

    WorkspaceBatchRecognition(JdbcClient db, ObjectMapper json, LibraryService library, ProviderService providers,
                              RecognitionService recognition, TaskService tasks) {
        this.db = db;
        this.json = json;
        this.library = library;
        this.providers = providers;
        this.recognition = recognition;
        this.tasks = tasks;
    }

    @Transactional
    public ObjectNode preview(long user, long folder, String explicitModelId) {
        // Count the complete subtree. Only keep an actionable candidate list when the whole list can be shown for approval.
        String name = String.valueOf(library.requireFolder(user, folder).get("name"));
        var counts = new EnumMap<Eligibility,Long>(Eligibility.class);
        db.sql(SUBTREE + " SELECT " + ELIGIBILITY + " AS eligibility,COUNT(*) AS amount " + SCOPED_VIDEOS + " GROUP BY eligibility")
                .param("user",user).param("folder",folder)
                .query((RowCallbackHandler) rs -> counts.put(Eligibility.valueOf(rs.getString("eligibility")),rs.getLong("amount")));
        long eligible = counts.getOrDefault(Eligibility.ELIGIBLE,0L);
        boolean tooMany = eligible > LIMIT;
        var result = json.createObjectNode().put("batchId",UUID.randomUUID().toString())
                .put("folderId",Long.toString(folder)).put("folderName",name)
                .put("total",counts.values().stream().mapToLong(Long::longValue).sum())
                .put("eligible",eligible).put("active",counts.getOrDefault(Eligibility.ACTIVE,0L))
                .put("hasSubtitles",counts.getOrDefault(Eligibility.HAS_SUBTITLES,0L))
                .put("mediaNotReady",counts.getOrDefault(Eligibility.MEDIA_NOT_READY,0L))
                .put("limit",LIMIT).put("tooMany",tooMany);
        result.putArray("folders").addObject().put("id",Long.toString(folder)).put("name",name);
        var videos = result.putArray("videos");
        if (eligible > 0 && !tooMany) {
            var model = vision(user,explicitModelId);
            result.put("modelId",model.id()).put("modelIdentifier",model.modelIdentifier())
                    .put("providerName",model.providerName()).put("providerId",model.providerId())
                    .put("providerRevision",model.configVersion()).put("keyVersion",model.keyVersion());
            db.sql(SUBTREE + """
                    SELECT v.id,v.title,v.duration_ms,m.id AS cover_id,m.storage_key AS cover_key
                    FROM video v JOIN scope s ON v.folder_id=s.id
                    LEFT JOIN media_asset m ON m.video_id=v.id AND m.user_id=v.user_id AND m.asset_type='COVER'
                    WHERE v.user_id=:user AND v.deleted_at IS NULL AND (
                    """ + ELIGIBILITY + ")='ELIGIBLE' ORDER BY v.title,v.id LIMIT :limit")
                    .param("user",user).param("folder",folder).param("limit",LIMIT)
                    .query((rs,index) -> new Video(rs.getLong("id"),rs.getString("title"),
                            MediaAccessService.coverUrl(rs.getString("cover_id"),rs.getString("cover_key")),rs.getLong("duration_ms")))
                    .list().stream().map(this::videoLink).forEach(videos::add);
        }
        return result;
    }

    Outcome submit(TaskExecution execution, long user, long chat, JsonNode batch, String selectedModelId,
                   String language, String targetLanguage, String strength) {
        var videos = batch.path("videos");
        if (!videos.isArray() || videos.isEmpty() || videos.size() > LIMIT || batch.path("tooMany").asBoolean()
                || batch.path("eligible").asLong(-1) != videos.size()) throw invalidApproval();
        var ids = new HashSet<Long>();
        for (var video : videos) if (!ids.add(positiveId(video.path("id").asText()))) throw invalidApproval();
        var folder = positiveId(batch.path("folderId").asText());
        String batchId;
        try { batchId = UUID.fromString(batch.path("batchId").asText()).toString(); }
        catch (IllegalArgumentException e) { throw invalidApproval(); }
        var selected = confirmedModel(user,batch,selectedModelId);
        var request = request(language,targetLanguage,strength,selected.id());

        var details = json.createObjectNode().put("folderId",Long.toString(folder))
                .put("folderName",batch.path("folderName").asText()).put("total",videos.size())
                .put("model",selected.modelIdentifier());
        details.set("folders",batch.path("folders"));
        var submitted = details.putArray("tasks");
        var linkedVideos = details.putArray("videos");
        var skipped = details.putArray("skipped");
        var failed = details.putArray("failed");
        for (var item : videos) {
            execution.checkCancelled();
            long id = positiveId(item.path("id").asText());
            String key = "workspace-batch-" + chat + "-" + batchId + "-" + id;
            var started = new AtomicReference<Started>();
            try {
                execution.atomic(() -> started.set(submitOne(user,folder,id,key,batch,selected.id(),request)));
            } catch (ApiException e) {
                if ("RECOGNITION_REPLACE_REQUIRED".equals(e.code())) {
                    skipped.add(itemResult(item).put("reason",Eligibility.HAS_SUBTITLES.label));
                } else {
                    failed.add(itemResult(item).put("reason",e.getMessage()));
                }
                continue;
            }
            var result = started.get();
            if (result.skipped() != null) {
                skipped.add(itemResult(item).put("reason",result.skipped().label));
                continue;
            }
            var accepted = result.accepted();
            submitted.add(itemResult(item).put("id",accepted.taskId()).put("taskId",accepted.taskId())
                    .put("trackId",accepted.trackId()).put("status",accepted.status()));
            linkedVideos.add(item);
        }
        details.put("count",submitted.size()).put("submittedCount",submitted.size())
                .put("skippedCount",skipped.size()).put("failedCount",failed.size());
        var summary = new StringBuilder("「").append(batch.path("folderName").asText()).append("」本批审核了 **")
                .append(videos.size()).append("** 个视频，已提交 **").append(submitted.size()).append("** 个字幕识别任务。");
        if (!submitted.isEmpty()) summary.append("可在任务中心查看各视频的识别进度。");
        appendOutcomes(summary,"跳过",skipped);
        appendOutcomes(summary,"提交失败",failed);
        return new Outcome(summary.toString(),details);
    }

    private Started submitOne(long user, long folder, long video, String key, JsonNode batch,
                              String modelId, RecognitionEngine.Request request) {
        // Library moves and competing recognition submissions serialize on the account. Subtitle edits and imports
        // serialize on the video row. Hold both guards through the check and through the protected submission.
        db.sql("SELECT id FROM sys_user WHERE id=:user FOR UPDATE").param("user",user).query(Long.class).single();
        var locked = db.sql("SELECT id FROM video WHERE user_id=:user AND id=:video AND deleted_at IS NULL FOR UPDATE")
                .param("user",user).param("video",video).query(Long.class).optional();
        var prior = tasks.findByKey(user,RecognitionService.TYPE,key);
        if (prior.isPresent()) {
            var task = prior.get();
            if (task.resourceId() != video) throw invalidApproval();
            return new Started(new RecognitionService.Accepted(Long.toString(task.id()),task.input().path("trackId").asText(),task.status()),null);
        }
        if (locked.isEmpty()) return new Started(null,Eligibility.OUT_OF_SCOPE);
        var state = db.sql(SUBTREE + " SELECT " + ELIGIBILITY + SCOPED_VIDEOS + " AND v.id=:video")
                .param("user",user).param("folder",folder).param("video",video).query(String.class)
                .optional().map(Eligibility::valueOf).orElse(Eligibility.OUT_OF_SCOPE);
        if (state != Eligibility.ELIGIBLE) return new Started(null,state);
        confirmedModel(user,batch,modelId);
        return new Started(recognition.start(user,video,key,request),null);
    }

    private ProviderService.ModelSnapshot confirmedModel(long user, JsonNode batch, String selectedModelId) {
        if (selectedModelId == null || !selectedModelId.equals(batch.path("modelId").asText())) throw modelChanged();
        var model = vision(user,selectedModelId);
        if (!model.providerId().equals(batch.path("providerId").asText())
                || !model.modelIdentifier().equals(batch.path("modelIdentifier").asText())
                || model.configVersion() != batch.path("providerRevision").asLong(-1)
                || model.keyVersion() != batch.path("keyVersion").asInt(-1)) throw modelChanged();
        return model;
    }

    private ProviderService.ModelSnapshot vision(long user, String modelId) {
        if (modelId == null || modelId.isBlank()) throw ApiException.badRequest("AGENT_MODEL_REQUIRED","请在当前对话选择支持视觉的模型，再提交字幕识别。");
        try { return providers.snapshot(user,ProviderService.numericId(modelId),"AGENT"); }
        catch (ApiException e) { throw ApiException.badRequest("AGENT_MODEL_UNAVAILABLE","当前选择的模型不可用或不支持视觉输入，请重新选择。"); }
    }

    private static RecognitionEngine.Request request(String source, String target, String strength, String modelId) {
        String language = source == null || source.isBlank() ? "en" : Locale.forLanguageTag(source).toLanguageTag();
        boolean translates = target != null && !target.isBlank() && !language.equalsIgnoreCase(target);
        var options = new LinkedHashMap<String,String>();
        options.put("engine","AGENT");
        options.put("agentStrength",strength == null ? "BALANCED" : strength);
        options.put("agentModelId",modelId);
        if (translates) options.put("agentTranslate","true");
        return new RecognitionEngine.Request(translates ? target : language,language,RecognitionEngine.Mode.ASR_OCR,
                null,null,null,0,null,"NEW_TRACK",options);
    }

    private ObjectNode videoLink(Video video) {
        return json.createObjectNode().put("id",Long.toString(video.id())).put("title",video.title())
                .put("coverUrl",video.coverUrl()).put("durationMs",video.durationMs());
    }

    private ObjectNode itemResult(JsonNode item) {
        return json.createObjectNode().put("videoId",item.path("id").asText()).put("title",item.path("title").asText());
    }

    private static void appendOutcomes(StringBuilder summary, String label, JsonNode items) {
        if (items.isEmpty()) return;
        summary.append("\n\n**").append(label).append("（").append(items.size()).append(" 个）**");
        for (int index = 0; index < Math.min(items.size(), 4); index++) {
            var item = items.get(index);
            summary.append("\n- ").append(item.path("title").asText()).append(" · ").append(item.path("reason").asText());
        }
        if (items.size() > 4) summary.append("\n- 另有 ").append(items.size() - 4).append(" 项，可展开查看本批明细。");
    }

    private static long positiveId(String id) {
        try {
            long value = Long.parseLong(id);
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {}
        throw invalidApproval();
    }

    private static ApiException invalidApproval() {
        return ApiException.badRequest("BATCH_APPROVAL_INVALID","批量识别的确认范围不可用，请重新检查目录后再提交。");
    }

    private static ApiException modelChanged() {
        return ApiException.conflict("BATCH_MODEL_CHANGED","模型选择或配置已变化，请重新预览并确认这批字幕识别。");
    }
}
