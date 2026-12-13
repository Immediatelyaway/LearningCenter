package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReadingImportTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void titleLevelCanBeCorrectedButCaptionsAndCrossPageTextAreProtected() throws Exception {
        var input = json.readTree("""
                {"format":"PDF","blocks":[
                    {"index":0,"page":1,"type":"heading3","text":"Abstract","hints":["bold","section"]},
                    {"index":1,"page":1,"type":"paragraph","text":"We studied"},
                    {"index":2,"page":1,"type":"paragraph","text":"wrapped words.","canJoin":true,"hints":["endsSentence"]},
                    {"index":3,"page":2,"type":"paragraph","text":"Different page","canJoin":true},
                    {"index":4,"page":2,"type":"paragraph","text":"Figure 2: caption","hints":["caption"]}
                ]}
                """);
        var batch = ReadingImport.validate(input);
        assertThat(batch.validChanges(json.readTree("""
                {"changes":[{"index":0,"action":"heading","level":1,"reason":"Title"},{"index":2,"action":"join","reason":"Wrapped line"}]}
                """))).isTrue();
        assertThat(batch.validChanges(json.readTree("""
                {"changes":[{"index":3,"action":"join","reason":"Cross-page"}]}
                """))).isFalse();
        assertThat(batch.validChanges(json.readTree("""
                {"changes":[{"index":4,"action":"heading","level":1,"reason":"Caption"}]}
                """))).isFalse();
        assertThat(batch.validChanges(json.readTree("""
                {"changes":[{"index":2,"action":"join","reason":"Wrapped line","text":"Substituted"}]}
                """))).isFalse();
        assertThat(batch.prompt(input.path("blocks"))).contains("同一原稿页", "图表题注", "原始格式为 PDF");
    }

    @Test
    void scannedParagraphsJoinWithinTheirBoundariesAndPreserveStructuralMarkdown() throws Exception {
        var page=json.readTree("""
                {"blocks":[{"paragraph":["原文。","下一句"]},{"paragraph":["Follow-","up. More","evidence."]},{"markdown":"- A\\n- B"}]}
                """);
        assertThat(ReadingImport.pageMarkdown(page)).isEqualTo("原文。下一句\n\nFollow-up. More evidence.\n\n- A\n- B");
        assertThat(ReadingImport.validPage(json.readTree("{\"blocks\":[{\"paragraph\":[7]}]}"))).isFalse();
        assertThat(ReadingImport.pageMarkdown(json.readTree("{\"markdown\":\"Legacy\"}"))).isEqualTo("Legacy");
    }

    @Test
    void rejectsAssetPayloadsAndUnexpectedMetadataBeforeTheModelCall() throws Exception {
        for (String block : new String[]{
                "{\"index\":0,\"type\":\"locked\",\"text\":\"data:image/png;base64,AAA\"}",
                "{\"index\":0,\"type\":\"paragraph\",\"text\":\"test\",\"hints\":[\"model instruction\"]}",
                "{\"index\":0,\"type\":\"paragraph\",\"text\":\"test\",\"page\":801}",
                "{\"index\":0,\"type\":\"paragraph\",\"text\":\"test\",\"extra\":\"content\"}"}) {
            var input = json.readTree("{\"format\":\"PDF\",\"blocks\":["+block+"]}");
            assertThatThrownBy(() -> ReadingImport.validate(input)).isInstanceOf(ApiException.class);
        }
    }
}
