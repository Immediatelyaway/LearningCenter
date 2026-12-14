package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class AgentFrames {
    private static final int MAX_FRAME_BYTES = 250_000;
    private static final String DATA_PREFIX = "data:image/jpeg;base64,";

    record Frame(long atMs, String dataUrl) {}

    private final String ffmpeg;

    AgentFrames(@Value("${workspace.media.ffmpeg:ffmpeg}") String ffmpeg) {
        this.ffmpeg = ffmpeg;
    }

    List<Frame> sample(Path media, List<Long> times, int width, Runnable checkCancelled)
            throws InterruptedException {
        Path image = null;
        try {
            image = Files.createTempFile("lingua-agent-frame-", ".jpg");
            var output = new ArrayList<Frame>();
            for (long time : times) {
                checkCancelled.run();
                // A damaged keyframe should not discard all other samples in the same window.
                Frame frame = null;
                try {
                    frame = extract(media, image, time, width, checkCancelled);
                } catch (IOException failed) {
                    checkCancelled.run();
                }
                if (frame == null && width > 640) {
                    checkCancelled.run();
                    try {
                        frame = extract(media, image, time, 640, checkCancelled);
                    } catch (IOException failed) {
                        checkCancelled.run(); // The engine will sample adjacent timestamps.
                    }
                }
                if (frame != null) output.add(frame);
            }
            return output;
        } catch (IOException failure) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AGENT_FRAMES_FAILED", "未能提取画面，请检查视频和 FFmpeg");
        } finally {
            if (image != null) {
                try { Files.deleteIfExists(image); } catch (IOException ignored) {}
            }
        }
    }

    private Frame extract(Path media, Path image, long time, int width, Runnable checkCancelled)
            throws IOException, InterruptedException {
        // Empty the previous JPEG first, since FFmpeg can exit normally without emitting a frame near EOF.
        Files.deleteIfExists(image);
        String seek = BigDecimal.valueOf(time, 3).toPlainString();
        String scale = "scale=" + width + ":" + (width * 9 / 16)
                + ":force_original_aspect_ratio=decrease:force_divisible_by=2,setsar=1";
        var ignored = ProcessBuilder.Redirect.DISCARD;
        var process = new ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-ss", seek, "-protocol_whitelist", "file,pipe", "-threads", "1", "-i", media.toString(),
                "-map", "0:V:0", "-frames:v", "1", "-vf", scale, "-filter_threads", "1",
                "-an", "-threads", "1", "-c:v", "mjpeg", "-q:v", "4", "-f", "image2", "-update", "1", image.toString())
                .redirectOutput(ignored).redirectError(ignored).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                checkCancelled.run();
                if (System.nanoTime() >= deadline) throw new IOException("Agent frame extraction timed out");
            }
            checkCancelled.run();
            if (process.exitValue() != 0) throw new IOException("Agent frame extraction failed");
            if (!Files.isRegularFile(image) || Files.size(image) > MAX_FRAME_BYTES) return null;
            byte[] bytes = Files.readAllBytes(image);
            if (bytes.length == 0) return null;
            return new Frame(time, DATA_PREFIX + Base64.getEncoder().encodeToString(bytes));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);
            }
        }
    }
}
