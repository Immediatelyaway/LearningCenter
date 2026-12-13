package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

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
        var view = store.finish(812, id, run.token(), List.of(), new AgentChatStore.PendingInput(
                "CLIENT_UPLOAD", "UPLOAD", "继续上传", "上传所选视频", List.of(), form));
        assertThat(view.pending().data()).isEqualTo(json.createObjectNode().put("folderId", "21").put("folderName", "资料库"));
    }
}
