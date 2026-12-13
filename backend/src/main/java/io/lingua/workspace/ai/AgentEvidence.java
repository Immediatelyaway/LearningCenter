package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;

/** Bounded references carried between steps. A numeric id alone never establishes its type. */
final class AgentEvidence {
    private AgentEvidence() {}

    record Observation(String call, AgentTool tool, String text, JsonNode data) {}

    static String referenceId(AgentTool tool, String id, JsonNode trusted) {
        return switch (tool.target) {
            case NONE -> null;
            case FOLDER -> contains(trusted, "folders", id) ? id : null;
            case VIDEO -> contains(trusted, "videos", id) ? id : null;
        };
    }

    static boolean contains(JsonNode trusted, String group, String id) {
        if (!id.matches("[1-9][0-9]{0,17}")) return false;
        for (var ref : trusted) {
            var data = ref.has("data") ? ref.path("data") : ref.path("references");
            for (var item : data.path(group)) {
                if (id.equals(item.path("id").asText())) return true;
            }
        }
        return false;
    }

    static ObjectNode compactEvidence(JsonNode data, boolean includeCues) {
        var compact = JsonNodeFactory.instance.objectNode();
        if (data == null) return compact;
        for (String key : List.of("total","count","page","hasMore","sampled","videoId","videoTitle","trackId","eligibleWords","vocabularyLevels")) {
            if (data.hasNonNull(key)) compact.set(key,data.get(key));
        }
        if (includeCues) for (String key : List.of("studyProgress","materials","practice")) {
            if (data.hasNonNull(key)) compact.set(key,data.get(key));
        }
        for (String key : (includeCues ? List.of("videos","folders","documents","plans","tags","cues") : List.of("videos","folders","documents","plans","tags"))) {
            var rows = data.path(key);
            if (!rows.isArray() || rows.isEmpty()) continue;
            var output = compact.putArray(key);
            for (var row : rows) {
                if (output.size() >= 8) break;
                output.add(row);
            }
        }
        return compact;
    }

    static ObjectNode flowReferences(List<Observation> observations) {
        var result = JsonNodeFactory.instance.objectNode();
        for (String key : List.of("videos","folders","documents","plans","tags","cues")) {
            var unique = new LinkedHashMap<String,JsonNode>();
            for (var observation : observations) {
                var source = observation.data();
                for (var row : source.path(key)) {
                    var item = row.deepCopy();
                    if ("cues".equals(key) && item instanceof ObjectNode cue) {
                        for (String field : List.of("videoId","videoTitle","trackId")) {
                            if (!cue.hasNonNull(field) && source.hasNonNull(field)) cue.set(field,source.get(field));
                        }
                    }
                    String identity = "cues".equals(key) ? item.path("videoId").asText() + ":" + item.path("startMs").asText() + ":" + item.path("text").asText()
                            : item.path("id").asText();
                    unique.putIfAbsent(identity,item);
                }
            }
            if (!unique.isEmpty()) result.putArray(key).addAll(unique.values().stream().limit(12).toList());
        }
        return result;
    }

}
