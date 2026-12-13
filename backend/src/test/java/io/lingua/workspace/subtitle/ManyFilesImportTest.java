package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.subtitle.SubtitleBatchImport.Item;
import io.lingua.workspace.subtitle.SubtitleBatchImport.Source;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class ManyFilesImportTest {
    @Container
    static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired SubtitleBatchImport imports;
    @Autowired SubtitleService subtitles;

    private static final byte[] JSON = """
            {"schemaVersion":"1.0","track":{"title":"原声字幕","nativeLanguage":"zh-CN","learningLanguage":"en"},
             "segments":[{"id":"cue","startMs":100,"endMs":900,"learningText":"Hello.","nativeText":"你好。",
                          "speaker":"A","revision":3,"sources":["ASR"],"metadata":{"verified":true}}]}
            """.getBytes(UTF_8);
    private static final byte[] SRT = """
            1
            00:00:00,000 --> 00:00:01,000
            你好。
            Hello.

            2
            00:00:01,000 --> 00:00:02,000
            This line
            wraps.
            """.getBytes(UTF_8);

    @Test
    void matchesExportsAndCopiedFilesWithoutWritingUntilConfirmed() throws Exception {
        user(1);
        user(2);
        video(1, 11, "2. 救人（The Rescue）.mp4", "sample.mp4");
        video(1, 12, "听写", "3. 义体医生（RipperDoc） .MP4");
        video(1, 13, "复习.mp3", "复习.mp3");
        video(1, 14, "无效字幕", "bad.mp4");
        video(1, 15, "已删除", "复习.mp3");
        jdbc.sql("UPDATE video SET deleted_at=CURRENT_TIMESTAMP WHERE id=15").update();
        video(2, 21, "2. 救人（The Rescue）.mp4", "sample.mp4");
        var files = List.of(
                new Source(5, "２.救人(The RESCUE) .JSON", JSON),
                new Source(7, "3.义体医生(RipperDoc).mp4-en-zh-CN.srt", SRT),
                new Source(8, "复习.vtt", "WEBVTT\n\n00:00.100 --> 00:01.000\nHi!\n你好！".getBytes(UTF_8)),
                new Source(9, "已删除.json", JSON),
                new Source(10, "无效字幕.json", "{}".getBytes(UTF_8)),
                new Source(11, "冒名字幕.json", JSON, "21"));
        var preview = imports.preview(1, files);
        assertThat(preview).extracting(Item::status)
                .containsExactly("READY", "READY", "READY", "UNMATCHED", "INVALID", "UNMATCHED");
        assertThat(preview).extracting(Item::videoId).containsExactly("11", "12", "13", null, "14", null);
        assertThat(preview).noneMatch(Item::overwrite);
        assertThat(subtitles.list(1, 11)).isEmpty();
        List<Item> roundTrip = json.readValue(json.writeValueAsBytes(preview), new TypeReference<>() {});
        assertThat(imports.apply(1, files, roundTrip)).extracting(Item::status)
                .containsExactly("IMPORTED", "IMPORTED", "IMPORTED", "UNMATCHED", "INVALID", "UNMATCHED");
        assertThat(subtitles.list(2, 21)).isEmpty();
        assertThat(cues(1, 11)).singleElement().satisfies(cue -> {
            assertThat(cue.speaker()).isEqualTo("A");
            assertThat(cue.revision()).isEqualTo(3L);
            assertThat(cue.metadata()).containsEntry("verified", true);
        });
        assertThat(cues(1, 12)).extracting(SubtitleDocument.Segment::learningText).containsExactly("Hello.", "This line\nwraps.");
        assertThat(cues(1, 13).getFirst().nativeText()).isEqualTo("你好！");
        assertThat(imports.apply(1, files, preview)).filteredOn(item -> item.videoId() != null && item.segments() > 0)
                .allMatch(item -> item.status().equals("STALE"));
    }

    @Test
    void ambiguousDuplicateAndBusyTargetsRequireUserAction() {
        user(3);
        video(3, 31, "第一课", "同名.mp4");
        video(3, 32, "第二课", "同名.mp4");
        video(3, 33, "第三课", "third.mp4");
        jdbc.sql("""
                INSERT INTO async_task(id,user_id,resource_id,type,status,input_json)
                VALUES(333,3,33,'SUBTITLE_RECOGNITION','RUNNING',JSON_OBJECT())
                """).update();
        subtitles.prepareRecognition(3, 33, 333, "识别", "zh-CN", "en", null, null);
        var files = List.of(new Source(0, "同名.json", JSON), new Source(1, "第一课.srt", SRT),
                new Source(2, "第一课.json", JSON), new Source(3, "第三课.srt", SRT));
        assertThat(imports.preview(3, files)).extracting(Item::status)
                .containsExactly("AMBIGUOUS", "DUPLICATE", "DUPLICATE", "BUSY");
        var picked = List.of(new Source(0, "同名.json", JSON, "32"));
        assertThat(imports.apply(3, picked, imports.preview(3, picked))).extracting(Item::status).containsExactly("IMPORTED");
        assertThat(subtitles.list(3, 31)).isEmpty();
        assertThat(cues(3, 32)).hasSize(1);
    }

    @Test
    void confirmationIsBoundToContentAndRevisionAndCanBeCancelledBetweenFiles() {
        user(4);
        for (int i = 1; i <= 4; i++) video(4, 40 + i, "课程 " + i, i + ".mp4");
        var first = List.of(new Source(0, "1.json", JSON));
        imports.apply(4, first, imports.preview(4, first));
        var update = IntStream.rangeClosed(1, 4).mapToObj(i -> new Source(i, i + ".srt", SRT)).toList();
        var preview = imports.preview(4, update);
        assertThat(preview).extracting(Item::overwrite).containsExactly(true, false, false, false);
        var track = subtitles.list(4, 41).getFirst();
        subtitles.rename(4, Long.parseLong(track.id()), "正在编辑", track.revision());
        var swapped = List.of(update.getFirst(), new Source(2, "2.srt", "invalid".getBytes(UTF_8)),
                update.get(2), update.get(3));
        var check = new AtomicInteger();
        assertThat(imports.apply(4, swapped, preview, () -> check.incrementAndGet() == 4))
                .extracting(Item::status).containsExactly("STALE", "STALE", "IMPORTED", "CANCELLED");
        assertThat(cues(4, 41).getFirst().id()).isEqualTo("cue");
        assertThat(subtitles.list(4, 42)).isEmpty();
        assertThat(subtitles.list(4, 44)).isEmpty();
        var fresh = imports.preview(4, update);
        var selected = List.of(fresh.getFirst());
        assertThat(imports.apply(4, update, selected)).extracting(Item::status).containsExactly("IMPORTED");
        assertThat(subtitles.list(4, 41)).singleElement().satisfies(current -> assertThat(current.id()).isEqualTo(track.id()));
        assertThat(cues(4, 41)).hasSize(2);
    }

    @Test
    void batchesLongTracksInOrderAndRollsBackOnlyTheFailedFile() {
        user(5);
        video(5, 51, "A", "a.mov");
        video(5, 52, "B", "b.mov");
        var original = List.of(new Source(0, "A.json", JSON));
        imports.apply(5, original, imports.preview(5, original));
        // Simulate a mid-import database failure in the second group of cues.
        jdbc.sql("ALTER TABLE subtitle_segment ADD CONSTRAINT reject_cue CHECK (learning_text <> 'reject')").update();
        var good = IntStream.range(0, 212).mapToObj(i -> "{\"startMs\":0,\"endMs\":1000,\"text\":\"line" + i + "\"}")
                .collect(Collectors.joining(",", "[", "]"));
        var files = List.of(new Source(0, "A.json", good.replace("line168", "reject").getBytes(UTF_8)),
                new Source(1, "B.json", good.getBytes(UTF_8)));
        assertThat(imports.apply(5, files, imports.preview(5, files))).extracting(Item::status)
                .containsExactly("FAILED", "IMPORTED");
        assertThat(cues(5, 51)).singleElement().satisfies(cue -> assertThat(cue.id()).isEqualTo("cue"));
        assertThat(cues(5, 52)).extracting(SubtitleDocument.Segment::learningText)
                .containsExactlyElementsOf(IntStream.range(0, 212).mapToObj(i -> "line" + i).toList());
    }

    private List<SubtitleDocument.Segment> cues(long user, long video) {
        var track = subtitles.list(user, video).getFirst();
        return subtitles.segments(user, Long.parseLong(track.id()), null, null, 1, 500).items();
    }

    private void user(long id) {
        jdbc.sql("INSERT INTO sys_user(id,username,email,password_hash,nickname) VALUES(?,?,?,'fixture','学习')")
                .params(id, "learner" + id, "learner" + id + "@example.invalid").update();
        jdbc.sql("INSERT INTO library_folder(id,user_id,name,root_flag) VALUES(?,?,'资料库',TRUE)").params(id, id).update();
    }

    private void video(long owner, long id, String title, String original) {
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES(?,?,?,?,?,5000,10000,'READY')
                """).params(id, owner, owner, title, original).update();
    }

    @Test
    void importsTwoHundredFiles() {
        user(10);
        var bytes = IntStream.range(0,250).mapToObj(i -> "{\"startMs\":"+i*10+",\"endMs\":"+(i*10+9)+",\"text\":\"Hello "+i+"\",\"translation\":\"你好\"}")
                .collect(Collectors.joining(",", "[", "]")).getBytes(UTF_8);
        IntStream.rangeClosed(1,200).forEach(i -> video(10,1000+i,i+". Test File （Sample） .mp4",i+".mp4"));
        var files=IntStream.rangeClosed(1,200).mapToObj(i -> new Source(i,i+".test file (sample).json",bytes)).toList();
        long start=System.nanoTime();
        var checked=imports.preview(10,files);
        assertThat(checked).hasSize(200).allMatch(Item::ready);
        long middle=System.nanoTime();
        var applied=imports.apply(10,files,checked);
        long finish=System.nanoTime();
        System.out.println("RESULT bytes="+bytes.length*200+" previewms="+(middle-start)/1000000+" applyms="+(finish-middle)/1000000);
        assertThat(applied).hasSize(200).allMatch(a -> a.status().equals("IMPORTED"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM subtitle_segment s JOIN subtitle_track t ON s.track_id=t.id WHERE t.user_id=10").query(Integer.class).single()).isEqualTo(50000);
    }

}