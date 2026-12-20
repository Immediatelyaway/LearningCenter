package io.lingua.workspace.ai;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/agent")
class WorkspaceAgentController {
    record Scene(String time, String caption, String selection, String before, String after, String playback, Boolean player, Long capturedAt) {}
    record Options(Double temperature,Integer capacity,Integer budget,Integer steps,Boolean nativeTools) {
        Options {
            if (temperature!=null && (!Double.isFinite(temperature) || temperature<0 || temperature>2)
                    || capacity!=null && (capacity<4096 || capacity>256000)
                    || budget!=null && (budget<1024 || budget>512000)
                    || steps!=null && (steps<1 || steps>24)) {
                throw new IllegalArgumentException("Invalid agent options");
            }
        }
    }
    record Turn(String text, List<AgentChatStore.AttachmentInput> attachments, String contextVideoId, Scene scene, Options options) {
        Turn(String text,List<AgentChatStore.AttachmentInput> attachments,String video,Scene scene) { this(text,attachments,video,scene,null); }
        Turn(String text,List<AgentChatStore.AttachmentInput> attachments,String video) { this(text,attachments,video,null); }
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
