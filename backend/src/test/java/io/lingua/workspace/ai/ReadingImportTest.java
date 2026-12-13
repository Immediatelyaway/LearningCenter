package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReadingImportTest {
    private final ObjectMapper json = new ObjectMapper();

    private ObjectNode document(String format) {
        var request = json.createObjectNode().put("format",format);
        var blocks = request.putArray("blocks");
        blocks.addObject().put("index",0).put("type","heading2").put("text","A real title");
        blocks.addObject().put("index",1).put("type","locked").put("text","Table");
        blocks.addObject().put("index",2).put("type","paragraph").put("text","Chapter 1: Observation");
        blocks.addObject().put("index",4).put("type","paragraph").put("text","This is");
        blocks.addObject().put("index",5).put("type","paragraph").put("text","a new sentence.");
        return request;
    }

    private ObjectNode change(int index, String action) {
        return json.createObjectNode().put("index",index).put("action",action).put("reason","版面线索");
    }

    private ObjectNode result(JsonNode... edits) {
        ObjectNode result = json.createObjectNode();
        result.putArray("changes").addAll(List.of(edits));
        return result;
    }

    @Test
    void formatAndBlockTypesConstrainTheProposals() {
        for (String format : List.of("PDF","DOCX","TXT","MD")) {
            var policy = ReadingImport.validate(document(format));
            assertThat(policy.validChanges(result())).isTrue();
            assertThat(policy.validChanges(result(change(2,"heading").put("level",6)))).isTrue();
            assertThat(policy.validChanges(result(change(5,"join")))).isEqualTo(format.equals("PDF") || format.equals("TXT"));
            assertThat(policy.validChanges(result(change(0,"paragraph")))).isEqualTo(format.equals("PDF"));
            for (String action : List.of("heading","join","paragraph")) {
                var edit = change(1,action);
                if (action.equals("heading")) edit.put("level",3);
                assertThat(policy.validChanges(result(edit))).isFalse();
            }
        }
    }

    @Test
    void noDeletionRewritingOrConflictingSuggestionsCanEscapeTheValidator() {
        var policy = ReadingImport.validate(document("PDF"));
        var heading = change(4,"heading").put("level",2);
        var join = change(5,"join");
        for (var response : List.of(
                result(change(3,"heading").put("level",1)), result(change(0,"heading").put("level",1)),
                result(change(4,"join")), result(change(2,"join")), result(change(4,"paragraph")),
                result(change(4,"remove")), result(change(2,"replace").put("text","invented")),
                result(change(2,"heading")), result(change(2,"heading").put("level",0)),
                result(change(2,"heading").put("level",7)), result(change(2,"heading").put("level","2")),
                result(join,heading), result(heading,join),result(heading,heading),
                result(heading.deepCopy().put("text","rewritten")), result(join.deepCopy().put("level",0)),
                result(join.deepCopy().put("reason"," ")), result(join.deepCopy().put("reason","x".repeat(161))),
                result(join.deepCopy().put("index","5")), result(join.deepCopy().put("index",5.0)),
                result(join.deepCopy().put("index",4_294_967_301L)), result().put("html","<p>rewrite</p>"))) {
            assertThat(policy.validChanges(response)).as("%s",response).isFalse();
        }
    }

    @Test
    void rejectsMalformedOrExcessiveInputBeforeContactingAnyModel() {
        var tooMany = document("MD");
        for (int i=6; i<=81; i++) tooMany.withArray("blocks").addObject().put("index",i).put("text","x").put("type","paragraph");
        assertThatThrownBy(() -> ReadingImport.validate(tooMany)).isInstanceOf(ApiException.class);
        for (var invalidBlock : List.of(json.createObjectNode().put("index",1),json.createObjectNode().put("index",-4),
                json.createObjectNode().put("index","4"),json.createObjectNode().put("text","x".repeat(12001)),
                json.createObjectNode().put("text"," "),json.createObjectNode().put("type","heading7"),
                json.createObjectNode().put("image","private"))) {
            var request = document("DOCX");
            ((ObjectNode)request.at("/blocks/3")).setAll(invalidBlock);
            assertThatThrownBy(() -> ReadingImport.validate(request)).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(() -> ReadingImport.validate(document("HTML"))).isInstanceOf(ApiException.class);
    }

    @Test
    void doesNotInventAResultForUnreadablePages() {
        assertThat(ReadingImport.validPage(json.createObjectNode().put("markdown",""))).isTrue();
        assertThat(ReadingImport.validPage(json.createObjectNode().put("markdown","x").put("next","continue"))).isFalse();
        assertThat(ReadingImport.validPage(json.createObjectNode().put("markdown","x".repeat(100_001)))).isFalse();
        assertThat(ReadingImport.validPage(json.createObjectNode().put("markdown",1))).isFalse();
        assertThat(ReadingImport.validPage(json.createObjectNode().put("markdown","a\0b"))).isFalse();
    }
}
