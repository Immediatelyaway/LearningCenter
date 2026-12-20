package io.lingua.workspace.reading;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.ai.ReadingAssistant;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/documents")
class ReadingDocumentController {
    private final ReadingDocumentStore documents;
    private final ReadingAssistant assistant;

    ReadingDocumentController(ReadingDocumentStore documents, ReadingAssistant assistant) {
        this.documents = documents;
        this.assistant = assistant;
    }

    @GetMapping
    List<ReadingDocumentStore.Summary> list(Principal principal) {
        return documents.list(Auth.userId(principal));
    }

    record Favorite(String text) {}

    @PostMapping("/favorites")
    ReadingDocumentStore.Document favorite(Principal principal, @RequestBody Favorite request) {
        return documents.favorite(Auth.userId(principal),request.text());
    }

    @GetMapping("/{id}")
    ReadingDocumentStore.Document read(Principal principal, @PathVariable long id) {
        return documents.read(Auth.userId(principal), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ReadingDocumentStore.Document create(Principal principal, @RequestBody ReadingDocumentStore.Create input,
                                         @RequestParam(defaultValue="false") boolean summary) {
        return documents.create(Auth.userId(principal), input, summary);
    }

    @PutMapping("/{id}")
    ReadingDocumentStore.Document update(Principal principal, @PathVariable long id,
                                         @RequestBody ReadingDocumentStore.Update input,
                                         @RequestParam(defaultValue="false") boolean summary) {
        return documents.update(Auth.userId(principal), id, input, summary);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        documents.delete(Auth.userId(principal), id);
    }

    // Import previews operate entirely on the supplied batch. Only POST /documents persists a document.
    @PostMapping("/organize")
    JsonNode organize(Principal principal, @RequestBody JsonNode request) {
        return assistant.organize(Auth.userId(principal),request);
    }

    @PostMapping("/recognize-page")
    JsonNode recognizePage(Principal principal, @RequestBody JsonNode request) {
        return assistant.recognizePage(Auth.userId(principal),request);
    }

    @PostMapping("/{id}/assist")
    ReadingAssistant.Answer assist(Principal principal, @PathVariable long id,
                                   @RequestBody ReadingAssistant.Request request) {
        long user = Auth.userId(principal);
        documents.requireOwned(user,id);
        return assistant.assist(user,request);
    }
}
