package io.lingua.workspace.subtitle;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.corpus.CorpusSearchService;
import io.lingua.workspace.study.StudyService;
import io.lingua.workspace.vocabulary.DictionaryService;
import io.lingua.workspace.vocabulary.WordbookService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@SpringBootTest
class LearningDataIntegrationTest {
    @Container
    static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired SubtitleService subtitles;
    @Autowired SubtitleSearchService search;
    @Autowired StudyService study;
    @Autowired CorpusSearchService corpus;
    @Autowired DictionaryService dictionary;
    @Autowired WordbookService wordbook;

    @Test
    void indexesOneReadyTrackAcrossThreeDirectoriesAndCapturesAccessibleVocabularySnapshots() {
        user(101);
        user(102);
        folder(101, null, 100, "资料库");
        folder(101, 100L, 101, "课程");
        folder(101, 101L, 102, "讲座");
        folder(101, 100L, 103, "自学");
        folder(102, null, 200, "另一个资料库");

        for (int i = 1; i <= 3; i++) {
            video(101, 100 + i, i);
            var main = track(101, i, "工作字幕");
            subtitles.createSegment(101, Long.parseLong(main.id()), cue("cue", "The bridge is a challenge.", "桥是一项挑战。"));
        }
        video(102, 200, 4);
        var privateTrack = track(102, 4, "个人字幕");
        subtitles.createSegment(102, Long.parseLong(privateTrack.id()), cue("cue", "The bridge is a challenge.", "桥是一项挑战。"));

        assertThat(search.search(101, query("THE BRIDGE", "BOTH", null)).total()).isEqualTo(3);
        var found = search.search(101, query("挑战", "NATIVE", "101"));
        assertThat(found.total()).isEqualTo(2);
        assertThat(found.items()).allSatisfy(hit -> {
            assertThat(hit.directoryPath()).contains("课程");
            assertThat(hit.displayFolderPath()).contains("资料库 / 课程");
            assertThat(hit.matches()).containsExactly(new SubtitleSearchService.Match("nativeText", 4, 6));
        });
        var initial = subtitles.list(101, 1).getFirst();
        var editable = subtitles.list(101, 3).getFirst();
        long editableId = Long.parseLong(editable.id());
        var original = subtitles.segments(101, editableId, null, null, 1, 20).items().getFirst();
        subtitles.batchEdit(101, editableId, new SubtitleService.BatchEdit("SPLIT", editable.revision(),
                List.of(original.resourceId()), null, 2000L, "The bridge", "is a challenge.", "桥是", "一项挑战。"));
        var split = subtitles.segments(101, editableId, null, null, 1, 20).items();
        assertThat(split).extracting(SubtitleDocument.Segment::startMs).containsExactly(1000L, 2000L);
        var merged = subtitles.batchEdit(101, editableId, new SubtitleService.BatchEdit("MERGE", null,
                split.stream().map(SubtitleDocument.Segment::resourceId).toList(), null, null, null, null, null, null));
        assertThatThrownBy(() -> subtitles.batchEdit(101, editableId, new SubtitleService.BatchEdit("OFFSET", merged.revision(),
                null, -1500L, null, null, null, null, null))).isInstanceOf(ApiException.class);
        assertThat(subtitles.segments(101, editableId, null, null, 1, 20).items()).singleElement()
                .satisfies(item -> assertThat(item.startMs()).isEqualTo(1000));

        var mergedCue = subtitles.segments(101, editableId, null, null, 1, 20).items().getFirst();
        subtitles.editSegment(101, Long.parseLong(mergedCue.resourceId()), new SubtitleDocument.Segment(null,
                null, null, "The bridge is a challenge.", "桥是一项挑战。", null, null, null, null, mergedCue.revision(),
                null, null, null, null));

        jdbc.sql("UPDATE video SET deleted_at=CURRENT_TIMESTAMP WHERE id=2").update();
        assertThat(search.search(101, query("挑战", "NATIVE", null)).total()).isEqualTo(2);
        jdbc.sql("UPDATE video SET deleted_at=NULL WHERE id=2").update();

        study.saveProgress(101, 1, new StudyService.ProgressInput(1000L, 1.25, .65, initial.id(), false));
        assertThat(study.recent(101, 1, 10).items()).singleElement().satisfies(item -> {
            assertThat(item.positionMs()).isEqualTo(1000);
            assertThat(item.activeTrackId()).isEqualTo(initial.id());
        });
        var note = study.createNote(101, 1, new StudyService.NoteInput(1000L, "定位到桥"));
        assertThat(study.editNote(101, Long.parseLong(note.id()), new StudyService.NoteInput(null, "继续听")).content())
                .isEqualTo("继续听");

        assertThat(dictionary.search("challenged", "en", "CET4", "EXACT", 1, 20).items())
                .singleElement().satisfies(entry -> assertThat(entry.lemma()).isEqualTo("challenge"));
        var input = new WordbookService.Save(null, " CHALLENGED ", "en", null,
                new WordbookService.ContextInput("1", initial.id(), "cue", 0L, null, null));
        var word = wordbook.add(101, input);
        assertThat(wordbook.add(101, input).id()).isEqualTo(word.id());
        Instant now = Instant.now();
        var dates = new WordbookService.Filters(null, null, null, null, null,
                now.minus(1, ChronoUnit.DAYS).toString(), now.plus(1, ChronoUnit.DAYS).toString());
        assertThat(wordbook.list(101, dates, 1, 20).total()).isEqualTo(1);
        var futureDate = now.atOffset(ZoneOffset.UTC).toLocalDate().plusDays(2);
        var future = new WordbookService.Filters(null, null, null, null, null,
                futureDate.toString(), futureDate.plusDays(1).toString());
        assertThat(wordbook.list(101, future, 1, 20).total()).isZero();
        assertThat(wordbook.detail(101, Long.parseLong(word.id())).contexts()).singleElement()
                .satisfies(context -> assertThat(context.learningText()).isEqualTo("The bridge is a challenge."));
        assertThatThrownBy(() -> wordbook.detail(102, Long.parseLong(word.id()))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> subtitles.segments(102, Long.parseLong(initial.id()), null, null, 1, 50))
                .isInstanceOf(ApiException.class);
        var replacement = importTrack(101, 1, "修订版", cue("next", "An alternative interpretation.", "另一种解释。"));
        assertThat(replacement.id()).isEqualTo(initial.id());
        assertThat(subtitles.list(101, 1)).containsExactly(replacement);
        assertThat(search.search(101, query("THE BRIDGE", "LEARNING", null)).total()).isEqualTo(2);
        assertThat(search.search(101, query("解释", "NATIVE", null)).total()).isEqualTo(1);
        jdbc.sql("DELETE FROM video WHERE id=1").update();
        assertThat(wordbook.detail(101, Long.parseLong(word.id())).contexts()).singleElement().satisfies(context -> {
            assertThat(context.videoId()).isNull();
            assertThat(context.learningText()).isEqualTo("The bridge is a challenge.");
        });
    }

    @Test
    void personalCorpusCountsRealOccurrencesAndReflectsTrackChangesAcrossThreeDirectories() {
        user(301);
        user(302);
        folder(301, null, 300, "资料库");
        folder(301, 300L, 301, "课程");
        folder(301, 301L, 302, "讲座");
        folder(301, 300L, 303, "自学");
        folder(302, null, 400, "他人资料库");
        video(301, 301, 31);
        video(301, 302, 32);
        video(301, 303, 33);
        video(302, 400, 34);
        var a = track(301, 31, "课程字幕");
        var b = track(301, 32, "讲座字幕");
        var c = track(301, 33, "自学字幕");
        var own = track(302, 34, "其他用户字幕");
        long aId = Long.parseLong(a.id());
        long bId = Long.parseLong(b.id());
        String timedText = "🙂 Challenge a challenge; challenged and unchallenged.";
        var time = new SubtitleDocument.WordTiming(0, "Challenge", 3, 12, 1170L, 1300L, .95);
        subtitles.createSegment(301, aId, new SubtitleDocument.Segment("cue", 1000L, 3000L, timedText,
                "挑战接连出现。", List.of("MANUAL"), null, null, "final", 1L, List.of(time), null, null, null));
        var editable = subtitles.createSegment(301, bId, cue("b", "Two challenges.", "两项挑战。"));
        subtitles.createSegment(301, Long.parseLong(c.id()), cue("c", "We are challenging assumptions.", "挑战假设。"));
        subtitles.createSegment(302, Long.parseLong(own.id()), cue("private", "Challenge challenge.", "其他用户。"));
        jdbc.sql("INSERT INTO user_tag(id,user_id,name,color) VALUES(301,301,'课程','#445566')").update();
        jdbc.sql("INSERT INTO video_tag(user_id,video_id,tag_id) VALUES(301,32,301)").update();

        var lemma = corpus.search(301, corpusQuery("Challenged", CorpusSearchService.Mode.LEMMA, null, List.of(), null, 1, 2));
        assertThat(lemma.lemmas()).containsExactly("challenge");
        assertThat(lemma.total()).isEqualTo(3);
        assertThat(lemma.occurrences()).isEqualTo(5);
        assertThat(lemma.videoCount()).isEqualTo(3);
        assertThat(lemma.coveredVideos()).isEqualTo(3);
        assertThat(lemma.items()).hasSize(2);
        var page = corpus.search(301, corpusQuery("Challenged", CorpusSearchService.Mode.LEMMA, null, List.of(), null, 2, 2));
        var hit = page.items().getFirst();
        assertThat(hit.videoId()).isEqualTo("31");
        assertThat(hit.folderPath()).isEqualTo("资料库 / 课程");
        assertThat(hit.matches()).hasSize(3);
        assertThat(hit.matches().getFirst()).isEqualTo(new CorpusSearchService.Match(3, 12, 1170L, 1300L));
        assertThat(corpus.search(301, corpusQuery("challenge", CorpusSearchService.Mode.WORD, "301", List.of(), null, 1, 20))
                .occurrences()).isEqualTo(2);
        assertThat(corpus.search(301, corpusQuery("challenge A challenge", CorpusSearchService.Mode.PHRASE, null, List.of(), null, 1, 20))
                .occurrences()).isEqualTo(1);
        assertThat(corpus.search(301, corpusQuery("challenge", null, null, List.of("301"), null, 1, 20))
                .items()).extracting(CorpusSearchService.Context::videoId).containsExactly("32");
        assertThat(corpus.search(301, corpusQuery("challenge", null, null, List.of(), "34", 1, 20))
                .total()).isZero();
        assertThat(corpus.search(302, corpusQuery("challenge", null, null, List.of(), null, 1, 20))
                .occurrences()).isEqualTo(2);
        assertThatThrownBy(() -> corpus.search(302, corpusQuery("challenge", null, "301", List.of(), null, 1, 20)))
                .isInstanceOf(ApiException.class);

        subtitles.editSegment(301, Long.parseLong(editable.resourceId()), new SubtitleDocument.Segment(null, null, null,
                "Two puzzles.", null, null, null, null, null, editable.revision(), null, null, null, null));
        assertThat(corpus.search(301, corpusQuery("challenge", null, null, List.of(), null, 1, 20))
                .occurrences()).isEqualTo(4);
        var replacement = importTrack(301, 31, "新字幕", cue("new", "A debate.", "一场辩论。"));
        assertThat(replacement.id()).isEqualTo(a.id());
        assertThat(corpus.search(301, corpusQuery("challenge", null, null, List.of(), null, 1, 20))
                .occurrences()).isEqualTo(1);
        jdbc.sql("UPDATE video SET deleted_at=CURRENT_TIMESTAMP WHERE id=33").update();
        var trashed = corpus.search(301, corpusQuery("challenge", null, null, List.of(), null, 1, 20));
        assertThat(trashed.total()).isZero();
        assertThat(trashed.coveredVideos()).isEqualTo(2);
        jdbc.sql("UPDATE video SET deleted_at=NULL WHERE id=33").update();
        assertThat(corpus.search(301, corpusQuery("challenge", null, null, List.of(), null, 1, 20))
                .total()).isEqualTo(1);
    }

    @Test
    void recognitionPublishesOnTheSameTrackAndPreservesPreviousContentUntilSuccess() {
        long owner = 401;
        long video = 41;
        user(owner);
        folder(owner, null, 410, "字幕验证");
        video(owner, 410, video);

        var manual = track(owner, video, "工作字幕");
        long trackId = Long.parseLong(manual.id());
        var original = subtitles.createSegment(owner, trackId, cue("manual", "Old dialogue.", ""));
        var existing = subtitles.list(owner, video).getFirst();
        assertThat(track(owner, video, "重复创建").id()).isEqualTo(manual.id());
        jdbc.sql("""
                INSERT INTO async_task(id,user_id,resource_id,type,status,input_json)
                VALUES(4100,:user,:video,'AI_RECOGNITION','RUNNING',JSON_OBJECT())
                """).param("user", owner).param("video", video).update();

        assertThatThrownBy(() -> subtitles.prepareRecognition(owner, video, 4100, "智能体识别",
                "zh-CN", "en", null, null)).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.code()).isEqualTo("RECOGNITION_REPLACE_REQUIRED"));
        assertThat(subtitles.prepareRecognition(owner, video, 4100, "智能体识别", "zh-CN", "en",
                existing.id(), Long.toString(existing.revision()))).isEqualTo(trackId);

        var newCue = SubtitleDocument.Segment.recognized("generated", 200L, 800L,
                "New dialogue.", "新对白。", List.of("ASR"), "final", 2);
        assertThat(subtitles.recordRecognitionSegment(owner, trackId, 4100, newCue).resourceId()).isNull();
        assertThat(subtitles.segments(owner, trackId, null, null, 1, 20).items()).containsExactly(original);
        assertThatThrownBy(() -> importTrack(owner, video, "并发导入", cue("import", "Imported.", "")))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("RECOGNITION_ACTIVE"));

        subtitles.failRecognition(owner, trackId, 4100);
        assertThat(subtitles.list(owner, video).getFirst().status()).isEqualTo("READY");
        assertThat(subtitles.segments(owner, trackId, null, null, 1, 20).items()).containsExactly(original);
        assertThat(subtitles.generatedSegments(owner, trackId, 4100, 1, 20))
                .extracting(SubtitleDocument.Segment::learningText).containsExactly("New dialogue.");

        subtitles.finishRecognition(owner, trackId, 4100);
        assertThat(subtitles.list(owner, video)).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(existing.id());
            assertThat(item.source()).isEqualTo("AI");
            assertThat(item.revision()).isGreaterThan(existing.revision());
        });
        assertThat(subtitles.segments(owner, trackId, null, null, 1, 20).items())
                .extracting(SubtitleDocument.Segment::learningText).containsExactly("New dialogue.");
        var imported = importTrack(owner, video, "导入字幕", cue("import", "Imported.", ""));
        assertThat(subtitles.list(owner, video)).containsExactly(imported);
        assertThat(subtitles.segments(owner, trackId, null, null, 1, 20).items())
                .extracting(SubtitleDocument.Segment::learningText).containsExactly("Imported.");
    }

    @Test
    void scopedRecognitionPreservesTheSurroundingPublishedCuesAndTheirIds() {
        long owner = 482;
        user(owner);
        folder(owner, null, 4820, "局部识别");
        video(owner, 4820, 4821);
        long track = Long.parseLong(track(owner, 4821, "原轨道").id());
        var before = subtitles.createSegment(owner, track, SubtitleDocument.Segment.recognized("before",
                0L, 1000L, "Before", "", List.of("MANUAL"), "final", 1));
        subtitles.createSegment(owner, track, cue("inside", "Replace", ""));
        var after = subtitles.createSegment(owner, track, SubtitleDocument.Segment.recognized("after",
                3000L, 5000L, "After", "", List.of("MANUAL"), "final", 1));
        var current = subtitles.list(owner, 4821).getFirst();
        jdbc.sql("""
                INSERT INTO async_task(id,user_id,resource_id,type,status,input_json)
                VALUES(4822,482,4821,'AI_RECOGNITION','RUNNING',JSON_OBJECT())
                """).update();
        subtitles.prepareRecognition(owner, 4821, 4822, "识别", "zh-CN", "en",
                current.id(), Long.toString(current.revision()));
        subtitles.recordRecognitionSegment(owner, track, 4822, SubtitleDocument.Segment.recognized("new",
                1100L, 2900L, "Corrected", "", List.of("ASR"), "final", 1));
        subtitles.finishRecognition(owner, track, 4822, 1000, 3000L);
        var rows = subtitles.segments(owner, track, null, null, 1, 10).items();
        assertThat(rows).extracting(SubtitleDocument.Segment::learningText).containsExactly("Before", "Corrected", "After");
        assertThat(rows.getFirst()).isEqualTo(before);
        assertThat(rows.getLast()).isEqualTo(after);
    }

    private SubtitleService.TrackView importTrack(long user, long video, String title, SubtitleDocument.Segment cue) {
        var track = new SubtitleDocument.Track(title, "zh-CN", "en", "IMPORT", 5000L);
        return subtitles.importDocument(user, video, new SubtitleFormats.Parsed(track, List.of(cue), 1, List.of()));
    }

    private CorpusSearchService.Search corpusQuery(String q, CorpusSearchService.Mode mode, String folderId,
                                                    List<String> tags, String video, int page, int size) {
        return new CorpusSearchService.Search(q, mode, "en", folderId, tags, video, page, size);
    }

    private SubtitleSearchService.Request query(String q, String language, String folderId) {
        return new SubtitleSearchService.Request(q, folderId, List.of(), language, 1, 20);
    }

    private SubtitleService.TrackView track(long user, long video, String title) {
        return subtitles.createManual(user, video, new SubtitleDocument.Track(title, "zh-CN", "en", "MANUAL", 5000L));
    }

    private SubtitleDocument.Segment cue(String key, String original, String translation) {
        return SubtitleDocument.Segment.recognized(key, 1000L, 3000L, original, translation, List.of("MANUAL"), "final", 1);
    }

    private void user(long id) {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES(:id,:username,:email,'test-fixture-hash',:username)
                """).param("id", id).param("username", "study" + id).param("email", "study" + id + "@example.invalid").update();
    }

    private void folder(long user, Long parent, long id, String name) {
        jdbc.sql("""
                INSERT INTO library_folder(id,user_id,parent_id,name,root_flag) VALUES(:id,:user,:parent,:name,:root)
                """).param("id", id).param("user", user).param("parent", parent).param("name", name)
                .param("root", parent == null).update();
    }

    private void video(long user, long folder, long id) {
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES(:id,:user,:folder,:title,'sample.mp4',5000,12345,'READY')
                """).param("id", id).param("user", user).param("folder", folder).param("title", "视频 " + id).update();
    }
}
