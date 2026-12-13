package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/agent")
class AgentChatController {
    private final AgentChatStore store;

    AgentChatController(AgentChatStore store) {
        this.store = store;
    }

    record GroupInput(String name) {}

    @GetMapping("/chats")
    List<AgentChatStore.Chat> chats(Principal principal, @RequestParam(required=false) String q) {
        return store.chats(Auth.userId(principal), q);
    }

    @GetMapping("/chats/{id}")
    AgentChatStore.Conversation conversation(Principal principal, @PathVariable long id) {
        return store.conversation(Auth.userId(principal), id);
    }

    @GetMapping("/chats/{chat}/messages/{message}/attachments/{index}")
    ResponseEntity<byte[]> attachment(Principal principal, @PathVariable long chat, @PathVariable long message,
                                      @PathVariable int index, @RequestParam(defaultValue="false") boolean preview) {
        var attachment = store.attachment(Auth.userId(principal), chat, message, index, preview);
        return file(attachment.name(), attachment.type(), attachment.contents());
    }

    @GetMapping("/chats/{chat}/messages/{message}/document")
    ResponseEntity<byte[]> document(Principal principal, @PathVariable long chat, @PathVariable long message,
                                    @RequestParam(defaultValue="md") String format) {
        var document = store.document(Auth.userId(principal), chat, message);
        return switch (format) {
            case "md" -> file(document.filename("md"), "text/markdown;charset=UTF-8",
                    document.content().getBytes(StandardCharsets.UTF_8));
            case "docx" -> file(document.filename("docx"),
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document", AgentDocuments.word(document));
            default -> throw ApiException.badRequest("AGENT_FILE_FORMAT", "请选择 Markdown 或 Word 格式");
        };
    }

    private static ResponseEntity<byte[]> file(String name, String type, byte[] data) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type)).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(data);
    }

    @PostMapping("/chats")
    @ResponseStatus(HttpStatus.CREATED)
    AgentChatStore.Chat create(Principal principal, @RequestBody ObjectNode form) {
        return store.create(Auth.userId(principal), form);
    }

    @PostMapping("/chats/{id}/messages/{message}/branch")
    @ResponseStatus(HttpStatus.CREATED)
    AgentChatStore.Chat branch(Principal principal,@PathVariable long id,@PathVariable long message) {
        return store.branch(Auth.userId(principal),id,message);
    }

    record Feedback(boolean liked) {}

    @PatchMapping("/chats/{id}/messages/{message}/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void feedback(Principal principal,@PathVariable long id,@PathVariable long message,@RequestBody Feedback feedback) {
        store.feedback(Auth.userId(principal),id,message,feedback.liked());
    }

    @PatchMapping("/chats/{id}")
    AgentChatStore.Chat patch(Principal principal, @PathVariable long id, @RequestBody ObjectNode form) {
        return store.patch(Auth.userId(principal), id, form);
    }

    @DeleteMapping("/chats/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        store.delete(Auth.userId(principal), id);
    }

    @GetMapping("/groups")
    List<AgentChatStore.Group> groups(Principal principal) {
        return store.groups(Auth.userId(principal));
    }

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    AgentChatStore.Group createGroup(Principal principal, @RequestBody GroupInput form) {
        return store.createGroup(Auth.userId(principal), form.name());
    }

    @PatchMapping("/groups/{id}")
    AgentChatStore.Group renameGroup(Principal principal, @PathVariable long id, @RequestBody GroupInput form) {
        return store.renameGroup(Auth.userId(principal), id, form.name());
    }

    @DeleteMapping("/groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteGroup(Principal principal, @PathVariable long id) {
        store.deleteGroup(Auth.userId(principal), id);
    }
}
