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
        checkCancelled.run();
        try {
            var batch=dense(media,times,width,checkCancelled);
            if (!batch.isEmpty()) return batch;
        } catch (IOException unavailable) {
            checkCancelled.run();
        }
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

    // Decode a dense window once. prev_t is the preceding decoded frame, not the previous
    // selected one. On sparse/variable-rate input, require a one-to-one result or retry by seek.
    private List<Frame> dense(Path media, List<Long> times, int width, Runnable cancel)
            throws IOException, InterruptedException {
        long first=times.getFirst();
        if (times.size()<3 || times.size()>24 || times.getLast()-first>20_000) return List.of();
        var select = new StringBuilder("select='isnan(prev_t)");
        for (int i=1; i<times.size(); i++) {
            if (times.get(i)-times.get(i-1)<60) return List.of();
            // Stay on the same frame at an exact second despite timestamp rounding.
            String at=BigDecimal.valueOf((times.get(i)-first)*1000-1,6).toPlainString();
            select.append("+gte(t,").append(at).append(")*lt(prev_t,").append(at).append(")");
        }
        select.append("',").append(scale(width));
        var folder=Files.createTempDirectory("lingua-agent-frames-");
        try {
            var discard=ProcessBuilder.Redirect.DISCARD;
            var process=new ProcessBuilder(ffmpeg,"-nostdin","-hide_banner","-v","error",
                    "-ss",BigDecimal.valueOf(first,3).toPlainString(),"-t",
                    BigDecimal.valueOf(times.getLast()-first+250,3).toPlainString(),
                    "-protocol_whitelist","file,pipe","-threads","4","-i",media.toString(),
                    "-map","0:V:0","-vf",select.toString(),"-filter_threads","1",
                    "-frames:v",Integer.toString(times.size()),"-fps_mode","passthrough",
                    "-an","-threads","1","-c:v","mjpeg","-q:v","4","-f","image2",folder.resolve("%d.jpg").toString())
                    .redirectError(discard).redirectOutput(discard).start();
            try {
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while(!process.waitFor(250,TimeUnit.MILLISECONDS)) {
                    cancel.run();
                    if (System.nanoTime()>deadline) return List.of();
                }
                cancel.run();
                if (process.exitValue()!=0) return List.of();
                var results=new ArrayList<Frame>();
                for (int i=0;i<times.size();i++) {
                    Frame frame=read(folder.resolve((i+1)+".jpg"),times.get(i));
                    if (frame==null) return List.of();
                    results.add(frame);
                }
                return results;
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
        } finally {
            for (int i=1;i<=times.size();i++) Files.deleteIfExists(folder.resolve(i+".jpg"));
            Files.deleteIfExists(folder);
        }
    }

    private static String scale(int width) {
        return "scale=" + width + ":" + (width * 9 / 16)
                + ":force_original_aspect_ratio=decrease:force_divisible_by=2,setsar=1";
    }

    private Frame read(Path image,long time) throws IOException {
        if (!Files.isRegularFile(image) || Files.size(image)>MAX_FRAME_BYTES) return null;
        byte[] bytes=Files.readAllBytes(image);
        return bytes.length==0 ? null : new Frame(time,DATA_PREFIX+Base64.getEncoder().encodeToString(bytes));
    }

    private Frame extract(Path media, Path image, long time, int width, Runnable checkCancelled)
            throws IOException, InterruptedException {
        // Empty the previous JPEG first, since FFmpeg can exit normally without emitting a frame near EOF.
        Files.deleteIfExists(image);
        String seek = BigDecimal.valueOf(time, 3).toPlainString();
        String scale = scale(width);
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
            return read(image,time);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);
            }
        }
    }
}
