package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.task.TaskExecution;
import java.util.List;

/** Bind one graph to an owned run. Only opaque state generated here goes into a pending approval. */
final class GraphExchange {
    final ObjectNode state;
    final ObjectMapper json;
    final TaskExecution task;
    final AgentRuntimeClient runtime;
    final ObjectNode identity;
    private boolean dispatched;

    GraphExchange(ObjectMapper json,AgentRuntimeClient runtime,TaskExecution task,AgentChatStore.Run run,boolean resume) {
        this.json=json;
        this.runtime=runtime;
        this.task=task;
        dispatched=resume;
        state=resume ? (ObjectNode)run.payload().path("graph").deepCopy() : json.createObjectNode()
                .put("run",run.token()).put("model",run.chat().modelId());
        if (!resume) state.putArray("refs");
        identity=json.createObjectNode().put("user",String.valueOf(task.task().userId()))
                .put("chat",String.valueOf(task.task().resourceId())).put("run",state.path("run").asText());
    }

    JsonNode start(ObjectNode input) {
        return runtime.advance(identity.deepCopy().set("start",input),task);
    }

    JsonNode next(JsonNode result) {
        return runtime.advance(identity.deepCopy().put("expected",state.path("expected").asText()).set("result",result),task);
    }

    void boundary(JsonNode step) {
        state.put("expected",step.path("expected").asText());
        state.put("name",step.path("name").asText());
        state.set("args",step.path("args"));
        state.set("stats",step.path("stats"));
        dispatched=true;
    }

    boolean started(){return dispatched;}

    AgentChatStore.PendingInput suspend(AgentChatStore.PendingInput pending) {
        var payload=(ObjectNode)pending.payload().deepCopy();
        payload.set("graph",state);
        return new AgentChatStore.PendingInput(pending.kind(),pending.tool(),pending.title(),pending.description(),pending.options(),payload);
    }

    void close() {
        try { runtime.advance(identity.deepCopy().put("cancel",true),null); }
        catch (AgentRuntimeClient.Offline ignored) { /* Expiry also covers process failure. */ }
    }

    ObjectNode reply(String text,boolean ok) {return json.createObjectNode().put("ok",ok).put("text",text);}

    void observe(JsonNode evidence) {
        ArrayNode refs=(ArrayNode)state.path("refs");
        refs.addObject().set("data",evidence);
        if (refs.size()>12)refs.remove(0);
    }

    static ObjectNode startBody(ObjectMapper json,String model,String goal,JsonNode history,JsonNode scene,
                                List<AgentChatStore.AttachmentInput> files,String strength,JsonNode options) {
        var body=json.createObjectNode().put("goal",goal).put("model",model);
        var turns=body.putArray("history");
        for(int n=Math.max(0,history.size()-9);n<history.size()-1;n++) turns.add(history.get(n));
        if(scene.isObject()) {
            ObjectNode current=scene.deepCopy();
            if(System.currentTimeMillis()-current.path("capturedAt").asLong()>300000) {
                current.remove(List.of("selection","before","after","caption","playback","time","player"));
                current.put("stale",true);
            }
            body.set("scene",current);
        }
        var attached=body.putArray("files");
        for(var file:files)attached.addObject().put("name",file.name()).put("kind",file.kind());
        body.put("steps",Integer.getInteger("lingua.agent.steps",switch(strength){case "FAST"->6;case "PRECISE"->16;default->10;}));
        body.put("budget",Integer.getInteger("lingua.agent.tokens",65536));
        body.put("capacity",Integer.getInteger("lingua.agent.context",32768));
        body.put("output_limit",Integer.getInteger("lingua.agent.output",2048));
        body.put("native",Boolean.parseBoolean(System.getProperty("lingua.agent.native", System.getenv("LINGUA_AGENT_NATIVE"))));
        var temperature=System.getProperty("lingua.agent.temperature");
        if (temperature!=null)body.put("temperature",Double.parseDouble(temperature));
        if(options!=null) {
            for(String key:List.of("capacity","temperature","steps","budget"))
                if(options.hasNonNull(key)) body.set(key,options.get(key));
            if(options.hasNonNull("nativeTools")) body.put("native",options.path("nativeTools").asBoolean());
            body.put("output_limit",Math.min(body.path("output_limit").asInt(),body.path("capacity").asInt()/4));
        }
        return body;
    }
}
