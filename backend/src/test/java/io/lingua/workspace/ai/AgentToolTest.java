package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class AgentToolTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void readLoopAllowsOnlyReadToolsAndHonorsPagination() {
        var refs = json.createArrayNode();
        for (var tool : AgentTool.values()) {
            var input = json.createObjectNode().put("tool", tool.name());
            assertThat(AgentPlanValidator.validPlan(input, refs, true))
                    .as(tool.name()).isEqualTo(tool.readable());
            assertThat(AgentPlanValidator.validPlan(input.put("page", 2), refs, true))
                    .as(tool.name()).isEqualTo(tool.paged());
            if (tool.writes()) assertThat(tool.readable()).isFalse();
        }
        assertThat(AgentTool.RESOLVED_ACTIONS).noneMatch(t -> t.target == AgentTool.Target.NONE);
    }

    @Test
    void referencesFromHistoryAndToolObservationsMustMatchResourceType() throws Exception {
        var evidence = json.readTree("""
            [{"references":{"folders":[{"id":"71"}]}},{"data":{"videos":[{"id":"9"}]}}]
            """);
        assertThat(AgentEvidence.referenceId(AgentTool.RELINK_FOLDER, "71", evidence)).isEqualTo("71");
        assertThat(AgentEvidence.referenceId(AgentTool.FAVORITE_VIDEO, "71", evidence)).isNull();
        assertThat(AgentEvidence.referenceId(AgentTool.RELINK_FOLDER, "9", evidence)).isNull();
        assertThat(AgentEvidence.referenceId(AgentTool.READ_SUBTITLES, "9", evidence)).isEqualTo("9");
        assertThat(AgentEvidence.referenceId(AgentTool.SEARCH_VIDEOS, "9", evidence)).isNull();
    }

    @Test
    void persistedPlanRetainsToolNamesAndOptionalFields() throws Exception {
        var saved = json.readTree("""
            {"tool":"READ_SUBTITLES","query":"Lesson","language":"en","targetLanguage":"zh-CN",
             "strength":"BALANCED","startMs":1200,"endMs":5000,"source":"VIDEO",
             "request":"查看字幕","recognitionModelId":null,"page":3}
            """);
        var plan = json.treeToValue(saved, AgentPlan.class);
        assertThat(plan.tool()).isEqualTo(AgentTool.READ_SUBTITLES);
        assertThat(plan.source()).isEqualTo(AgentPlan.Source.VIDEO);
        assertThat(plan.page()).isEqualTo(3);
        assertThat(json.readTree(json.writeValueAsString(plan))).isEqualTo(saved);
    }
}
