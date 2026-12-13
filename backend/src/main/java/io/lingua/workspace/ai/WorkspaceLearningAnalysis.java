package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class WorkspaceLearningAnalysis {
    static final int DEFAULT_DAYS = 14;
    private static final int MAX_DAYS = 365;
    private static final Pattern EXPLICIT_DAYS = Pattern.compile("(?:最近|过去|近)\\s*([0-9]{1,3})\\s*(?:天|日)|(?:last|past)\\s+([0-9]{1,3})\\s+days?", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANALYSIS = Pattern.compile("分析|总结|回顾|评估|怎么样|如何|进展|统计|复盘|学了多少|情况|表现|建议|analysis|analy[sz]e|review|report|feedback|how");
    private static final Pattern LEARNING = Pattern.compile("学习|学得|学过|看过|看视频|练习|复习|study|learning|practice");
    private static final Pattern ACCOUNT = Pattern.compile("我的?|我最近|最近|过去|近[一二三四六七两十0-9]|本周|这周|this week|recent|last |past |my |i have|i've");
    private static final Pattern NEGATED = Pattern.compile("^(?:(?:请问|请帮我|请|我现在|我)[，,\\s]*)*(?:不要|不用|别|不必|无需|不需要|don.t|do not)");

    enum Step {
        STUDY_PROGRESS("读取学习进度"),
        STUDY_MATERIALS("统计笔记与收藏"),
        PRACTICE_ROUNDS("分析自测记录");

        final String label;
        Step(String label) { this.label = label; }
    }

    record Report(String answer, ObjectNode details) {}
    private record Progress(long videos, long completed, long inProgress) {}
    private record Materials(long notes, long words, long lines, long wordsInReview) {}
    private record Practice(long rounds, long submitted, long correct, long incorrect, long known, long unknown,
                            long revealed) {}
    private record Video(String id, String title, Long duration, long position, String trackId, Instant updatedAt,
                         boolean completed, String coverId) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    WorkspaceLearningAnalysis(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    static boolean requested(String text) {
        String normalized = text.strip().toLowerCase(Locale.ROOT);
        return !NEGATED.matcher(normalized).find() && ACCOUNT.matcher(normalized).find()
                && LEARNING.matcher(normalized).find() && ANALYSIS.matcher(normalized).find();
    }

    static int days(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        var explicit = EXPLICIT_DAYS.matcher(normalized);
        if (explicit.find()) return Math.clamp(Integer.parseInt(explicit.group(1) == null ? explicit.group(2) : explicit.group(1)), 1, MAX_DAYS);
        if (normalized.matches("(?s).*(?:最近|过去|近)\\s*(?:三个月|3个月).*")) return 90;
        if (normalized.matches("(?s).*(?:最近|过去|近)\\s*(?:一个月|1个月|一月|1月).*")) return 30;
        if (normalized.matches("(?s).*(?:(?:最近|过去|近)\\s*(?:一周|1周|七天)|last week|past week).*")) return 7;
        return DEFAULT_DAYS;
    }

    Report report(long user, int requestedDays, BiConsumer<Step, ObjectNode> observed) {
        int days = Math.clamp(requestedDays, 1, MAX_DAYS);
        Instant now = Instant.now();
        Timestamp since = Timestamp.from(now.minus(days, ChronoUnit.DAYS));

        var progress = progress(user, since);
        var videos = videos(user, since);
        var progressEvidence = json.createObjectNode().put("windowDays", days).put("videoCount", progress.videos())
                .put("markedCompleted", progress.completed()).put("inProgress", progress.inProgress())
                .put("withoutSavedPosition", progress.videos() - progress.completed() - progress.inProgress());
        var references = json.createArrayNode();
        for (Video video : videos) {
            var reference = references.addObject().put("id", video.id()).put("title", video.title()).put("durationMs", video.duration())
                    .put("positionMs", video.position()).put("trackId", video.trackId()).put("completed", video.completed())
                    .put("lastStudiedAt", video.updatedAt().toString());
            if (video.coverId() != null) reference.put("coverUrl", "/api/v1/media/" + video.coverId() + "/content");
        }
        progressEvidence.set("recentVideos", references);
        observed.accept(Step.STUDY_PROGRESS, progressEvidence);

        var materials = materials(user, since);
        var materialEvidence = json.createObjectNode().put("windowDays", days).put("newNotes", materials.notes())
                .put("newWordFavorites", materials.words()).put("newLineFavorites", materials.lines()).put("wordsInReview", materials.wordsInReview());
        observed.accept(Step.STUDY_MATERIALS, materialEvidence);

        var practice = practice(user, since);
        var practiceEvidence = json.createObjectNode().put("windowDays", days).put("roundsWithActivity", practice.rounds())
                .put("submittedRounds", practice.submitted()).put("correct", practice.correct())
                .put("incorrect", practice.incorrect()).put("known", practice.known()).put("unknown", practice.unknown())
                .put("revealed", practice.revealed());
        observed.accept(Step.PRACTICE_ROUNDS, practiceEvidence);

        var details = json.createObjectNode().put("windowDays", days).put("asOf", now.toString());
        details.set("studyProgress", progressEvidence);
        details.set("materials", materialEvidence);
        details.set("practice", practiceEvidence);
        details.set("videos", references);
        return new Report(answer(days, progress, materials, practice, videos.stream().findFirst().orElse(null)), details);
    }

    private Progress progress(long user, Timestamp since) {
        return jdbc.sql("""
                SELECT COUNT(*) AS video_count, COALESCE(SUM(p.completed = 1),0) AS finished_count,
                       COALESCE(SUM(p.completed = 0 AND p.position_ms > 0),0) AS active_count
                FROM study_progress p JOIN video v ON v.id=p.video_id AND v.user_id=p.user_id
                WHERE p.user_id=:user AND v.deleted_at IS NULL AND p.last_studied_at>=:since
                """).param("user", user).param("since", since)
                .query((rs, row) -> new Progress(rs.getLong("video_count"), rs.getLong("finished_count"), rs.getLong("active_count"))).single();
    }

    private List<Video> videos(long user, Timestamp since) {
        return jdbc.sql("""
                SELECT v.id, v.title, v.duration_ms, p.position_ms, p.active_track_id, p.last_studied_at, p.completed,
                       (SELECT MIN(a.id) FROM media_asset a WHERE a.video_id=v.id AND a.user_id=v.user_id
                        AND a.asset_type='COVER' AND a.status='READY') AS cover_id
                FROM study_progress p JOIN video v ON v.id=p.video_id AND v.user_id=p.user_id
                WHERE p.user_id=:user AND v.deleted_at IS NULL AND p.last_studied_at>=:since
                ORDER BY (p.completed = 0 AND p.position_ms > 0) DESC, p.last_studied_at DESC, v.id DESC
                LIMIT 6
                """).param("user", user).param("since", since)
                .query((rs, row) -> new Video(rs.getString("id"), rs.getString("title"), rs.getObject("duration_ms", Long.class),
                        rs.getLong("position_ms"), rs.getString("active_track_id"), rs.getTimestamp("last_studied_at").toInstant(),
                        rs.getBoolean("completed"), rs.getString("cover_id"))).list();
    }

    private Materials materials(long user, Timestamp since) {
        return jdbc.sql("""
                SELECT
                    (SELECT COUNT(*) FROM study_note n JOIN video v ON v.id=n.video_id AND v.user_id=n.user_id
                     WHERE n.user_id=:user AND v.deleted_at IS NULL AND n.created_at>=:since) AS note_count,
                    (SELECT COUNT(*) FROM user_word w WHERE w.user_id=:user AND w.unfavorited_at IS NULL AND w.created_at>=:since) AS word_count,
                    (SELECT COUNT(*) FROM favorite_line f WHERE f.user_id=:user AND f.created_at>=:since AND f.cancelled_at IS NULL) AS line_count,
                    (SELECT COUNT(*) FROM user_word w WHERE w.user_id=:user AND w.unfavorited_at IS NULL AND w.mastery_status='LEARNING') AS review_count
                """).param("user", user).param("since", since)
                .query((rs, row) -> new Materials(rs.getLong("note_count"), rs.getLong("word_count"), rs.getLong("line_count"),
                        rs.getLong("review_count"))).single();
    }

    private Practice practice(long user, Timestamp since) {
        return jdbc.sql("""
                SELECT COUNT(DISTINCT p.id) AS total,
                       COUNT(DISTINCT CASE WHEN p.submitted=1 THEN p.id END) AS submitted,
                       COALESCE(SUM(a.answer_state='correct'),0) AS correct,
                       COALESCE(SUM(a.answer_state='incorrect'),0) AS incorrect,
                       COALESCE(SUM(a.answer_state='known'),0) AS known,
                       COALESCE(SUM(a.answer_state='unknown'),0) AS unknown,
                       COALESCE(SUM(a.answer_state='revealed'),0) AS revealed
                FROM practice_round p
                LEFT JOIN JSON_TABLE(p.state, '$.statuses.*' COLUMNS (answer_state VARCHAR(16) PATH '$')) a ON p.submitted=1
                WHERE p.user_id=:user AND p.updated_at>=:since
                """).param("user", user).param("since", since)
                .query((rs, row) -> new Practice(rs.getLong("total"), rs.getLong("submitted"), rs.getLong("correct"),
                        rs.getLong("incorrect"), rs.getLong("known"), rs.getLong("unknown"), rs.getLong("revealed"))).single();
    }

    private String answer(int days, Progress progress, Materials materials, Practice practice, Video nextVideo) {
        var answer = new StringBuilder("### 最近 ").append(days).append(" 天的学习情况\n\n");
        if (progress.videos() == 0) {
            answer.append("- **视频** · 没有找到这个时段内更新的播放进度。\n");
        } else {
            answer.append("- **视频** · 有 **").append(progress.videos()).append("** 个视频更新过进度，其中 ")
                    .append(progress.completed()).append(" 个当前标记为已完成，").append(progress.inProgress()).append(" 个有尚未完成的续播位置。")
                    .append(" 播放位置只用于续播，无法据此估算观看时长。\n");
        }
        answer.append("- **笔记和收藏** · 新增 **").append(materials.notes()).append("** 条笔记、**").append(materials.words())
                .append("** 个收藏单词和 **").append(materials.lines()).append("** 条收藏台词。");
        if (materials.wordsInReview() > 0) answer.append(" 单词本目前有 ").append(materials.wordsInReview()).append(" 个词标记为学习中。");
        answer.append("\n");
        if (practice.rounds() == 0) {
            answer.append("- **自测** · 这个时段没有更新过自测记录。\n");
        } else {
            answer.append("- **自测** · 有 ").append(practice.rounds()).append(" 轮记录更新，其中 ").append(practice.submitted()).append(" 轮已提交。");
            long graded = practice.correct() + practice.incorrect();
            if (graded > 0) answer.append(" 可判正误的题目答对 **").append(practice.correct()).append("/").append(graded).append("** 题。");
            if (practice.known() + practice.unknown() > 0) {
                answer.append(" 另外，认识判断中标记认识 ").append(practice.known()).append(" 题、不认识 ").append(practice.unknown()).append(" 题。");
            }
            if (practice.revealed() > 0) answer.append(" 已直接查看答案 ").append(practice.revealed()).append(" 题。");
            answer.append("\n");
        }
        answer.append("\n### 下一步\n\n");
        if (nextVideo != null && !nextVideo.completed() && nextVideo.position() > 0) {
            answer.append("1. 从下方第一张视频卡片的 **").append(clock(nextVideo.position())).append("** 续看。选一个短片段，先听原声，再打开字幕复述两句。\n");
        } else if (nextVideo != null) {
            answer.append("1. 从下方视频里挑一个短片段重听，试着在看字幕前先复述意思。\n");
        } else {
            answer.append("1. 在[资料库](/library)挑一段有字幕的视频，先做一次短片段跟读或复述。\n");
        }
        if (practice.incorrect() > 0 || practice.unknown() > 0) {
            answer.append("2. 在[自我检测](/practice)的抽题记录回顾错题和不认识的题目，隔天再测一遍。");
        } else if (materials.words() + materials.lines() + materials.wordsInReview() > 0) {
            answer.append("2. 在[自我检测](/practice)从收藏里抽 5 题，记录下还需要复习的表达。");
        } else {
            answer.append("2. 留下一条能复述的台词或一条时间点笔记，作为下一次复习的起点。");
        }
        return answer.toString();
    }

    private static String clock(long ms) {
        long seconds = ms / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
