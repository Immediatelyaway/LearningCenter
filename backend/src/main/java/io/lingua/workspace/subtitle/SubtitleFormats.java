package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

import static io.lingua.workspace.subtitle.SubtitleDocument.invalid;

@Component
public class SubtitleFormats {
    static final int MAX_FILE_BYTES = 12 * 1024 * 1024;
    static final int MAX_SEGMENTS = 50_000;
    private static final Pattern TIMING = Pattern.compile("(\\S+)\\s+-->\\s+(\\S+)(?:[ \\t]+.*)?");
    private static final Pattern STAMP = Pattern.compile("(?:(\\d{2,7}):)?([0-5]\\d):([0-5]\\d)([.,])(\\d{3})");
    private static final Pattern INLINE_VTT_MARKUP = Pattern.compile("</?(?:c(?:\\.[^>]+)?|[ibu]|ruby|rt|v [^>]+|lang [^>]+|v|lang)>");

    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");

    public enum ImportMode { LEARNING, NATIVE, BILINGUAL_LEARNING_FIRST, BILINGUAL_NATIVE_FIRST, AUTO }
    public enum ExportMode { BILINGUAL, LEARNING, NATIVE }
    public enum Format {
        JSON("json", "application/json"), SRT("srt", "application/x-subrip"),
        VTT("vtt", "text/vtt"), TXT("txt", "text/plain");

        final String extension;
        final String contentType;

        Format(String extension, String contentType) {
            this.extension = extension;
            this.contentType = contentType;
        }
    }

    record ImportError(int entry, String message) {}
    record Parsed(SubtitleDocument.Track track, List<SubtitleDocument.Segment> segments, int total,
                  List<ImportError> errors) {}
    private record Raw(List<SubtitleDocument.Segment> segments, int total) {}

    private final ObjectMapper mapper;

    public SubtitleFormats(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    Parsed parse(String filename, byte[] bytes, String charset, String title, String nativeLanguage,
                 String learningLanguage, ImportMode mode, String delimiter, Long durationMs) {
        if (bytes.length == 0 || bytes.length > MAX_FILE_BYTES) throw invalid("字幕文件应在 1 字节至 12 MiB 之间");
        String text = decode(bytes, charset);
        int dot = filename == null ? -1 : filename.lastIndexOf('.');
        String extension = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        String defaultTitle = dot > 0 ? filename.substring(0, dot) : "导入字幕";
        SubtitleDocument.Track track;
        List<SubtitleDocument.Segment> raw;
        int total;
        List<ImportError> errors = new ArrayList<>();
        if ("json".equals(extension)) {
            try {
                JsonNode root = mapper.readTree(text);
                if (root == null) throw invalid("缺少 JSON 字幕内容");
                boolean exchange = root.has("schemaVersion");
                JsonNode entries;
                SubtitleDocument.Track embedded;
                if (exchange) {
                    if (!"1.0".equals(root.path("schemaVersion").asText()) || !root.path("track").isObject()
                            || !root.path("segments").isArray()) {
                        throw invalid("映语 JSON 必须包含 schemaVersion 1.0、track 和 segments");
                    }
                    entries = root.path("segments");
                    embedded = mapper.treeToValue(root.path("track"), SubtitleDocument.Track.class);
                } else {
                    entries = root.isArray() ? root : root.has("segments") ? root.path("segments") : root.path("cues");
                    if (!entries.isArray() || root.has("segments") && root.has("cues")) {
                        throw invalid("请选择映语 JSON 或包含时间码的字幕数组（segments 或 cues）");
                    }
                    embedded = new SubtitleDocument.Track(defaultTitle, null, null, "IMPORT", durationMs);
                }
                track = SubtitleDocument.validateTrack(new SubtitleDocument.Track(
                        title == null || title.isBlank() ? embedded.title() : title,
                        nativeLanguage == null || nativeLanguage.isBlank() ? embedded.nativeLanguage() : nativeLanguage,
                        learningLanguage == null || learningLanguage.isBlank() ? embedded.learningLanguage() : learningLanguage,
                        embedded.source(), embedded.durationMs()), durationMs, "IMPORT");
                total = entries.size();
                if (total > MAX_SEGMENTS) throw invalid("字幕条目最多 50000 条");
                raw = new ArrayList<>(total);
                int entry = 0;
                for (JsonNode segment : entries) {
                    entry++;
                    if (errors.size() >= 100) break;
                    try {
                        if (exchange) {
                            milliseconds(segment.path("startMs"));
                            milliseconds(segment.path("endMs"));
                            raw.add(mapper.treeToValue(segment, SubtitleDocument.Segment.class));
                        } else {
                            raw.add(timedCue(segment));
                        }
                    } catch (IOException | ApiException e) {
                        errors.add(new ImportError(entry, e instanceof ApiException ? e.getMessage() : "字幕 JSON 字段类型无效"));
                        raw.add(null);
                    }
                }
            } catch (IOException e) {
                throw invalid("无法解析 JSON 字幕");
            }
        } else if ("srt".equals(extension) || "vtt".equals(extension)) {
            track = SubtitleDocument.validateTrack(new SubtitleDocument.Track(
                    title == null || title.isBlank() ? defaultTitle : title, nativeLanguage, learningLanguage,
                    "IMPORT", durationMs), durationMs, "IMPORT");
            Raw cues = parseCues(text, extension.equals("vtt"), mode, delimiter, errors);
            raw = cues.segments();
            total = cues.total();
        } else {
            throw invalid("请选择 JSON、SRT 或 VTT 字幕文件");
        }
        if (total == 0) errors.add(new ImportError(0, "文件没有可导入的字幕条目"));
        Set<String> ids = new HashSet<>();
        List<SubtitleDocument.Segment> valid = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size() && errors.size() < 100; i++) {
            if (raw.get(i) == null) continue;
            try {
                SubtitleDocument.Segment segment = SubtitleDocument.validateSegment(raw.get(i), track.durationMs(), "IMPORT");
                if (!ids.add(segment.id())) throw invalid("同一轨道中的条目标识不能重复");
                valid.add(segment);
            } catch (ApiException e) {
                errors.add(new ImportError(i + 1, e.getMessage()));
            }
        }
        valid.sort(Comparator.comparing(SubtitleDocument.Segment::startMs));
        errors.sort(Comparator.comparingInt(ImportError::entry));
        return new Parsed(track, valid, total, List.copyOf(errors));
    }

    // Unversioned timestamps must use a complete pair with an unambiguous unit. Never synthesize cue boundaries.
    private static SubtitleDocument.Segment timedCue(JsonNode entry) {
        boolean ms = entry.has("startMs") || entry.has("endMs");
        boolean seconds = entry.has("start") || entry.has("end");
        if (ms == seconds) throw invalid("请提供 startMs、endMs（毫秒）或 start、end（秒）中的一组时间码");
        long start = ms ? milliseconds(entry.path("startMs")) : secondsToMillis(entry.path("start"));
        long end = ms ? milliseconds(entry.path("endMs")) : secondsToMillis(entry.path("end"));
        String text = cueText(entry, entry.has("learningText") ? "learningText" : "text");
        String translation = cueText(entry, entry.has("nativeText") ? "nativeText" : "translation");
        return new SubtitleDocument.Segment(null, start, end, text, translation, List.of("IMPORT"),
                cueText(entry, "speaker"), null, "final", 1L, List.of(), List.of(), java.util.Map.of(), null);
    }

    private static String cueText(JsonNode entry, String key) {
        if (!entry.hasNonNull(key)) return null;
        if (!entry.get(key).isTextual()) throw invalid(key + " 必须为文本");
        return entry.get(key).textValue();
    }

    private static long milliseconds(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw invalid("startMs 和 endMs 必须为整数");
        return value.longValue();
    }

    private static long secondsToMillis(JsonNode value) {
        if (!value.isNumber() || !Double.isFinite(value.doubleValue()) || value.doubleValue() < 0
                || value.doubleValue() >= Long.MAX_VALUE / 1000d) throw invalid("start 和 end 必须是有效的非负秒数");
        return Math.round(value.doubleValue() * 1000);
    }

    private Raw parseCues(String text, boolean vtt, ImportMode mode, String delimiter, List<ImportError> errors) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (vtt && !normalized.matches("(?s)^WEBVTT(?:[ \\t][^\\n]*)?(?:\\n.*)?$")) {
            throw invalid("WebVTT 文件缺少 WEBVTT 头");
        }
        String[] blocks = normalized.split("\\n[ \\t]*\\n+");
        if (blocks.length > MAX_SEGMENTS + 1) throw invalid("字幕条目最多 50000 条");
        List<SubtitleDocument.Segment> segments = new ArrayList<>();
        int entry = 0;
        for (int i = vtt ? 1 : 0; i < blocks.length; i++) {
            String block = blocks[i];
            if (block.isBlank() || vtt && isVttNonCue(block)) continue;
            entry++;
            if (errors.size() >= 100) continue;
            try {
                segments.add(parseCue(block, vtt, mode, delimiter));
            } catch (ApiException | ArithmeticException e) {
                errors.add(new ImportError(entry, e instanceof ApiException ? e.getMessage() : "字幕时间超出范围"));
                segments.add(null);
            }
        }
        return new Raw(segments, entry);
    }

    private boolean isVttNonCue(String block) {
        String first = block.split("\n", 2)[0];
        return first.equals("NOTE") || first.startsWith("NOTE ") || first.startsWith("NOTE\t")
                || first.equals("STYLE") || first.equals("REGION");
    }

    private SubtitleDocument.Segment parseCue(String block, boolean vtt, ImportMode mode, String delimiter) {
        String[] lines = block.split("\n", 3);
        Matcher timing = TIMING.matcher(lines[0].strip());
        String payload;
        if (timing.matches()) {
            payload = lines.length >= 2 ? lines[1] + (lines.length == 3 ? "\n" + lines[2] : "") : "";
        } else if (lines.length >= 2 && (timing = TIMING.matcher(lines[1].strip())).matches()) {
            payload = lines.length == 3 ? lines[2] : "";
        } else {
            throw invalid("缺少有效的字幕时间行");
        }
        long start = parseStamp(timing.group(1), vtt);
        long end = parseStamp(timing.group(2), vtt);
        if (vtt) payload = INLINE_VTT_MARKUP.matcher(payload).replaceAll("")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", "\u00A0")
                .replace("&lrm;", "\u200E").replace("&rlm;", "\u200F").replace("&amp;", "&");
        String learning = "";
        String nativeText = "";
        // In a batch, files and even individual cues can have different text layouts. Keep uncertain
        // multi-line cues together instead of rejecting a whole file or guessing a translation.
        if (mode == ImportMode.AUTO) {
            mode = ImportMode.LEARNING;
            int split = payload.indexOf('\n');
            if (split > 0 && split == payload.lastIndexOf('\n')) {
                String first = payload.substring(0, split);
                String second = payload.substring(split + 1);
                boolean firstHan = HAN.matcher(first).find();
                boolean secondHan = HAN.matcher(second).find();
                if (firstHan != secondHan && LATIN.matcher(firstHan ? second : first).find()) {
                    mode = firstHan ? ImportMode.BILINGUAL_NATIVE_FIRST : ImportMode.BILINGUAL_LEARNING_FIRST;
                    delimiter = "\n";
                }
            }
        }
        switch (mode) {
            case LEARNING -> learning = payload;
            case NATIVE -> nativeText = payload;
            case BILINGUAL_LEARNING_FIRST, BILINGUAL_NATIVE_FIRST -> {
                String separator = delimiter == null || delimiter.isEmpty() ? "\n" : delimiter;
                int index = payload.indexOf(separator);
                if (index < 0) throw invalid("按当前双语分隔规则无法划分原文和译文");
                String first = payload.substring(0, index);
                String second = payload.substring(index + separator.length());
                learning = mode == ImportMode.BILINGUAL_LEARNING_FIRST ? first : second;
                nativeText = mode == ImportMode.BILINGUAL_LEARNING_FIRST ? second : first;
            }
        }
        return new SubtitleDocument.Segment(null, start, end, learning, nativeText, List.of("IMPORT"), null,
                null, "final", 1L, List.of(), List.of(), java.util.Map.of(), null);
    }

    private long parseStamp(String value, boolean vtt) {
        Matcher match = STAMP.matcher(value);
        if (!match.matches() || (!vtt && match.group(1) == null) || (vtt && !match.group(4).equals("."))) {
            throw invalid("字幕时间格式无效");
        }
        long hours = match.group(1) == null ? 0 : Long.parseLong(match.group(1));
        return hours * 3_600_000 + Long.parseLong(match.group(2)) * 60_000 + Long.parseLong(match.group(3)) * 1000
                + Long.parseLong(match.group(5));
    }

    private String decode(byte[] bytes, String requestedCharset) {
        try {
            Charset charset = requestedCharset == null || requestedCharset.isBlank()
                    ? StandardCharsets.UTF_8 : Charset.forName(requestedCharset);
            String decoded = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        } catch (CharacterCodingException | IllegalArgumentException e) {
            throw invalid("无法使用所选编码读取字幕。请选择 UTF-8、GB18030 或其他适用的编码");
        }
    }

    byte[] export(SubtitleDocument.Track track, List<SubtitleDocument.Segment> segments, Format format,
                  ExportMode mode, boolean nativeFirst) {
        if (format == Format.JSON) {
            try {
                return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(new SubtitleDocument(
                        "1.0", track, segments.stream().map(SubtitleDocument.Segment::exchange).toList()));
            } catch (IOException e) {
                throw new IllegalStateException("Could not serialize subtitles", e);
            }
        }
        StringBuilder content = new StringBuilder();
        if (format == Format.VTT) content.append("WEBVTT\n\n");
        int cueNumber = 0;
        for (SubtitleDocument.Segment segment : segments) {
            String text = render(segment, mode, nativeFirst);
            if (text.isBlank()) continue;
            if (format == Format.SRT) content.append(++cueNumber).append('\n');
            if (format != Format.TXT) {
                content.append(stamp(segment.startMs(), format)).append(" --> ")
                        .append(stamp(segment.endMs(), format)).append('\n');
            }
            if (format == Format.VTT) text = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            content.append(text).append("\n\n");
        }
        return content.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String render(SubtitleDocument.Segment segment, ExportMode mode, boolean nativeFirst) {
        return switch (mode) {
            case LEARNING -> segment.learningText();
            case NATIVE -> segment.nativeText();
            case BILINGUAL -> {
                String first = nativeFirst ? segment.nativeText() : segment.learningText();
                String second = nativeFirst ? segment.learningText() : segment.nativeText();
                yield first.isBlank() ? second : second.isBlank() ? first : first + "\n" + second;
            }
        };
    }

    private String stamp(long millis, Format format) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d%s%03d", millis / 3_600_000, millis / 60_000 % 60,
                millis / 1000 % 60, format == Format.SRT ? "," : ".", millis % 1000);
    }
}
