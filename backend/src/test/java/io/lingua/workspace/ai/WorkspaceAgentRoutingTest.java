package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.lingua.workspace.common.ApiException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class WorkspaceAgentRoutingTest {
    @Test
    void routesNaturalLibraryQueriesAndLeavesUnrelatedRequestsOutOfTheToolchain() {
        for (String phrase : List.of("目前我有多少视频？","请问我一共有几个视频？","我上传了多少部视频？","我的资料库有多少个视频？")) {
            assertThat(WorkspaceAgent.simple(phrase).tool()).isEqualTo(WorkspaceAgent.Tool.LIBRARY_OVERVIEW);
        }
        assertThat(WorkspaceAgent.simple("查看我的资料库").tool()).isEqualTo(WorkspaceAgent.Tool.SEARCH_VIDEOS);
        assertThat(WorkspaceAgent.simple("在台词中搜索 make progress").query()).isEqualTo("make progress");
        assertThat(WorkspaceAgent.simple("导出资料库视频清单为 Word").source()).isEqualTo(WorkspaceAgent.Source.LIBRARY);
        assertThat(WorkspaceAgent.simple("不要说目前我有多少视频").tool()).isEqualTo(WorkspaceAgent.Tool.HELP);
        assertThat(WorkspaceAgent.simple("运行终端").tool()).isEqualTo(WorkspaceAgent.Tool.HELP);
    }

    @Test
    void distinguishesUnrecognizedSubtitlesFromAnInstructionNotToRecognizeThem() {
        assertThat(WorkspaceAgent.batchRequest("跟赛博朋克的所有未识别字幕的视频智能识别字幕")).isTrue();
        assertThat(WorkspaceAgent.batchRequest("别为赛博朋克里所有未识别字幕的视频识别字幕")).isFalse();
        assertThat(WorkspaceAgent.batchRequest("列出赛博朋克里所有尚未识别过字幕的视频")).isFalse();
        assertThat(WorkspaceAgent.batchRequest("给拿货识别字幕")).isFalse();
    }

    @Test
    void usesPreferredSubtitleLanguagesWhenUnspecifiedAndKeepsExplicitChoices() {
        assertThat(WorkspaceAgent.recognitionLanguages("识别字幕：山顶","en","en","ja","zh-CN"))
                .isEqualTo(new WorkspaceAgent.RecognitionLanguages("ja",""));
        assertThat(WorkspaceAgent.recognitionLanguages("识别字幕：山顶并翻译","en","en","ja","zh-CN"))
                .isEqualTo(new WorkspaceAgent.RecognitionLanguages("ja","zh-CN"));
        assertThat(WorkspaceAgent.recognitionLanguages("识别字幕：山顶，源语言为韩语，翻译成法语","en","","ja","zh-CN"))
                .isEqualTo(new WorkspaceAgent.RecognitionLanguages("ko","fr"));
        assertThat(WorkspaceAgent.recognitionLanguages("识别字幕：「怎样翻译短语」，不用翻译","en","en","ja","zh-CN"))
                .isEqualTo(new WorkspaceAgent.RecognitionLanguages("ja",""));
        assertThat(WorkspaceAgent.simple("识别字幕：山顶，源语言为韩语，翻译成法语").query()).isEqualTo("山顶");
    }

    @Test
    void sendsValidatedPngAsInlineImageAndPreservesPlainMarkdownAnswers() throws Exception {
        var json = new ObjectMapper();
        var received = new AtomicReference<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions",exchange -> {
            received.set(json.readTree(exchange.getRequestBody()));
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"## Image notes\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var config = new ProviderService.Connection(origin + "/v1",null,2000,0);
            var adapter = new OpenAiClient(json,new ProviderHttpClient(json,new ProviderAddress("127.0.0.1","")));
            String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jYeoAAAAASUVORK5CYII=";
            var image = new OpenAiClient.ChatImage("sample.png",Base64.getDecoder().decode(png));
            assertThat(adapter.chatImages(config,"vision","Describe the learning image.",List.of(image),null,null))
                    .isEqualTo("## Image notes");
            var parts = received.get().path("messages").get(0).path("content");
            assertThat(parts.get(0).path("text").asText()).isEqualTo("Describe the learning image.");
            assertThat(parts.get(2).path("image_url").path("url").asText()).isEqualTo("data:image/png;base64," + png);
            assertThatThrownBy(() -> adapter.chatImages(config,"vision","prompt",List.of(
                    new OpenAiClient.ChatImage("vector.svg","<svg/>".getBytes(StandardCharsets.UTF_8))),null,null))
                    .isInstanceOf(ApiException.class);
        } finally {
            server.stop(0);
        }
    }
}
