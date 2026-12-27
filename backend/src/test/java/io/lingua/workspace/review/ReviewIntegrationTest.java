package io.lingua.workspace.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.vocabulary.WordbookService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReviewIntegrationTest {
    @Container static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcClient db;
    @Autowired ReviewService review;
    @Autowired ReviewLibrary library;
    @Autowired ReviewProgress progress;
    @Autowired FavoriteLineService favorites;
    @Autowired WordbookService wordbook;
    @Autowired SubtitleService subtitles;

    private final ReviewService.Filter all = new ReviewService.Filter(null, null, 1, 10);

    @Test
    void enrollsMixedFavoritesOnceAndReportsRatingsInTheLearnersCalendar() {
        createUser(881);
        createUser(882);
        createVideo(881, 891);
        var track = subtitles.createManual(881, 891,
                new SubtitleDocument.Track("早课", "zh-CN", "en", "MANUAL", 6500L));
        var cue = subtitles.createSegment(881, Long.parseLong(track.id()), SubtitleDocument.Segment.recognized(
                "daily", 1000, 3600, "Make room for one more chair.", "再腾一个位置。", List.of("MANUAL"), "final", 1));
        var phrase = wordbook.add(881, new WordbookService.Save(null, "make room for", "en", "给……腾出空间",
                new WordbookService.ContextInput("891", track.id(), cue.id(), cue.startMs(), null, null)));
        var line = favorites.addSegment(881, Long.parseLong(cue.resourceId()), cue.revision());
        var selected = List.of(
                new ReviewLibrary.Selection(ReviewLibrary.Kind.PHRASE, List.of(Long.valueOf(phrase.id()))),
                new ReviewLibrary.Selection(ReviewLibrary.Kind.LINE, List.of(Long.valueOf(line.id()))));
        assertThat(library.choices(881, ReviewLibrary.Kind.PHRASE, "腾出", 1).total()).isOne();
        assertThat(library.choices(881, ReviewLibrary.Kind.LINE, "一个位置", 1).total()).isOne();
        assertThat(library.addBatch(882, selected).added()).isZero();
        assertThat(library.addBatch(881, selected).added()).isEqualTo(2);
        assertThat(library.addBatch(881, selected).added()).isZero();
        assertThat(library.choices(881, ReviewLibrary.Kind.LINE, "", 1).counts().values()).containsOnly(0L);
        var query = new ReviewService.Filter(null, null, 1, 10, "腾出");
        var card = review.cards(881, query, true, "Asia/Shanghai").items().getFirst();
        assertThat(card.snapshot().learningText()).isEqualTo("Make room for one more chair.");
        assertThat(card.snapshot().endMs()).isEqualTo(3600L);
        var rating = ReviewScheduler.Rating.HARD;
        var answer = new ReviewService.Answer(rating, card.revision());
        var event = review.answer(881, Long.parseLong(card.id()), "enroll-hard", answer);
        assertThat(review.answer(881, Long.parseLong(card.id()), "enroll-hard", answer).id()).isEqualTo(event.id());
        assertThat(event.state().intervalMinutes()).isEqualTo(card.intervals().get(rating));
        for (String zone : List.of("Asia/Shanghai", "Pacific/Honolulu", "America/New_York")) {
            var date = event.reviewedAt().atZone(java.time.ZoneId.of(zone)).toLocalDate();
            var report = progress.report(881, zone);
            assertThat(report.overview().due()).isOne();
            assertThat(report.days()).hasSize(30).anySatisfy(day -> {
                assertThat(day.date()).isEqualTo(date);
                assertThat(day.hard()).isOne();
            });
            assertThat(report.upcoming()).hasSize(7);
            assertThat(report.upcoming().stream().mapToInt(ReviewProgress.Forecast::count).sum()).isOne();
            assertThat(review.history(881, query, date, zone, rating).total()).isOne();
            assertThat(review.history(881, query, date.minusDays(1), zone, rating).total()).isZero();
            assertThat(review.history(882, query, date, zone, rating).total()).isZero();
        }
    }

    @Test
    void movesLegacySnapshotsToFavoritesAndIsolatesChangesFromOtherAccounts() throws Exception {
        createUser(861);
        createUser(862);
        createVideo(861, 871);
        var track = subtitles.createManual(861, 871,
                new SubtitleDocument.Track("字幕", "zh-CN", "en", "MANUAL", 6500L));
        long trackId = Long.parseLong(track.id());
        var first = subtitles.createSegment(861, trackId, SubtitleDocument.Segment.recognized(
                "legacy", 500, 1800, "Keep the legacy sentence.", "保留旧台词。", List.of("MANUAL"), "final", 1));
        var second = subtitles.createSegment(861, trackId, SubtitleDocument.Segment.recognized(
                "saved", 2100, 3800, "Keep the new sentence.", "保留新台词。", List.of("MANUAL"), "final", 1));
        long firstId = Long.parseLong(first.resourceId());
        long secondId = Long.parseLong(second.resourceId());
        var word = wordbook.add(861, new WordbookService.Save("2", "significant", "en", null,
                new WordbookService.ContextInput("871", track.id(), first.id(), first.startMs(), null, null)));
        long context = Long.parseLong(word.contexts().getFirst().id());
        review.add(861, new ReviewSources.AddItem(ReviewSources.Kind.SENTENCE, null, null, firstId, first.revision()));
        review.add(861, new ReviewSources.AddItem(ReviewSources.Kind.CONTEXT, null, context, null, null));
        review.add(861, new ReviewSources.AddItem(ReviewSources.Kind.WORD, Long.parseLong(word.id()), null, null, null));

        var migration = new ClassPathResource("db/migration/V10__line_favorites.sql").getContentAsString(StandardCharsets.UTF_8);
        db.sql(migration.substring(migration.indexOf("INSERT INTO favorite_line"))).update();
        assertThat(favorites.list(861, "", 1, 10).total()).isEqualTo(2);
        assertThat(favorites.contexts(861, List.of(context))).containsExactly(Long.toString(context));
        assertThat(favorites.list(862, "", 1, 10).total()).isZero();
        assertThatThrownBy(() -> favorites.videoSegments(862, 871)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> favorites.addSegment(862, secondId, second.revision())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> favorites.addSegment(861, secondId, second.revision() + 1)).isInstanceOf(ApiException.class);

        db.sql("UPDATE subtitle_track SET status='PARTIAL' WHERE id=?").param(trackId).update();
        db.sql("UPDATE subtitle_segment SET status='draft' WHERE id=?").param(secondId).update();
        assertThatThrownBy(() -> favorites.addSegment(861, secondId, second.revision())).isInstanceOf(ApiException.class);
        db.sql("UPDATE subtitle_segment SET status='final' WHERE id=?").param(secondId).update();
        var added = favorites.addSegment(861, secondId, second.revision());
        assertThat(favorites.addSegment(861, secondId, second.revision()).id()).isEqualTo(added.id());
        assertThat(favorites.videoSegments(861, 871)).containsExactlyInAnyOrder(first.resourceId(), second.resourceId());
        assertThat(favorites.list(861, "新台词", 1, 10).items()).containsExactly(added);
        long favoriteId = Long.parseLong(added.id());
        favorites.remove(861, favoriteId);
        assertThat(favorites.grouped(861, "新台词", 1, 10).items()).isEmpty();
        assertThat(favorites.videoSegments(861, 871)).containsExactly(first.resourceId());
        assertThat(favorites.addSegment(861, secondId, second.revision()).id()).isEqualTo(added.id());
        assertThatThrownBy(() -> favorites.restore(862, favoriteId)).isInstanceOf(ApiException.class);
        favorites.remove(862, Long.parseLong(added.id()));
        assertThat(favorites.list(861, "", 1, 10).total()).isEqualTo(3);

        db.sql("DELETE FROM video WHERE id=871").update();
        assertThat(favorites.list(861, "台词", 1, 10).items())
                .hasSize(3).allMatch(line -> !line.videoAvailable() && !line.playable());
        favorites.remove(861, favoriteId);
        assertThat(favorites.list(861, "新台词", 1, 10).items()).isEmpty();
        assertThat(favorites.restore(861, favoriteId).snapshot()).isEqualTo(added.snapshot());
        favorites.removeSource(861, "sentence:" + firstId);
        assertThat(favorites.list(861, "", 1, 10).total()).isEqualTo(2);
        assertThat(review.cards(861, all, false, "Asia/Shanghai").total()).isEqualTo(3);
    }

    @Test
    void schedulesOnceUnderConcurrentRetriesAndKeepsTheOriginalSnapshotAfterDeletion() throws Exception {
        createUser(821);
        createUser(822);
        createVideo(821, 831);
        var track = subtitles.createManual(821, 831,
                new SubtitleDocument.Track("双语正片", "zh-CN", "en", "MANUAL", 6500L));
        var first = subtitles.createSegment(821, Long.parseLong(track.id()), SubtitleDocument.Segment.recognized(
                "cue-1", 1000, 2400, "A significant idea.", "一个重要想法。", List.of("MANUAL"), "final", 1));
        var second = subtitles.createSegment(821, Long.parseLong(track.id()), SubtitleDocument.Segment.recognized(
                "cue-2", 3200, 4100, "A significant change.", "一次显著变化。", List.of("MANUAL"), "final", 1));
        var word = wordbook.add(821, new WordbookService.Save("2", "significant", "en", null,
                new WordbookService.ContextInput("831", track.id(), first.id(), first.startMs(), null, null)));
        var firstContext = word.contexts().getFirst();
        wordbook.addContext(821, Long.parseLong(word.id()), new WordbookService.ContextInput(
                "831", track.id(), second.id(), second.startMs(), null, null));
        var secondContext = wordbook.detail(821, Long.parseLong(word.id())).contexts().stream()
                .filter(row -> !row.id().equals(firstContext.id())).findFirst().orElseThrow();
        var wordCard = review.add(821, new ReviewSources.AddItem(ReviewSources.Kind.WORD, Long.parseLong(word.id()), null, null, null));
        var fromSavedContext = new ReviewSources.AddItem(ReviewSources.Kind.CONTEXT, null, Long.parseLong(firstContext.id()), null, null);
        var contextCard = review.add(821, fromSavedContext);
        var otherContext = review.add(821, new ReviewSources.AddItem(ReviewSources.Kind.CONTEXT, null,
                Long.parseLong(secondContext.id()), null, null));
        var sentence = new ReviewSources.AddItem(ReviewSources.Kind.SENTENCE, null, null,
                Long.parseLong(first.resourceId()), first.revision());
        var sentenceCard = review.add(821, sentence);
        assertThat(contextCard.playable()).isTrue();
        assertThat(contextCard.snapshot().endMs()).isEqualTo(2400);
        assertThat(wordCard.snapshot().definition()).contains("显著");
        assertThat(otherContext.id()).isNotEqualTo(contextCard.id());
        assertThat(review.add(821, fromSavedContext).id()).isEqualTo(contextCard.id());
        assertThat(review.add(821, sentence).id()).isEqualTo(sentenceCard.id());
        assertThat(review.cards(821, all, true, "Asia/Shanghai").total()).isEqualTo(4);
        assertThat(review.cards(821, new ReviewService.Filter("CET6", 831L, 1, 1), true, "Asia/Shanghai").total()).isEqualTo(2);
        assertThat(review.cards(822, all, true, "Asia/Shanghai").items()).isEmpty();
        assertThatThrownBy(() -> review.add(822, sentence)).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).status()).isEqualTo(HttpStatus.NOT_FOUND));

        long cardId = Long.parseLong(contextCard.id());
        var answer = new ReviewService.Answer(ReviewScheduler.Rating.GOOD, contextCard.revision());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var release = new CountDownLatch(1);
            java.util.concurrent.Callable<ReviewService.Event> submit = () -> {
                release.await();
                return review.answer(821, cardId, "same-operation", answer);
            };
            var a = workers.submit(submit);
            var b = workers.submit(submit);
            release.countDown();
            var committed = a.get(10, TimeUnit.SECONDS);
            assertThat(b.get(10, TimeUnit.SECONDS)).isEqualTo(committed);
            assertThat(committed.nextDueAt()).isEqualTo(committed.reviewedAt().plusSeconds(86400));
            assertThat(committed.state().reviews()).isEqualTo(1);
        }
        assertThat(review.history(821, all).total()).isEqualTo(1);
        assertThat(review.history(822, all).total()).isZero();
        assertThat(review.cards(821, all, true, "Asia/Shanghai").reviewedToday()).isEqualTo(1);
        assertThat(wordbook.detail(821, Long.parseLong(word.id())).masteryStatus()).isEqualTo("UNLEARNED");
        assertThatThrownBy(() -> review.answer(821, cardId, "different-operation", answer)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> review.answer(821, cardId, "same-operation",
                new ReviewService.Answer(ReviewScheduler.Rating.EASY, contextCard.revision()))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> review.answer(822, cardId, "another-user", answer)).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).status()).isEqualTo(HttpStatus.NOT_FOUND));

        long wordCardId = Long.parseLong(wordCard.id());
        var paused = review.status(821, wordCardId, new ReviewService.StatusChange(ReviewService.Status.PAUSED, wordCard.revision()));
        assertThat(review.cards(821, all, true, "Asia/Shanghai").total()).isEqualTo(2);
        var resumed = review.status(821, wordCardId, new ReviewService.StatusChange(ReviewService.Status.ACTIVE, paused.revision()));
        assertThat(resumed.dueAt()).isEqualTo(wordCard.dueAt());

        db.sql("DELETE FROM video WHERE id=831").update();
        db.sql("DELETE FROM user_word WHERE id=?").param(Long.parseLong(word.id())).update();
        var archived = review.cards(821, new ReviewService.Filter(null, 831L, 1, 10), false, "Asia/Shanghai");
        assertThat(archived.total()).isEqualTo(3);
        assertThat(archived.items()).allMatch(item -> !item.videoAvailable() && !item.playable());
        var textOnly = archived.items().stream().filter(item -> item.id().equals(sentenceCard.id())).findFirst().orElseThrow();
        assertThat(textOnly.snapshot().learningText()).isEqualTo("A significant idea.");
        assertThat(textOnly.snapshot().nativeText()).isEqualTo("一个重要想法。");
        review.answer(821, Long.parseLong(textOnly.id()), "after-deletion",
                new ReviewService.Answer(ReviewScheduler.Rating.AGAIN, textOnly.revision()));
        assertThat(review.export(821).history()).hasSize(2);
        assertThat(review.export(822).cards()).isEmpty();
    }

    private void createUser(long id) {
        db.sql("INSERT INTO sys_user(id,username,email,nickname,password_hash) VALUES (?,?,?,?,?)")
                .params(id, "review-" + id, "review-" + id + "@example.test", "review-" + id, "test").update();
    }

    private void createVideo(long user, long video) {
        db.sql("INSERT INTO library_folder(id,user_id,name,root_flag) VALUES (?,?,?,TRUE)")
                .params(video, user, "review root").update();
        db.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,duration_ms,size_bytes,media_status)
                VALUES (?,?,?,?,?,6500,20,'READY')
                """).params(video, user, video, "Lesson with audio", "review.mp4").update();
        db.sql("INSERT INTO media_asset(user_id,video_id,asset_type,storage_key,mime_type,size_bytes,status) VALUES (?,?,?,?,?,20,'READY')")
                .params(user, video, "ORIGINAL", "test/review.mp4", "video/mp4").update();
    }
}
