package io.lingua.workspace.ai;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/agent")
class WorkspaceAgentController {
    record Turn(String text, List<AgentChatStore.AttachmentInput> attachments, String contextVideoId) {
        Turn(String text,List<AgentChatStore.AttachmentInput> attachments) { this(text,attachments,null); }
    }
    record Decision(String pendingId, String decision) {}
    record UploadResult(String pendingId, List<String> videoIds) {}

    private final WorkspaceAgent agent;

    WorkspaceAgentController(WorkspaceAgent agent) { this.agent = agent; }

    @GetMapping("/models")
    WorkspaceAgent.Models models(Principal principal) {
        return agent.models(Auth.userId(principal));
    }

    @PostMapping("/chats/{chat}/turns")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AgentChatStore.Conversation turn(Principal principal, @PathVariable long chat, @RequestBody Turn input) {
        return agent.turn(Auth.userId(principal), chat, input);
    }

    @PostMapping("/chats/{chat}/resolve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AgentChatStore.Conversation resolve(Principal principal, @PathVariable long chat, @RequestBody Decision input) {
        return agent.resolve(Auth.userId(principal), chat, input);
    }

    @PostMapping("/chats/{chat}/client-upload")
    AgentChatStore.Conversation uploaded(Principal principal, @PathVariable long chat, @RequestBody UploadResult input) {
        return agent.uploaded(Auth.userId(principal), chat, input);
    }
}
