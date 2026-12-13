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
    void importsPriorBatchWithoutAModelAndNeverRoutesSubtitleFilesToVideoUpload() throws Exception {
        long owner = 811;
        long video = library.insertVideo(owner,library.rootId(owner),"2. 救人（The Rescue）.mp4",500);
        jdbc.sql("UPDATE video SET duration_ms=3000,media_status='READY' WHERE id=?").param(video).update();
        String content = """
                {"schemaVersion":"1.0","track":{"title":"原声字幕","learningLanguage":"en","nativeLanguage":"zh-CN"},
                 "segments":[{"startMs":0,"endMs":800,"learningText":"Hello.","nativeText":"你好。"}]}
                """;
        long chat = Long.parseLong(store.create(owner,json.createObjectNode()).id());
        var files = new java.util.ArrayList<AgentChatStore.AttachmentInput>();
        files.add(new AgentChatStore.AttachmentInput("2. 救人 (The Rescue) .json", content));
        for(int i = 1; i < 200; i++) files.add(new AgentChatStore.AttachmentInput("unmatched-" + i + ".json",content + " ".repeat(1600)));
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("帮我导入字幕",files));
        var preview = awaitTurn(owner,chat);
        assertThat(preview.pending().tool()).isEqualTo("IMPORT_SUBTITLES");
        assertThat(preview.pending().data().path("subtitleFiles")).hasSize(200);
        assertThat(preview.pending().data().toString()).doesNotContain("fingerprint","Hello.");
        assertThat(preview.pending().data().path("subtitleFiles").get(0).path("status").asText()).isEqualTo("READY");
        assertThat(store.attachment(owner,chat,Long.parseLong(preview.messages().getFirst().id()),199,true).contents()).hasSizeGreaterThan(1600);
        workspace.resolve(owner,chat,new WorkspaceAgentController.Decision(preview.pending().id(),"decline"));
        awaitTurn(owner,chat);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM subtitle_track WHERE video_id=?").param(video).query(Integer.class).single()).isZero();
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("上传文件，这些文件对应着资源库的视频名称，然后请你帮我导入",List.of()));
        var followUp = awaitTurn(owner,chat);
        assertThat(followUp.pending().tool()).isEqualTo("IMPORT_SUBTITLES");
        workspace.resolve(owner,chat,new WorkspaceAgentController.Decision(followUp.pending().id(),"approve"));
        var done = awaitTurn(owner,chat);
        assertThat(done.messages().getLast().text()).contains("已导入 1 份字幕","199 份未导入");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM subtitle_track WHERE video_id=?").param(video).query(Integer.class).single()).isOne();
        store.patch(owner,chat,json.createObjectNode().put("approval","AUTO"));
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("只预览字幕匹配，不要导入",List.of()));
        var readOnly = awaitTurn(owner,chat);
        assertThat(readOnly.pending()).isNull();
        assertThat(readOnly.messages().getLast().text()).contains("未写入");
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("导入这些字幕",List.of()));
        assertThat(awaitTurn(owner,chat).pending().description()).contains("替换已有字幕");
        long other = Long.parseLong(store.create(owner,json.createObjectNode()).id());
        workspace.turn(owner,other,new WorkspaceAgentController.Turn("帮我导入字幕",List.of()));
        var noFiles = awaitTurn(owner,other);
        assertThat(noFiles.pending()).isNull();
        assertThat(noFiles.messages().getLast().text()).contains("请添加 JSON");
    }

    @Test
    void manualMatchingRequiresANewConfirmationEvenInAutoMode() throws Exception {
        long owner = 811;
        long video = library.insertVideo(owner,library.rootId(owner),"Episode 5.mp4",500);
        jdbc.sql("UPDATE video SET duration_ms=3000,media_status='READY' WHERE id=?").param(video).update();
        long chat = Long.parseLong(store.create(owner,json.createObjectNode().put("approval","AUTO")).id());
        var file = new AgentChatStore.AttachmentInput("different.srt","1\n00:00:00,000 --> 00:00:00,800\nHello.\n");
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("帮我导入字幕",List.of(file)));
        var preview = awaitTurn(owner,chat).pending();
        assertThat(preview.options()).extracting(AgentChatStore.Option::value).containsExactly("decline");
        assertThatThrownBy(() -> store.claim(owner,chat,preview.id(),"rematch:17:" + video)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> store.claim(owner,chat,preview.id(),"approve")).isInstanceOf(ApiException.class);
        workspace.resolve(owner,chat,new WorkspaceAgentController.Decision(preview.id(),"rematch:0:" + video));
        var updated = awaitTurn(owner,chat).pending();
        assertThat(updated.data().path("subtitleFiles").get(0).path("videoId").asText()).isEqualTo(Long.toString(video));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM subtitle_track WHERE video_id=?").param(video).query(Integer.class).single()).isZero();
        workspace.resolve(owner,chat,new WorkspaceAgentController.Decision(updated.id(),"approve"));
        assertThat(awaitTurn(owner,chat).messages().getLast().text()).contains("已导入 1 份字幕");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM subtitle_track WHERE video_id=?").param(video).query(Integer.class).single()).isOne();
    }

    @Autowired io.lingua.workspace.library.UploadService uploads;

    @Test
    void localMediaDoesNotConsumeRemoteUploadQuota() {
        long video = library.insertVideo(812,library.rootId(812),"local-large.mp4",60_000_000_000L);
        jdbc.sql("UPDATE video SET local_file_key=? WHERE id=?").params(java.util.UUID.randomUUID().toString(),video).update();
        assertThat(uploads.start(812,null,"small.mp4",123L,"test-small")).isNotEmpty();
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
        store.feedback(811,id,last,true);
        assertThat(store.conversation(811,id).messages().getLast().details().path("liked").asBoolean()).isTrue();
        assertThatThrownBy(()->store.branch(812,id,last)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->store.feedback(812,id,last,false)).isInstanceOf(ApiException.class);
        var next=store.begin(811,id,"下一轮",List.of());
        store.finish(811,id,next.token(),List.of(new AgentChatStore.Output("ASSISTANT","下一个回答",null)),null);
        var fork=store.branch(811,id,last);
        long branchId=Long.parseLong(fork.id());
        var copied=store.conversation(811,branchId);
        assertThat(copied.messages()).hasSize(done.messages().size());
        assertThat(copied.pending()).isNull();
        assertThat(store.attachment(811,branchId,Long.parseLong(copied.messages().getFirst().id()),0,false).contents()).isEqualTo(bytes);
        assertThat(store.document(811,branchId,Long.parseLong(copied.messages().getLast().id()))).isEqualTo(word);
        assertThat(copied.messages().getLast().details().has("liked")).isFalse();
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

    @Autowired WorkspaceChanges changes;
    @Autowired WorkspaceResources resources;

    @Test
    void readsOnlyRequestedAttachmentAndRetainsFollowUpPageInSameConversation() throws Exception {
        long owner=811;
        long chat=Long.parseLong(store.create(owner,json.createObjectNode()).id());
        var file=new AgentChatStore.AttachmentInput("extract.txt","first"+"物".repeat(4494)+"🎧second","TEXT",9000L);
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("列出附件",List.of(file)));
        assertThat(awaitTurn(owner,chat).messages().getLast().text()).contains("extract.txt").doesNotContain("second");
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("读取附件：1 第2页",List.of()));
        assertThat(awaitTurn(owner,chat).messages().getLast().text()).contains("🎧second").doesNotContain("first");
        long other=Long.parseLong(store.create(owner,json.createObjectNode()).id());
        workspace.turn(owner,other,new WorkspaceAgentController.Turn("读取附件：1",List.of()));
        assertThat(awaitTurn(owner,other).messages().getLast().text()).contains("添加文件").doesNotContain("extract.txt");
    }

    @Test
    void changesNeedApprovalAndOnlyCommitOnce() throws Exception {
        long owner=811;
        long chat=Long.parseLong(store.create(owner,json.createObjectNode().put("approval","CHANGES")).id());
        workspace.turn(owner,chat,new WorkspaceAgentController.Turn("新建文件夹：Approved study",List.of()));
        var preview=awaitTurn(owner,chat).pending();
        assertThat(preview.data().path("preview").asText()).contains("Approved study");
        String count="SELECT count(*) FROM library_folder WHERE user_id=811 AND name='Approved study'";
        assertThat(jdbc.sql(count).query(Integer.class).single()).isZero();
        var decision=new WorkspaceAgentController.Decision(preview.id(),"approve");
        workspace.resolve(owner,chat,decision);
        assertThat(awaitTurn(owner,chat).messages().getLast().text()).contains("已保存 1 项");
        assertThatThrownBy(()->workspace.resolve(owner,chat,decision)).isInstanceOf(ApiException.class);
        assertThat(jdbc.sql(count).query(Integer.class).single()).isOne();
    }

    @Test
    void scopedResourceToolsAndAtomicBatch() throws Exception {
        long owner=811;
        var draft=json.readTree("""
                {"actions":[{"op":"CREATE_FOLDER","name":"Notes folder"},{"op":"CREATE_DOCUMENT","folderId":"$new","name":"Unique study document","text":"Topic\\nFirst paragraph"},
                {"op":"SAVE_WORD","name":"experiment"}]}
                """);
        String request="新建文件夹并保存文档，然后收藏单词";
        var actions=WorkspaceChanges.parse(draft,request,json.createArrayNode());
        assertThatThrownBy(()->WorkspaceChanges.parse(draft,"只预览，"+request,json.createArrayNode())).isInstanceOf(ApiException.class);
        var output=changes.apply(owner,changes.preview(owner,actions));
        var doc=output.path("documents").get(0).path("id").asText();
        assertThat(resources.read(owner,AgentTool.READ_DOCUMENT,"#"+doc,1,List.of()).text()).contains("Topic\nFirst paragraph");
        assertThat(resources.read(812,AgentTool.READ_DOCUMENT,"#"+doc,1,List.of()).text()).doesNotContain("First paragraph");
        assertThat(resources.read(owner,AgentTool.LIST_WORDS,"experiment",1,List.of()).text()).contains("experiment");
        for (var tool : AgentTool.values()) {
            if (tool.resourceLookup()) resources.read(owner,tool,"",1,List.of());
        }
        var refs=json.createArrayNode();
        refs.addObject().set("data",output);
        var rename=json.readTree("{\"actions\":[{\"op\":\"RENAME_DOCUMENT\",\"documentId\":\""+doc+"\",\"name\":\"Updated\"}]}");
        assertThatThrownBy(()->WorkspaceChanges.parse(rename,"重命名",json.createArrayNode())).isInstanceOf(ApiException.class);
        var change=WorkspaceChanges.parse(rename,"重命名",refs);
        assertThatThrownBy(()->changes.preview(812,change)).isInstanceOf(ApiException.class);
        var batch=changes.preview(owner,change);
        changes.apply(owner,batch);
        assertThatThrownBy(()->changes.apply(owner,batch)).isInstanceOf(ApiException.class);
        var duplicate=json.readTree("""
            {"actions":[{"op":"CREATE_FOLDER","name":"Must roll back"},{"op":"CREATE_FOLDER","name":"Notes folder"}]}
            """);
        var collision=changes.preview(owner,WorkspaceChanges.parse(duplicate,request,refs));
        assertThatThrownBy(()->changes.apply(owner,collision)).isInstanceOf(ApiException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM library_folder WHERE user_id=811 AND name='Must roll back'").query(Integer.class).single()).isZero();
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
