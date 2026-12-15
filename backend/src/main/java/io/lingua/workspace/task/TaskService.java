package io.lingua.workspace.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.TableOrder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TaskService {
    static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "CANCELLED");
    private final JdbcClient db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public record Task(long id, long userId, long resourceId, String type, String status, String stage,
                       Integer progress, Long processedDurationMs, Long totalDurationMs, Integer segmentCount,
                       JsonNode input, JsonNode result, String errorCode, String errorMessage, int attempt,
                       String owner, String createdAt, String updatedAt) {}

    public TaskService(JdbcClient db, ObjectMapper json, TransactionTemplate tx) {
        this.db = db;
        this.json = json;
        this.tx = tx;
    }

    public Task enqueue(long userId, long resourceId, String type, JsonNode input, String key) {
        if (key != null && (key.isBlank() || key.length() > 150)) {
            throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "幂等键长度须为 1 至 150 字符");
        }
        return tx.execute(status -> {
            var existing = findByKey(userId, type, key);
            if (existing.isPresent()) return sameRequest(existing.get(), resourceId, input);
            var generated = new GeneratedKeyHolder();
            boolean chatTask = "WORKSPACE_AGENT".equals(type);
            try {
                db.sql("""
                    INSERT INTO async_task(user_id,resource_id,agent_chat_id,type,status,input_json,idempotency_key)
                    VALUES (:user,:video,:chat,:type,'QUEUED',:input,:key)
                    """).param("user", userId).param("video", chatTask || DocumentRecognition.TYPE.equals(type) ? null : resourceId)
                    .param("chat", chatTask ? resourceId : null).param("type", type)
                    .param("input", input.toString()).param("key", key).update(generated);
            } catch (DuplicateKeyException ex) {
                var concurrent = db.sql("""
                    SELECT * FROM async_task WHERE user_id=:user AND type=:type AND idempotency_key=:key FOR UPDATE
                    """).param("user", userId).param("type", type).param("key", key).query(this::map).optional();
                if (concurrent.isPresent()) return sameRequest(concurrent.get(), resourceId, input);
                throw ex;
            }
            Task task = find(generated.getKey().longValue(), false).orElseThrow();
            event(task, "TASK_STATE", json.createObjectNode().put("status", "QUEUED"));
            return task;
        });
    }

    private Task sameRequest(Task task, long resource, JsonNode input) {
        if (task.resourceId() != resource || !task.input().equals(input)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "该幂等键已经用于不同的请求");
        }
        return task;
    }

    public Optional<Task> findByKey(long user, String type, String key) {
        if (key == null) return Optional.empty();
        return db.sql("SELECT * FROM async_task WHERE user_id=:user AND type=:type AND idempotency_key=:key")
            .param("user", user).param("type", type).param("key", key).query(this::map).optional();
    }

    public Task require(long user, long id) {
        return db.sql("SELECT * FROM async_task WHERE user_id=:user AND id=:id")
            .param("user", user).param("id", id).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public Optional<Task> active(long user, long video, String type) {
        return db.sql("""
            SELECT * FROM async_task WHERE user_id=:user AND resource_id=:video AND type=:type
                AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED') ORDER BY id DESC LIMIT 1
            """).param("user", user).param("video", video).param("type", type).query(this::map).optional();
    }

    public Map<String, Object> page(long user, String status, String type, int page, int size) {
        return page(user, status, type, page, size, null);
    }

    public Map<String, Object> page(long user, String status, String type, int page, int size, String sort) {
        int currentPage = Math.max(1, page);
        int pageSize = Math.clamp(size, 1, 100);
        String condition = " WHERE user_id=:user";
        Map<String,Object> params = new LinkedHashMap<>();
        params.put("user", user);
        if (status != null && !status.isBlank()) {
            condition += " AND status=:status";
            params.put("status", status);
        }
        if (type != null && !type.isBlank()) {
            condition += " AND type IN (:types)";
            params.put("types", "MEDIA_PROCESS".equals(type) ? List.of("MEDIA_PROCESS", "UPLOAD_FINALIZE") : List.of(type));
        }
        long total = db.sql("SELECT COUNT(*) FROM async_task" + condition).params(params).query(Long.class).single();
        var order = TableOrder.by(sort, Map.of("name", """
                COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(input_json,'$.title')), 'null'),
                    CASE type WHEN 'AI_RECOGNITION' THEN 'AI 字幕识别' WHEN 'WORKSPACE_AGENT' THEN '智能体对话'
                      WHEN 'MEDIA_PROCESS' THEN '视频处理' WHEN 'UPLOAD_FINALIZE' THEN '视频处理' ELSE type END)
                """.strip(), "status", "status", "progress", "progress", "created", "created_at"), "id DESC", "id DESC");
        var items = db.sql("SELECT * FROM async_task" + condition + " ORDER BY " + order + " LIMIT :size OFFSET :offset")
            .params(params).param("size", pageSize).param("offset", (long) (currentPage - 1) * pageSize)
            .query(this::map).list().stream().map(this::view).toList();
        return Map.of("items", items, "total", total, "page", currentPage, "size", pageSize);
    }

    public Map<String, Object> view(Task task) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("id", Long.toString(task.id()));
        result.put("taskId", Long.toString(task.id()));
        result.put("resourceId", Long.toString(task.resourceId()));
        boolean chatTask = "WORKSPACE_AGENT".equals(task.type());
        if (chatTask) result.put("chatId", Long.toString(task.resourceId()));
        else if (DocumentRecognition.TYPE.equals(task.type())) result.remove("resourceId");
        else result.put("videoId", Long.toString(task.resourceId()));
        result.put("name", task.input().path("title").asText(switch (task.type()) {
            case "AI_RECOGNITION" -> "AI 字幕识别";
            case "WORKSPACE_AGENT" -> "智能体对话";
            case "MEDIA_PROCESS", "UPLOAD_FINALIZE" -> "视频处理";
            default -> task.type();
        }));
        result.put("type", task.type());
        result.put("status", task.status());
        result.put("stage", task.stage());
        result.put("progress", task.progress());
        result.put("processedDurationMs", task.processedDurationMs());
        result.put("totalDurationMs", task.totalDurationMs());
        result.put("segmentCount", task.segmentCount());
        result.put("input", chatTask ? json.createObjectNode() : task.input());
        result.put("result", DocumentRecognition.TYPE.equals(task.type()) && task.result().has("documentId")
                ? Map.of("documentId", task.result().path("documentId").asText()) : task.result());
        result.put("errorCode", task.errorCode());
        result.put("errorMessage", task.errorMessage());
        result.put("attempt", task.attempt());
        result.put("createdAt", task.createdAt());
        result.put("updatedAt", task.updatedAt());
        return result;
    }

    public Task cancel(long user, long id) {
        return tx.execute(status -> {
            Task task = ownLocked(user, id);
            if (TERMINAL.contains(task.status()) || task.status().equals("CANCEL_REQUESTED")) return task;
            if (DocumentRecognition.TYPE.equals(task.type())) {
                closeDocument(task, "CANCELLED", null);
                return require(user, id);
            }
            updateState(id, "CANCEL_REQUESTED");
            Task changed = find(id, false).orElseThrow();
            event(changed, "TASK_STATE", json.createObjectNode().put("status", changed.status()));
            return changed;
        });
    }

    public Task retry(long user, long id) {
        return tx.execute(status -> {
            db.sql("SELECT id FROM sys_user WHERE id=:user FOR UPDATE").param("user", user).query(Long.class).single();
            Task task = ownLocked(user, id);
            if (!Set.of("FAILED", "CANCELLED").contains(task.status())) {
                throw ApiException.conflict("TASK_NOT_RETRYABLE", "当前任务状态不支持重试");
            }
            if (DocumentRecognition.TYPE.equals(task.type())) {
                throw ApiException.conflict("TASK_NOT_RETRYABLE", "请重新选择原 PDF 继续识别");
            }
            if (task.type().equals("WORKSPACE_AGENT")) {
                throw ApiException.conflict("TASK_NOT_RETRYABLE", "请在智能体对话中重新发送请求");
            }
            if (task.input().path("audioExcerpt").asBoolean()) {
                throw ApiException.conflict("TASK_NOT_RETRYABLE","请从桌面版重新提交所选时段的音轨");
            }
            if (task.type().equals("AI_RECOGNITION")) {
                if (active(user, task.resourceId(), task.type()).isPresent()) {
                    throw ApiException.conflict("RECOGNITION_ACTIVE", "当前视频已有进行中的识别任务");
                }
                var video = db.sql("""
                        SELECT id FROM video WHERE id=:video AND user_id=:user AND deleted_at IS NULL FOR UPDATE
                        """).param("video", task.resourceId()).param("user", user).query(Long.class).optional();
                if (video.isEmpty() || !db.sql("""
                        SELECT EXISTS(SELECT 1 FROM subtitle_recognition_draft d JOIN subtitle_track t ON t.id=d.track_id
                        WHERE d.task_id=:task AND t.user_id=:user AND t.video_id=:video AND t.revision=d.base_revision)
                        """).param("task", id).param("user", user).param("video", task.resourceId()).query(Boolean.class).single()) {
                    throw ApiException.conflict("RECOGNITION_SUPERSEDED", "字幕已更新，请重新发起识别");
                }
            }
            // A failed retry may itself have no checkpoint. Restore the last committed window.
            var cp = "AI_RECOGNITION".equals(task.type()) ? checkpoint(task) : NullNode.instance;
            var next = cp.path("nextAgentMs");
            long start = task.input().path("request").path("startMs").asLong();
            long total = task.input().path("endMs").asLong() - start;
            boolean resume = next.isNumber() && total > 0 && next.asLong() >= start && next.asLong() <= start + total;
            long elapsed = next.asLong() - start;
            db.sql("""
                UPDATE async_task SET status='QUEUED',stage=NULL,progress=:progress,processed_duration_ms=:elapsed,
                  total_duration_ms=:total,segment_count=:count,result_json=NULL,error_code=NULL,error_message=NULL,
                  lease_owner=NULL,lease_until=NULL,heartbeat_at=NULL WHERE id=:id
                """).param("id", id).param("progress", resume ? (int)(elapsed * 98 / total) : null)
                    .param("elapsed", resume ? elapsed : null).param("total", resume ? total : null)
                    .param("count", resume ? cp.path("segmentCount").asInt() : null).update();
            Task changed = find(id, false).orElseThrow();
            event(changed, "TASK_STATE", json.createObjectNode().put("status", "QUEUED"));
            return changed;
        });
    }

    void noteDocumentSaved(Task task) {
        event(task,"DOCUMENT_SAVED",json.createObjectNode());
    }

    void closeDocument(Task task, String status, String message) {
        db.sql("""
            UPDATE async_task SET status=:state,error_message=:message,lease_owner=NULL,
                stage=NULL,heartbeat_at=CURRENT_TIMESTAMP(3) WHERE id=:id
            """).param("state",status).param("message",message).param("id",task.id()).update();
        finishAttempt(task,status,message);
        event(require(task.userId(),task.id()), "TASK_" + status, json.createObjectNode().put("status",status));
    }

    Task ownLocked(long user, long id) {
        Task task = find(id, true).orElseThrow(ApiException::notFound);
        if (task.userId() != user) throw ApiException.notFound();
        return task;
    }

    Optional<Task> claim(Set<String> types) {
        if (types.isEmpty()) return Optional.empty();
        return tx.execute(status -> {
            var candidate = db.sql("""
                SELECT * FROM async_task WHERE type IN (:types) AND
                   (status='QUEUED' OR (status IN ('RUNNING','CANCEL_REQUESTED')
                     AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))))
                ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).param("types", types).query(this::map).optional();
            if (candidate.isEmpty()) return Optional.empty();
            Task previous = candidate.get();
            if (previous.attempt() > 0 && !previous.status().equals("QUEUED")) {
                finishAttempt(previous, "ABANDONED", "Worker 租约超时");
            }
            String state = previous.status().equals("CANCEL_REQUESTED") ? "CANCEL_REQUESTED" : "RUNNING";
            db.sql("""
                UPDATE async_task SET status=:state,attempt=attempt+1,lease_owner=:owner,
                    lease_until=TIMESTAMPADD(SECOND,45,CURRENT_TIMESTAMP(3)),heartbeat_at=CURRENT_TIMESTAMP(3)
                WHERE id=:id
                """).param("state", state).param("owner", UUID.randomUUID().toString()).param("id", previous.id()).update();
            Task claimed = find(previous.id(), false).orElseThrow();
            db.sql("INSERT INTO task_attempt(task_id,attempt_no,status) VALUES (:id,:attempt,'RUNNING')")
                .param("id", claimed.id()).param("attempt", claimed.attempt()).update();
            event(claimed, "TASK_STATE", json.createObjectNode().put("status", state).put("attempt", claimed.attempt()));
            return Optional.of(claimed);
        });
    }

    void heartbeat(Task task) {
        db.sql("""
            UPDATE async_task SET heartbeat_at=CURRENT_TIMESTAMP(3),lease_until=TIMESTAMPADD(SECOND,45,CURRENT_TIMESTAMP(3))
            WHERE id=:id AND lease_owner=:owner AND status='RUNNING'
            """).param("id", task.id()).param("owner", task.owner()).update();
    }

    boolean isOwned(Task task) {
        return find(task.id(), false).filter(row -> row.status().equals("RUNNING") && Objects.equals(row.owner(), task.owner()))
            .isPresent();
    }

    void atomic(Task task, Runnable write) {
        tx.executeWithoutResult(status -> {
            requireLease(task);
            write.run();
        });
    }

    private void requireLease(Task task) {
        Task current = find(task.id(), true).orElseThrow(TaskExecution.TaskCancelled::new);
        if (!current.status().equals("RUNNING") || !Objects.equals(current.owner(), task.owner())) {
            throw new TaskExecution.TaskCancelled();
        }
    }

    void emit(Task task, String type, String stage, Integer progress, Long processed, Long total,
              Integer count, JsonNode payload) {
        atomic(task, () -> {
            db.sql("""
                UPDATE async_task SET stage=COALESCE(:stage,stage),progress=COALESCE(:progress,progress),
                   processed_duration_ms=COALESCE(:processed,processed_duration_ms),
                   total_duration_ms=COALESCE(:total,total_duration_ms),segment_count=COALESCE(:count,segment_count)
                WHERE id=:id
                """).param("stage", stage).param("progress", progress).param("processed", processed).param("total", total)
                .param("count", count).param("id", task.id()).update();
            event(find(task.id(), false).orElseThrow(), type, payload);
        });
    }

    void checkpoint(Task task, JsonNode payload) {
        atomic(task, () -> db.sql("UPDATE task_attempt SET checkpoint_json=:payload WHERE task_id=:id AND attempt_no=:attempt")
            .param("payload", payload.toString()).param("id", task.id()).param("attempt", task.attempt()).update());
    }

    void note(Task task, String type, JsonNode payload) {
        atomic(task, () -> event(task, type, payload));
    }

    JsonNode checkpoint(Task task) {
        return db.sql("""
            SELECT checkpoint_json FROM task_attempt WHERE task_id=:id AND checkpoint_json IS NOT NULL
            ORDER BY attempt_no DESC LIMIT 1
            """).param("id", task.id()).query(String.class).optional().map(this::parse).orElse(NullNode.instance);
    }

    void finish(Task task, JsonNode result, Exception error, TaskHandler handler) {
        tx.executeWithoutResult(transaction -> {
            var currentOptional = find(task.id(), true);
            if (currentOptional.isEmpty()) return;
            Task current = currentOptional.get();
            if (!Objects.equals(current.owner(), task.owner()) || TERMINAL.contains(current.status())) return;
            String state = current.status().equals("CANCEL_REQUESTED") ? "CANCELLED" : error == null ? "SUCCEEDED" : "FAILED";
            String message = error instanceof ApiException ? safeMessage(error)
                : "FAILED".equals(state) ? "后台处理失败，可查看任务后重试" : null;
            if (state.equals("SUCCEEDED")) handler.onSuccess(task, result);
            else handler.onFailure(task, state);
            db.sql("""
                UPDATE async_task SET status=:state,progress=IF(:state='SUCCEEDED',100,progress),result_json=:result,
                    error_code=:code,error_message=:message,lease_owner=NULL,lease_until=NULL WHERE id=:id
                """).param("state", state).param("result", result == null ? null : result.toString())
                .param("code", !state.equals("FAILED") ? null :
                        error instanceof ApiException api && "AI_CONFIG_CHANGED".equals(api.code()) ? api.code() : "TASK_FAILED").param("message", message)
                .param("id", task.id()).update();
            finishAttempt(current, state, message);
            ObjectNode payload = json.createObjectNode().put("status", state);
            if (result != null) payload.set("result", result);
            if (message != null) payload.put("errorMessage", message);
            event(find(task.id(), false).orElseThrow(), "TASK_" + state, payload);
        });
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null ? "后台处理失败" : message.substring(0, Math.min(1000, message.length()));
    }

    private void finishAttempt(Task task, String state, String reason) {
        db.sql("""
            UPDATE task_attempt SET status=:status,error_summary=:reason,finished_at=CURRENT_TIMESTAMP(3)
            WHERE task_id=:id AND attempt_no=:attempt AND finished_at IS NULL
            """).param("status", state).param("reason", reason).param("id", task.id()).param("attempt", task.attempt()).update();
    }

    private void updateState(long id, String state) {
        db.sql("UPDATE async_task SET status=:state WHERE id=:id").param("state", state).param("id", id).update();
    }

    Optional<Task> find(long id, boolean lock) {
        return db.sql("SELECT * FROM async_task WHERE id=:id" + (lock ? " FOR UPDATE" : ""))
            .param("id", id).query(this::map).optional();
    }

    private Task map(ResultSet row, int index) throws SQLException {
        Long chat = row.getObject("agent_chat_id", Long.class);
        return new Task(row.getLong("id"), row.getLong("user_id"), chat == null ? row.getLong("resource_id") : chat,
            row.getString("type"), row.getString("status"), row.getString("stage"),
            row.getObject("progress", Integer.class), row.getObject("processed_duration_ms", Long.class),
            row.getObject("total_duration_ms", Long.class), row.getObject("segment_count", Integer.class),
            parse(row.getString("input_json")), parse(row.getString("result_json")), row.getString("error_code"),
            row.getString("error_message"), row.getInt("attempt"), row.getString("lease_owner"),
            iso(row.getTimestamp("created_at")), iso(row.getTimestamp("updated_at")));
    }

    private String iso(Timestamp timestamp) { return timestamp.toInstant().toString(); }

    private JsonNode parse(String text) {
        if (text == null) return NullNode.instance;
        try { return json.readTree(text); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid stored JSON", ex); }
    }

    private void event(Task task, String type, JsonNode payload) {
        long sequence = db.sql("SELECT COALESCE(MAX(sequence),0)+1 FROM task_event WHERE task_id=:id")
            .param("id", task.id()).query(Long.class).single();
        ObjectNode envelope = json.createObjectNode()
            .put("taskId", Long.toString(task.id())).put("type", type).put("status", task.status())
            .put("sequence", sequence).put("attempt", task.attempt()).put("stage", task.stage()).put("progress", task.progress())
            .put("segmentCount", task.segmentCount()).put("processedDurationMs", task.processedDurationMs())
            .put("totalDurationMs", task.totalDurationMs());
        envelope.set("trackId", task.input().path("trackId").isMissingNode() ? NullNode.instance : task.input().path("trackId"));
        envelope.set("payload", payload == null ? NullNode.instance : payload);
        db.sql("INSERT INTO task_event(task_id,sequence,event_type,payload_json) VALUES (:id,:seq,:type,:payload)")
            .param("id", task.id()).param("seq", sequence).param("type", type).param("payload", envelope.toString()).update();
    }

    List<ObjectNode> events(long user, Long task, long cursor) {
        return events(user, task, cursor, false);
    }

    List<ObjectNode> events(long user, Long task, long cursor, boolean trace) {
        String filter = task == null ? " AND e.event_type NOT IN ('AGENT_TEXT_DELTA','AGENT_TEXT_RESET','AGENT_CHAT_CHANGED')" : " AND t.id=:task";
        if (trace) filter += " AND e.event_type IN ('TASK_STATE','STAGE_CHANGED','TASK_SUCCEEDED','TASK_FAILED','TASK_CANCELLED')";
        var query = db.sql("""
            SELECT e.id,e.payload_json FROM task_event e JOIN async_task t ON t.id=e.task_id
            WHERE t.user_id=:user AND e.id>:cursor
            """ + filter + " ORDER BY e.id LIMIT 100").param("user", user).param("cursor", cursor);
        if (task != null) query.param("task", task);
        return query.query((row, index) -> {
            ObjectNode event = (ObjectNode) parse(row.getString("payload_json"));
            return event.put("eventId", Long.toString(row.getLong("id")));
        }).list();
    }

    public List<Map<String,Object>> attempts(long user, long taskId) {
        require(user, taskId);
        return db.sql("""
            SELECT attempt_no,started_at,finished_at,status,error_summary FROM task_attempt
            WHERE task_id=:id ORDER BY attempt_no DESC
            """).param("id", taskId).query((row, index) -> {
                Map<String,Object> attempt = new LinkedHashMap<>();
                attempt.put("attempt", row.getInt("attempt_no"));
                attempt.put("startedAt", iso(row.getTimestamp("started_at")));
                Timestamp finished = row.getTimestamp("finished_at");
                attempt.put("finishedAt", finished == null ? null : iso(finished));
                attempt.put("status", row.getString("status"));
                attempt.put("errorMessage", row.getString("error_summary"));
                return attempt;
            }).list();
    }

    long eventCursor(long user) {
        return db.sql("""
            SELECT COALESCE(MAX(e.id),0) FROM task_event e JOIN async_task t ON t.id=e.task_id WHERE t.user_id=:user
            """).param("user", user).query(Long.class).single();
    }
}
