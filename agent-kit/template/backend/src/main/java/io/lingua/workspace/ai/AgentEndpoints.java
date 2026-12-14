package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.task.TaskService;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class AgentEndpoints {
    private final AgentChatStore store;
    private final TaskService tasks;
    private final JdbcClient db;
    private final ObjectMapper json;
    private final ProviderService providers;

    AgentEndpoints(AgentChatStore store, TaskService tasks, JdbcClient db, ObjectMapper json, ProviderService providers) {
        this.store=store;
        this.tasks=tasks;
        this.db=db;
        this.json=json;
        this.providers=providers;
    }

    @GetMapping("/agent/session")
    Map<String,Object> session(Principal principal) throws Exception {
        long user=Auth.userId(principal);
        var value=db.sql("SELECT COALESCE(preferences,'{}') FROM sys_user WHERE id=?")
                .param(user).query(String.class).single();
        return Map.of("id", Long.toString(user), "preferences", json.readTree(value));
    }

    @PatchMapping("/agent/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void save(Principal principal, @RequestBody ObjectNode patch) {
        long user=Auth.userId(principal);
        patch.retain("agentStrength","agentModelId","recognition");
        if (patch.toString().length()>4096 || (patch.has("agentStrength") &&
                !Set.of("FAST","BALANCED","PRECISE").contains(patch.path("agentStrength").asText()))) {
            throw ApiException.badRequest("INVALID_PREFERENCES","偏好设置无效");
        }
        var model=patch.path("agentModelId").asText("");
        if (!model.isBlank()) providers.snapshot(user,ProviderService.numericId(model),"ASSISTANT");
        db.sql("UPDATE sys_user SET preferences=JSON_MERGE_PATCH(COALESCE(preferences,JSON_OBJECT()),?) WHERE id=?")
                .params(patch.toString(),user).update();
    }

    @GetMapping("/ai/recognition-capabilities")
    Map<String,Object> capabilities(Principal principal) {
        return Map.of("available",false,"whisperEnabled",false,"ocrEnabled",false,"modes",List.of(),
                "providerAsrEnabled",providers.hasAsrModel(Auth.userId(principal)),
                "localOllamaUrl",providers.localOllamaUrl());
    }

    record Model(String id,String name,String provider,boolean vision) {}
    @GetMapping("/agent/models")
    Map<String,List<Model>> models(Principal principal) {
        return Map.of("items",db.sql("""
                SELECT m.id,m.display_name,p.name,JSON_CONTAINS(m.capabilities_json,JSON_QUOTE('VISION'))
                FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE p.user_id=? AND p.enabled AND m.enabled AND p.api_protocol='OPENAI_COMPATIBLE'
                  AND JSON_CONTAINS(m.capabilities_json,JSON_QUOTE('TEXT'))
                ORDER BY p.name,m.display_name,m.id
                """).param(Auth.userId(principal)).query((rs,n) ->
                    new Model(rs.getString(1),rs.getString(2),rs.getString(3),rs.getBoolean(4))).list());
    }

    record Turn(String text,List<AgentChatStore.AttachmentInput> attachments) {}
    record Decision(String pendingId,String decision) {}

    @Transactional
    @PostMapping("/agent/chats/{chat}/turns")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AgentChatStore.Conversation turn(Principal principal,@PathVariable long chat,@RequestBody Turn input) {
        long user=Auth.userId(principal);
        return queue(user,chat,store.begin(user,chat,input.text(),input.attachments()));
    }

    @Transactional
    @PostMapping("/agent/chats/{chat}/resolve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AgentChatStore.Conversation resolve(Principal principal,@PathVariable long chat,@RequestBody Decision input) {
        long user=Auth.userId(principal);
        return queue(user,chat,store.claim(user,chat,input.pendingId(),input.decision()));
    }

    private AgentChatStore.Conversation queue(long user,long chat,AgentChatStore.Run run) {
        tasks.enqueue(user,chat,ChatWorker.TYPE,json.createObjectNode().put("token",run.token())
                .put("title","智能体对话"),"chat-"+chat+"-"+run.token());
        return store.conversation(user,chat);
    }
}
