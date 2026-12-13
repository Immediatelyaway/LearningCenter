package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.practice.PracticeRoundService;
import io.lingua.workspace.subtitle.SubtitleDocument;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.task.TaskService;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class AgentChatStoreIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired AgentChatStore store;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired TaskService tasks;
    @Autowired WorkspaceAgent workspace;
    @Autowired LibraryService library;
    @Autowired SubtitleService subtitles;
    @Autowired PracticeRoundService rounds;

    @Test
    void workspaceCountsTheWholeOwnedLibraryAndRecordsPlanToolAndConclusionWithoutAModel() throws Exception {
        long owner = 813;
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES (813,'agent-library-owner','agent-library-owner@example.test','hash','Fixture library')
                """).update();
        var root = library.rootId(owner);
        var nested = Long.parseLong(library.createFolder(owner,root,"子目录").get("id").toString());
        for (int i = 0; i < 9; i++) library.insertVideo(owner,i % 2 == 0 ? nested : root,"lesson-" + i + ".mp4",500);
        long trashed = library.insertVideo(owner,nested,"trashed.mp4",500);
        library.trash(owner,List.of(new LibraryService.Item("video",trashed)));
        library.insertVideo(812,library.rootId(812),"another-owner.mp4",500);
        long chat = Long.parseLong(store.create(owner,json.createObjectNode()).id());
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("目前我有多少视频？",List.of()));
        var view = awaitTurn(owner,chat);
        assertThat(view.messages()).extracting(AgentChatStore.Message::role)
                .containsExactly("USER","ASSISTANT","TOOL","TOOL","ASSISTANT");
        assertThat(view.messages().get(1).details().path("phase").asText()).isEqualTo("PLAN");
        var start = view.messages().get(2).details();
        var end = view.messages().get(3).details();
        assertThat(start.path("callId").asText()).isNotBlank().isEqualTo(end.path("callId").asText());
        assertThat(start.has("input")).isFalse();
        assertThat(end.path("output").path("total").asInt()).isEqualTo(9);
        assertThat(view.messages().getLast().details().path("total").asLong()).isEqualTo(9);
        assertThat(view.messages().getLast().text()).contains("**9** 个视频");
    }

    @Test
    void approvesAndSavesAVideoQuizUsingVerifiedWordListsFromBeyondTheFirstEightCues() throws Exception {
        long owner = 814;
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES (814,'agent-video-quiz','agent-video-quiz@example.test','hash','Fixture quiz')
                """).update();
        long video = library.insertVideo(owner,library.rootId(owner),"选择来源.mp4",500);
        jdbc.sql("UPDATE video SET duration_ms=100000,media_status='READY' WHERE id=?").param(video).update();
        long track = Long.parseLong(subtitles.createManual(owner,video,
                new SubtitleDocument.Track("英语字幕","zh-CN","en","MANUAL",100000L)).id());
        for (int index = 0; index < 8; index++) {
            subtitles.createSegment(owner,track,SubtitleDocument.Segment.recognized("earlier-" + index,
                    index * 2000L,index * 2000L + 1000,"Hello","",List.of("MANUAL"),"final",1));
        }
        subtitles.createSegment(owner,track,SubtitleDocument.Segment.recognized("later",
                60000,61000,"Significantly, summit.","",List.of("MANUAL"),"final",1));
        long chat = Long.parseLong(store.create(owner,json.createObjectNode()).id());
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("用「选择来源」生成 10 道六级和雅思词汇自测",List.of()));
        var waiting = awaitTurn(owner,chat);
        assertThat(waiting.pending().kind()).isEqualTo("APPROVAL");
        assertThat(waiting.pending().tool()).isEqualTo("CREATE_PRACTICE");
        assertThat(rounds.list(owner,1,null).items()).isEmpty();
        workspace.resolve(owner,chat,new WorkspaceAgentController.Decision(waiting.pending().id(),"approve"));

        var finished = awaitTurn(owner,chat);
        assertThat(finished.pending()).isNull();
        var details = finished.messages().getLast().details();
        assertThat(details.path("tool").asText()).isEqualTo("CREATE_PRACTICE");
        assertThat(details.path("requested").asInt()).isEqualTo(10);
        assertThat(details.path("questionCount").asInt()).isEqualTo(2);
        var round = rounds.get(owner,details.path("practiceRoundId").asLong());
        assertThat(round.questions().findValuesAsText("prompt")).containsExactlyInAnyOrder("significant","summit");
        assertThat(round.questions().findValuesAsText("videoId")).containsOnly(Long.toString(video));
        assertThat(round.questions().findValuesAsText("trackId")).containsOnly(Long.toString(track));
        assertThat(round.questions().findValuesAsText("startMs")).containsOnly("60000");
    }

    private AgentChatStore.Conversation awaitTurn(long owner, long chat) throws InterruptedException {
        var view = store.conversation(owner,chat);
        for (int retries = 0; view.chat().busy() && retries < 100; retries++) {
            Thread.sleep(100);
            view = store.conversation(owner,chat);
        }
        assertThat(view.chat().busy()).isFalse();
        return view;
    }

    @Test
    void closingAnExecutionFinishesOnlyItsOpenToolCalls() {
        long id = Long.parseLong(store.create(811,json.createObjectNode()).id());
        var run = store.begin(811,id,"检查学习记录",List.of());
        for (String call : List.of("open","finished","previous")) {
            var trace = json.createObjectNode().put("callId",call).put("tool","STUDY_NOTES").put("stage","RUNNING")
                    .put("executionId",call.equals("previous") ? "119" : "120");
            store.append(811,id,run.token(),new AgentChatStore.Output("TOOL","读取",trace));
        }
        store.append(811,id,run.token(),new AgentChatStore.Output("TOOL","完成",
                json.createObjectNode().put("callId","finished").put("stage","COMPLETE")));
        var result = store.fail(811,id,run.token(),120,"CANCELLED","已停止");
        var cancelled = result.messages().stream().filter(item -> item.details() != null && "CANCELLED".equals(item.details().path("stage").asText())).toList();
        assertThat(cancelled).singleElement().satisfies(item -> {
            assertThat(item.details().path("callId").asText()).isEqualTo("open");
            assertThat(item.details().path("output").path("message").asText()).isEqualTo("已停止");
        });
    }

    @Test
    void separatesBinaryContentsFromHistoryAndProtectsPreviewsAndDocuments() {
        var chat = store.create(811, json.createObjectNode().put("strength", "PRECISE"));
        long id = Long.parseLong(chat.id());
        var word = new AgentDocuments.Document("英语复习提纲", "## 课堂练习\n\n- 阅读原文。\n- 复述关键句。");
        byte[] bytes = AgentDocuments.word(word);
        var file = new AgentChatStore.AttachmentInput("英语.docx", Base64.getEncoder().encodeToString(bytes), "FILE", (long) bytes.length);
        var turn = store.begin(811, id, "整理附件", List.of(file));
        long first = Long.parseLong(store.conversation(811, id).messages().getFirst().id());
        assertThat(turn.chat().strength()).isEqualTo("PRECISE");
        assertThat(store.activeRun(811, id, turn.token()).attachments()).containsExactly(file);
        assertThat(store.attachment(811, id, first, 0, false).contents()).isEqualTo(bytes);
        assertThat(store.attachment(811, id, first, 0, true).type()).startsWith("text/plain");
        assertThat(AgentDocuments.attachmentText(file)).contains("英语复习提纲", "课堂练习", "复述关键句。");
        assertThatThrownBy(() -> store.attachment(812, id, first, 0, true)).isInstanceOf(ApiException.class);

        var details = json.createObjectNode();
        details.set("document", json.valueToTree(word));
        var done = store.finish(811, id, turn.token(), List.of(new AgentChatStore.Output("ASSISTANT", "文档已整理", details)), null);
        long last = Long.parseLong(done.messages().getLast().id());
        assertThat(store.document(811, id, last)).isEqualTo(word);
        assertThatThrownBy(() -> store.document(812, id, last)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> store.document(811, id, first)).isInstanceOf(ApiException.class);
        assertThat(store.patch(811, id, json.createObjectNode().put("strength", "FAST")).strength()).isEqualTo("FAST");
    }

    @Test
    void chatTasksUseTheirOwnResourceAndFollowChatDeletion() {
        var chat = store.create(812, json.createObjectNode());
        var id = Long.parseLong(chat.id());
        var task = tasks.enqueue(812, id, WorkspaceAgent.TYPE, json.createObjectNode().put("token", "private"), null);
        assertThat(tasks.view(task)).containsEntry("chatId", chat.id()).doesNotContainKey("videoId");
        assertThat(tasks.view(task).get("input")).isEqualTo(json.createObjectNode());
        store.delete(812, id);
        assertThatThrownBy(() -> tasks.require(812, task.id())).isInstanceOf(ApiException.class);
    }

    @BeforeEach
    void users() {
        jdbc.sql("""
                INSERT IGNORE INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(811,'agent-storage-one','agent-storage-one@example.test','hash','Fixture one'),
                      (812,'agent-storage-two','agent-storage-two@example.test','hash','Fixture two')
                """).update();
    }

    @Test
    void submittedTurnAndPendingDecisionAreOwnerScopedAndRecoverable() {
        var folder = store.createGroup(811, "练习视频");
        var chat = store.create(811, json.createObjectNode().put("groupId", folder.id()).put("favorited", true));
        long id = Long.parseLong(chat.id());
        var turn = store.begin(811, id, "帮我分析这些台词", List.of(
                new AgentChatStore.AttachmentInput("视频.mp4", null, "VIDEO", 512L),
                new AgentChatStore.AttachmentInput("参考.vtt", "WEBVTT")));
        assertThat(turn.chat().approval()).isEqualTo("CHANGES");
        assertThat(turn.chat().title()).isEqualTo("帮我分析这些台词");
        assertThat(store.activeRun(811, id, turn.token()).attachments()).containsExactly(
                new AgentChatStore.AttachmentInput("视频.mp4", null, "VIDEO", 512L),
                new AgentChatStore.AttachmentInput("参考.vtt", "WEBVTT", "TEXT", 6L));
        assertThat(store.activeRun(812, id, turn.token())).isNull();
        assertThatThrownBy(() -> store.conversation(812, id)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> store.begin(811, id, "覆盖运行", List.of())).isInstanceOf(ApiException.class);

        store.append(811, id, turn.token(), new AgentChatStore.Output("TOOL", "获取视频列表",
                json.createObjectNode().put("status", "success")));
        var waiting = store.finish(811, id, turn.token(), List.of(), new AgentChatStore.PendingInput(
                "APPROVAL", "RECOGNIZE", "开始识别吗", "开始识别需要确认",
                List.of(new AgentChatStore.Option("approve", "确认"),
                        new AgentChatStore.Option("deny", "取消")),
                json.createObjectNode().put("videoId", "77")));
        assertThat(waiting.pending().data()).isNull();
        assertThat(waiting.pending().options()).hasSize(2);
        assertThat(waiting.messages().getFirst().attachments()).containsExactly(
                new AgentChatStore.Attachment("视频.mp4", 512, "VIDEO"),
                new AgentChatStore.Attachment("参考.vtt", 6, "TEXT"));

        var resolution = store.claim(811, id, waiting.pending().id(), "approve");
        assertThat(resolution.payload().path("videoId").asText()).isEqualTo("77");
        var resumed = store.activeRun(811, id, resolution.token());
        assertThat(resumed.decision()).isEqualTo("approve");
        assertThat(resumed.attachments()).containsExactlyElementsOf(turn.attachments());
        assertThatThrownBy(() -> store.claim(811, id, waiting.pending().id(), "approve")).isInstanceOf(ApiException.class);
        store.finish(811, id, resolution.token(), List.of(new AgentChatStore.Output("ASSISTANT", "已提交识别任务", null)), null);
        assertThatThrownBy(() -> store.claim(811, id, waiting.pending().id(), "approve")).isInstanceOf(ApiException.class);
        assertThat(store.chats(811, "已提交")).extracting(AgentChatStore.Chat::id).containsExactly(chat.id());
        assertThat(store.chats(812, "已提交")).isEmpty();
        store.deleteGroup(811, Long.parseLong(folder.id()));
        var after = store.conversation(811, id);
        assertThat(after.chat().groupId()).isNull();
        assertThat(after.chat().favorited()).isTrue();
        assertThat(after.messages()).hasSize(4);
    }

    @Test
    void onlySafeUploadFolderMetadataIsVisibleAndBinaryIsRejected() {
        long id = Long.parseLong(store.create(812, json.createObjectNode()).id());
        assertThatThrownBy(() -> store.begin(812, id, "", List.of(
                new AgentChatStore.AttachmentInput("测试.mp4", "video bytes", "VIDEO", 512L))))
                .isInstanceOf(ApiException.class);
        var run = store.begin(812, id, "上传视频", List.of(
                new AgentChatStore.AttachmentInput("测试.mp4", null, "VIDEO", 512L)));
        var form = json.createObjectNode().put("folderId", "21").put("folderName", "资料库")
                .put("internal", "private");
        form.putArray("videoNames").add("测试.mp4");
        var view = store.finish(812, id, run.token(), List.of(), new AgentChatStore.PendingInput(
                "CLIENT_UPLOAD", "UPLOAD", "继续上传", "上传所选视频", List.of(), form));
        var exposed = json.createObjectNode().put("folderId", "21").put("folderName", "资料库");
        exposed.putArray("videoNames").add("测试.mp4");
        assertThat(view.pending().data()).isEqualTo(exposed);
    }
}
