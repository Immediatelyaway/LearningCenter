package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class TesseractSubtitleAdapter {
    static final String ENGINE = "TESSERACT";
    private static final Map<String, String> LANGUAGES = Map.of("en", "eng", "zh-CN", "chi_sim");
    enum Region {
        BOTTOM("0.68"), MIDDLE("0.34"), TOP("0");
        final String top;
        Region(String top) { this.top = top; }
    }

    record Scan(Region region, int framesPerSecond) {
        static Scan parse(String region, String rate) {
            try {
                int fps = Integer.parseInt(rate);
                if (List.of(1, 2, 4).contains(fps)) return new Scan(Region.valueOf(region), fps);
            } catch (IllegalArgumentException ignored) {}
            throw ApiException.badRequest("INVALID_OCR_OPTIONS", "请选择支持的画面字幕位置和抽帧频率");
        }

        String filter() {
            return "fps=" + framesPerSecond + ":start_time=0,crop=iw:ih*0.32:0:ih*" + region.top
                    + ",scale=1280:-2,format=gray";
        }
    }
    private final boolean configured;
    private final String ffmpeg;
    private final String tesseract;

    TesseractSubtitleAdapter(@Value("${workspace.ai.ocr-enabled:false}") boolean configured,
                             @Value("${workspace.media.ffmpeg:ffmpeg}") String ffmpeg,
                             @Value("${workspace.ai.tesseract:tesseract}") String tesseract) {
        this.configured = configured;
        this.ffmpeg = ffmpeg;
        this.tesseract = tesseract;
    }

    boolean configured() { return configured; }

    List<String> languages() { return LANGUAGES.keySet().stream().sorted().toList(); }

    boolean supports(String tag) { return language(tag) != null; }

    String language(String tag) {
        var locale = Locale.forLanguageTag(tag);
        if ("en".equals(locale.getLanguage())) return LANGUAGES.get("en");
        if ("zh".equals(locale.getLanguage()) && (locale.getScript().equals("Hans")
                || locale.getScript().isEmpty() && List.of("", "CN", "SG").contains(locale.getCountry()))) {
            return LANGUAGES.get("zh-CN");
        }
        return null;
    }

    List<RecognitionEngine.RawSegment> recognize(Path media, long from, long to, String languageTag, Scan scan,
                                                 Runnable checkCancelled) throws InterruptedException {
        String language = language(languageTag);
        if (language == null) throw ApiException.badRequest("OCR_LANGUAGE_UNAVAILABLE", "画面识别支持 English 和简体中文");
        Path scratch = null;
        try {
            scratch = Files.createTempDirectory("lingua-ocr-");
            var ignored = ProcessBuilder.Redirect.DISCARD;
            run(new ProcessBuilder(ffmpeg, "-nostdin", "-v", "error", "-ss", seconds(from),
                    "-protocol_whitelist", "file,pipe", "-i", media.toString(), "-t", seconds(to - from), "-map", "0:v:0",
                    "-vf", scan.filter(),
                    "-threads", "1", scratch.resolve("frame-%04d.png").toString())
                    .redirectOutput(ignored).redirectError(ignored), 45, checkCancelled);
            List<Path> frames;
            try (var files = Files.list(scratch)) { frames = files.sorted().toList(); }
            var result = new ArrayList<RecognitionEngine.RawSegment>();
            String previous = "";
            long start = from;
            var output = scratch.resolve("recognition.tsv");
            var recognized = new HashMap<Long, List<FrameText>>();
            for (int i = 0; i <= frames.size(); i++) {
                checkCancelled.run();
                long at = Math.min(to, from + i * (1000 / scan.framesPerSecond()));
                String current = "";
                if (i < frames.size() && at < to) {
                    Path frame = frames.get(i);
                    long bytes = Files.size(frame);
                    var sameSize = recognized.computeIfAbsent(bytes, k -> new ArrayList<>());
                    FrameText identical = null;
                    for (var candidate : sameSize) {
                        if (Files.mismatch(frame, candidate.path()) == -1) { identical = candidate; break; }
                    }
                    if (identical != null) current = identical.text();
                    else {
                        var command = new ProcessBuilder(tesseract, frame.toString(), "stdout", "-l", language,
                                "--psm", "6", "tsv").redirectOutput(output.toFile()).redirectError(ignored);
                        command.environment().put("OMP_THREAD_LIMIT", "1");
                        run(command, 15, checkCancelled);
                        current = SpeechText.dialogue(text(Files.readAllLines(output)));
                        sameSize.add(new FrameText(frame, current));
                    }
                }
                if (!current.equalsIgnoreCase(previous)) {
                    if (!previous.isBlank() && at > start) {
                        result.add(new RecognitionEngine.RawSegment("ocr-" + start, start, at, previous, "OCR", null));
                    }
                    start = at;
                    previous = current;
                }
            }
            return result;
        } catch (IOException failure) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OCR_FAILED", "画面识别失败，请检查视频及 OCR 语言包");
        } finally {
            if (scratch != null) {
                try (var files = Files.list(scratch)) {
                    for (var file : files.toList()) Files.deleteIfExists(file);
                } catch (IOException ignored) {}
                try { Files.deleteIfExists(scratch); } catch (IOException ignored) {}
            }
        }
    }

    private record FrameText(Path path, String text) {}

    private String text(List<String> rows) {
        var words = new ArrayList<String>();
        for (String row : rows) {
            String[] cells = row.split("\\t", 12);
            if (cells.length != 12 || !"5".equals(cells[0]) || Double.parseDouble(cells[10]) < 45) continue;
            String word = cells[11].strip();
            if (!word.isEmpty()) words.add(word);
        }
        String text = String.join(" ", words).replaceAll("(?<=\\p{IsHan}) (?=\\p{IsHan})", "");
        return text.codePoints().filter(Character::isLetterOrDigit).limit(2).count() >= 2 ? text : "";
    }

    private void run(ProcessBuilder command, int timeout, Runnable checkCancelled)
            throws IOException, InterruptedException {
        var process = command.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        try {
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                checkCancelled.run();
                if (System.nanoTime() >= deadline) throw new IOException("OCR process timed out");
            }
            if (process.exitValue() != 0) throw new IOException("OCR process failed");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private String seconds(long ms) { return BigDecimal.valueOf(ms, 3).toPlainString(); }
}
