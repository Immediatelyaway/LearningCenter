package io.lingua.workspace.review;

import io.lingua.workspace.learningplan.ActivityService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewProgress {
    public record Overview(LocalDate date, long due, long active, long paused, long answered, long distinctCards,
                           Instant nextDueAt, Instant midnight) {}
    public record Day(LocalDate date, int again, int hard, int good, int easy, long watchedMs) {}
    public record Forecast(LocalDate date, int count) {}
    public record Report(Overview overview, List<Day> days, List<Forecast> upcoming) {}

    private final JdbcClient jdbc;
    private final ActivityService activity;

    ReviewProgress(JdbcClient jdbc, ActivityService activity) {
        this.jdbc = jdbc;
        this.activity = activity;
    }

    @Transactional(readOnly = true)
    public Overview overview(long user, String timeZone) {
        return overview(user, ReviewService.zone(timeZone), Instant.now());
    }

    private Overview overview(long user, ZoneId zone, Instant now) {
        var today = now.atZone(zone).toLocalDate();
        var tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant();
        var current = Timestamp.from(now);
        return jdbc.sql("""
                SELECT d.due, d.active, d.paused, d.next_due, e.answered, e.distinct_cards
                FROM (
                  SELECT COUNT(CASE WHEN status='ACTIVE' AND due_at<=? THEN 1 END) due,
                         COUNT(CASE WHEN status='ACTIVE' THEN 1 END) active,
                         COUNT(CASE WHEN status='PAUSED' THEN 1 END) paused,
                         MIN(CASE WHEN status='ACTIVE' AND due_at>? THEN due_at END) next_due
                    FROM review_item WHERE user_id=?
                ) d CROSS JOIN (
                  SELECT COUNT(*) answered, COUNT(DISTINCT review_item_id) distinct_cards
                    FROM review_event WHERE user_id=? AND reviewed_at>=? AND reviewed_at<?
                ) e
                """).params(current, current, user, user, Timestamp.from(today.atStartOfDay(zone).toInstant()),
                        Timestamp.from(tomorrow)).query((rs, n) -> {
                    Timestamp due = rs.getTimestamp("next_due");
                    return new Overview(today, rs.getLong("due"), rs.getLong("active"), rs.getLong("paused"),
                            rs.getLong("answered"), rs.getLong("distinct_cards"), due == null ? null : due.toInstant(), tomorrow);
                }).single();
    }

    @Transactional(readOnly = true)
    public Report report(long user, String timeZone) {
        ZoneId zone = ReviewService.zone(timeZone);
        Instant now = Instant.now();
        var overview = overview(user, zone, now);
        LocalDate first = overview.date().minusDays(29);
        int[][] ratings = new int[30][4];
        long[] watched = new long[30];
        for (var day : activity.summary(user, first, zone, now).days()) {
            watched[(int)(day.date().toEpochDay() - first.toEpochDay())] = day.watchedMs();
        }
        // Use the learner's local calendar even at DST and year boundaries.
        jdbc.sql("""
                SELECT reviewed_at,rating FROM review_event
                WHERE user_id=? AND reviewed_at>=? AND reviewed_at<=?
                """).params(user, Timestamp.from(first.atStartOfDay(zone).toInstant()), Timestamp.from(now))
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    int day = offset(rs.getTimestamp(1), zone, first);
                    ratings[day][ReviewScheduler.Rating.valueOf(rs.getString(2)).ordinal()]++;
                });
        int[] forecast = new int[7];
        jdbc.sql("""
                SELECT due_at FROM review_item
                WHERE user_id=? AND status='ACTIVE' AND due_at>? AND due_at<?
                """).params(user, Timestamp.from(now),
                        Timestamp.from(overview.date().plusDays(7).atStartOfDay(zone).toInstant()))
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        forecast[offset(rs.getTimestamp(1), zone, overview.date())]++);
        var days = IntStream.range(0, 30).mapToObj(i -> new Day(first.plusDays(i),
                ratings[i][0], ratings[i][1], ratings[i][2], ratings[i][3], watched[i])).toList();
        var upcoming = IntStream.range(0, 7).mapToObj(i -> new Forecast(overview.date().plusDays(i), forecast[i])).toList();
        return new Report(overview, days, upcoming);
    }

    private static int offset(Timestamp timestamp, ZoneId zone, LocalDate first) {
        return (int)(timestamp.toInstant().atZone(zone).toLocalDate().toEpochDay() - first.toEpochDay());
    }
}
