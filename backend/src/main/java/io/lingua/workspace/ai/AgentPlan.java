package io.lingua.workspace.ai;

/** Immutable wire format used when an interrupted turn is resumed. */
record AgentPlan(AgentTool tool, String query, String language, String targetLanguage, String strength, Long startMs, Long endMs,
            Source source, String request, String recognitionModelId, int page) {
    enum Source { LIBRARY, VIDEO, ATTACHMENTS, BRIEF }

    AgentPlan(AgentTool tool,String query,String language,String targetLanguage,String strength,Long startMs,Long endMs,Source source,String request,String recognitionModelId) {
        this(tool,query,language,targetLanguage,strength,startMs,endMs,source,request,recognitionModelId,1);
    }
    AgentPlan page(int n) {return new AgentPlan(tool,query,language,targetLanguage,strength,startMs,endMs,source,request,recognitionModelId,n);}
    AgentPlan(AgentTool tool, String query, String language, String targetLanguage, String strength, Long startMs, Long endMs) {
        this(tool, query, language, targetLanguage, strength, startMs, endMs, null, null);
    }
    AgentPlan(AgentTool tool, String query, String language, String targetLanguage, String strength, Long startMs, Long endMs, Source source, String request) {
        this(tool, query, language, targetLanguage, strength, startMs, endMs, source, request, null);
    }
    AgentPlan withQuery(String value) { return new AgentPlan(tool, value, language, targetLanguage, strength, startMs, endMs, source, request, recognitionModelId,page); }
    AgentPlan withStrength(String value) { return new AgentPlan(tool, query, language, targetLanguage, value, startMs, endMs, source, request, recognitionModelId,page); }
    AgentPlan withRequest(String value) { return new AgentPlan(tool, query, language, targetLanguage, strength, startMs, endMs, source, value, recognitionModelId,page); }
    static AgentPlan of(AgentTool tool,String query) { return new AgentPlan(tool,query,"en","","BALANCED",null,null); }
}
