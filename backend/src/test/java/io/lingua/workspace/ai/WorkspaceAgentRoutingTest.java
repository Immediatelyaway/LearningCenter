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
    void distinguishesPagesFromSearchTermsAndTitles() {
        for (String request:List.of("列出文档 第2页","请列出文档第 2 页","列出文档 第 2 页。")) {
            var page=AgentIntent.shortcut(request);
            assertThat(page.tool()).isEqualTo(AgentTool.LIST_DOCUMENTS);
            assertThat(page.query()).isEmpty();
            assertThat(page.page()).isEqualTo(2);
        }
        var filtered=AgentIntent.shortcut("搜索笔记：make progress 第 3 页");
        assertThat(filtered.query()).isEqualTo("make progress");
        assertThat(filtered.page()).isEqualTo(3);
        assertThat(AgentIntent.shortcut("阅读文档：第2页").query()).isEqualTo("第2页");
        assertThat(AgentIntent.shortcut("第2页")).isNull();
    }

    @Test
    void routesWindowsDirectoriesOnlyForExplicitRelinks() {
        String path="D:\\Media samples\\口语视频";
        String request=path+"。帮我重新链接资源库中已有的资源";
        assertThat(AgentIntent.localDirectory(request)).isEqualTo(path);
        assertThat(AgentIntent.directoryRequest(request).query()).isEqualTo("口语视频");
        assertThat(AgentIntent.directoryRequest(path+"，重新链接资源库中对话练习的视频").query()).isEqualTo("对话练习");
        assertThat(AgentIntent.directoryRequest(path+"，不要重新链接")).isNull();
        assertThat(AgentIntent.directoryRequest(path+"，如何重新链接")).isNull();
        assertThat(AgentIntent.directoryRequest(path+"，重新链接并删除重复项")).isNull();
        assertThat(AgentIntent.windowsDirectory(path+"，或 D:\\other")).isEmpty();
    }

    @Test
    void routesLocalFolderAndFavoriteOperationsWithoutAModel() {
        var plan=AgentIntent.simple("请重新链接赛博朋克文件夹中的视频为'/Volumes/Study Drive/赛博朋克双语视频'");
        assertThat(plan.tool()).isEqualTo(AgentTool.RELINK_FOLDER);
        assertThat(plan.query()).isEqualTo("赛博朋克");
        assertThat(AgentIntent.simple("请收藏视频：公司狗").query()).isEqualTo("公司狗");
        assertThat(AgentIntent.simple("取消收藏视频：公司狗").tool()).isEqualTo(AgentTool.UNFAVORITE_VIDEO);
        assertThat(AgentIntent.simple("不要重新链接赛博朋克文件夹").tool()).isEqualTo(AgentTool.HELP);
    }

    @Test
    void routesNaturalLibraryQueriesAndLeavesUnrelatedRequestsOutOfTheToolchain() {
        for (String phrase : List.of("目前我有多少视频？","请问我一共有几个视频？","我上传了多少部视频？","我的资料库有多少个视频？")) {
            assertThat(AgentIntent.simple(phrase).tool()).isEqualTo(AgentTool.LIBRARY_OVERVIEW);
        }
        assertThat(AgentIntent.simple("查看我的资料库").tool()).isEqualTo(AgentTool.SEARCH_VIDEOS);
        assertThat(AgentIntent.simple("在台词中搜索 make progress").query()).isEqualTo("make progress");
        assertThat(AgentIntent.simple("导出资料库视频清单为 Word").source()).isEqualTo(AgentPlan.Source.LIBRARY);
        assertThat(AgentIntent.simple("不要说目前我有多少视频").tool()).isEqualTo(AgentTool.HELP);
        assertThat(AgentIntent.simple("运行终端").tool()).isEqualTo(AgentTool.HELP);
    }

    @Test
    void resolvesExplicitStudyCommandsWithoutAModel() {
        var actions = new WorkspaceStudyActions(new ObjectMapper(),null,null,null,null,null);
        var practice = actions.simplePractice("帮我随机生成100个雅思单词测试的题");
        assertThat(practice.path("count").asInt()).isEqualTo(100);
        assertThat(practice.path("levels").get(0).asText()).isEqualTo("IELTS");
        assertThat(practice.path("sources").get(0).asText()).isEqualTo("DICTIONARY");
        assertThat(actions.simplePractice("不要生成100个雅思单词测试的题")).isNull();
        assertThat(actions.simplePractice("如何生成雅思单词测试")).isNull();
        var scoped = actions.simplePractice("从雅思词表抽取 20 道首字母填空题，创建自测");
        assertThat(scoped.path("count").asInt()).isEqualTo(20);
        assertThat(scoped.path("modes").get(0).asText()).isEqualTo("fill");

        var schedule = actions.simplePlan("创建学习计划：雅思复习，2027-01-01 至 2027-01-05");
        assertThat(schedule.path("title").asText()).isEqualTo("雅思复习");
        assertThat(schedule.path("startDate").asText()).isEqualTo("2027-01-01");
        assertThat(schedule.path("dueDate").asText()).isEqualTo("2027-01-05");
        var relative = actions.simplePlan("创建一个从今天开始、持续 7 天的英语学习计划");
        var start = java.time.LocalDate.parse(relative.path("startDate").asText());
        assertThat(relative.path("dueDate").asText()).isEqualTo(start.plusDays(6).toString());
        assertThat(WorkspaceStudyActions.requestsPlan("推荐一个雅思复习计划")).isFalse();
    }

    @Test
    void routesScopedVideoQuizzesToTheIndexedVocabularyAndKeepsTheRequestedFilters() {
        var actions = new WorkspaceStudyActions(new ObjectMapper(),null,null,null,null,null);
        var video = actions.videoPractice("用「公司狗」生成 10 道六级和雅思词汇自测");
        assertThat(video.target()).isEqualTo("公司狗");
        assertThat(video.draft().count()).isEqualTo(10);
        assertThat(video.draft().sources()).containsExactly("VIDEO_WORDS");
        assertThat(video.draft().levels()).containsExactly("CET6","IELTS");
        assertThat(video.draft().modes()).containsExactly("en-zh");

        var unquoted = actions.videoPractice("根据公司狗视频的字幕生成 20 道 CET-6 和 IELTS 首字母填空题");
        assertThat(unquoted.target()).isEqualTo("公司狗");
        assertThat(unquoted.draft().count()).isEqualTo(20);
        assertThat(unquoted.draft().levels()).containsExactly("CET6","IELTS");
        assertThat(unquoted.draft().modes()).containsExactly("fill");

        assertThat(actions.videoPractice("用这个视频生成 10 道雅思词汇自测").target()).isEmpty();
        assertThat(actions.videoPractice("用 /study/23 生成 10 道雅思词汇自测").target()).isEqualTo("/study/23");
        assertThat(actions.videoPractice("生成 10 道雅思词汇自测")).isNull();
        assertThat(actions.videoPractice("怎么用这个视频生成雅思词汇自测")).isNull();
        var listening = actions.videoPractice("用「公司狗」生成 10 道听台词写句子自测");
        assertThat(listening.draft().sources()).containsExactly("VIDEO_LINES");
        assertThat(listening.draft().modes()).containsExactly("listen-line");
        assertThat(listening.target()).isEqualTo("公司狗");
        assertThat(actions.videoPractice("不要用这个视频生成雅思词汇自测")).isNull();
        assertThat(AgentIntent.simple("查看视频词汇：公司狗").tool()).isEqualTo(AgentTool.VIDEO_VOCABULARY);
    }

    @Test
    void distinguishesUnrecognizedSubtitlesFromAnInstructionNotToRecognizeThem() {
        assertThat(AgentIntent.batchRequest("跟赛博朋克的所有未识别字幕的视频智能识别字幕")).isTrue();
        assertThat(AgentIntent.batchRequest("别为赛博朋克里所有未识别字幕的视频识别字幕")).isFalse();
        assertThat(AgentIntent.batchRequest("列出赛博朋克里所有尚未识别过字幕的视频")).isFalse();
        assertThat(AgentIntent.batchRequest("给拿货识别字幕")).isFalse();
    }

    @Test
    void usesPreferredSubtitleLanguagesWhenUnspecifiedAndKeepsExplicitChoices() {
        assertThat(AgentIntent.recognitionLanguages("识别字幕：山顶","en","en","ja","zh-CN"))
                .isEqualTo(new AgentIntent.RecognitionLanguages("ja",""));
        assertThat(AgentIntent.recognitionLanguages("识别字幕：山顶并翻译","en","en","ja","zh-CN"))
                .isEqualTo(new AgentIntent.RecognitionLanguages("ja","zh-CN"));
        assertThat(AgentIntent.recognitionLanguages("识别字幕：山顶，源语言为韩语，翻译成法语","en","","ja","zh-CN"))
                .isEqualTo(new AgentIntent.RecognitionLanguages("ko","fr"));
        assertThat(AgentIntent.recognitionLanguages("识别字幕：「怎样翻译短语」，不用翻译","en","en","ja","zh-CN"))
                .isEqualTo(new AgentIntent.RecognitionLanguages("ja",""));
        assertThat(AgentIntent.simple("识别字幕：山顶，源语言为韩语，翻译成法语").query()).isEqualTo("山顶");
        assertThat(AgentIntent.simple("帮我转写音频：英语播客").query()).isEqualTo("英语播客");
        assertThat(AgentIntent.simple("识别音频字幕：访谈").tool()).isEqualTo(AgentTool.RECOGNIZE_VIDEO);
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
