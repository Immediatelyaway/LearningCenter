package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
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

    @PostMapping("/chats")
    @ResponseStatus(HttpStatus.CREATED)
    AgentChatStore.Chat create(Principal principal, @RequestBody ObjectNode form) {
        return store.create(Auth.userId(principal), form);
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
