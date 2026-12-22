package io.lingua.workspace.ai;

import io.lingua.workspace.ai.AgentRecognitionEngine.Profile;
import io.lingua.workspace.ai.RecognitionEngine.RawSegment;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Optional local evidence. Start decoding once per window, in parallel with Whisper. */
final class LocalCaptionScan implements AutoCloseable {
    private final List<Process> pipeline;
    private final Path output;
    private final int fps;
    private final long from, to;
    private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);

    private LocalCaptionScan(List<Process> pipeline, Path output, int fps, long from, long to) {
        this.pipeline = pipeline;
        this.output = output;
        this.fps = fps;
        this.from = from;
        this.to = to;
    }

    private static String seconds(long ms) {
        return BigDecimal.valueOf(ms, 3).toPlainString();
    }

    static LocalCaptionScan start(String ffmpeg, Path media, long from, long to, Profile profile, String language) {
        if (ffmpeg == null || profile == Profile.FAST || to-from < 500
                || !"en".equals(Locale.forLanguageTag(language).getLanguage())) return null;
        var decoder = Path.of(ffmpeg);
        var reader = decoder.resolveSibling("caption-reader.exe");
        if (!decoder.isAbsolute() || !Files.isRegularFile(reader)) return null;

        int fps = switch (profile) {
            case ULTRA -> 6;
            case PRECISE -> 4;
            default -> 2;
        };
        Path file = null;
        try {
            file = Files.createTempFile("lingua-captions-", ".tsv");
            var discard = ProcessBuilder.Redirect.DISCARD;
            var frames = new ProcessBuilder(ffmpeg, "-nostdin", "-v", "error", "-ss", seconds(from),
                    "-t", seconds(to-from), "-protocol_whitelist", "file,pipe", "-hwaccel", "auto", "-threads", "6", "-i", media.toString(),
                    "-map", "0:V:0", "-an", "-filter_threads", "2", "-vf",
                    "fps=" + fps + ",scale=w='if(gte(dar,1),1920,1440)':h='if(gte(dar,1),1440,1920)':force_original_aspect_ratio=decrease:flags=fast_bilinear",
                    "-frames:v", Long.toString((fps*(to-from)+999)/1000),
                    "-pix_fmt", "rgb24", "-c:v", "ppm", "-f", "image2pipe", "pipe:1").redirectError(discard);
            var ocr = new ProcessBuilder(reader.toString(), profile.name()).redirectError(discard).redirectOutput(file.toFile());
            return new LocalCaptionScan(ProcessBuilder.startPipeline(List.of(frames,ocr)),file,fps,from,to);
        } catch (IOException unavailable) {
            remove(file);
            return null;
        }
    }

    List<RawSegment> combine(List<RawSegment> speech, Runnable cancel) throws InterruptedException {
        try {
            for (var process : pipeline) {
                while (!process.waitFor(200,TimeUnit.MILLISECONDS)) {
                    cancel.run();
                    if (System.nanoTime() > deadline) return speech;
                }
                if (process.exitValue()!=0) return speech;
            }
            cancel.run();
            if (Files.size(output)>512_000) return speech;
            return CaptionFusion.combine(speech,Files.readAllLines(output),from,to,fps);
        } catch (IOException | NumberFormatException badRead) {
            return speech;
        }
    }

    private static void remove(Path file) {
        if (file!=null) try { Files.deleteIfExists(file); } catch (IOException ignored) {}
    }

    @Override public void close() {
        for (var process : pipeline) if (process.isAlive()) process.destroyForcibly();
        for (var process : pipeline) {
            try { process.waitFor(2,TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        remove(output);
    }
}