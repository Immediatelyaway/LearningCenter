package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiResponse;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai")
class ProviderController {
    private final ProviderService providers;

    ProviderController(ProviderService providers) { this.providers = providers; }

    @GetMapping("/providers")
    List<ProviderService.Provider> list(Principal principal) { return providers.list(Auth.userId(principal)); }

    @PostMapping("/providers")
    @ResponseStatus(HttpStatus.CREATED)
    ProviderService.Provider create(Principal principal, @RequestBody ObjectNode form) {
        return providers.save(Auth.userId(principal), null, form);
    }

    @GetMapping("/providers/{id}")
    ProviderService.Provider get(Principal principal, @PathVariable long id) {
        return providers.get(Auth.userId(principal), id);
    }

    @PatchMapping("/providers/{id}")
    ProviderService.Provider update(Principal principal, @PathVariable long id, @RequestBody ObjectNode form) {
        return providers.save(Auth.userId(principal), id, form);
    }

    @DeleteMapping("/providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) { providers.delete(Auth.userId(principal), id); }

    @PostMapping("/providers/{id}/test")
    Map<String, String> test(Principal principal, @PathVariable long id, @RequestBody(required = false) ObjectNode form) {
        return providers.test(Auth.userId(principal), id, form == null ? null : form.path("modelId").asText(null),
                form == null ? null : form.path("purpose").asText(null));
    }

    @PostMapping("/providers/{id}/discover-models")
    ApiResponse.Page<Map<String, String>> discover(Principal principal, @PathVariable long id) {
        return providers.discover(Auth.userId(principal), id);
    }

    @GetMapping("/providers/{id}/models")
    List<ProviderService.Model> models(Principal principal, @PathVariable long id) {
        return providers.models(Auth.userId(principal), id);
    }

    @PostMapping("/providers/{id}/models")
    @ResponseStatus(HttpStatus.CREATED)
    ProviderService.Model createModel(Principal principal, @PathVariable long id, @RequestBody ObjectNode form) {
        return providers.saveModel(Auth.userId(principal), id, null, form);
    }

    @PatchMapping("/models/{id}")
    ProviderService.Model updateModel(Principal principal, @PathVariable long id, @RequestBody ObjectNode form) {
        return providers.saveModel(Auth.userId(principal), null, id, form);
    }

    @DeleteMapping("/models/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteModel(Principal principal, @PathVariable long id) { providers.deleteModel(Auth.userId(principal), id); }

    @GetMapping("/model-bindings")
    Map<String, String> bindings(Principal principal) { return providers.bindings(Auth.userId(principal)); }

    @PutMapping("/model-bindings")
    Map<String, String> bind(Principal principal, @RequestBody Map<String, String> form) {
        return providers.bind(Auth.userId(principal), form);
    }
}
