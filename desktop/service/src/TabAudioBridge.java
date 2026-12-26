package io.lingua.embedded;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.library.OnlineVideo;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** A separate, short-lived loopback origin for the external browser. No desktop session or library API. */
@RestController
@RequestMapping("/api/v1/desktop/tab-audio")
public final class TabAudioBridge implements AutoCloseable {
    private static final int MAX_BYTES = 15 * 1024 * 1024;
    private final LibraryService library;
    private final Path ui;
    private Session active;

    public TabAudioBridge(LibraryService library, Path ui) {
        this.library = library;
        this.ui = ui;
    }

    @PostMapping("/{videoId}")
    public synchronized Map<String,String> begin(Principal principal, @PathVariable long videoId) throws IOException {
        long user = Auth.userId(principal);
        var video = library.requireVideo(user, videoId);
        if (!(video.get("online") instanceof OnlineVideo source) || video.get("localFileKey") != null)
            throw ApiException.badRequest("ONLINE_REQUIRED", "请选择在线视频");
        if (active != null)
            throw ApiException.conflict("CAPTURE_BUSY", "另一个窗口正在分享音频，请先关闭它的识别对话框。");
        var session = new Session(user, source.url());
        active = session;
        session.server.start();
        return Map.of("id",session.id,"href",session.origin+"/#"+session.token);
    }

    @GetMapping("/{id}")
    public synchronized ResponseEntity<byte[]> poll(Principal principal, @PathVariable UUID id) {
        Session s = require(principal, id);
        s.lastPoll = System.nanoTime();
        byte[] data = s.audio;
        if (data == null) return ResponseEntity.noContent().build();
        return ResponseEntity.ok().header("Cache-Control","no-store").header("Content-Type","audio/webm")
                .header("X-Duration-Ms",Integer.toString(s.duration)).body(data);
    }

    @DeleteMapping("/{id}")
    public synchronized void release(Principal principal, @PathVariable UUID id) {
        require(principal,id);
        close();
    }

    private Session require(Principal principal, UUID id) {
        if (active == null || active.user != Auth.userId(principal) || !id.toString().equals(active.id))
            throw ApiException.notFound();
        return active;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 10000)
    public synchronized void expire() {
        long now = System.nanoTime();
        if (active != null && (now-active.lastPoll > Duration.ofMinutes(3).toNanos()
                || now-active.created > Duration.ofMinutes(90).toNanos())) close();
    }

    @Override public synchronized void close() {
        if (active != null) {
            active.server.stop(0);
            active.workers.shutdownNow();
            active = null;
        }
    }

    private final class Session {
        final long user;
        final String url, origin;
        final String token = UUID.randomUUID().toString(), id = UUID.randomUUID().toString();
        final HttpServer server;
        final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(3, Thread.ofPlatform().daemon().factory());
        volatile long lastPoll = System.nanoTime();
        final long created = lastPoll;
        volatile byte[] audio;
        int duration;

        Session(long user, String url) throws IOException {
            this.user = user;
            this.url = url;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
            origin = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.setExecutor(workers);
        }

        private void handle(HttpExchange request) throws IOException {
            try (request) {
                var headers = request.getRequestHeaders();
                var response = request.getResponseHeaders();
                response.set("Cache-Control","no-store");
                response.set("Referrer-Policy","no-referrer");
                response.set("X-Content-Type-Options","nosniff");
                response.set("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
                String path = request.getRequestURI().getPath();
                if (!origin.equals("http://"+headers.getFirst("Host"))) { request.sendResponseHeaders(403,-1); return; }
                if ("GET".equals(request.getRequestMethod()) && (path.equals("/") || path.equals("/tab-audio.js"))) {
                    boolean html = path.equals("/");
                    byte[] file = Files.readAllBytes(ui.resolve(html ? "tab-audio.html" : "tab-audio.js"));
                    response.set("Content-Type", html ? "text/html; charset=utf-8" : "text/javascript; charset=utf-8");
                    request.sendResponseHeaders(200,file.length);
                    request.getResponseBody().write(file);
                    return;
                }
                if (!"POST".equals(request.getRequestMethod()) || !origin.equals(headers.getFirst("Origin"))
                        || !token.equals(headers.getFirst("X-Lingua-Share"))) {
                    request.sendResponseHeaders(403,-1); return;
                }
                if (path.equals("/source") && audio == null) {
                    response.set("Content-Type","text/plain; charset=utf-8");
                    byte[] bytes = url.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    request.sendResponseHeaders(200,bytes.length);
                    request.getResponseBody().write(bytes);
                    return;
                }
                if (!path.equals("/audio") || !"audio/webm".equals(headers.getFirst("Content-Type"))) {
                    request.sendResponseHeaders(400,-1); return;
                }
                int length, ms;
                try {
                    length = Integer.parseInt(headers.getFirst("Content-Length"));
                    ms = Integer.parseInt(headers.getFirst("X-Duration-Ms"));
                } catch (NumberFormatException invalid) {
                    request.sendResponseHeaders(400,-1); return;
                }
                if (length < 64 || length > MAX_BYTES || ms < 1000 || ms > 3600000) {
                    request.sendResponseHeaders(413,-1); return;
                }
                byte[] bytes = request.getRequestBody().readNBytes(length);
                if (bytes.length != length || java.nio.ByteBuffer.wrap(bytes).getInt() != 0x1a45dfa3) {
                    request.sendResponseHeaders(400,-1); return;
                }
                synchronized (this) {
                    if (audio != null) { request.sendResponseHeaders(409,-1); return; }
                    request.sendResponseHeaders(204,-1);
                    duration = ms;
                    audio = bytes;
                }
            }
        }
    }
}
