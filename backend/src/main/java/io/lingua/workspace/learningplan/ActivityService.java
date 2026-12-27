package io.lingua.workspace.learningplan;

import io.lingua.workspace.common.ApiException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ActivityService {
    private static final long MAX_RANGE_MS = 30_000;
    private static final long MAX_AGE_MS = 10 * 60_000;
    private static final long FUTURE_TOLERANCE_MS = 60_000;
    private static final int MAX_RANGES = 64;

    private final JdbcClient jdbc;
    private final JdbcTemplate writes;

    public ActivityService(JdbcClient jdbc, JdbcTemplate writes) {
        this.jdbc = jdbc;
        this.writes = writes;
    }

    public record Range(Long startMs, Long endMs) {}
    public record Input(List<Range> ranges) {}
    public record Day(LocalDate date, long watchedMs, int videoCount) {}
    public record Summary(List<Day> days, long watchedMs, int videoCount, int activeDays,
                          int longestStreak, int currentStreak) {}
    public record VideoSummary(long watchedMs, long recentFromMs, List<Range> recentRanges) {}
    record Interval(long videoId, long startMs, long endMs) {}

    @Transactional
    public void save(long user, long video, Input input) {
        long now = Instant.now().toEpochMilli();
        if (input == null || input.ranges() == null || input.ranges().isEmpty() || input.ranges().size() > MAX_RANGES) {
            throw invalidActivity();
        }
        for (var range : input.ranges()) {
            if (range == null || range.startMs() == null || range.endMs() == null || range.startMs() < now - MAX_AGE_MS
                    || range.endMs() > now + FUTURE_TOLERANCE_MS || range.endMs() <= range.startMs()
                    || range.endMs() - range.startMs() > MAX_RANGE_MS) throw invalidActivity();
        }
        // Video ids are retained for distinct historical counts after the original file is removed.
        jdbc.sql("SELECT id FROM video WHERE user_id=? AND id=? AND deleted_at IS NULL AND media_status='READY' FOR SHARE")
                .params(user, video).query(Long.class).optional().orElseThrow(ApiException::notFound);
        writes.batchUpdate("""
                INSERT INTO learning_activity(user_id,video_id,start_ms,end_ms) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE end_ms=learning_activity.end_ms
                """, input.ranges().stream().map(range -> new Object[]{user, video, range.startMs(), range.endMs()}).toList());
    }

    public Summary summary(long user, int year, String timeZone) {
        if (year < 1000 || year > 9999) throw ApiException.badRequest("INVALID_ACTIVITY_YEAR", "请选择有效年份");
        ZoneId zone;
        try { zone = ZoneId.of(timeZone); }
        catch (DateTimeException error) { throw ApiException.badRequest("INVALID_ACTIVITY_TIME_ZONE", "请选择有效时区"); }

        return summary(user, LocalDate.of(year, 1, 1), zone, Instant.now());
    }

    public Summary summary(long user, LocalDate first, ZoneId zone, Instant now) {
        long from = epoch(first, zone);
        long to = Math.min(epoch(first.plusYears(1), zone), now.toEpochMilli());
        try (var rows = jdbc.sql("""
                SELECT video_id, start_ms, end_ms FROM learning_activity
                WHERE user_id=? AND start_ms>=? AND start_ms<? AND end_ms>?
                ORDER BY start_ms,video_id,end_ms
                """).params(user, from - MAX_RANGE_MS, to, from)
                .query((rs, row) -> new Interval(rs.getLong(1), rs.getLong(2), rs.getLong(3))).stream()) {
            return summarize(first, zone, now, rows);
        }
    }

    @Transactional(readOnly = true)
    public VideoSummary videoSummary(long user, long video) {
        jdbc.sql("SELECT id FROM video WHERE user_id=? AND id=? AND deleted_at IS NULL")
                .params(user, video).query(Long.class).optional().orElseThrow(ApiException::notFound);
        long now = Instant.now().toEpochMilli();
        try (var rows = jdbc.sql("""
                SELECT video_id, start_ms, end_ms FROM learning_activity
                WHERE user_id=? AND video_id=? AND start_ms<?
                ORDER BY start_ms,end_ms
                """).params(user, video, now)
                .query((rs, row) -> new Interval(rs.getLong(1), rs.getLong(2), rs.getLong(3))).stream()) {
            return summarizeVideo(now, rows);
        }
    }

    static VideoSummary summarizeVideo(long now, Stream<Interval> intervals) {
        long recentFrom = now - MAX_AGE_MS;
        var recent = new ArrayList<Range>();
        long watched = 0;
        long lastEnd = Long.MIN_VALUE;
        var rows = intervals.iterator();
        while (rows.hasNext()) {
            var range = rows.next();
            long start = Math.max(range.startMs(), lastEnd);
            long end = Math.min(now, range.endMs());
            if (start >= end) continue;
            watched += end - start;
            lastEnd = end;

            // Return only the part the client might still be reconciling with its local pending intervals.
            long recentStart = Math.max(start, recentFrom);
            if (recentStart >= end) continue;
            if (!recent.isEmpty() && recent.getLast().endMs() == recentStart) {
                recent.set(recent.size()-1, new Range(recent.getLast().startMs(), end));
            } else {
                recent.add(new Range(recentStart, end));
            }
        }
        return new VideoSummary(watched, recentFrom, List.copyOf(recent));
    }

    static Summary summarize(LocalDate first, ZoneId zone, Instant now, Stream<Interval> intervals) {
        long from = epoch(first, zone);
        long to = Math.min(epoch(first.plusYears(1), zone), now.toEpochMilli());
        var days = new TreeMap<LocalDate, DailyActivity>();
        var videos = new HashSet<Long>();
        // The database streams ranges in start order. Keep each day's union and its distinct videos.
        intervals.forEachOrdered(interval -> {
            long start = Math.max(from, interval.startMs());
            long end = Math.min(to, interval.endMs());
            while (start < end) {
                var date = Instant.ofEpochMilli(start).atZone(zone).toLocalDate();
                long boundary = Math.min(end, epoch(date.plusDays(1), zone));
                days.computeIfAbsent(date, ignored -> new DailyActivity()).add(start, boundary, interval.videoId());
                videos.add(interval.videoId());
                start = boundary;
            }
        });
        var values = days.entrySet().stream().map(entry -> new Day(entry.getKey(), entry.getValue().watchedMs,
                entry.getValue().videos.size())).toList();
        var today = now.atZone(zone).toLocalDate();
        LocalDate previous = null;
        int streak = 0, longest = 0;
        for (var day : days.keySet()) {
            streak = previous != null && previous.plusDays(1).equals(day) ? streak + 1 : 1;
            longest = Math.max(streak, longest);
            previous = day;
        }
        int current = !today.isBefore(first) && today.isBefore(first.plusYears(1)) && previous != null
                && !previous.isBefore(today.minusDays(1)) ? streak : 0;
        return new Summary(values, values.stream().mapToLong(Day::watchedMs).sum(), videos.size(), values.size(), longest, current);
    }

    private static long epoch(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static ApiException invalidActivity() {
        return ApiException.badRequest("INVALID_LEARNING_ACTIVITY", "播放时段无效，请重新播放视频");
    }

    private static class DailyActivity {
        final HashSet<Long> videos = new HashSet<>();
        long watchedMs;
        long lastEnd;

        void add(long start, long end, long video) {
            watchedMs += Math.max(0, end - Math.max(start, lastEnd));
            lastEnd = Math.max(lastEnd, end);
            videos.add(video);
        }
    }
}
