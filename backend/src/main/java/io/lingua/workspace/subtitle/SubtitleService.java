package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static io.lingua.workspace.subtitle.SubtitleDocument.invalid;
import static io.lingua.workspace.subtitle.SubtitleDocument.validateSegment;
import static io.lingua.workspace.subtitle.SubtitleDocument.validateTrack;

@Service
public class SubtitleService {
    private static final String SEGMENT_COLUMNS = """
            SELECT id, external_segment_key, start_ms, end_ms, learning_text, native_text, status,
                   revision, sources_json, metadata_json
            """;
    private static final String SEGMENTS = SEGMENT_COLUMNS + " FROM subtitle_segment ";
    private static final String STAGED_SEGMENTS = SEGMENT_COLUMNS + " FROM subtitle_recognition_segment ";
    private static final String INSERT_SEGMENT = """
            INSERT INTO subtitle_segment(track_id,external_segment_key,start_ms,end_ms,learning_text,native_text,
                                         status,revision,sources_json,metadata_json) VALUES
            """;
    private static final String TRACKS = """
            SELECT t.*, v.duration_ms
            FROM subtitle_track t JOIN video v ON v.id=t.video_id AND v.user_id=t.user_id
            """;
    private static final String TRACK_OWNERSHIP = " t.user_id=:user AND v.deleted_at IS NULL AND t.status<>'ARCHIVED'";
    private static final Set<String> EDITABLE_STATUSES = Set.of("READY", "PARTIAL");

    public record TrackView(String id, String videoId, String title, String nativeLanguage, String learningLanguage,
                            String source, String status, String taskId, String parentTrackId, long revision,
                            Long durationMs) {
        SubtitleDocument.Track document() {
            return new SubtitleDocument.Track(title, nativeLanguage, learningLanguage, source, durationMs);
        }
    }

    public record SegmentPage(List<SubtitleDocument.Segment> items, long total) {}
    record Video(long id, String title, Long durationMs) {}
    private record RecognitionDraft(String title, String nativeLanguage, String learningLanguage, long baseRevision) {}
    private record SegmentMetadata(String speaker, Double confidence, List<SubtitleDocument.WordTiming> wordTimings,
                                   List<JsonNode> evidenceRefs, Map<String, Object> metadata) {}
    public record BatchEdit(String operation, Long revision, List<String> resourceIds, Long offsetMs, Long splitMs,
                            String firstLearningText, String secondLearningText, String firstNativeText,
                            String secondNativeText) {}

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final SubtitleFormats formats;

    public SubtitleService(JdbcClient jdbc, ObjectMapper mapper, SubtitleFormats formats) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.formats = formats;
    }

    public List<TrackView> list(long user, long video) {
        video(user, video, false);
        return jdbc.sql(TRACKS + " WHERE " + TRACK_OWNERSHIP + " AND t.video_id=:video")
                .param("user", user).param("video", video).query(this::mapTrack).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrackView createManual(long user, long videoId, SubtitleDocument.Track input) {
        Video video = video(user, videoId, true);
        var existing = trackForVideo(user, videoId);
        if (existing.isPresent()) return existing.get();
        var track = validateTrack(new SubtitleDocument.Track(input.title(), input.nativeLanguage(), input.learningLanguage(),
                "MANUAL", video.durationMs()), video.durationMs(), "MANUAL");
        long id = insertTrack(user, video.id(), track, "READY", null);
        setFirstIndexTrack(video.id(), id);
        return track(user, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long prepareRecognition(long user, long videoId, long taskId, String title, String nativeLanguage,
                                   String learningLanguage, String confirmedTrack, String confirmedRevision) {
        return prepareRecognition(user, videoId, taskId, title, nativeLanguage, learningLanguage, confirmedTrack, confirmedRevision, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long prepareRecognition(long user, long videoId, long taskId, String title, String nativeLanguage,
                                   String learningLanguage, String confirmedTrack, String confirmedRevision, String confirmedDraft) {
        Video video = video(user, videoId, true);
        var input = validateTrack(new SubtitleDocument.Track(title, nativeLanguage, learningLanguage, "AI", video.durationMs()),
                video.durationMs(), "AI");
        var existing = trackForVideo(user, videoId);
        TrackView current;
        if (existing.isEmpty()) {
            current = track(user, insertTrack(user, videoId, input, "DRAFT", taskId));
        } else {
            current = existing.get();
            long trackId = id(current.id());
            boolean populated = jdbc.sql("SELECT EXISTS(SELECT 1 FROM subtitle_segment WHERE track_id=:track)")
                    .param("track", trackId).query(Boolean.class).single();
            boolean staged = jdbc.sql("""
                    SELECT EXISTS(SELECT 1 FROM subtitle_recognition_draft d
                      JOIN subtitle_recognition_segment s ON d.task_id=s.task_id WHERE d.track_id=:track)
                    """).param("track", trackId).query(Boolean.class).single();
            if (staged && !java.util.Objects.equals(current.taskId(), confirmedDraft)) {
                throw ApiException.conflict("RECOGNITION_DRAFT_EXISTS", "新建任务会清除已有识别草稿。要保留进度，请取消并在任务中心重试原任务。");
            }
            if ((populated || staged) && (!current.id().equals(confirmedTrack) || !Long.toString(current.revision()).equals(confirmedRevision))) {
                throw ApiException.conflict("RECOGNITION_REPLACE_REQUIRED", "已有字幕，请确认覆盖当前版本");
            }
            discardDraft(trackId);
            jdbc.sql("UPDATE subtitle_track SET task_id=:task WHERE id=:id")
                    .param("task", taskId).param("id", trackId).update();
        }
        long trackId = id(current.id());
        jdbc.sql("""
                INSERT INTO subtitle_recognition_draft(task_id,track_id,title,native_language,learning_language,base_revision)
                VALUES(:task,:track,:title,:native,:learning,:revision)
                """).param("task", taskId).param("track", trackId).param("title", input.title())
                .param("native", input.nativeLanguage()).param("learning", input.learningLanguage())
                .param("revision", current.revision()).update();
        return trackId;
    }

    public List<SubtitleDocument.Segment> generatedSegments(long user, long trackId, long taskId, int page, int size) {
        track(user, trackId);
        requireDraft(trackId, taskId);
        return jdbc.sql(STAGED_SEGMENTS + """
                 WHERE task_id=:task ORDER BY start_ms,id LIMIT :limit OFFSET :offset
                """).param("task", taskId).param("limit", size).param("offset", (page - 1L) * size)
                .query(this::mapStagedSegment).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubtitleDocument.Segment recordRecognitionSegment(long userId, long trackId, long taskId,
                                                               SubtitleDocument.Segment segment) {
        TrackView current = lockTrack(userId, trackId);
        requireDraft(trackId, taskId);
        if (segment.id() == null) throw invalid("识别字幕需提供稳定条目标识");
        var validated = validateSegment(segment, current.durationMs(), "ASR");
        var previous = jdbc.sql(STAGED_SEGMENTS + " WHERE task_id=:task AND external_segment_key=:key")
                .param("task", taskId).param("key", validated.id()).query(this::mapStagedSegment).optional();
        if (previous.isPresent() && previous.get().revision() >= validated.revision()) return previous.get();
        if (previous.isPresent()) {
            segmentValues(jdbc.sql("""
                    UPDATE subtitle_recognition_segment SET start_ms=:start,end_ms=:end,learning_text=:learning,
                        native_text=:native,status=:status,revision=:revision,sources_json=:sources,metadata_json=:metadata
                    WHERE task_id=:task AND external_segment_key=:key
                    """).param("task", taskId).param("key", validated.id()), validated).update();
        } else {
            segmentValues(jdbc.sql("""
                    INSERT INTO subtitle_recognition_segment(task_id,external_segment_key,start_ms,end_ms,learning_text,
                         native_text,status,revision,sources_json,metadata_json)
                    VALUES(:task,:key,:start,:end,:learning,:native,:status,:revision,:sources,:metadata)
                    """).param("task", taskId).param("key", validated.id()), validated).update();
        }
        return withResourceId(validated, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void finishRecognition(long userId, long trackId, long taskId) {
        finishRecognition(userId, trackId, taskId, 0, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void finishRecognition(long userId, long trackId, long taskId, long start, Long end) {
        TrackView current = lockTrack(userId, trackId);
        RecognitionDraft draft = requireDraft(trackId, taskId);
        verifyRevision(draft.baseRevision(), current.revision());
        boolean ready = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM subtitle_recognition_segment WHERE task_id=:task)
                   AND NOT EXISTS(SELECT 1 FROM subtitle_recognition_segment WHERE task_id=:task AND status<>'final')
                """).param("task", taskId).query(Boolean.class).single();
        if (!ready) throw invalid("识别轨道必须包含已确认的字幕");

        boolean retain = false;
        if (end == null) clearSegments(trackId);
        else {
            if (end <= start) throw invalid("无效的字幕识别时段");
            jdbc.sql("DELETE FROM subtitle_segment WHERE track_id=:track AND start_ms < :untilMs AND end_ms > :fromMs")
                    .param("track",trackId).param("untilMs",end).param("fromMs",start).update();
            retain = jdbc.sql("SELECT EXISTS(SELECT 1 FROM subtitle_segment WHERE track_id=:track)")
                    .param("track",trackId).query(Boolean.class).single();
        }
        replaceTrack(trackId, retain
                ? new SubtitleDocument.Track(current.title(), current.nativeLanguage(), current.learningLanguage(),
                        current.source(), current.durationMs())
                : new SubtitleDocument.Track(draft.title(), draft.nativeLanguage(), draft.learningLanguage(),
                        "AI", current.durationMs()), taskId);
        jdbc.sql("""
                INSERT INTO subtitle_segment(track_id,external_segment_key,start_ms,end_ms,learning_text,native_text,
                                             status,revision,sources_json,metadata_json)
                SELECT :track,external_segment_key,start_ms,end_ms,learning_text,native_text,status,revision,
                       sources_json,metadata_json FROM subtitle_recognition_segment WHERE task_id=:task ORDER BY start_ms,id
                """).param("track", trackId).param("task", taskId).update();
        discardDraft(trackId);
        setFirstIndexTrack(Long.parseLong(current.videoId()), trackId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void failRecognition(long userId, long trackId, long taskId) {
        // Only a first-time recognition placeholder changes status. A published track stays visible.
        jdbc.sql("""
                UPDATE subtitle_track SET status='PARTIAL'
                WHERE id=:track AND user_id=:user AND task_id=:task AND status='DRAFT'
                """).param("track", trackId).param("user", userId).param("task", taskId).update();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrackView rename(long user, long id, String title, Long revision) {
        TrackView current = lockTrack(user, id);
        verifyRevision(revision, current.revision());
        var updated = validateTrack(new SubtitleDocument.Track(title, current.nativeLanguage(), current.learningLanguage(),
                current.source(), current.durationMs()), current.durationMs(), current.source());
        jdbc.sql("UPDATE subtitle_track SET title=:title, revision=revision+1 WHERE id=:id")
                .param("title", updated.title()).param("id", id).update();
        return track(user, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long user, long id) {
        TrackView track = lockTrack(user, id);
        requireEditable(track);
        requireNoActiveRecognition(id);
        long video = Long.parseLong(track.videoId());
        jdbc.sql("DELETE FROM subtitle_track WHERE id=:id").param("id", id).update();
        jdbc.sql("""
                UPDATE video SET corpus_track_id=(
                   SELECT MIN(id) FROM subtitle_track WHERE video_id=:video AND status='READY'
                ) WHERE id=:video AND corpus_track_id=:id
                """).param("video", video).param("id", id).update();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void setCorpusTrack(long user, long video, long requestedTrack) {
        video(user, video, true);
        TrackView track = track(user, requestedTrack);
        if (!track.videoId().equals(Long.toString(video)) || !track.status().equals("READY")) {
            throw invalid("请选择该视频中已完成的字幕轨道");
        }
        jdbc.sql("UPDATE video SET corpus_track_id=:track WHERE id=:video")
                .param("track", requestedTrack).param("video", video).update();
    }

    public SegmentPage segments(long user, long id, Long fromMs, Long toMs, Integer page, Integer size) {
        track(user, id);
        if (fromMs != null && fromMs < 0 || toMs != null && toMs < 0 || fromMs != null && toMs != null && toMs <= fromMs) {
            throw invalid("字幕查询时间范围无效");
        }
        int count = size == null ? 500 : Math.max(1, Math.min(size, 1000));
        int pageNumber = page == null ? 1 : Math.max(page, 1);
        String predicate = " WHERE track_id=:track"
                + (fromMs == null ? "" : " AND end_ms>:fromMs")
                + (toMs == null ? "" : " AND start_ms<:toMs");
        Map<String, Object> parameters = new java.util.HashMap<>();
        parameters.put("track", id);
        if (fromMs != null) parameters.put("fromMs", fromMs);
        if (toMs != null) parameters.put("toMs", toMs);
        List<SubtitleDocument.Segment> items = jdbc.sql(SEGMENTS + predicate + " ORDER BY start_ms,id LIMIT :size OFFSET :offset")
                .params(parameters).param("size", count).param("offset", ((long) pageNumber - 1) * count)
                .query(this::mapSegment).list();
        long total = jdbc.sql("SELECT COUNT(*) FROM subtitle_segment" + predicate).params(parameters).query(Long.class).single();
        return new SegmentPage(items, total);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubtitleDocument.Segment createSegment(long user, long trackId, SubtitleDocument.Segment input) {
        TrackView track = lockTrack(user, trackId);
        requireEditable(track);
        var item = validateSegment(manuallyEdited(input.id(), input.startMs(), input.endMs(), input.learningText(),
                input.nativeText(), 1L, input, false), track.durationMs(), "MANUAL");
        try {
            var result = insertSegment(trackId, item);
            bumpRevision(trackId);
            return result;
        } catch (DuplicateKeyException e) {
            throw conflict("同一轨道中的条目标识不能重复");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubtitleDocument.Segment editSegment(long user, long resourceId, SubtitleDocument.Segment input) {
        TrackView track = lockTrack(user, trackIdForSegment(user, resourceId));
        requireEditable(track);
        long trackId = Long.parseLong(track.id());
        var old = segmentById(trackId, resourceId);
        verifyRevision(input.revision(), old.revision());
        long start = input.startMs() == null ? old.startMs() : input.startMs();
        long end = input.endMs() == null ? old.endMs() : input.endMs();
        String learning = input.learningText() == null ? old.learningText() : input.learningText();
        String nativeText = input.nativeText() == null ? old.nativeText() : input.nativeText();
        boolean changedAlignment = start != old.startMs() || end != old.endMs() || !learning.equals(old.learningText());
        var edited = validateSegment(manuallyEdited(old.id(), start, end, learning, nativeText, old.revision() + 1,
                old, changedAlignment), track.durationMs(), "MANUAL");
        updateSegment(resourceId, edited);
        bumpRevision(trackId);
        return segmentById(trackId, resourceId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteSegment(long user, long resourceId, Long revision) {
        TrackView track = lockTrack(user, trackIdForSegment(user, resourceId));
        requireEditable(track);
        long trackId = Long.parseLong(track.id());
        verifyRevision(revision, segmentById(trackId, resourceId).revision());
        deleteSegmentRow(resourceId);
        bumpRevision(trackId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void saveTranslations(long user, long id, long revision, String target, Map<Long,String> lines) {
        var track=lockTrack(user,id);
        requireEditable(track);
        requireNoActiveRecognition(id);
        verifyRevision(revision,track.revision());
        for (var line:lines.entrySet()) {
            if (line.getValue().isBlank() || line.getValue().length()>12000) throw invalid("字幕译文长度无效");
            int changed=jdbc.sql("UPDATE subtitle_segment SET native_text=?,revision=revision+1 WHERE track_id=? AND id=?")
                    .params(line.getValue(),id,line.getKey()).update();
            if (changed!=1) throw conflict("字幕已更新，译文未保存");
        }
        jdbc.sql("UPDATE subtitle_track SET native_language=?,revision=revision+1 WHERE id=?").params(target,id).update();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrackView batchEdit(long user, long id, BatchEdit input) {
        TrackView track = lockTrack(user, id);
        requireEditable(track);
        verifyRevision(input.revision(), track.revision());
        switch (input.operation() == null ? "" : input.operation()) {
            case "OFFSET" -> offset(track, input);
            case "SPLIT" -> split(track, input);
            case "MERGE" -> merge(track, input);
            default -> throw invalid("不支持的字幕编辑操作");
        }
        bumpRevision(id);
        return track(user, id);
    }

    SubtitleFormats.Parsed parse(long user, long videoId, String filename, byte[] bytes, String charset,
                                 String title, String nativeLanguage, String learningLanguage,
                                 SubtitleFormats.ImportMode mode, String delimiter) {
        Video video = video(user, videoId, false);
        return formats.parse(filename, bytes, charset, title, nativeLanguage, learningLanguage, mode, delimiter,
                video.durationMs());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrackView importDocument(long user, long videoId, SubtitleFormats.Parsed parsed) {
        if (!parsed.errors().isEmpty()) throw invalid("字幕导入失败。请修复预览中列出的错误");
        Video video = video(user, videoId, true);
        var track = validateTrack(parsed.track(), video.durationMs(), "IMPORT");
        var existing = trackForVideo(user, videoId);
        long id;
        if (existing.isPresent()) {
            id = id(existing.get().id());
            requireNoActiveRecognition(id);
            discardDraft(id);
            clearSegments(id);
            replaceTrack(id, track, null);
        } else {
            id = insertTrack(user, videoId, track, "READY", null);
        }
        insertImportedSegments(id, track.durationMs(), parsed.segments());
        setFirstIndexTrack(videoId, id);
        return track(user, id);
    }

    @Transactional(readOnly = true)
    public byte[] export(long user, long id, SubtitleFormats.Format format, SubtitleFormats.ExportMode mode,
                         boolean nativeFirst) {
        TrackView track = track(user, id);
        return formats.export(track.document(), allSegments(id), format, mode, nativeFirst);
    }

    public String videoTitle(long user, long trackId) {
        return video(user, Long.parseLong(track(user, trackId).videoId()), false).title();
    }

    private void offset(TrackView track, BatchEdit input) {
        if (input.offsetMs() == null || input.offsetMs() == 0) throw invalid("请输入非零偏移毫秒数");
        for (var segment : allSegments(Long.parseLong(track.id()))) {
            try {
                long start = Math.addExact(segment.startMs(), input.offsetMs());
                long end = Math.addExact(segment.endMs(), input.offsetMs());
                var moved = manuallyEdited(segment.id(), start, end, segment.learningText(), segment.nativeText(),
                        segment.revision() + 1, segment, true);
                updateSegment(Long.parseLong(segment.resourceId()), validateSegment(moved, track.durationMs(), "MANUAL"));
            } catch (ArithmeticException e) {
                throw invalid("偏移后字幕时间超出范围");
            }
        }
    }

    private void split(TrackView track, BatchEdit input) {
        if (input.resourceIds() == null || input.resourceIds().size() != 1 || input.splitMs() == null) {
            throw invalid("拆分必须提供一条字幕和拆分时间");
        }
        long trackId = Long.parseLong(track.id());
        long resourceId = id(input.resourceIds().getFirst());
        var source = segmentById(trackId, resourceId);
        long split = input.splitMs();
        if (split <= source.startMs() || split >= source.endMs()) throw invalid("拆分时间必须落在字幕区间内");
        Parts learning = splitText(source.learningText(), input.firstLearningText(), input.secondLearningText());
        Parts nativeText = splitText(source.nativeText(), input.firstNativeText(), input.secondNativeText());
        var first = manuallyEdited(source.id(), source.startMs(), split, learning.before(), nativeText.before(),
                source.revision() + 1, source, true);
        var second = manuallyEdited(UUID.randomUUID().toString(), split, source.endMs(), learning.after(),
                nativeText.after(), 1L, source, true);
        updateSegment(resourceId, validateSegment(first, track.durationMs(), "MANUAL"));
        insertSegment(trackId, validateSegment(second, track.durationMs(), "MANUAL"));
    }

    private record Parts(String before, String after) {}

    private Parts splitText(String text, String before, String after) {
        if (before != null || after != null) return new Parts(before == null ? "" : before, after == null ? "" : after);
        int midpoint = text.offsetByCodePoints(0, text.codePointCount(0, text.length()) / 2);
        int nextSpace = text.indexOf(' ', midpoint);
        int previousSpace = text.lastIndexOf(' ', midpoint);
        int boundary = midpoint;
        if (nextSpace >= 0) boundary = nextSpace;
        if (previousSpace > 0 && (nextSpace == -1 || midpoint - previousSpace < nextSpace - midpoint)) {
            boundary = previousSpace;
        }
        return new Parts(text.substring(0, boundary).stripTrailing(), text.substring(boundary).stripLeading());
    }

    private void merge(TrackView track, BatchEdit input) {
        if (input.resourceIds() == null || input.resourceIds().size() < 2 || input.resourceIds().size() > 100) {
            throw invalid("合并需选择 2–100 条字幕");
        }
        long trackId = Long.parseLong(track.id());
        List<SubtitleDocument.Segment> selected = input.resourceIds().stream().map(SubtitleService::id).distinct()
                .map(resourceId -> segmentById(trackId, resourceId))
                .sorted(Comparator.comparing(SubtitleDocument.Segment::startMs)
                        .thenComparing(item -> Long.parseLong(item.resourceId()))).toList();
        if (selected.size() != input.resourceIds().size()) throw invalid("字幕选择中包含重复条目");
        var first = selected.getFirst();
        long end = selected.stream().mapToLong(SubtitleDocument.Segment::endMs).max().orElseThrow();
        String learning = joinText(selected.stream().map(SubtitleDocument.Segment::learningText).toList());
        String nativeText = joinText(selected.stream().map(SubtitleDocument.Segment::nativeText).toList());
        var merged = manuallyEdited(first.id(), first.startMs(), end, learning, nativeText, first.revision() + 1,
                first, true);
        updateSegment(Long.parseLong(first.resourceId()), validateSegment(merged, track.durationMs(), "MANUAL"));
        selected.stream().skip(1).forEach(segment -> deleteSegmentRow(Long.parseLong(segment.resourceId())));
    }

    private String joinText(List<String> parts) {
        return String.join("\n", parts.stream().filter(text -> !text.isBlank()).toList());
    }

    private SubtitleDocument.Segment manuallyEdited(String key, Long start, Long end, String learning, String nativeText,
                                                     long revision, SubtitleDocument.Segment base, boolean alignmentChanged) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>(base.metadata() == null ? Map.of() : base.metadata());
        if (alignmentChanged && base.wordTimings() != null && !base.wordTimings().isEmpty()) {
            metadata.put("alignmentRequired", true);
        }
        return new SubtitleDocument.Segment(key, start, end, learning, nativeText, List.of("MANUAL"), base.speaker(),
                base.confidence(), "final", revision, alignmentChanged ? List.of() : base.wordTimings(),
                base.evidenceRefs(), metadata, null);
    }

    private TrackView lockTrack(long user, long id) {
        TrackView initial = track(user, id);
        video(user, Long.parseLong(initial.videoId()), true);
        return track(user, id);
    }

    TrackView track(long user, long id) {
        return jdbc.sql(TRACKS + " WHERE " + TRACK_OWNERSHIP + " AND t.id=:id")
                .param("user", user).param("id", id).query(this::mapTrack).optional().orElseThrow(ApiException::notFound);
    }

    private Optional<TrackView> trackForVideo(long user, long videoId) {
        return jdbc.sql(TRACKS + " WHERE " + TRACK_OWNERSHIP + " AND t.video_id=:video")
                .param("user", user).param("video", videoId).query(this::mapTrack).optional();
    }

    private RecognitionDraft requireDraft(long trackId, long taskId) {
        return jdbc.sql("""
                SELECT title,native_language,learning_language,base_revision FROM subtitle_recognition_draft
                WHERE track_id=:track AND task_id=:task
                """).param("track", trackId).param("task", taskId).query((rs, row) -> new RecognitionDraft(
                rs.getString("title"), rs.getString("native_language"), rs.getString("learning_language"),
                rs.getLong("base_revision"))).optional().orElseThrow(() -> conflict("识别任务已被替代，请重新发起"));
    }

    private void requireNoActiveRecognition(long trackId) {
        boolean active = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM subtitle_recognition_draft d JOIN async_task a ON a.id=d.task_id
                WHERE d.track_id=:track AND a.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED'))
                """).param("track", trackId).query(Boolean.class).single();
        if (active) throw ApiException.conflict("RECOGNITION_ACTIVE", "请等待字幕识别结束或停止识别后再操作");
    }

    private void discardDraft(long trackId) {
        jdbc.sql("DELETE FROM subtitle_recognition_draft WHERE track_id=:track").param("track", trackId).update();
    }

    private void clearSegments(long trackId) {
        jdbc.sql("DELETE FROM subtitle_segment WHERE track_id=:track").param("track", trackId).update();
    }

    private void replaceTrack(long trackId, SubtitleDocument.Track track, Long taskId) {
        jdbc.sql("""
                UPDATE subtitle_track SET title=:title,native_language=:native,learning_language=:learning,
                    source=:source,status='READY',task_id=:task,revision=revision+1 WHERE id=:id
                """).param("title", track.title()).param("native", track.nativeLanguage())
                .param("learning", track.learningLanguage()).param("source", track.source())
                .param("task", taskId).param("id", trackId).update();
    }

    private long trackIdForSegment(long user, long id) {
        return jdbc.sql("""
                SELECT t.id FROM subtitle_segment s JOIN subtitle_track t ON s.track_id=t.id
                JOIN video v ON v.id=t.video_id AND v.user_id=t.user_id WHERE
                """ + TRACK_OWNERSHIP + " AND s.id=:id").param("user", user).param("id", id)
                .query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    private Video video(long user, long video, boolean lock) {
        return jdbc.sql("SELECT id,title,duration_ms FROM video WHERE id=:id AND user_id=:user AND deleted_at IS NULL"
                        + (lock ? " FOR UPDATE" : ""))
                .param("user", user).param("id", video)
                .query((rs, row) -> new Video(rs.getLong("id"), rs.getString("title"), rs.getObject("duration_ms", Long.class)))
                .optional().orElseThrow(ApiException::notFound);
    }

    private long insertTrack(long user, long videoId, SubtitleDocument.Track track, String status, Long task) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO subtitle_track(user_id,video_id,title,native_language,learning_language,source,status,task_id,metadata_json)
                VALUES(:user,:video,:title,:native,:learning,:source,:status,:task,JSON_OBJECT())
                """).param("user", user).param("video", videoId).param("title", track.title())
                .param("native", track.nativeLanguage()).param("learning", track.learningLanguage())
                .param("source", track.source()).param("status", status).param("task", task).update(keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private SubtitleDocument.Segment insertSegment(long trackId, SubtitleDocument.Segment segment) {
        var keys = new GeneratedKeyHolder();
        segmentValues(jdbc.sql(INSERT_SEGMENT + "(:track,:key,:start,:end,:learning,:native,:status,:revision,:sources,:metadata)")
                .param("track", trackId).param("key", segment.id()), segment).update(keys);
        return withResourceId(segment, Objects.requireNonNull(keys.getKey()).toString());
    }

    // Imported cues don't need generated keys. Bounded multi-row statements avoid one round trip per cue.
    private void insertImportedSegments(long track, Long duration, List<SubtitleDocument.Segment> segments) {
        int batchSize = 100;
        for (int start = 0; start < segments.size(); start += batchSize) {
            int count = Math.min(batchSize, segments.size() - start);
            var bindings = new ArrayList<Object>(count * 10);
            for (int i = start; i < start + count; i++) {
                var cue = validateSegment(segments.get(i), duration, "IMPORT");
                Collections.addAll(bindings, track, cue.id(), cue.startMs(), cue.endMs(), cue.learningText(),
                        cue.nativeText(), cue.status(), cue.revision(), json(cue.sources()), metadata(cue));
            }
            var values = String.join(",", Collections.nCopies(count, "(?,?,?,?,?,?,?,?,?,?)"));
            jdbc.sql(INSERT_SEGMENT + values).params(bindings).update();
        }
    }

    private void updateSegment(long id, SubtitleDocument.Segment segment) {
        segmentValues(jdbc.sql("""
                UPDATE subtitle_segment SET start_ms=:start,end_ms=:end,learning_text=:learning,native_text=:native,
                    status=:status,revision=:revision,sources_json=:sources,metadata_json=:metadata WHERE id=:id
                """).param("id", id), segment).update();
    }

    private JdbcClient.StatementSpec segmentValues(JdbcClient.StatementSpec stmt, SubtitleDocument.Segment segment) {
        return stmt.param("start", segment.startMs()).param("end", segment.endMs())
                .param("learning", segment.learningText()).param("native", segment.nativeText())
                .param("status", segment.status()).param("revision", segment.revision())
                .param("sources", json(segment.sources())).param("metadata", metadata(segment));
    }

    private String metadata(SubtitleDocument.Segment segment) {
        return json(new SegmentMetadata(segment.speaker(), segment.confidence(), segment.wordTimings(),
                segment.evidenceRefs(), segment.metadata()));
    }

    private void deleteSegmentRow(long id) {
        jdbc.sql("DELETE FROM subtitle_segment WHERE id=:id").param("id", id).update();
    }

    private List<SubtitleDocument.Segment> allSegments(long track) {
        return jdbc.sql(SEGMENTS + " WHERE track_id=:track ORDER BY start_ms,id").param("track", track).query(this::mapSegment).list();
    }

    private SubtitleDocument.Segment segmentById(long track, long id) {
        return jdbc.sql(SEGMENTS + " WHERE track_id=:track AND id=:id").param("track", track).param("id", id)
                .query(this::mapSegment).optional().orElseThrow(ApiException::notFound);
    }

    private SubtitleDocument.Segment withResourceId(SubtitleDocument.Segment segment, String id) {
        return new SubtitleDocument.Segment(segment.id(), segment.startMs(), segment.endMs(), segment.learningText(),
                segment.nativeText(), segment.sources(), segment.speaker(), segment.confidence(), segment.status(),
                segment.revision(), segment.wordTimings(), segment.evidenceRefs(), segment.metadata(), id);
    }

    private SubtitleDocument.Segment mapSegment(ResultSet rs, int row) throws SQLException {
        try {
            SegmentMetadata metadata = mapper.readValue(rs.getString("metadata_json"), SegmentMetadata.class);
            List<String> sources = mapper.readValue(rs.getString("sources_json"), new TypeReference<>() {});
            return new SubtitleDocument.Segment(rs.getString("external_segment_key"), rs.getLong("start_ms"),
                    rs.getLong("end_ms"), rs.getString("learning_text"), rs.getString("native_text"), sources,
                    metadata.speaker(), metadata.confidence(), rs.getString("status"), rs.getLong("revision"),
                    metadata.wordTimings(), metadata.evidenceRefs(), metadata.metadata(), rs.getString("id"));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid persisted subtitle metadata", e);
        }
    }

    private SubtitleDocument.Segment mapStagedSegment(ResultSet rs, int row) throws SQLException {
        return withResourceId(mapSegment(rs, row), null);
    }

    private TrackView mapTrack(ResultSet rs, int row) throws SQLException {
        return new TrackView(rs.getString("id"), rs.getString("video_id"), rs.getString("title"),
                rs.getString("native_language"), rs.getString("learning_language"), rs.getString("source"),
                rs.getString("status"), rs.getString("task_id"), rs.getString("parent_track_id"), rs.getLong("revision"),
                rs.getObject("duration_ms", Long.class));
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialize subtitle metadata", e);
        }
    }

    private void setFirstIndexTrack(long video, long track) {
        jdbc.sql("UPDATE video SET corpus_track_id=:track WHERE id=:video AND corpus_track_id IS NULL")
                .param("track", track).param("video", video).update();
    }

    private void bumpRevision(long track) {
        jdbc.sql("UPDATE subtitle_track SET revision=revision+1 WHERE id=:id").param("id", track).update();
    }

    private void verifyRevision(Long supplied, long current) {
        if (supplied != null && supplied != current) throw conflict("字幕已更新。请重新加载后再编辑");
    }

    private void requireEditable(TrackView track) {
        if (!EDITABLE_STATUSES.contains(track.status())) throw conflict("生成中的字幕轨道暂不可变更");
    }

    static long id(String supplied) {
        try {
            long id = Long.parseLong(supplied);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Invalid external resource identifiers receive the usual input error.
        }
        throw invalid("资源标识无效");
    }

    private ApiException conflict(String message) {
        return ApiException.conflict("SUBTITLE_CONFLICT", message);
    }
}
