package io.lingua.workspace.ai;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ModelUsageController {
    private final ModelUsage usage;

    ModelUsageController(ModelUsage usage) {
        this.usage = usage;
    }

    @GetMapping("/api/v1/ai/model-usage")
    ModelUsage.Summary modelUsage(Principal principal, @RequestParam(defaultValue = "30") int days) {
        return usage.summary(Auth.userId(principal), days);
    }
}
