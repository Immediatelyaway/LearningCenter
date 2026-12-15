package io.lingua.workspace.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.lingua.workspace.ai.ReadingAssistant;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.reading.ReadingDocumentStore;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.security.Principal;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

/**
 * PDF.js supplies one raster at a time. Persist only verified transcriptions in
 * the private attempt checkpoint, never the image or draft in task list/events.
 * A retry of an acknowledged page is a read, even after a lost HTTP response.
 */
@RestController
@RequestMapping("/api/v1/documents/recognition")
public class DocumentRecognition {
    static final String TYPE = "DOCUMENT_RECOGNITION";
    private final TaskService tasks;
    private final ReadingAssistant assistant;
    private final ReadingDocumentStore documents;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    DocumentRecognition(TaskService tasks, ReadingAssistant assistant, JdbcClient db, TransactionTemplate tx, ObjectMapper json,
                        ReadingDocumentStore documents) {
        this.documents = documents;
        this.tasks = tasks;
        this.assistant = assistant;
        this.db = db;
        this.tx = tx;
        this.json = json;
    }

    record Start(String title, String digest, String modelId, int pages) {}

    @PostMapping
    Map<String,Object> start(Principal principal, @RequestBody Start input) {
        long user = Auth.userId(principal);
        if (input.title()==null || input.title().isBlank() || input.title().length()>255 ||
                input.digest()==null || !input.digest().matches("[a-f0-9]{64}") ||
                input.modelId()==null || !input.modelId().matches("[0-9]{1,19}") || input.pages()<1 || input.pages()>800)
            throw ApiException.badRequest("INVALID_DOCUMENT","请检查 PDF 和视觉模型。");
        String key = input.digest() + "-" + input.modelId();
        return tx.execute(status -> {
            var metadata = json.createObjectNode().put("title",input.title()).put("pages",input.pages()).put("modelId",input.modelId());
            var existing = tasks.findByKey(user, TYPE, key);
            var task = tasks.ownLocked(user,existing.orElseGet(() -> tasks.enqueue(user,0,TYPE,metadata,key)).id());
            if (task.input().path("pages").asInt()!=input.pages()) throw invalid();
            var pages = pages(task);
            if (!Set.of("RUNNING","SUCCEEDED").contains(task.status())) {
                db.sql("""
                    UPDATE async_task SET status='RUNNING',attempt=attempt+1,lease_owner=:owner,
                      heartbeat_at=CURRENT_TIMESTAMP(3),error_message=NULL WHERE id=:id
                    """).param("owner", UUID.randomUUID().toString()).param("id",task.id()).update();
                db.sql("INSERT INTO task_attempt(task_id,attempt_no,status) VALUES (:id,:attempt,'RUNNING')")
                        .param("id",task.id()).param("attempt",task.attempt()+1).update();
                task = tasks.require(user,task.id());
                tasks.emit(task,"TASK_STATE","DOCUMENT_SCAN",pages.size()*100/input.pages(),null,null,null,metadata);
            }
            return Map.of("id",Long.toString(task.id()),"pages",pages,"attempt",task.attempt());
        });
    }

    private ArrayNode pages(TaskService.Task task) {
        var value = tasks.checkpoint(task);
        return value.isNull() ? json.createArrayNode() : (ArrayNode) value;
    }

    private static ApiException invalid() {
        return ApiException.conflict("DOCUMENT_TASK_CHANGED","任务已停止或变更，请重新选择原文件继续识别。");
    }

    private TaskService.Task owned(long user, long id, int attempt) {
        var task = tasks.ownLocked(user,id);
        if (!TYPE.equals(task.type())) throw ApiException.notFound();
        if (task.attempt()!=attempt) throw invalid();
        return task;
    }

    @PostMapping("/{id}/page")
    JsonNode page(Principal principal, @PathVariable long id, @RequestParam int attempt, @RequestBody JsonNode request) {
        long user = Auth.userId(principal);
        int page = request.path("page").asInt();
        var task = tasks.require(user,id);
        if (!TYPE.equals(task.type())) throw ApiException.notFound();
        if (!inFlight.add(id)) throw ApiException.conflict("DOCUMENT_BUSY","正在识别此页。");
        try {
            var cached = tx.execute(status -> {
                var current = owned(user,id,attempt);
                if (!Set.of("RUNNING","SUCCEEDED").contains(current.status()) || page < 1 ||
                        page > current.input().path("pages").asInt() ||
                        !current.input().path("modelId").equals(request.path("modelId"))) throw invalid();
                var saved = pages(current);
                if (page <= saved.size()) return json.createObjectNode().put("markdown",saved.get(page-1).asText());
                if (page != saved.size()+1 || !"RUNNING".equals(current.status())) throw invalid();
                if (!"DOCUMENT_SCAN".equals(current.stage()))
                    tasks.emit(current,"PROGRESS","DOCUMENT_SCAN",null,null,null,null,null);
                db.sql("UPDATE async_task SET heartbeat_at=CURRENT_TIMESTAMP(3) WHERE id=:id").param("id",id).update();
                return null;
            });
            if (cached != null) return cached;
            // No DB lock/transaction spans a provider call.
            JsonNode answer;
            try {
                answer = assistant.recognizePage(user,request,() -> {
                    if (!tasks.isOwned(task)) throw invalid();
                });
            } catch (ApiException failure) {
                String stage = switch (failure.code()) {
                    case "AI_RATE_LIMITED" -> "DOCUMENT_LIMIT";
                    case "AI_RESPONSE_TIMEOUT" -> "DOCUMENT_TIMEOUT";
                    case "AI_CONNECTION_FAILED","AI_DNS_ERROR" -> "DOCUMENT_NETWORK";
                    default -> null;
                };
                if (stage != null) tx.executeWithoutResult(status -> {
                    var current = owned(user,id,attempt);
                    if ("RUNNING".equals(current.status())) tasks.emit(current,"PROGRESS",stage,null,null,null,null,null);
                });
                throw failure;
            }
            tx.executeWithoutResult(status -> {
                var current = owned(user,id,attempt);
                if (!"RUNNING".equals(current.status())) throw invalid();
                var saved = pages(current);
                if (saved.size()!=page-1) throw invalid();
                saved.add(answer.path("markdown").textValue());
                long chars = 0;
                for (var text : saved) chars += text.textValue().length();
                if (chars>2_000_000) throw ApiException.badRequest("DOCUMENT_TOO_LONG","识别结果超过 200 万字，请拆分文档。");
                tasks.checkpoint(current,saved);
                int total = current.input().path("pages").asInt();
                tasks.emit(current,"PROGRESS","DOCUMENT_SCAN",page*100/total,null,null,null,null);
                if (page==total) tasks.closeDocument(current,"SUCCEEDED",null);
            });
            return answer;
        } finally {
            inFlight.remove(id);
        }
    }

    @PostMapping("/{id}/pause")
    void pause(Principal principal, @PathVariable long id, @RequestParam int attempt, @RequestParam boolean cancelled) {
        tx.executeWithoutResult(status -> {
            var task = owned(Auth.userId(principal),id,attempt);
            if ("RUNNING".equals(task.status())) tasks.closeDocument(task,cancelled ? "CANCELLED" : "FAILED",
                    cancelled ? null : switch (String.valueOf(task.stage())) {
                        case "DOCUMENT_TIMEOUT" -> "模型响应超时，已保留进度。请稍后重新选择原文件和同一模型继续。";
                        case "DOCUMENT_LIMIT" -> "供应商限流，已保留进度。请稍后重新选择原文件和同一模型继续。";
                        case "DOCUMENT_NETWORK" -> "供应商连接失败，已保留进度。请检查网络后继续识别。";
                        default -> "请在文档导入中重新选择原文件和同一模型，继续识别。";
                    });
        });
    }

    // Commit the document, receipt and checkpoint removal together. A lost
    // acknowledgement can be replayed without creating another library entry.
    @PostMapping("/{id}/save")
    ReadingDocumentStore.Document save(Principal principal, @PathVariable long id, @RequestParam int attempt,
                                       @RequestBody ReadingDocumentStore.Create input) throws Exception {
        long user = Auth.userId(principal);
        if (!"PDF".equals(input.format())) throw invalid();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));
        return tx.execute(status -> {
            var task = owned(user,id,attempt);
            if (!"SUCCEEDED".equals(task.status())) throw invalid();
            if (task.result().has("documentId")) {
                if (!digest.equals(task.result().path("digest").asText())) throw invalid();
                return documents.read(user,task.result().path("documentId").asLong());
            }
            var saved = documents.create(user,input,true);
            var receipt = json.createObjectNode().put("documentId",saved.id()).put("digest",digest);
            db.sql("UPDATE async_task SET result_json=:receipt WHERE id=:id")
                    .param("receipt",receipt.toString()).param("id",id).update();
            clear(id);
            tasks.noteDocumentSaved(tasks.require(user,id));
            return saved;
        });
    }

    @DeleteMapping("/{id}/draft")
    void discard(Principal principal, @PathVariable long id, @RequestParam int attempt) {
        tx.executeWithoutResult(status -> {
            var task = owned(Auth.userId(principal),id,attempt);
            if (!TaskService.TERMINAL.contains(task.status())) throw invalid();
            clear(id);
        });
    }

    private void clear(long id) {
        db.sql("UPDATE task_attempt SET checkpoint_json=NULL WHERE task_id=:id").param("id",id).update();
        db.sql("UPDATE async_task SET idempotency_key=NULL WHERE id=:id").param("id",id).update();
    }

    @Scheduled(fixedDelay=300_000)
    public void expire() {
        // A closed client cannot render more pages. Do not leave phantom jobs running.
        var expired = db.sql("""
            SELECT id FROM async_task WHERE type=:type AND idempotency_key IS NOT NULL AND (
             (status='RUNNING' AND heartbeat_at<TIMESTAMPADD(MINUTE,-20,CURRENT_TIMESTAMP(3)))
             OR heartbeat_at<TIMESTAMPADD(HOUR,-24,CURRENT_TIMESTAMP(3))) LIMIT 100
            """).param("type",TYPE).query(Long.class).list();
        for (var id : expired) tx.executeWithoutResult(status -> {
            var stale = db.sql("""
                SELECT status FROM async_task WHERE id=:id AND idempotency_key IS NOT NULL
                AND heartbeat_at<TIMESTAMPADD(MINUTE,CASE WHEN status='RUNNING' THEN -20 ELSE -1440 END,CURRENT_TIMESTAMP(3))
                FOR UPDATE
                """).param("id",id).query(String.class).optional();
            if (stale.isEmpty()) return;
            if ("RUNNING".equals(stale.get())) {
                var task = tasks.find(id,true).orElseThrow();
                tasks.closeDocument(task,"FAILED","请重新选择原 PDF 和同一模型继续识别。");
            } else clear(id);
        });
    }
}
