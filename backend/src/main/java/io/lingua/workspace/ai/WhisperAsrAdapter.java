package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class WhisperAsrAdapter {
    static final String ENGINE = "WHISPER";
    static final String PROVIDER_ENGINE = "OPENAI_ASR";

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(4)).build();
    private final ObjectMapper json;
    private final OpenAiClient remote;
    private final URI endpoint;
    private final String model;
    private final String ffmpeg;
    private final Duration timeout;

    WhisperAsrAdapter(ObjectMapper json, OpenAiClient remote, @Value("${workspace.ai.whisper-url:}") String url,
                      @Value("${workspace.ai.whisper-model:Whisper tiny}") String model,
                      @Value("${workspace.media.ffmpeg:ffmpeg}") String ffmpeg,
                      @Value("${workspace.ai.whisper-timeout-seconds:240}") long timeoutSeconds) {
        this.json = json;
        this.remote = remote;
        this.endpoint = url.isBlank() ? null : endpoint(url);
        this.model = model;
        this.ffmpeg = ffmpeg;
        this.timeout = Duration.ofSeconds(Math.clamp(timeoutSeconds, 10, 1200));
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LocalTranscriber desktop;

    boolean configured() { return desktop != null || endpoint != null; }

    boolean onDevice() { return desktop != null; }

    List<RecognitionEngine.RawSegment> shadowing(Path wav, long durationMs) throws IOException, InterruptedException {
        if (!configured()) throw failure("ASR_UNAVAILABLE", "未配置跟读识别服务");
        long until = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        return parse(request(wav, "en", () -> {
            if (System.nanoTime() > until) throw failure("ASR_TIMEOUT", "识别超时，请稍后重试。");
        }), 0, durationMs);
    }

    String model() { return model; }

    LocalCaptionScan scanCaptions(Path media,long from,long to,AgentRecognitionEngine.Profile profile,String language) {
        return desktop == null ? null : LocalCaptionScan.start(ffmpeg,media,from,to,profile,language);
    }

    List<RecognitionEngine.RawSegment> transcribe(Path media, long from, long to, String languageTag,
                                                   Runnable checkCancelled) throws InterruptedException {
        return transcribe(media, from, to, languageTag, checkCancelled, null);
    }

    List<RecognitionEngine.RawSegment> transcribe(Path media, long from, long to, String languageTag,
                                                  Runnable checkCancelled, Long excerptOffset) throws InterruptedException {
        if (!configured()) throw failure("ASR_UNAVAILABLE", "本地 Whisper 未配置");
        return transcribeWindow(media, from, to, languageTag, checkCancelled, excerptOffset, 0,
                (audio, language) -> request(audio, language, checkCancelled));
    }

    List<RecognitionEngine.RawSegment> transcribeProvider(Path media, long from, long to, String languageTag,
                                                         Runnable checkCancelled, ProviderService.Connection config,
                                                         String modelId) throws InterruptedException {
        return transcribeProvider(media, from, to, languageTag, checkCancelled, config, modelId, null);
    }

    List<RecognitionEngine.RawSegment> transcribeProvider(Path media, long from, long to, String languageTag,
                                                         Runnable checkCancelled, ProviderService.Connection config,
                                                         String modelId, OpenAiClient.UsageContext usage) throws InterruptedException {
        return transcribeProvider(media, from, to, languageTag, checkCancelled, config, modelId, usage, null);
    }

    List<RecognitionEngine.RawSegment> transcribeProvider(Path media, long from, long to, String languageTag,
                                                         Runnable checkCancelled, ProviderService.Connection config,
                                                         String modelId, OpenAiClient.UsageContext usage,
                                                         Long excerptOffset) throws InterruptedException {
        return transcribeWindow(media, from, to, languageTag, checkCancelled, excerptOffset, 0,
                (audio, language) -> ModelCalls.recognition(config, false, checkCancelled,
                        attempt -> remote.transcribe(config, modelId, language, audio, usage, checkCancelled)));
    }

    // Change the decoder alignment without processing audio outside the requested interval.
    List<RecognitionEngine.RawSegment> verify(Path media, long from, long to, String language,
                                               Runnable cancel, Long offset) throws InterruptedException {
        return transcribeWindow(media, from, to, language, cancel, offset, 640,
                (audio, tag) -> request(audio, tag, cancel));
    }

    @FunctionalInterface
    private interface AudioRequest {
        JsonNode send(Path audio, String language) throws IOException, InterruptedException;
    }

    private List<RecognitionEngine.RawSegment> transcribeWindow(Path media, long from, long to, String languageTag,
                                                               Runnable checkCancelled, Long excerptOffset, int padding, AudioRequest request)
            throws InterruptedException {
        String language = Locale.forLanguageTag(languageTag).getLanguage();
        if (language.equals("yue")) language = "zh";
        Path audio = null;
        try {
            audio = Files.createTempFile("lingua-recognition-", ".wav");
            long offset = excerptOffset == null ? 0 : excerptOffset;
            extract(media, audio, from - offset, to - offset, checkCancelled, excerptOffset != null, padding);
            checkCancelled.run();
            if (Files.size(audio) <= 96) return List.of();
            JsonNode transcript = request.send(audio, language);
            checkCancelled.run();
            if (padding == 0) return parse(transcript, from, to);
            return parse(transcript, from - padding, to).stream().filter(row -> row.endMs() > from)
                    .map(row -> new RecognitionEngine.RawSegment(row.id(), Math.max(from,row.startMs()),
                            row.endMs(),row.text(),row.source(),row.evidence())).toList();
        } catch (IOException ex) {
            throw failure("ASR_IO_FAILED", "无法处理临时音频或读取识别结果");
        } finally {
            if (audio != null) {
                try { Files.deleteIfExists(audio); }
                catch (IOException ignored) {}
            }
        }
    }

    private void extract(Path media, Path audio, long from, long to, Runnable checkCancelled, boolean excerpt, int padding)
            throws IOException, InterruptedException {
        var command = new java.util.ArrayList<>(List.of(ffmpeg, "-nostdin", "-v", "error", "-y", "-ss", seconds(from),
                "-protocol_whitelist", "file,pipe"));
        if (excerpt) command.addAll(RecognitionAudio.isWebm(media) ? List.of("-f", "matroska")
                : List.of("-f", "mov", "-enable_drefs", "0"));
        command.addAll(List.of("-i", media.toString(), "-t", seconds(to - from + padding)));
        if (padding > 0) command.addAll(List.of("-af","adelay=" + padding + ":all=1"));
        command.addAll(List.of("-map", "0:a:0", "-vn", "-ac", "1",
                "-ar", "16000", "-c:a", "pcm_s16le", audio.toString()));
        var process = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(350, TimeUnit.MILLISECONDS)) {
                checkCancelled.run();
                if (System.nanoTime() >= deadline) throw failure("ASR_AUDIO_TIMEOUT", "提取音轨超时");
            }
            if (process.exitValue() != 0) {
                throw ApiException.badRequest("ASR_AUDIO_UNAVAILABLE", "无法提取音轨，请检查资源是否有可解码的声音");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private JsonNode request(Path audio, String language, Runnable checkCancelled)
            throws IOException, InterruptedException {
        if (desktop != null) return desktop.transcribe(audio, language, timeout, checkCancelled);
        String boundary = UUID.randomUUID().toString();
        var options = new StringBuilder();
        for (var part : List.of(new String[]{"language", language}, new String[]{"response_format", "verbose_json"},
                new String[]{"temperature", "0"}, new String[]{"token_timestamps", "false"})) {
            options.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"")
                    .append(part[0]).append("\"\r\n\r\n").append(part[1]).append("\r\n");
        }
        options.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
                .append("Content-Type: audio/wav\r\n\r\n");
        var body = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(options.toString()),
                HttpRequest.BodyPublishers.ofFile(audio),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Accept", "application/json").POST(body).build();
        var result = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            while (true) {
                checkCancelled.run();
                try {
                    var response = result.get(500, TimeUnit.MILLISECONDS);
                    if (response.statusCode() != 200) {
                        throw failure("ASR_REMOTE_FAILED", "本地 Whisper 无法识别此音轨，HTTP " + response.statusCode());
                    }
                    if (response.body().length > 2_000_000) {
                        throw failure("ASR_RESPONSE_INVALID", "本地 Whisper 返回了过大的响应");
                    }
                    return json.readTree(response.body());
                } catch (TimeoutException ignored) {}
            }
        } catch (ExecutionException ex) {
            throw failure("ASR_CONNECTION_FAILED", "无法连接本地 Whisper 或识别已超时");
        } finally {
            if (!result.isDone()) result.cancel(true);
        }
    }

    static List<RecognitionEngine.RawSegment> parse(JsonNode document, long from, long to) {
        if (document == null || !document.path("segments").isArray()) {
            throw failure("ASR_RESPONSE_INVALID", "语音模型没有返回带时间的识别结果");
        }
        var output = new ArrayList<RecognitionEngine.RawSegment>();
        int position = 0;
        for (var row : document.path("segments")) {
            int index = position++;
            String text = SpeechText.dialogue(row.path("text").asText());
            if (text.isEmpty()) continue;
            long max = to - from;
            long start = Math.clamp(milliseconds(row.path("start")), 0, max);
            long end = Math.clamp(milliseconds(row.path("end")), 0, max);
            if (end <= start) continue;
            output.add(new RecognitionEngine.RawSegment("whisper-" + from + "-" + index, from + start,
                    from + end, text, "ASR", row.get("tokenMean")));
        }
        return output;
    }

    private static long milliseconds(JsonNode seconds) {
        if (!seconds.isNumber() || !Double.isFinite(seconds.doubleValue())) {
            throw failure("ASR_RESPONSE_INVALID", "语音模型返回了无效的字幕时间");
        }
        return Math.round(seconds.doubleValue() * 1000);
    }

    private static URI endpoint(String value) {
        var uri = URI.create(value.strip());
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Invalid ASR_WHISPER_URL");
        }
        return uri;
    }

    private static String seconds(long value) {
        return java.math.BigDecimal.valueOf(value, 3).toPlainString();
    }

    private static ApiException failure(String code, String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
