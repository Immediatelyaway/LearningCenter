package io.lingua.workspace.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.library.UploadService;
import io.lingua.workspace.storage.LocalStorageService;
import io.lingua.workspace.storage.StorageCleanup;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class LibraryTaskIntegrationTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static JdbcClient db;
    private static TransactionTemplate transactions;

    @TempDir Path storage;
    private LibraryService library;
    private TaskService tasks;
    private UploadService uploads;

    @BeforeAll
    static void migrate() {
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        db = JdbcClient.create(source);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @Test
    void deepFolderCanBeRestoredAndCannotBeMovedIntoItsOwnDescendant() {
        connectServices();
        long first = user();
        long second = user();
        long folder = folder(first, null, "课程");
        long topic = folder(first, folder, "专业英语");
        long lesson = folder(first, topic, "术语");
        assertThatThrownBy(() -> transactions.execute(status -> library.updateFolder(first, folder, null, lesson)))
            .isInstanceOf(ApiException.class).hasMessageContaining("子目录");
        assertThatThrownBy(() -> library.requireFolder(second, lesson)).isInstanceOf(ApiException.class);

        transactions.executeWithoutResult(status -> library.trash(first, List.of(new LibraryService.Item("folder", folder))));
        assertThatThrownBy(() -> library.requireFolder(first, lesson)).isInstanceOf(ApiException.class);
        assertThat(library.trashPage(first, 1, 20).get("total")).isEqualTo(1L);

        transactions.executeWithoutResult(status -> library.restore(first, List.of(new LibraryService.Item("folder", folder))));
        assertThat(library.directoryPath(first, lesson).stream().map(row -> row.get("name")))
            .containsExactly("我的资料库", "课程", "专业英语", "术语");
    }

    @Test
    void folderAppearanceIsValidatedAndPreservedAcrossRenameAndMove() {
        connectServices();
        long owner = user();
        long outsider = user();
        long container = folder(owner, null, "资料");
        long id = id(transactions.execute(status -> library.createFolder(owner, null, "课程", "symbol:🎬", "#198675")).get("id"));

        assertThatThrownBy(() -> transactions.execute(status -> library.updateFolder(outsider, id, null, null, "book", "#012345")))
            .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> transactions.execute(status -> library.updateFolder(owner, id, null, null, "symbol:多个", null)))
            .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> transactions.execute(status -> library.updateFolder(owner, id, null, null, null, "pink")))
            .isInstanceOf(ApiException.class);

        var updated = transactions.execute(status -> library.updateFolder(owner, id, "英语", container));
        assertThat(updated).containsEntry("icon", "symbol:🎬").containsEntry("color", "#198675");
        assertThat(library.directoryPath(owner, id).getLast()).containsEntry("icon", "symbol:🎬");
        var reset = transactions.execute(status -> library.updateFolder(owner, id, null, null, "folder", ""));
        assertThat(reset).containsEntry("icon", "folder").containsEntry("color", null);
    }

    @Test
    void nameSortingUsesNumericOrderAcrossPagesAndSearch() {
        connectServices();
        long owner = user();
        long root = library.rootId(owner);
        folder(owner, root, "第10单元");
        folder(owner, root, "第2单元");
        long tenth = library.insertVideo(owner, root, "10. 片段.mp4", 4096);
        long second = library.insertVideo(owner, root, "2. 片段.mp4", 4096);
        long first = library.insertVideo(owner, root, "1. 片段.mp4", 4096);
        library.insertVideo(owner, root, "11. 片段.mp4", 4096);
        library.insertVideo(owner, root, "3. 片段.mp4", 4096);
        library.insertVideo(owner, root, "第２集片段10.mp4", 4096);
        library.insertVideo(owner, root, "第２集片段2.mp4", 4096);

        assertThat(names(library.tree(owner,root))).containsExactly("第2单元","第10单元");
        var page = library.children(owner,root,1,4,"name,asc");
        assertThat(page.get("total")).isEqualTo(9L);
        assertThat(names(page)).containsExactly("第2单元","第10单元","1. 片段.mp4","2. 片段.mp4");
        assertThat(names(library.children(owner,root,2,4,"name,asc")))
            .containsExactly("3. 片段.mp4","10. 片段.mp4","11. 片段.mp4","第２集片段2.mp4");
        assertThat(names(library.children(owner,root,3,4,"name,asc"))).containsExactly("第２集片段10.mp4");
        assertThat(names(library.children(owner,root,1,4,"name,desc")))
            .containsExactly("第10单元","第2单元","第２集片段10.mp4","第２集片段2.mp4");
        var search = library.search(owner, new LibraryService.Search("片段",root,true,null,null,null,null,null,
            null,null,null,null,null,null,"name,asc",2,3));
        assertThat(search.get("total")).isEqualTo(7L);
        assertThat(names(search)).containsExactly("10. 片段.mp4","11. 片段.mp4","第２集片段2.mp4");

        transactions.executeWithoutResult(status -> library.trash(owner,List.of(
            new LibraryService.Item("video",tenth),new LibraryService.Item("video",second),new LibraryService.Item("video",first))));
        assertThat(names(library.trashPage(owner,1,3,"name,asc"))).containsExactly("1. 片段.mp4","2. 片段.mp4","10. 片段.mp4");
    }

    private List<String> names(Object payload) {
        JsonNode body = JSON.valueToTree(payload);
        return body.path("items").valueStream().map(item -> item.path("name").asText()).toList();
    }

    @Test
    void videoFavoritesAreIdempotentAndVisibleOnlyToTheOwner() {
        connectServices();
        long owner = user();
        long outsider = user();
        long folder = folder(owner, null, "课程");
        long video = library.insertVideo(owner, folder, "lesson.mp4", 4096L);
        var original = library.requireVideo(owner, video);
        assertThat(original.get("favorited")).isEqualTo(false);

        transactions.executeWithoutResult(status -> library.setVideoFavorite(owner, video, true));
        transactions.executeWithoutResult(status -> library.setVideoFavorite(owner, video, true));
        var saved = library.requireVideo(owner, video);
        assertThat(saved.get("favorited")).isEqualTo(true);
        assertThat(saved.get("updatedAt")).isEqualTo(original.get("updatedAt"));
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> library.setVideoFavorite(outsider, video, false)))
            .isInstanceOf(ApiException.class);
        assertThat(library.requireVideo(owner, video).get("favorited")).isEqualTo(true);

        transactions.executeWithoutResult(status -> library.setVideoFavorite(owner, video, false));
        assertThat(library.requireVideo(owner, video).get("favorited")).isEqualTo(false);
    }

    @Test
    void exactChunkReplayIsIdempotentAndCompletionSurvivesWorkerLeaseExpiry() throws Exception {
        connectServices();
        long owner = user();
        long outsider = user();
        byte[] first = new byte[65_536];
        byte[] last = {1, 2, 3};
        var started = transactions.execute(status -> uploads.start(owner, null, "sample.mp4", 65_539L, "sample-fingerprint"));
        long upload = id(started.get("id"));
        assertThatThrownBy(() -> uploads.view(outsider, upload)).isInstanceOf(ApiException.class);

        uploadPart(owner, upload, 0, first);
        uploadPart(owner, upload, 0, first);
        assertThat(uploads.view(owner, upload).get("confirmedBytes")).isEqualTo(65_536L);
        assertThatThrownBy(() -> transactions.execute(status -> uploads.complete(owner, upload)))
            .isInstanceOf(ApiException.class).hasMessageContaining("所有分片");
        uploadPart(owner, upload, 1, last);
        assertThat(uploads.view(owner, upload).get("receivedParts")).isEqualTo(List.of(0, 1));

        var accepted = transactions.execute(status -> uploads.complete(owner, upload));
        long task = id(accepted.get("taskId"));
        assertThat(transactions.execute(status -> uploads.complete(owner, upload)).get("taskId")).isEqualTo(Long.toString(task));
        assertThatThrownBy(() -> tasks.require(outsider, task)).isInstanceOf(ApiException.class);

        var firstLease = tasks.claim(Set.of("MEDIA_PROCESS")).orElseThrow();
        assertThat(firstLease.id()).isEqualTo(task);
        var firstWorker = new TaskExecution(tasks, firstLease);
        firstWorker.checkpoint(JSON.createObjectNode().put("uploadedParts", 2));
        db.sql("UPDATE async_task SET lease_until=TIMESTAMPADD(SECOND,-5,CURRENT_TIMESTAMP(3)) WHERE id=:id")
            .param("id", task).update();

        var secondLease = tasks.claim(Set.of("MEDIA_PROCESS")).orElseThrow();
        assertThat(secondLease.attempt()).isEqualTo(2);
        var secondWorker = new TaskExecution(tasks, secondLease);
        assertThat(firstWorker.cancelled()).isTrue();
        assertThat(secondWorker.checkpoint().path("uploadedParts").asInt()).isEqualTo(2);
        secondWorker.emit("STAGE_CHANGED", "PROBING", null, null, null, null, null);
        tasks.cancel(owner, task);
        assertThat(secondWorker.cancelled()).isTrue();
        tasks.finish(secondLease, null, null, handler());

        assertThat(tasks.require(owner, task).status()).isEqualTo("CANCELLED");
        assertThat(tasks.attempts(owner, task).stream().map(row -> row.get("status"))).containsExactly("CANCELLED", "ABANDONED");
        assertThat(tasks.events(outsider, task, 0)).isEmpty();
        var events = tasks.events(owner, task, 0);
        assertThat(events.stream().map(event -> event.path("sequence").asLong())).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
        long after = events.get(3).path("eventId").asLong();
        assertThat(tasks.events(owner, task, after).stream().map(event -> event.path("type").asText()))
            .containsExactly("TASK_STATE", "TASK_CANCELLED");
        assertThat(tasks.retry(owner, task).status()).isEqualTo("QUEUED");

        long video = id(accepted.get("videoId"));
        tasks.enqueue(owner, video, "UPLOAD_FINALIZE", JSON.createObjectNode(), null);
        tasks.enqueue(owner, video, "AI_RECOGNITION", JSON.createObjectNode(), null);
        assertThat(tasks.page(owner, "QUEUED", "MEDIA_PROCESS", 1, 1))
            .containsEntry("total", 2L).containsEntry("size", 1);
        assertThat(tasks.page(owner, null, "AI_RECOGNITION", 1, 20)).containsEntry("total", 1L);
        assertThat(tasks.page(owner, "FAILED", "MEDIA_PROCESS", 1, 20)).containsEntry("total", 0L);
        assertThat(tasks.page(outsider, null, "MEDIA_PROCESS", 1, 20)).containsEntry("total", 0L);
    }

    private void connectServices() {
        var fileStorage = new LocalStorageService(storage.toString());
        var cleanup = new StorageCleanup(db, fileStorage);
        library = new LibraryService(db, cleanup);
        tasks = new TaskService(db, JSON, transactions);
        uploads = new UploadService(db, library, fileStorage, cleanup, tasks, JSON, transactions,
            1_048_576, 1_048_576, 65_536, 48, 2, 3);
    }

    private long user() {
        var uuid = UUID.randomUUID().toString();
        var key = new GeneratedKeyHolder();
        db.sql("INSERT INTO sys_user(username,email,password_hash,nickname) VALUES (:name,:email,'testfixture','测试')")
            .param("name", uuid).param("email", uuid + "@example.invalid").update(key);
        return key.getKey().longValue();
    }

    private long folder(long user, Long parent, String name) {
        return id(transactions.execute(status -> library.createFolder(user, parent, name)).get("id"));
    }

    private long id(Object id) { return Long.parseLong(id.toString()); }

    private void uploadPart(long user, long upload, int part, byte[] bytes) throws Exception {
        String checksum = HexFormat.of().formatHex(UploadService.sha256().digest(bytes));
        uploads.part(user, upload, part, checksum, bytes.length, new ByteArrayInputStream(bytes));
    }

    private TaskHandler handler() {
        return new TaskHandler() {
            public Set<String> types() { return Set.of("MEDIA_PROCESS"); }
            public JsonNode handle(TaskExecution execution) { return JSON.nullNode(); }
        };
    }
}
