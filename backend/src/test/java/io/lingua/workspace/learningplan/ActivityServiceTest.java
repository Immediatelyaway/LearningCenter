package io.lingua.workspace.learningplan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ActivityServiceTest {
    private static final LocalDate FIRST = LocalDate.of(2026, 1, 1);

    @Test
    void combinesOverlappingTabsAndKeepsDistinctVideoCountsAcrossDays() {
        var zone = ZoneId.of("Asia/Shanghai");
        var summary = ActivityService.summarize(FIRST, zone, Instant.parse("2026-12-08T20:00:00Z"), Stream.of(
                interval(7, "2026-12-07T15:59:56Z", "2026-12-07T16:00:04Z"),
                interval(8, "2026-12-07T16:00:00Z", "2026-12-07T16:00:06Z"),
                interval(8, "2026-12-07T16:00:00Z", "2026-12-07T16:00:06Z"),
                interval(7, "2026-12-07T16:00:08Z", "2026-12-07T16:00:10Z")
        ));
        assertThat(summary.days()).containsExactly(
                new ActivityService.Day(LocalDate.of(2026, 12, 7), 4_000, 1),
                new ActivityService.Day(LocalDate.of(2026, 12, 8), 8_000, 2));
        assertThat(summary.watchedMs()).isEqualTo(12_000);
        assertThat(summary.videoCount()).isEqualTo(2);
        assertThat(summary.activeDays()).isEqualTo(2);
        assertThat(summary.longestStreak()).isEqualTo(2);
        assertThat(summary.currentStreak()).isEqualTo(2);
    }

    @Test
    void videoTotalIncludesOldPlaybackAndReturnsOnlyRecentCoverageForReconciliation() {
        long now = 1_000_000;
        var summary = ActivityService.summarizeVideo(now, Stream.of(
                new ActivityService.Interval(7, 200_000, 205_000),
                new ActivityService.Interval(7, 397_000, 403_000),
                new ActivityService.Interval(7, 401_000, 407_000),
                new ActivityService.Interval(7, 407_000, 408_000),
                new ActivityService.Interval(7, 999_000, 1_001_000)
        ));
        assertThat(summary.watchedMs()).isEqualTo(17_000);
        assertThat(summary.recentFromMs()).isEqualTo(400_000);
        assertThat(summary.recentRanges()).containsExactly(
                new ActivityService.Range(400_000L, 408_000L),
                new ActivityService.Range(999_000L, now));
    }

    @Test
    void clipsToTheLocalYearAndAccountsForTheShortDstDay() {
        var zone = ZoneId.of("America/New_York");
        var summary = ActivityService.summarize(FIRST, zone, Instant.parse("2026-12-30T19:00:00Z"), Stream.of(
                interval(1, "2026-01-01T04:59:58Z", "2026-01-01T05:00:02Z"),
                interval(1, "2026-03-09T03:59:58Z", "2026-03-09T04:00:03Z")
        ));
        assertThat(summary.days()).containsExactly(
                new ActivityService.Day(LocalDate.of(2026, 1, 1), 2_000, 1),
                new ActivityService.Day(LocalDate.of(2026, 3, 8), 2_000, 1),
                new ActivityService.Day(LocalDate.of(2026, 3, 9), 3_000, 1));
        assertThat(summary.videoCount()).isEqualTo(1);
        assertThat(summary.longestStreak()).isEqualTo(2);
        assertThat(summary.currentStreak()).isZero();
    }

    private static ActivityService.Interval interval(long video, String start, String end) {
        return new ActivityService.Interval(video, Instant.parse(start).toEpochMilli(), Instant.parse(end).toEpochMilli());
    }
}
