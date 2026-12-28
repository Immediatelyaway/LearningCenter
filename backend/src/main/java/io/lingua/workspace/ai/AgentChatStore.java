package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentChatStore {
    private static final String DEFAULT_TITLE = "新聊天";
    private static final String CHAT_FIELDS = """
            SELECT id,group_id,title,favorited,model_id,approval,strength,updated_at,
                COALESCE(run_until > CURRENT_TIMESTAMP(3),FALSE) AS busy
            FROM agent_chat
            """;
    private static final Set<String> APPROVALS = Set.of("ASK", "CHANGES", "AUTO");
    private static final Set<String> STRENGTHS = Set.of("FAST", "BALANCED", "PRECISE");
    private static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "mov", "mkv", "webm", "m4v",
            "mp3", "m4a", "wav", "ogg", "flac", "aac", "opus");
    static final int MAX_FILES = 200;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ATTACHMENT_BYTES = 12 * 1024 * 1024;
    private static final int MAX_PROMPT_LENGTH = 20_000;
    private static final int MAX_OUTPUT_LENGTH = 100_000;

    public record Chat(String id, String title, String groupId, boolean favorited, String modelId,
                       String approval, String strength, Instant updatedAt, boolean busy) {}
    public record Group(String id, String name) {}
    public record Message(String id, String role, String text, JsonNode details, List<Attachment> attachments,
                          Instant createdAt) {
        public Message {
            text=displayText(role,text,details);
        }
    }
    public record Attachment(String name, long size, String kind) {}
    public record AttachmentInput(String name, String content, String kind, Long size) {
        public AttachmentInput(String name, String content) {
            this(name, content, null, null);
        }
    }
    // Keep existing rows intact. Don't display or replay old turns where 0.12.0
    // mistook prose followed by a tool envelope for a completed answer.
    private static final String MISSED_TOOL="上一版未能执行这条工具请求。可以发送“重试”继续。";
    private static String displayText(String role,String text,JsonNode details) {
        if ("ASSISTANT".equals(role) && details!=null && details.has("agentRun") && text!=null
                && text.contains("\"tool\"") && text.contains("\"args\"")
                && text.matches("(?s).*\\{\\s*\"tool\"\\s*:\\s*\"[A-Z_]+\".*\\}\\s*")) return MISSED_TOOL;
        return text;
    }
    public record History(String role, String text, JsonNode details) {
        public History {text=displayText(role,text,details);}
    }
    public record Option(String value, String label) {}
    public record Pending(String id, String kind, String tool, String title, String description, List<Option> options, JsonNode data) {}
    public record PendingInput(String kind, String tool, String title, String description, List<Option> options, JsonNode payload) {}
    public record Output(String role, String text, JsonNode details) {}
    public record Run(String token, Chat chat, List<History> history, List<AttachmentInput> attachments,
                      JsonNode payload, String decision) {}
    public record Conversation(Chat chat, List<Message> messages, Pending pending, String activeTaskId) {}
    private record StoredPending(Pending view, JsonNode payload, Long attachmentMessageId) {}
    private record RunState(String modelId, String approval, String strength, Long attachmentMessageId, JsonNode payload, String decision) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    AgentChatStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<Chat> chats(long user, String query) {
        String search = query == null ? "" : query.strip();
        if (search.length() > 200) throw ApiException.badRequest("AGENT_INVALID_SEARCH", "搜索关键词最多 200 字符");
        String filter = search.isEmpty() ? "" : """
                 AND (LOCATE(LOWER(:q),LOWER(agent_chat.title))>0 OR EXISTS (
                     SELECT 1 FROM agent_chat_message m WHERE m.chat_id=agent_chat.id AND LOCATE(LOWER(:q),LOWER(m.text))>0
                 ))
                """;
        var statement = jdbc.sql(CHAT_FIELDS + " WHERE user_id=:user " + filter + " ORDER BY updated_at DESC,id DESC")
                .param("user", user);
        if (!search.isEmpty()) statement.param("q", search);
        return statement.query(this::mapChat).list();
    }

    @Transactional(readOnly = true)
    public Conversation conversation(long user, long id) {
        var chat = owned(user, id, false);
        var messages = jdbc.sql("""
                SELECT id,role,text,details,attachments,created_at FROM agent_chat_message
                WHERE chat_id=? ORDER BY id
                """).param(id).query((rs, row) -> new Message(rs.getString("id"), rs.getString("role"),
                    rs.getString("text"), parse(rs.getString("details")),
                    attachments(rs.getString("attachments")).stream()
                        .map(file -> new Attachment(file.name(), file.size(), file.kind())).toList(),
                    rs.getTimestamp("created_at").toInstant())).list();
        var state = pending(id);
        String task = chat.busy() ? jdbc.sql("""
                SELECT t.id FROM async_task t JOIN agent_chat c ON c.id=t.agent_chat_id
                WHERE t.agent_chat_id=? AND t.user_id=? AND t.type='WORKSPACE_AGENT'
                  AND t.input_json->>'$.token'=c.run_token ORDER BY t.id DESC LIMIT 1
                """).params(id, user).query((rs, n) -> rs.getString(1)).optional().orElse(null) : null;
        return new Conversation(chat, messages, state == null ? null : state.view(), task);
    }

    @Transactional
    public Chat create(long user, ObjectNode form) {
        lockOwner(user);
        String title = field(form, "title", DEFAULT_TITLE, 120, false);
        String policy = approval(field(form, "approval", "CHANGES", 20, false));
        String strength = strength(field(form, "strength", "BALANCED", 12, false));
        Long model = ownedModel(user, nullableId(form, "modelId", null));
        Long group = ownedGroup(user, nullableId(form, "groupId", null));
        boolean favorite = favorite(form, false);
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO agent_chat(user_id,group_id,title,favorited,model_id,approval,strength) VALUES (?,?,?,?,?,?,?)
                """).params(user, group, title, favorite, model, policy, strength).update(key, "id");
        return owned(user, Objects.requireNonNull(key.getKey()).longValue(), false);
    }

    private void requireReply(long chat,long message) {
        jdbc.sql("SELECT id FROM agent_chat_message WHERE chat_id=? AND id=? AND role='ASSISTANT'")
                .params(chat,message).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    @Transactional
    public void feedback(long user,long chat,long message,boolean liked) {
        owned(user,chat,true);
        requireReply(chat,message);
        jdbc.sql("UPDATE agent_chat_message SET details=JSON_SET(COALESCE(details,JSON_OBJECT()),'$.liked',CAST(? AS JSON)) WHERE chat_id=? AND id=?")
                .params(Boolean.toString(liked),chat,message).update();
    }

    @Transactional
    public Chat branch(long user,long chat,long through) {
        lockOwner(user);
        var source=owned(user,chat,true);
        requireReply(chat,through);
        var form=json.createObjectNode().put("title",source.title().codePoints().limit(52)
                .collect(StringBuilder::new,StringBuilder::appendCodePoint,StringBuilder::append).toString()+" · 分支")
                .put("approval",source.approval()).put("strength",source.strength())
                .put("modelId",source.modelId()).put("groupId",source.groupId());
        var fork=create(user,form);
        var messages=jdbc.sql("SELECT id FROM agent_chat_message WHERE chat_id=? AND id<=? ORDER BY id")
                .params(chat,through).query(Long.class).list();
        for (long message:messages) {
            var key=new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO agent_chat_message(chat_id,role,text,details,attachments,created_at)
                    SELECT ?,role,text,JSON_REMOVE(details,'$.liked'),attachments,created_at
                    FROM agent_chat_message WHERE chat_id=? AND id=?
                    """).params(fork.id(),chat,message).update(key,"id");
            jdbc.sql("""
                    INSERT INTO agent_chat_attachment(message_id,file_index,contents)
                    SELECT ?,file_index,contents FROM agent_chat_attachment WHERE message_id=?
                    """).params(Objects.requireNonNull(key.getKey()).longValue(),message).update();
        }
        return fork;
    }

    @Transactional
    public Chat patch(long user, long id, ObjectNode form) {
        lockOwner(user);
        var before = owned(user, id, true);
        String title = field(form, "title", before.title(), 120, false);
        String policy = approval(field(form, "approval", before.approval(), 20, false));
        String strength = strength(field(form, "strength", before.strength(), 12, false));
        Long currentModel = before.modelId() == null ? null : Long.valueOf(before.modelId());
        Long currentGroup = before.groupId() == null ? null : Long.valueOf(before.groupId());
        Long model = form.has("modelId") ? ownedModel(user, nullableId(form, "modelId", currentModel)) : currentModel;
        Long group = form.has("groupId") ? ownedGroup(user, nullableId(form, "groupId", currentGroup)) : currentGroup;
        jdbc.sql("""
                UPDATE agent_chat SET group_id=?,title=?,favorited=?,model_id=?,approval=?,strength=? WHERE id=? AND user_id=?
                """).params(group, title, favorite(form, before.favorited()), model, policy, strength, id, user).update();
        return owned(user, id, false);
    }

    @Transactional
    public void delete(long user, long id) {
        var chat = owned(user, id, true);
        requireIdle(chat);
        jdbc.sql("DELETE FROM agent_chat WHERE id=? AND user_id=?").params(id, user).update();
    }

    @Transactional(readOnly = true)
    public List<Group> groups(long user) {
        return jdbc.sql("SELECT id,name FROM agent_chat_group WHERE user_id=? ORDER BY name,id")
                .param(user).query((rs, row) -> new Group(rs.getString(1), rs.getString(2))).list();
    }

    @Transactional
    public Group createGroup(long user, String name) {
        lockOwner(user);
        String cleaned = nonblank(name, 100, "请输入分组名称，最多 100 个字符");
        var key = new GeneratedKeyHolder();
        try {
            jdbc.sql("INSERT INTO agent_chat_group(user_id,name) VALUES (?,?)")
                    .params(user, cleaned).update(key, "id");
        } catch (DuplicateKeyException ex) {
            throw ApiException.conflict("AGENT_GROUP_NAME_EXISTS", "已经有同名分组");
        }
        return new Group(String.valueOf(Objects.requireNonNull(key.getKey()).longValue()), cleaned);
    }

    @Transactional
    public Group renameGroup(long user, long id, String name) {
        lockOwner(user);
        ownedGroup(user, id);
        String cleaned = nonblank(name, 100, "请输入分组名称，最多 100 个字符");
        try {
            jdbc.sql("UPDATE agent_chat_group SET name=? WHERE id=? AND user_id=?").params(cleaned, id, user).update();
        } catch (DuplicateKeyException ex) {
            throw ApiException.conflict("AGENT_GROUP_NAME_EXISTS", "已经有同名分组");
        }
        return new Group(Long.toString(id), cleaned);
    }

    @Transactional
    public void deleteGroup(long user, long id) {
        lockOwner(user);
        if (jdbc.sql("DELETE FROM agent_chat_group WHERE id=? AND user_id=?").params(id, user).update() == 0) {
            throw ApiException.notFound();
        }
    }

    @Transactional
    public Run begin(long user, long id, String text, List<AttachmentInput> files) {
        return begin(user,id,text,files,null);
    }

    @Transactional
    public Run begin(long user,long id,String text,List<AttachmentInput> files,JsonNode references) {
        String message = text == null ? "" : text.strip();
        var attached = validateAttachments(files);
        if (message.length() > MAX_PROMPT_LENGTH || message.isEmpty() && attached.isEmpty()) {
            throw ApiException.badRequest("AGENT_INVALID_MESSAGE", "请输入消息或添加附件，单条消息最多 20000 字符");
        }
        var chat = owned(user, id, true);
        requireIdle(chat);
        if (pending(id) != null) throw ApiException.conflict("AGENT_PENDING", "请先处理当前待确认事项");
        if (attached.isEmpty() && message.matches("(?i)(再次执行|再执行一次|重新执行|重试|再试一次|重新尝试|retry|try again)[。！!]?")) {
            // Re-plan the last explicit relink, never replay tool output or reuse a decision.
            for(var previous:history(id).reversed()) {
                if(!"USER".equals(previous.role()) || previous.details()!=null && "DECISION".equals(previous.details().path("phase").asText())) continue;
                if(AgentIntent.directoryRequest(previous.text())!=null) message=previous.text();
                break;
            }
        }
        if (DEFAULT_TITLE.equals(chat.title())) {
            String title = message.isEmpty() ? attached.getFirst().name() : message.lines().findFirst().orElse(DEFAULT_TITLE);
            jdbc.sql("""
                    UPDATE agent_chat SET title=?
                    WHERE id=? AND user_id=? AND NOT EXISTS (SELECT 1 FROM agent_chat_message WHERE chat_id=?)
                    """).params(title.substring(0, title.offsetByCodePoints(0, Math.min(34, title.codePointCount(0, title.length())))),
                             id, user, id).update();
        }
        Long source = null;
        // Resolve references only inside this chat. A newer batch always supersedes the previous one.
        boolean reuseFiles=message.matches("(?is).*(附件|刚才的文件|上次的文件|刚才发的文件|上一批文件|attached files?|attachments?).*");
        if (attached.isEmpty() && (reuseFiles || WorkspaceSubtitleImports.mayReferToFiles(message))) {
            source = jdbc.sql("""
                    SELECT id FROM (
                        SELECT id, role, JSON_LENGTH(attachments) AS file_count FROM agent_chat_message
                        WHERE chat_id=? ORDER BY id DESC LIMIT 18
                    ) recent WHERE role='USER' AND file_count>0 ORDER BY id DESC LIMIT 1
                    """).param(id).query(Long.class).optional().orElse(null);
            if (!reuseFiles && source != null && !WorkspaceSubtitleImports.requested(message, filesForRun(id, source))) source = null;
        }
        long written = insertMessage(id, "USER", message, references, attached);
        if (!attached.isEmpty()) source = written;
        var state = new RunState(chat.modelId(), chat.approval(), chat.strength(), source, null, null);
        String token = reserve(user, id, state);
        return run(token, owned(user, id, false), id, state, attached);
    }

    @Transactional
    public Run claim(long user, long id, String pendingId, String decision) {
        var chat = owned(user, id, true);
        requireIdle(chat);
        var item = pending(id);
        if (item == null || !item.view().id().equals(pendingId)) {
            throw ApiException.conflict("AGENT_PENDING_CHANGED", "该事项已处理，请刷新聊天");
        }
        String answer = nonblank(decision, 4_000, "请输入回答");
        String displayed = "decline".equals(answer) && "RELINK_RESULT".equals(item.payload().path("step").asText()) ? "跳过重新链接" : answer;
        if ("IMPORT_SUBMIT".equals(item.payload().path("step").asText()) && answer.matches("rematch:(?:0|[1-9][0-9]{0,2}):[1-9][0-9]{0,18}")) {
            int index = Integer.parseInt(answer.split(":")[1]);
            String name = null;
            for (var file : item.payload().path("items")) {
                if (file.path("index").asInt(-1) == index) name = file.path("name").asText();
            }
            if (name == null) throw ApiException.badRequest("AGENT_INVALID_DECISION", "请选择本批次中的字幕");
            displayed = "为「" + name + "」重新指定资源";
        } else if ("RELINK_RESULT".equals(item.payload().path("step").asText()) && !"decline".equals(answer)) {
            if (!answer.matches("[0-9]{1,9}(?:,[0-9]{1,9}){0,10}")) throw ApiException.badRequest("AGENT_INVALID_DECISION","桌面端匹配结果无效");
            var values=java.util.Arrays.stream(answer.split(",")).map(Integer::parseInt).toList();
            int total=item.payload().path("files").size();
            if (values.getFirst()>total || values.size()-1>total-values.getFirst()
                    || values.stream().skip(1).anyMatch(index->index>=total) || values.stream().skip(1).distinct().count()!=values.size()-1) {
                throw ApiException.badRequest("AGENT_INVALID_DECISION","桌面端匹配数量无效");
            }
            displayed="已选择本地目录并完成匹配";
        } else if (!item.view().options().isEmpty()) {
            displayed = item.view().options().stream().filter(option -> option.value().equals(answer))
                    .findFirst().orElseThrow(() -> ApiException.badRequest("AGENT_INVALID_DECISION", "请选择有效选项")).label();
        }
        var attached = filesForRun(id, item.attachmentMessageId());
        var state = new RunState(chat.modelId(), chat.approval(), chat.strength(), item.attachmentMessageId(), item.payload(), answer);
        String token = reserve(user, id, state);
        // Consume under the same chat lock before the caller performs any nontransactional work.
        jdbc.sql("DELETE FROM agent_chat_pending WHERE chat_id=? AND id=?").params(id, pendingId).update();
        if (!"CLIENT_UPLOAD".equals(item.view().kind())) insertMessage(id, "USER", displayed, json.createObjectNode().put("phase","DECISION"), List.of());
        return run(token, owned(user, id, false), id, state, attached);
    }

    @Transactional
    public Run activeRun(long user, long id, String token) {
        var saved = lockedRun(user, id, token);
        if (saved == null) return null;
        extendRun(user, id, token);
        return run(token, owned(user, id, false), id, saved, filesForRun(id, saved.attachmentMessageId()));
    }

    @Transactional
    public void append(long user, long id, String token, Output message) {
        requireRun(user, id, token);
        writeOutput(id, message);
        extendRun(user, id, token);
    }

    @Transactional
    public Conversation finish(long user, long id, String token, List<Output> messages, PendingInput next) {
        var saved = requireRun(user, id, token);
        for (var message : messages == null ? List.<Output>of() : messages) {
            writeOutput(id, message);
        }
        if (next != null) savePending(id, next, saved.attachmentMessageId());
        release(user, id, token);
        return conversation(user, id);
    }

    @Transactional
    public Conversation fail(long user, long id, String token, long execution, String stage, String publicText) {
        if (lockedRun(user, id, token) == null) return null;
        var open = jdbc.sql("""
                SELECT started.details FROM agent_chat_message started
                WHERE started.chat_id = :chat AND started.role = 'TOOL'
                  AND started.details->>'$.executionId' = :execution
                  AND started.details->>'$.stage' = 'RUNNING'
                  AND NOT EXISTS (SELECT 1 FROM agent_chat_message finished
                    WHERE finished.chat_id = started.chat_id AND finished.id > started.id AND finished.role = 'TOOL'
                      AND finished.details->>'$.callId' = started.details->>'$.callId')
                ORDER BY started.id
                """).param("chat",id).param("execution",Long.toString(execution)).query(String.class).list();
        for (String raw : open) {
            var started = parse(raw);
            var terminal = json.createObjectNode().put("callId",started.path("callId").asText())
                    .put("tool",started.path("tool").asText()).put("stage",stage);
            terminal.putObject("output").put("message",publicText);
            writeOutput(id,new Output("TOOL","",terminal));
        }
        insertMessage(id, "ASSISTANT", boundedOutput(publicText), null, List.of());
        release(user, id, token);
        return conversation(user, id);
    }

    private Run run(String token, Chat chat, long id, RunState state, List<AttachmentInput> attached) {
        var snapshot = new Chat(chat.id(), chat.title(), chat.groupId(), chat.favorited(), state.modelId(),
                state.approval(), state.strength() == null ? "BALANCED" : state.strength(), chat.updatedAt(), chat.busy());
        return new Run(token, snapshot, history(id), attached, state.payload(), state.decision());
    }

    private void writeOutput(long id, Output message) {
        if (!Set.of("ASSISTANT", "TOOL").contains(message.role())) throw new IllegalArgumentException("Invalid agent message role");
        insertMessage(id, message.role(), boundedOutput(message.text()), message.details(), List.of());
    }

    // Tool traces can push the original question out of the short model window.
    // Only a failed practice request in this same owned conversation can be retried.
    String failedPractice(long user,long chat) {
        var rows=jdbc.sql("""
                SELECT m.role,m.text,m.details FROM agent_chat_message m
                JOIN agent_chat c ON c.id=m.chat_id WHERE c.user_id=? AND c.id=? AND m.role IN ('USER','ASSISTANT')
                ORDER BY m.id DESC LIMIT 14
                """).params(user,chat).query((rs,n)->new History(rs.getString(1),rs.getString(2),parse(rs.getString(3)))).list();
        boolean failed=false;
        for(var item:rows) {
            var info=item.details();
            if (info!=null && (info.hasNonNull("practiceRoundId") || info.hasNonNull("practices"))) return null;
            if (info!=null && "DECISION".equals(info.path("phase").asText())) {
                if(!failed)return null;
                continue;
            }
            if ("ASSISTANT".equals(item.role())) {
                if (MISSED_TOOL.equals(item.text()) || item.text().startsWith("暂时无法完成剩余步骤。当前请求未明确授权此项修改")
                        || info!=null && info.path("retryPractice").asBoolean())
                    failed=true;
                else if (info==null || !"PLAN".equals(info.path("phase").asText())) return null;
            } else if (!PracticeScope.retry(item.text())) {
                return failed && AgentIntent.explicitWrite(AgentTool.CREATE_PRACTICE,item.text()) ? item.text() : null;
            }
        }
        return null;
    }

    private List<History> history(long id) {
        return jdbc.sql("""
                SELECT role,text,details FROM (
                    SELECT id,role,LEFT(text, 4000) AS text,details FROM agent_chat_message WHERE chat_id=?
                    ORDER BY id DESC LIMIT 18
                ) recent ORDER BY id
                """).param(id).query((rs, row) -> new History(rs.getString(1), rs.getString(2), parse(rs.getString(3)))).list();
    }

    private List<AttachmentInput> filesForRun(long chat, Long message) {
        if (message == null) return List.of();
        var files = jdbc.sql("SELECT attachments FROM agent_chat_message WHERE id=? AND chat_id=?")
                .params(message, chat).query(String.class).optional().map(this::attachments).orElseGet(List::of);
        if (files.stream().noneMatch(file -> file.content() == null && !"VIDEO".equals(file.kind()))) return files;
        var restored = new ArrayList<>(files);
        jdbc.sql("SELECT file_index,contents FROM agent_chat_attachment WHERE message_id=?")
                .param(message).query(rs -> {
                    while (rs.next()) {
                        int index = rs.getInt("file_index");
                        var file = files.get(index);
                        byte[] content = rs.getBytes("contents");
                        String value = binary(file) ? Base64.getEncoder().encodeToString(content) : new String(content, StandardCharsets.UTF_8);
                        restored.set(index, new AttachmentInput(file.name(), value, file.kind(), file.size()));
                    }
                    return restored;
                });
        return List.copyOf(restored);
    }

    private Chat owned(long user, long id, boolean lock) {
        return jdbc.sql(CHAT_FIELDS + " WHERE id=? AND user_id=?" + (lock ? " FOR UPDATE" : ""))
                .params(id, user).query(this::mapChat).optional().orElseThrow(ApiException::notFound);
    }

    private Chat mapChat(ResultSet rs, int row) throws SQLException {
        return new Chat(rs.getString("id"), rs.getString("title"), rs.getString("group_id"),
                rs.getBoolean("favorited"), rs.getString("model_id"), rs.getString("approval"), rs.getString("strength"),
                rs.getTimestamp("updated_at").toInstant(), rs.getBoolean("busy"));
    }

    private Long ownedGroup(long user, Long id) {
        if (id == null) return null;
        return jdbc.sql("SELECT id FROM agent_chat_group WHERE id=? AND user_id=? FOR SHARE")
                .params(id, user).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    private Long ownedModel(long user, Long id) {
        if (id == null) return null;
        return jdbc.sql("""
                SELECT m.id FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE m.id=? AND p.user_id=? AND m.enabled AND p.enabled
                  AND p.api_protocol='OPENAI_COMPATIBLE' AND JSON_CONTAINS(m.capabilities_json, JSON_QUOTE('TEXT'))
                FOR SHARE
                """).params(id, user).query(Long.class).optional().orElseThrow(() ->
                    ApiException.badRequest("AGENT_MODEL_INVALID", "请选择当前账户启用的文本模型"));
    }

    private StoredPending pending(long id) {
        return jdbc.sql("SELECT id,kind,tool,title,description,options,payload,attachment_message_id FROM agent_chat_pending WHERE chat_id=?")
                .param(id).query((rs, row) -> {
                    String kind = rs.getString("kind");
                    var payload = parse(rs.getString("payload"));
                    var data = "CLIENT_UPLOAD".equals(kind) ? json.createObjectNode()
                            .put("folderId", payload.path("folderId").asText(null))
                            .put("folderName", payload.path("folderName").asText(null)) : null;
                    if (data != null) {
                        var names = data.putArray("videoNames");
                        for (var item : payload.path("videoNames")) {
                            if (item.isTextual()) names.add(item.asText());
                        }
                    }
                    if ("PLAYER".equals(payload.path("step").asText())) {
                        data=json.createObjectNode().put("videoId",payload.path("videoId").asText())
                                .put("action",payload.path("action").asText()).put("value",payload.path("value").asDouble());
                    }
                    if ("CHANGES".equals(payload.path("step").asText())) {
                        data=json.createObjectNode().put("preview",payload.path("batch").path("preview").asText());
                    }
                    if ("RELINK_RESULT".equals(payload.path("step").asText())) {
                        data=json.createObjectNode().put("directory",payload.path("directory").asText(""));
                        data.set("files",payload.path("files"));
                    }
                    if ("IMPORT_SUBMIT".equals(payload.path("step").asText())) {
                        data = json.createObjectNode();
                        data.set("subtitleFiles", WorkspaceSubtitleImports.publicRows(payload.path("items")));
                    }
                    if ("BATCH_SUBMIT".equals(payload.path("step").asText())) {
                        data = json.createObjectNode();
                        var videos = data.putArray("batchVideos");
                        for (var candidate : payload.path("batch").path("videos")) {
                            videos.addObject().put("id", candidate.path("id").asText())
                                    .put("title", candidate.path("title").asText());
                        }
                    }
                    return new StoredPending(new Pending(rs.getString("id"), kind,
                            rs.getString("tool"), rs.getString("title"), rs.getString("description"),
                            decode(rs.getString("options"), new TypeReference<List<Option>>() {}), data), payload,
                            rs.getObject("attachment_message_id", Long.class));
                }).optional().orElse(null);
    }

    private void savePending(long id, PendingInput input, Long attachmentMessageId) {
        if (!Set.of("APPROVAL", "QUESTION", "CLIENT_UPLOAD").contains(input.kind())) throw new IllegalArgumentException("Invalid pending request");
        var options = input.options() == null ? List.<Option>of() : List.copyOf(input.options());
        var values = new HashSet<String>();
        if (options.size() > 16 || "APPROVAL".equals(input.kind()) && options.isEmpty()) {
            throw new IllegalArgumentException("Invalid pending choices");
        }
        for (var option : options) {
            if (option.value() == null || option.value().isBlank() || option.value().length() > 120
                    || option.label() == null || option.label().isBlank() || option.label().length() > 250
                    || !values.add(option.value())) throw new IllegalArgumentException("Invalid pending option");
        }
        jdbc.sql("""
                INSERT INTO agent_chat_pending(id,chat_id,kind,tool,title,description,options,payload,attachment_message_id)
                VALUES (?,?,?,?,?,?,?,?,?)
                """).params(UUID.randomUUID().toString(), id, input.kind(),
                    input.tool() == null || input.tool().isBlank() ? "" : nonblank(input.tool(), 40, "工具名称无效"), nonblank(input.title(), 120, "名称无效"),
                    nonblank(input.description(), 4000, "请补充问题或操作说明"),
                    encode(options), encode(input.payload() == null ? json.createObjectNode() : input.payload()), attachmentMessageId).update();
    }

    private long insertMessage(long id, String role, String text, JsonNode details, List<AttachmentInput> attached) {
        var key = new GeneratedKeyHolder();
        // Keep large texts out of the conversation query. Old inline text remains readable.
        var metadata = attached.stream().map(file -> new Attachment(file.name(), file.size(), file.kind())).toList();
        jdbc.sql("INSERT INTO agent_chat_message(chat_id,role,text,details,attachments) VALUES (?,?,?,?,?)")
                .params(id, role, text, details == null ? null : encode(details), encode(metadata)).update(key, "id");
        long message = Objects.requireNonNull(key.getKey()).longValue();
        for (int i = 0; i < attached.size(); i++) {
            var file = attached.get(i);
            if (file.content() != null) {
                byte[] bytes = binary(file) ? Base64.getDecoder().decode(file.content()) : file.content().getBytes(StandardCharsets.UTF_8);
                jdbc.sql("INSERT INTO agent_chat_attachment(message_id,file_index,contents) VALUES (?,?,?)")
                        .params(message, i, bytes).update();
            }
        }
        return message;
    }

    private void lockOwner(long user) {
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE")
                .param(user).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    private void requireIdle(Chat chat) {
        if (chat.busy()) throw ApiException.conflict("AGENT_BUSY", "当前聊天正在执行任务");
    }

    private String reserve(long user, long id, RunState state) {
        String token = UUID.randomUUID().toString();
        jdbc.sql("""
                UPDATE agent_chat SET run_token=?,run_until=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 10 MINUTE),run_state=?
                WHERE id=? AND user_id=?
                """).params(token, encode(state), id, user).update();
        return token;
    }

    private RunState lockedRun(long user, long id, String token) {
        if (token == null) return null;
        return jdbc.sql("SELECT run_state FROM agent_chat WHERE id=? AND user_id=? AND run_token=? FOR UPDATE")
                .params(id, user, token).query(String.class).optional()
                .map(value -> decode(value, new TypeReference<RunState>() {})).orElse(null);
    }

    private RunState requireRun(long user, long id, String token) {
        var saved = lockedRun(user, id, token);
        if (saved == null) throw ApiException.conflict("AGENT_RUN_CHANGED", "任务已变更，请刷新聊天");
        return saved;
    }

    private void extendRun(long user, long id, String token) {
        jdbc.sql("""
                UPDATE agent_chat SET run_until=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 10 MINUTE)
                WHERE id=? AND user_id=? AND run_token=?
                """).params(id, user, token).update();
    }

    private void release(long user, long id, String token) {
        jdbc.sql("UPDATE agent_chat SET run_token=NULL,run_until=NULL,run_state=NULL WHERE id=? AND user_id=? AND run_token=?")
                .params(id, user, token).update();
    }

    private static List<AttachmentInput> validateAttachments(List<AttachmentInput> submitted) {
        if (submitted == null) return List.of();
        if (submitted.size() > MAX_FILES) throw invalidAttachments();
        int totalBytes = 0;
        var normalized = new ArrayList<AttachmentInput>();
        for (var file : submitted) {
            if (file == null || file.name() == null || file.name().isBlank() || file.name().length() > 240
                    || file.name().contains("/") || file.name().contains("\\")
                    || file.name().chars().anyMatch(Character::isISOControl)) throw invalidAttachments();
            String name = file.name().toLowerCase(Locale.ROOT);
            int dot = name.lastIndexOf('.');
            String extension = dot < 1 ? "" : name.substring(dot + 1);
            String kind = file.kind() == null ? "TEXT" : file.kind();
            if ("VIDEO".equals(kind)) {
                if (!VIDEO_EXTENSIONS.contains(extension) || file.size() == null || file.size() <= 0
                        || file.content() != null && !file.content().isEmpty()) throw invalidAttachments();
                normalized.add(new AttachmentInput(file.name(), null, "VIDEO", file.size()));
                continue;
            }
            if (file.content() == null || file.content().isEmpty()) throw invalidAttachments();
            if ("TEXT".equals(kind)) {
                if (file.content().length() > MAX_FILE_BYTES || file.content().indexOf(0) >= 0) throw invalidAttachments();
                int size = bytes(file.content());
                totalBytes += size;
                if (size > MAX_FILE_BYTES || totalBytes > MAX_ATTACHMENT_BYTES) throw invalidAttachments();
                normalized.add(new AttachmentInput(file.name(), file.content(), "TEXT", (long) size));
                continue;
            }
            if (!binary(file) || file.content().length() > (MAX_FILE_BYTES + 2) / 3 * 4) throw invalidAttachments();
            byte[] data;
            try {
                data = Base64.getDecoder().decode(file.content());
            } catch (IllegalArgumentException invalid) {
                throw invalidAttachments();
            }
            totalBytes += data.length;
            if (data.length == 0 || data.length > MAX_FILE_BYTES || totalBytes > MAX_ATTACHMENT_BYTES) throw invalidAttachments();
            String normalizedKind = AgentDocuments.mediaType(data).startsWith("image/") ? "IMAGE" : "FILE";
            normalized.add(new AttachmentInput(file.name(), Base64.getEncoder().encodeToString(data), normalizedKind, (long) data.length));
        }
        return List.copyOf(normalized);
    }

    static boolean binary(AttachmentInput file) {
        return "FILE".equals(file.kind()) || "IMAGE".equals(file.kind());
    }

    record AttachmentData(String name, String type, byte[] contents) {}

    @Transactional(readOnly = true)
    AttachmentData attachment(long user, long chat, long message, int index, boolean preview) {
        owned(user, chat, false);
        var files = jdbc.sql("SELECT attachments FROM agent_chat_message WHERE chat_id=? AND id=?")
                .params(chat, message).query(String.class).optional().map(this::attachments)
                .orElseThrow(ApiException::notFound);
        if (index < 0 || index >= files.size()) throw ApiException.notFound();
        var file = files.get(index);
        if ("TEXT".equals(file.kind()) && file.content() != null) return new AttachmentData(file.name(), "text/plain;charset=UTF-8",
                file.content().getBytes(StandardCharsets.UTF_8));
        byte[] data = jdbc.sql("SELECT contents FROM agent_chat_attachment WHERE message_id=? AND file_index=?")
                .params(message, index).query((row, i) -> row.getBytes(1)).optional().orElseThrow(ApiException::notFound);
        if ("TEXT".equals(file.kind())) return new AttachmentData(file.name(), "text/plain;charset=UTF-8", data);
        if (preview && file.name().toLowerCase(Locale.ROOT).endsWith(".docx")) {
            String sample = AgentDocuments.attachmentText(new AttachmentInput(file.name(), Base64.getEncoder().encodeToString(data),
                    file.kind(), file.size()));
            if (!sample.isBlank()) return new AttachmentData(file.name(), "text/plain;charset=UTF-8", sample.getBytes(StandardCharsets.UTF_8));
        }
        return new AttachmentData(file.name(), AgentDocuments.mediaType(data), data);
    }

    @Transactional(readOnly = true)
    AgentDocuments.Document document(long user, long chat, long message) {
        owned(user, chat, false);
        var object = jdbc.sql("SELECT details FROM agent_chat_message WHERE chat_id=? AND id=? AND role='ASSISTANT'")
                .params(chat, message).query(String.class).optional().map(this::parse).orElseThrow(ApiException::notFound);
        var document = object.path("document");
        String markdown = document.path("markdown").asText("");
        if (markdown.isBlank()) throw ApiException.notFound();
        return new AgentDocuments.Document(document.path("title").asText("学习资料"), markdown);
    }

    private List<AttachmentInput> attachments(String stored) {
        return decode(stored, new TypeReference<List<AttachmentInput>>() {});
    }

    private static ApiException invalidAttachments() {
        return ApiException.badRequest("AGENT_INVALID_ATTACHMENTS", "每条消息可附加 200 个文件。非音视频附件单个不超过 4 MiB，合计不超过 12 MiB。请检查文件名、格式和大小。");
    }

    private static int bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Unable to encode chat state", ex); }
    }

    private JsonNode parse(String value) {
        if (value == null) return null;
        try { return json.readTree(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Unreadable chat state", ex); }
    }

    private <T> T decode(String value, TypeReference<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Unreadable chat state", ex); }
    }

    private static String field(ObjectNode form, String key, String fallback, int limit, boolean allowBlank) {
        if (!form.has(key)) return fallback;
        var node = form.get(key);
        if (node.isTextual() && node.asText().length() <= limit) {
            String value = node.asText().strip();
            if (allowBlank || !value.isEmpty()) return value;
        }
        throw ApiException.badRequest("AGENT_INVALID_FIELD", "请检查聊天设置");
    }

    private static Long nullableId(ObjectNode form, String key, Long fallback) {
        if (!form.has(key)) return fallback;
        if (form.get(key).isNull()) return null;
        String value = field(form, key, "", 20, true);
        if (value.isEmpty()) return null;
        return ProviderService.numericId(value);
    }

    private static String strength(String value) {
        if (!STRENGTHS.contains(value)) throw ApiException.badRequest("AGENT_INVALID_FIELD", "请选择有效的思考强度");
        return value;
    }

    private static String approval(String value) {
        if (!APPROVALS.contains(value)) throw ApiException.badRequest("AGENT_INVALID_APPROVAL", "请选择有效的批准设置");
        return value;
    }

    private static boolean favorite(ObjectNode form, boolean fallback) {
        if (!form.has("favorited")) return fallback;
        var node = form.get("favorited");
        if (!node.isBoolean()) throw ApiException.badRequest("AGENT_INVALID_FIELD", "收藏状态无效");
        return node.asBoolean();
    }

    private static String nonblank(String value, int limit, String error) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.isEmpty() || cleaned.length() > limit) throw ApiException.badRequest("AGENT_INVALID_FIELD", error);
        return cleaned;
    }

    private static String boundedOutput(String value) {
        if (value == null) return "";
        if (value.length() <= MAX_OUTPUT_LENGTH) return value;
        int cutoff = MAX_OUTPUT_LENGTH;
        if (Character.isHighSurrogate(value.charAt(cutoff - 1))) cutoff--;
        return value.substring(0, cutoff);
    }
}
