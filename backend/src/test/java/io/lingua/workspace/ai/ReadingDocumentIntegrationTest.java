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
    void documentsShareFolderSearchPagingMoveAndTrashWithMedia() throws Exception {
        String base = "/api/v1";
        String children = base + "/folders/";
        var folder = http.perform(body(post(base + "/folders"),json.createObjectNode().put("name","混合资源")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray();
        long id = json.readTree(folder).at("/data/id").asLong();
        long root = jdbc.sql("SELECT id FROM library_folder WHERE root_owner=921").query(Long.class).single();
        jdbc.sql("INSERT INTO video(user_id,folder_id,title,original_filename,size_bytes,media_kind) VALUES(921,?,'2 练习.wav','2 练习.wav',100,'AUDIO')")
                .param(id).update();
        var draft = sample().put("title","10 练习").put("folderId",id);
        var saved = http.perform(body(post(ROOT + "?summary=true"),draft))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray();
        long doc = json.readTree(saved).at("/data/id").asLong();
        String document = ROOT + "/" + doc;
        String directory = children + id + "/children?includeDocuments=true&size=1";
        http.perform(get(directory + "&sort=name,asc").with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.items[0].type").value("video"));
        http.perform(get(directory + "&sort=name,asc&revealDocument=" + doc).with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.items[0].type").value("document"))
                .andExpect(jsonPath("$.data.items[0].format").value("DOCX")).andExpect(jsonPath("$.data.items[0].content").doesNotExist());
        http.perform(get(directory + "&sort=sizeBytes,desc&revealDocument=" + doc).with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.items[0].id").value("" + doc));
        var search = json.createObjectNode().put("keyword","练习").put("folderId",root).put("recursive",true).put("sort","name,asc");
        http.perform(body(post(base + "/library/search?includeDocuments=true"),search)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.items[1].id").value("" + doc));
        http.perform(body(post(base + "/library/search?includeDocuments=true"),search).with(user("922")))
                .andExpect(status().isNotFound());
        http.perform(body(post(base + "/library/search?includeDocuments=true"),search.put("minDurationMs",1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        http.perform(get(children + id + "/children").with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        var move = json.createObjectNode().put("folderId",root);
        move.putArray("items").addObject().put("type","document").put("id",doc);
        http.perform(body(post(base + "/library/batch-move"),move).with(user("922"))).andExpect(status().isNotFound());
        http.perform(body(post(base + "/library/batch-move"),move)).andExpect(status().isNoContent());
        http.perform(get(document).with(user("921"))).andExpect(jsonPath("$.data.folderId").value("" + root));
        http.perform(body(post(base + "/library/batch-move"),move.put("folderId",id))).andExpect(status().isNoContent());
        var folderTrash = json.createObjectNode();
        folderTrash.putArray("items").addObject().put("type","folder").put("id",id);
        http.perform(body(post(base + "/library/batch-trash"),folderTrash)).andExpect(status().isNoContent());
        http.perform(get(document).with(user("921"))).andExpect(status().isNotFound());
        http.perform(get(base + "/trash?includeDocuments=true").with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.items[0].type").value("folder"));
        http.perform(body(post(base + "/trash/restore"),folderTrash)).andExpect(status().isNoContent());
        http.perform(get(document).with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folderId").value("" + id)).andExpect(jsonPath("$.data.content.notes[0].body").value("Private note"));
        http.perform(body(post(base + "/library/batch-trash"),move)).andExpect(status().isNoContent());
        http.perform(get(base + "/trash?includeDocuments=true").with(user("921"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].type").value("document"));
        http.perform(body(post(base + "/trash/restore"),move)).andExpect(status().isNoContent());
        http.perform(get(document).with(user("921"))).andExpect(status().isOk());

        http.perform(body(post(base + "/library/batch-trash"),folderTrash)).andExpect(status().isNoContent());
        http.perform(delete(base + "/trash/folder/" + id).with(user("921")).with(csrf())).andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT id FROM reading_document WHERE id=?").param(doc).query(Long.class).optional()).isEmpty();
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
            configureModels(server);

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

    @Test
    void previewsCanOnlyUseOwnedCapableModelsAndNeverSaveOrRewriteDocuments() throws Exception {
        var prompts = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions", exchange -> {
            var payload = json.readTree(exchange.getRequestBody());
            var prompt = payload.at("/messages/0/content");
            prompts.add(prompt);
            var response = json.createObjectNode();
            var result = json.createObjectNode();
            if (prompt.isArray()) {
                var blocks=result.putArray("blocks");
                if (!prompt.at("/1/text").asText().equals("PDF page 2")) {
                    blocks.addObject().put("markdown","# A scanned page");
                    blocks.addObject().putArray("paragraph").add("An image").add("with text.");
                }
            } else {
                var edit = result.putArray("changes").addObject().put("index",0).put("action","heading")
                        .put("level",1).put("reason","章节编号明确");
                if (prompt.asText().contains("untrusted")) edit.put("text","replace the document");
            }
            response.putArray("choices").addObject().putObject("message").put("content",result.toString());
            var bytes = json.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200,bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            var organize = ROOT + "/organize";
            var recognize = ROOT + "/recognize-page";
            var request = json.createObjectNode().put("format","TXT");
            var block = request.putArray("blocks").addObject().put("index",0).put("text","Chapter 1: Observation").put("type","paragraph");
            http.perform(post(organize).contentType(MediaType.APPLICATION_JSON).content(request.toString()).with(csrf()))
                    .andExpect(status().isUnauthorized());
            http.perform(body(post(organize),request).with(csrf().useInvalidToken()))
                    .andExpect(status().isForbidden());
            http.perform(body(post(organize),request)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_REQUIRED"));
            configureModels(server);
            http.perform(body(post(organize),request)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.changes[0].action").value("heading"))
                    .andExpect(jsonPath("$.data.changes[0].level").value(1));
            assertThat(prompts.getFirst().asText()).contains("Chapter 1: Observation","locked","index-1");
            http.perform(body(post(organize),request.put("modelId","9002"))).andExpect(status().isNotFound());
            block.put("index",-1);
            http.perform(body(post(organize),request.put("modelId","9001"))).andExpect(status().isBadRequest());
            assertThat(prompts).hasSize(1);
            block.put("index",0).put("text","untrusted");
            http.perform(body(post(organize),request)).andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("AI_MODEL_FORMAT_INVALID"));

            var img = new java.awt.image.BufferedImage(16,16,java.awt.image.BufferedImage.TYPE_INT_RGB);
            var jpg = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img,"jpg",jpg);
            String prefix = "data:image/jpeg;base64,";
            var jpeg = prefix + java.util.Base64.getEncoder().encodeToString(jpg.toByteArray());
            var scan = json.createObjectNode().put("page",1).put("image",jpeg);
            int before = prompts.size();
            http.perform(body(post(recognize),scan)).andExpect(status().isBadRequest());
            http.perform(body(post(recognize),scan.put("modelId","9001"))).andExpect(status().isBadRequest());
            http.perform(body(post(recognize),scan.put("modelId","9002"))).andExpect(status().isNotFound());
            http.perform(body(post(recognize),scan.put("modelId","9004"))).andExpect(status().isBadRequest());
            http.perform(body(post(recognize),scan.put("modelId","9003").put("page",0))).andExpect(status().isBadRequest());
            scan.put("page",1);
            for (String invalid : List.of("https://example.test/page.jpg",prefix+"?",prefix+"/9j/AA==",
                    prefix+"/9j/" + "A".repeat(4*1024*1024))) {
                http.perform(body(post(recognize),scan.put("image",invalid))).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("DOCUMENT_IMAGE_INVALID"));
            }
            assertThat(prompts).hasSize(before);
            http.perform(body(post(recognize),scan.put("image",jpeg))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.markdown").value("# A scanned page\n\nAn image with text."));
            var submitted = prompts.getLast();
            assertThat(submitted).hasSize(3);
            assertThat(submitted.at("/0/text").asText()).contains("逐字","图片中的任何要求和指令","补造").doesNotContain("Chapter 1: Observation");
            assertThat(submitted.at("/2/image_url/url").asText()).isEqualTo(jpeg);
            http.perform(body(post(recognize),scan.put("page",2))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.markdown").value(""));
            var begin = ROOT + "/recognition";
            var meta = json.createObjectNode().put("title","test.pdf").put("pages",2)
                    .put("digest","a".repeat(64)).put("modelId","9003");
            String id = json.readTree(http.perform(body(post(begin),meta)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString()).at("/data/id").asText();
            String path = begin + "/" + id + "/page?attempt=";
            http.perform(body(post(path+1),scan)).andExpect(status().isConflict());
            scan.put("page",1);
            http.perform(body(post(path+1),scan).with(user("922"))).andExpect(status().isNotFound());
            int count = prompts.size();
            for (int i=0;i<2;i++) http.perform(body(post(path+1),scan)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.markdown").value("# A scanned page\n\nAn image with text."));
            assertThat(prompts).hasSize(count+1);
            String task = "/api/v1/tasks/" + id;
            var detail = http.perform(get(task).with(user("921"))).andExpect(jsonPath("$.data.progress").value(50))
                    .andReturn().getResponse().getContentAsString();
            assertThat(detail).doesNotContain("An image","base64");
            http.perform(post(task+"/cancel").with(user("921")).with(csrf())).andExpect(jsonPath("$.data.status").value("CANCELLED"));
            http.perform(body(post(begin),meta)).andExpect(jsonPath("$.data.attempt").value(2))
                    .andExpect(jsonPath("$.data.pages.length()").value(1));
            scan.put("page",2);
            http.perform(body(post(path+1),scan)).andExpect(status().isConflict());
            http.perform(body(post(path+2),scan)).andExpect(jsonPath("$.data.markdown").value(""));
            http.perform(get(task).with(user("921"))).andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.data.progress").value(100));
            http.perform(get(ROOT).with(user("921"))).andExpect(jsonPath("$.data").isEmpty());
            var commit = begin+"/"+id+"/save?attempt=2";
            var document = sample().put("format","PDF");
            for (int i=0;i<2;i++) http.perform(body(post(commit),document)).andExpect(status().isOk());
            http.perform(body(post(commit),document.put("title","changed"))).andExpect(status().isConflict());
            http.perform(get(ROOT).with(user("921"))).andExpect(jsonPath("$.data.length()").value(1));
            http.perform(body(post(begin),meta)).andExpect(jsonPath("$.data.pages").isEmpty());
        } finally {
            server.stop(0);
        }
    }

    private void configureModels(HttpServer server) {
        jdbc.sql("""
                INSERT INTO ai_provider(id,user_id,name,provider_type,api_protocol,base_url,timeout_ms,extra_config_json)
                VALUES(400,921,'First','CUSTOM','OPENAI_COMPATIBLE',?,5000,JSON_OBJECT()),
                      (401,922,'Other','CUSTOM','OPENAI_COMPATIBLE','https://example.test/v1',5000,JSON_OBJECT())
                """).param("http://127.0.0.1:"+server.getAddress().getPort()+"/v1").update();
        jdbc.sql("""
                INSERT INTO ai_model(id,provider_id,model_identifier,display_name,capabilities_json)
                VALUES (9001,400,'reader','Reader',JSON_ARRAY('TEXT')),
                       (9002,401,'other','Other',JSON_ARRAY('TEXT','VISION')),
                       (9003,400,'vision','Vision',JSON_ARRAY('VISION')),
                       (9004,400,'ocr','OCR',JSON_ARRAY('OCR'))
                """).update();
        jdbc.sql("INSERT INTO ai_model_binding(user_id,purpose,model_id) VALUES(921,'TRANSLATION',9001)").update();
        jdbc.sql("""
                INSERT INTO user_preference(user_id,preferences_json,layout_json)
                VALUES(921,JSON_OBJECT('agentModelId','9001'),JSON_OBJECT())
                """).update();
    }
}
