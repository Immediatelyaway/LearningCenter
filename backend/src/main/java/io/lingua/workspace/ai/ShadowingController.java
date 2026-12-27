package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.Principal;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Short, one-shot recordings only. No media library entry, task, history or provider fallback. */
@RestController
@RequestMapping("/api/v1/speaking")
class ShadowingController {
    private static final int MAX_BYTES = 44 + 45 * 32000;
    private final WhisperAsrAdapter whisper;
    private final Set<Long> active = ConcurrentHashMap.newKeySet();
    private final Semaphore jobs = new Semaphore(2);

    ShadowingController(WhisperAsrAdapter whisper) { this.whisper = whisper; }

    record Capabilities(boolean available, boolean onDevice) {}
    record Transcript(String text) {}

    @GetMapping("/capabilities")
    Capabilities capabilities(Principal principal) {
        Auth.userId(principal);
        return new Capabilities(whisper.configured(),whisper.onDevice());
    }

    @PostMapping(value="/assess",consumes="audio/wav")
    Transcript assess(Principal principal, HttpServletRequest request) throws IOException {
        long user = Auth.userId(principal);
        if (!whisper.configured()) throw ApiException.badRequest("ASR_UNAVAILABLE","当前服务未启用跟读识别。");
        if (request.getContentLengthLong()>MAX_BYTES) throw invalid();
        if (!active.add(user)) throw busy();
        try {
            byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES+1);
            long duration = validate(bytes);
            if (!jobs.tryAcquire()) throw busy();
            try {
                var file = Files.createTempFile("lingua-voice-", ".wav");
                try {
                    Files.write(file, bytes);
                    String text = whisper.shadowing(file,duration).stream()
                            .map(RecognitionEngine.RawSegment::text).collect(Collectors.joining(" ")).strip();
                    if (text.isEmpty()) throw quiet();
                    return new Transcript(text);
                } finally { Files.deleteIfExists(file); }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw busy();
            } catch (IOException e) {
                throw new ApiException(HttpStatus.BAD_GATEWAY,"ASR_RECORDING_FAILED","无法识别录音，请重试或对照原声练习。");
            } finally { jobs.release(); }
        } finally { active.remove(user); }
    }

    // Only accept the canonical mono 16 kHz signed PCM emitted by our browser encoder.
    static long validate(byte[] bytes) {
        if (bytes.length<44+8000 || bytes.length>MAX_BYTES || bytes.length%2!=0) throw invalid();
        var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt()!=0x46464952 || b.getInt()!=bytes.length-8 || b.getInt()!=0x45564157
                || b.getInt()!=0x20746d66 || b.getInt()!=16 || b.getShort()!=1 || b.getShort()!=1
                || b.getInt()!=16000 || b.getInt()!=32000 || b.getShort()!=2 || b.getShort()!=16
                || b.getInt()!=0x61746164 || b.getInt()!=bytes.length-44) throw invalid();
        int voiced=0;
        while (b.hasRemaining()) if (Math.abs((int)b.getShort())>150) voiced++;
        if (voiced<200) throw quiet();
        return (bytes.length-44)/32;
    }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_RECORDING","请录制 0.25 至 45 秒的单声道语音。");
    }
    private static ApiException quiet() {
        return ApiException.badRequest("NO_SPEECH","没有听清录音，请检查麦克风或靠近一些再读。");
    }
    private static ApiException busy() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS,"VOICE_BUSY","正在处理其他录音，请稍后重试。");
    }
}
