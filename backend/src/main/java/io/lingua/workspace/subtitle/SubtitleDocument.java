package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public record SubtitleDocument(String schemaVersion, Track track, List<Segment> segments) {
    private static final Set<String> TRACK_SOURCES = Set.of("AI", "IMPORT", "MANUAL");
    private static final Set<String> SEGMENT_SOURCES = Set.of("ASR", "FRAME", "OCR", "IMPORT", "MANUAL");
    private static final Set<String> SEGMENT_STATUSES = Set.of("partial", "final");

    public record Track(String title, String nativeLanguage, String learningLanguage, String source, Long durationMs) {}

    public record WordTiming(
            Integer tokenIndex, String text, Integer charStart, Integer charEnd, Long startMs, Long endMs,
            Double confidence) {}

    public record Segment(
            String id, Long startMs, Long endMs, String learningText, String nativeText, List<String> sources,
            String speaker, Double confidence, String status, Long revision, List<WordTiming> wordTimings,
            List<JsonNode> evidenceRefs, Map<String, Object> metadata,
            @JsonInclude(JsonInclude.Include.NON_NULL) String resourceId) {

        public static Segment recognized(String id, long startMs, long endMs, String learningText, String nativeText,
                                         List<String> sources, String status, long revision) {
            return new Segment(id, startMs, endMs, learningText, nativeText, sources, null, null, status, revision,
                    List.of(), List.of(), Map.of(), null);
        }

        public Segment withConfidence(Double score) {
            return new Segment(id, startMs, endMs, learningText, nativeText, sources, speaker, score,
                    status, revision, wordTimings, evidenceRefs, metadata, resourceId);
        }

        public Segment exchange() {
            return new Segment(id, startMs, endMs, learningText, nativeText, sources, speaker, confidence,
                    status, revision, wordTimings, evidenceRefs, metadata, null);
        }
    }

    public static Track validateTrack(Track input, Long durationMs, String defaultSource) {
        if (input == null) throw invalid("缺少字幕轨道信息");
        String title = input.title() == null ? "" : input.title().strip();
        if (title.isEmpty() || title.length() > 240) throw invalid("轨道名称应为 1–240 个字符");
        String source = input.source() == null ? defaultSource : input.source();
        if (!TRACK_SOURCES.contains(source)) throw invalid("无效的轨道来源");
        Long declaredDuration = input.durationMs();
        if (declaredDuration != null && declaredDuration < 0) throw invalid("轨道时长不能为负数");
        return new Track(title, language(input.nativeLanguage(), "zh-CN"),
                language(input.learningLanguage(), "en"), source, durationMs == null ? declaredDuration : durationMs);
    }

    public static String language(String value, String defaultLanguage) {
        if (value == null || value.isBlank()) return defaultLanguage;
        if (value.length() > 64) throw invalid("语言标签过长");
        try {
            return new Locale.Builder().setLanguageTag(value).build().toLanguageTag();
        } catch (java.util.IllformedLocaleException e) {
            throw invalid("语言标签必须符合 BCP 47");
        }
    }

    public static Segment validateSegment(Segment input, Long durationMs, String defaultSource) {
        if (input == null) throw invalid("字幕条目不能为空");
        Long start = input.startMs();
        Long end = input.endMs();
        if (start == null || end == null || start < 0 || end <= start || (durationMs != null && end > durationMs)) {
            throw invalid("字幕时间必须为非负整数，结束时间晚于开始时间且不超过视频时长");
        }
        String learning = input.learningText() == null ? "" : input.learningText();
        String nativeText = input.nativeText() == null ? "" : input.nativeText();
        if (learning.isBlank() && nativeText.isBlank()) throw invalid("原文和译文至少有一项必须填写");
        if (learning.length() > 12000 || nativeText.length() > 12000) throw invalid("单条字幕超过 12000 个字符");
        String id = input.id() == null ? UUID.randomUUID().toString() : input.id();
        if (id.isBlank() || id.length() > 160) throw invalid("字幕条目标识无效");
        List<String> sources = input.sources() == null ? List.of(defaultSource) : input.sources();
        if (sources.size() > 4 || sources.stream().anyMatch(s -> s == null || !SEGMENT_SOURCES.contains(s))) {
            throw invalid("字幕条目来源无效");
        }
        String status = input.status() == null ? "final" : input.status();
        Long revision = input.revision() == null ? 1L : input.revision();
        if (!SEGMENT_STATUSES.contains(status) || revision < 1 || revision == Long.MAX_VALUE) {
            throw invalid("字幕条目状态或修订号无效");
        }
        validateConfidence(input.confidence());
        if (input.speaker() != null && input.speaker().length() > 240) throw invalid("说话人名称过长");
        List<WordTiming> timings = input.wordTimings() == null ? List.of() : input.wordTimings();
        if (timings.size() > learning.length()) throw invalid("词级时间条目过多");
        Set<Integer> tokenIndices = new java.util.HashSet<>();
        for (WordTiming timing : timings) {
            if (timing == null || timing.tokenIndex() == null || timing.tokenIndex() < 0
                    || !tokenIndices.add(timing.tokenIndex()) || timing.charStart() == null || timing.charEnd() == null
                    || timing.charStart() < 0 || timing.charEnd() > learning.length() || timing.charEnd() <= timing.charStart()
                    || !learning.substring(timing.charStart(), timing.charEnd()).equals(timing.text())
                    || timing.startMs() == null || timing.endMs() == null || timing.startMs() < start
                    || timing.endMs() > end || timing.endMs() <= timing.startMs()) {
                throw invalid("词级时间或 UTF-16 文本偏移超出字幕条目范围");
            }
            validateConfidence(timing.confidence());
        }
        return new Segment(id, start, end, learning, nativeText, sources, input.speaker(), input.confidence(),
                status, revision, timings, input.evidenceRefs() == null ? List.of() : input.evidenceRefs(),
                input.metadata() == null ? Map.of() : input.metadata(), input.resourceId());
    }

    private static void validateConfidence(Double confidence) {
        if (confidence != null && (!Double.isFinite(confidence) || confidence < 0 || confidence > 1)) {
            throw invalid("置信度必须介于 0 和 1 之间");
        }
    }

    static ApiException invalid(String message) {
        return ApiException.badRequest("INVALID_SUBTITLE", message);
    }
}
