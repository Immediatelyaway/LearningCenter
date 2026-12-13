package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import java.util.Locale;
import static io.lingua.workspace.ai.AgentEvidence.referenceId;

/** Validate model output before it reaches tool dispatch. Execution still checks ownership. */
final class AgentPlanValidator {
    private AgentPlanValidator() {}

    static String toolName(JsonNode plan) {
        return plan.path("tool").asText("").strip().toUpperCase(Locale.ROOT);
    }

    static boolean validPlan(JsonNode plan, JsonNode trusted, boolean followUp) {
        String name = toolName(plan);
        if (followUp && "FINISH".equals(name)) return true;
        AgentTool tool;
        try { tool = AgentTool.valueOf(name); }
        catch (IllegalArgumentException invalid) { return false; }
        if (tool==AgentTool.APPLY_CHANGES) {
            if (followUp || !trusted.isArray() || trusted.isEmpty()) return false;
            try {WorkspaceChanges.parse(plan.path("business"),trusted.get(trusted.size()-1).path("text").asText(""),trusted); return true;}
            catch (ApiException invalid) {return false;}
        }
        if (plan.hasNonNull("page") && (!plan.path("page").isInt() || plan.path("page").asInt()<1 || plan.path("page").asInt()>2000
                || !tool.paged() && plan.path("page").asInt()!=1)) return false;
        if (tool == AgentTool.BATCH_RECOGNIZE || followUp && !tool.readable()) return false;
        if (tool == AgentTool.CREATE_PRACTICE || tool == AgentTool.CREATE_PLAN) {
            var business = plan.path("business");
            return business.isObject() && business.toString().length() <= 32_000;
        }
        for (String key : List.of("query","language","targetLanguage","strength","source")) {
            if (plan.hasNonNull(key) && !plan.path(key).isTextual()) return false;
        }
        for (String key : List.of("startMs","endMs")) {
            if (plan.hasNonNull(key) && (number(plan.path(key)) == null || plan.path(key).asLong() < 0)) return false;
        }
        if (plan.hasNonNull("startMs") && plan.hasNonNull("endMs") && plan.path("endMs").asLong() <= plan.path("startMs").asLong()) return false;
        if (!plan.hasNonNull("resourceId")) return true;
        var resource = plan.get("resourceId");
        return (resource.isTextual() || resource.isIntegralNumber())
                && (resource.asText().isBlank() || referenceId(tool,resource.asText(),trusted) != null);
    }

    static Long number(JsonNode value) { return value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null; }
}
