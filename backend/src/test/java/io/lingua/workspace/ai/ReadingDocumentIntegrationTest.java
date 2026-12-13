package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DirtiesContext
@SpringBootTest(properties={"workspace.ai.allowed-private-hosts=127.0.0.1", "workspace.ai.free-translation-enabled=false"})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ReadingDocumentIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc http;
    private static final String ROOT = "/api/v1/documents";

    @BeforeEach
    void accounts() {
        jdbc.sql("DELETE FROM sys_user WHERE id IN (921,922)").update();
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(921,'reading-one','reading-one@example.test','hash','First'),
                      (922,'reading-two','reading-two@example.test','hash','Second')
                """).update();
    }

    private ObjectNode sample() throws Exception {
        return (ObjectNode) json.readTree("""
                {"title":"  阅读课  ","format":"DOCX","content":{
                    "version":1,
                    "doc":{"type":"doc","content":[
                      {"type":"heading","attrs":{"level":3},"content":[{"type":"text","text":"Lesson 1"}]},
                      {"type":"paragraph","content":[
                        {"type":"text","text":"Illustration","marks":[{"type":"underline"},{"type":"highlight"}]},
                        {"type":"formula","attrs":{"latex":"x^2","display":false}}]}]},
                    "notes":[{"body":"Private note"}],"words":["illustration"]}}
                """);
    }

    private MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Object payload) throws Exception {
        return request.contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(payload)).with(user("921")).with(csrf());
    }

    private String create() throws Exception {
        var form = sample();
        var saved = http.perform(body(post(ROOT),form))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.title").value("阅读课"))
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.updatedAt").isString())
                .andReturn().getResponse().getContentAsByteArray();
        var document = json.readTree(saved).path("data");
        assertThat(document.path("content")).isEqualTo(form.path("content"));
        return ROOT + "/" + document.path("id").asText();
    }

    @Test
    void roundTripMetadataAndRejectConcurrentChangesOrOtherAccounts() throws Exception {
        String path = create();
        http.perform(get(ROOT).with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].format").value("DOCX"))
                .andExpect(jsonPath("$.data[0].content").doesNotExist());
        http.perform(get(ROOT).with(user("922"))).andExpect(jsonPath("$.data").isEmpty());
        http.perform(get(path).with(user("922"))).andExpect(status().isNotFound());
        var update = sample().put("revision",1).put("title","第一课");
        http.perform(body(put(path),update).with(user("922"))).andExpect(status().isNotFound());
        http.perform(body(post(path+"/assist"),json.createObjectNode().put("action","SUMMARY").put("text","Test"))
                .with(user("922"))).andExpect(status().isNotFound());
        http.perform(delete(path).with(user("922")).with(csrf())).andExpect(status().isNotFound());
        http.perform(body(put(path),update)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(2));
        http.perform(body(put(path),update.put("title","旧页面"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_CONFLICT"));
        http.perform(get(path).with(user("921"))).andExpect(jsonPath("$.data.title").value("第一课"))
                .andExpect(jsonPath("$.data.content.notes[0].body").value("Private note"));
        http.perform(delete(path).with(user("921")).with(csrf())).andExpect(status().isNoContent());
        http.perform(get(path).with(user("921"))).andExpect(status().isNotFound());
    }

    @Test
    void metadataOnlyResponsesOmitContentButRetainTheFullDocument() throws Exception {
        var form = sample();
        var created = http.perform(body(post(ROOT + "?summary=true"),form))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.content").doesNotExist())
                .andReturn().getResponse().getContentAsByteArray();
        String path = ROOT + "/" + json.readTree(created).at("/data/id").asText();
        form.put("revision",1).put("title","新的标题");
        http.perform(body(put(path + "?summary=true"),form))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").doesNotExist())
                .andExpect(jsonPath("$.data.revision").value(2))
                .andExpect(jsonPath("$.data.title").value("新的标题"))
                .andExpect(jsonPath("$.data.updatedAt").isString());
        http.perform(get(path).with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.doc.content[1].content[1].attrs.latex").value("x^2"));
    }

    @Test
    void rejectsInvalidEditorStateAndNeverImplicitlyForwardsToFreeProvider() throws Exception {
        http.perform(body(post(ROOT),sample().put("format","HTML"))).andExpect(status().isBadRequest());
        var invalid = sample();
        ((ObjectNode) invalid.path("content")).put("version",2);
        http.perform(body(post(ROOT),invalid)).andExpect(status().isBadRequest());
        for (String field : List.of("href","src")) {
            var unsafe = sample();
            ((ObjectNode) unsafe.at("/content/doc/content/0/attrs"))
                    .put(field,field.equals("href") ? "javascript:alert(1)" : "https://invalid.example/track");
            http.perform(body(post(ROOT),unsafe)).andExpect(status().isBadRequest());
        }
        String path = create() + "/assist";
        var request = json.createObjectNode().put("action","ASK").put("text","Bilingual");
        http.perform(body(post(path),request)).andExpect(status().isBadRequest());
        http.perform(body(post(path),request.put("question","什么意思？"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_REQUIRED"));
        http.perform(body(post(path),request.put("action","TRANSLATE"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_REQUIRED"));
        http.perform(body(post(path),request.put("modelId","free"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FREE_TRANSLATION_DISABLED"));
        http.perform(body(post(path),request.put("text","x".repeat(6001)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENT_ASSIST_INPUT"));
    }

    @Test
    void readingToolsUseOnlyTheSelectedExcerptAndRespectBoundTranslationAndModelOwnership() throws Exception {
        String path = create() + "/assist";
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var prompts = new CopyOnWriteArrayList<String>();
        server.createContext("/v1/chat/completions", exchange -> {
            var payload = json.readTree(exchange.getRequestBody());
            var prompt = payload.at("/messages/0/content").asText();
            prompts.add(prompt);
            var response = json.createObjectNode();
            String answer;
            if (prompt.contains("targetLanguage")) {
                answer = prompt.contains("Wrong count") ? "{\"texts\":[\"少一段\"]}" : "{\"texts\":[\"猫\",\"狗\"]}";
            } else if (prompt.contains("sectionNotes")) answer = "完整总结";
            else if (prompt.contains("长文中的一节")) answer = prompt.contains("last-section") ? "末节" : "首节";
            else answer = "阅读回答";
            response.putArray("choices").addObject().putObject("message").put("content",answer);
            var bytes = json.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200,bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            jdbc.sql("""
                    INSERT INTO ai_provider(id,user_id,name,provider_type,api_protocol,base_url,timeout_ms,extra_config_json)
                    VALUES(400,921,'First','CUSTOM','OPENAI_COMPATIBLE',?,5000,JSON_OBJECT()),
                          (401,922,'Other','CUSTOM','OPENAI_COMPATIBLE','https://example.test/v1',5000,JSON_OBJECT())
                    """).param("http://127.0.0.1:"+server.getAddress().getPort()+"/v1").update();
            jdbc.sql("""
                    INSERT INTO ai_model(id,provider_id,model_identifier,display_name,capabilities_json)
                    VALUES (9001,400,'reader','Reader',JSON_ARRAY('TEXT')),
                           (9002,401,'other','Other',JSON_ARRAY('TEXT'))
                    """).update();
            jdbc.sql("INSERT INTO ai_model_binding(user_id,purpose,model_id) VALUES(921,'TRANSLATION',9001)").update();
            jdbc.sql("""
                    INSERT INTO user_preference(user_id,preferences_json,layout_json)
                    VALUES(921,JSON_OBJECT('agentModelId','9001'),JSON_OBJECT())
                    """).update();

            var request = json.createObjectNode().put("action","ANNOTATE").put("text","Only the selection");
            http.perform(body(post(path),request)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.text").value("阅读回答"));
            assertThat(prompts.getFirst()).contains("Only the selection").doesNotContain("Private note","Lesson 1");
            http.perform(body(post(path),request.put("action","ASK").put("question","具体指什么？")))
                    .andExpect(status().isOk());
            assertThat(prompts.getLast()).contains("具体指什么？");
            http.perform(body(post(path),request.put("modelId","9002"))).andExpect(status().isNotFound());
            assertThat(prompts).hasSize(2);
            request.remove("modelId");
            String source = "start-section " + "a".repeat(19_985) + "🌞last-section";
            assertThat(String.join("",ReadingAssistant.sections(source))).isEqualTo(source);
            http.perform(body(post(path),request.put("action","SUMMARY").put("text",source)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.text").value("完整总结"));
            assertThat(prompts.getLast()).contains("首节","末节");
            assertThat(prompts).hasSize(5);

            var batch = json.createObjectNode().put("action","TRANSLATE").put("sourceLanguage","auto")
                    .put("targetLanguage","zh-CN");
            batch.putArray("texts").add("Cat").add("Dog");
            http.perform(body(post(path),batch)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.texts[0]").value("猫"))
                    .andExpect(jsonPath("$.data.texts[1]").value("狗"));
            assertThat(prompts.getLast()).contains("Cat","Dog","zh-CN");
            batch.putArray("texts").add("Cat").add("Wrong count");
            http.perform(body(post(path),batch)).andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("AI_MODEL_FORMAT_INVALID"));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM ai_model_usage WHERE user_id=921").query(Long.class).single())
                    .isEqualTo(prompts.size());
        } finally {
            server.stop(0);
        }
    }
}
