package io.lingua.embedded;

import io.lingua.workspace.WorkspaceApplication;
import io.lingua.workspace.user.AccountService;
import jakarta.servlet.Filter;
import jakarta.servlet.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.servlet.config.annotation.*;

/** Compiled only into the desktop distribution. The shell owns stdin and the private startup pipe. */
@Configuration
public class Desktop implements WebMvcConfigurer {
    private static final String ticket = secret();
    private static volatile String owner;
    private static boolean lite;
    private static Path whisper, model;

    // Keep WebView storage (route positions, annotations and queues) on a stable origin.
    private static int port() throws Exception {
        var file = Path.of("port");
        if (Files.exists(file)) {
            int previous = Integer.parseInt(Files.readString(file).strip());
            if (previous >= 1024 && previous <= 65535) {
                try (var socket = new java.net.ServerSocket()) {
                    socket.bind(new java.net.InetSocketAddress("127.0.0.1", previous));
                    return previous;
                } catch (java.net.BindException occupied) { /* allocate a fresh port */ }
            }
        }
        return 0;
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
    public static void main(String[] args) throws Exception {
        var pipe = System.out;
        System.setOut(System.err);
        Thread.ofPlatform().daemon().start(() -> {
            try { while (System.in.read() != -1) {} }
            catch (Exception ignored) {}
            System.exit(0);
        });
        Path service = Path.of(args[0]).toAbsolutePath();
        serviceUi = service.resolve("ui");
        whisper = service.resolve(args[1]).resolve("whisper-cli" + args[2]);
        model = service.resolve("ggml-base-q5_1.bin");
        lite = Files.exists(service.resolve("lite"));
        Path agent = service.resolve("agent/python/python.exe");
        if (!lite && Files.isRegularFile(agent) && !"off".equals(System.getenv("LINGUA_AGENT_RUNTIME")))
            System.setProperty("lingua.agent.python",agent.toString());
        Path key = Path.of("model.key");
        Path db = Path.of("library.mv.db");
        if (!Files.exists(db)) {
            if (!Files.exists(key)) Files.writeString(key, secret(), StandardOpenOption.CREATE_NEW);
            Path temp = Files.createTempFile(Path.of("."), "new-library", ".tmp");
            Files.copy(service.resolve("seed.mv.db"), temp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp, db);
        }
        var app = new SpringApplication(WorkspaceApplication.class, Desktop.class, DesktopSql.class);
        var context = (ServletWebServerApplicationContext) app.run(
            "--spring.config.location=classpath:/application.yml",
            "--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.session.SessionAutoConfiguration",
            "--server.port=" + port(), "--workspace.ai.whisper-model=Whisper Base (Q5)", "--server.address=127.0.0.1", "--server.forward-headers-strategy=none",
            "--spring.flyway.enabled=false", "--management.health.redis.enabled=false",
            "--springdoc.api-docs.enabled=false", "--springdoc.swagger-ui.enabled=false",
            "--spring.web.resources.static-locations=" + service.resolve("ui").toUri(),
            "--workspace.ai.local-ollama-url=http://127.0.0.1:11434/v1",
            "--workspace.storage.root=./media", "--workspace.ai.encryption-key=" + Files.readString(key).strip(),
            "--workspace.media.ffmpeg=" + service.resolve(args[1]).resolve("ffmpeg" + args[2]),
            "--workspace.media.ffprobe=" + service.resolve(args[1]).resolve("ffprobe" + args[2]));
        var jdbc = context.getBean(JdbcClient.class);
        owner = jdbc.sql("SELECT id FROM sys_user").query(String.class).optional()
            .orElseGet(() -> context.getBean(AccountService.class).register("Learner","learner@desktop.invalid",secret()).id());
        Files.writeString(Path.of("port"),Integer.toString(context.getWebServer().getPort()));
        pipe.println(context.getWebServer().getPort() + " " + ticket);
        pipe.flush();
    }

    @Override public void addViewControllers(ViewControllerRegistry routes) {
        for (String page : List.of("library","trash","study","recent","plans","settings","tasks","favorites",
                                   "corpus","vocabulary","review","dictionary","agent","practice","documents")) {
            routes.addViewController("/" + page + "/**").setViewName("forward:/index.html");
        }
    }

    @Bean DesktopMedia desktopMedia() { return new DesktopMedia(System.getenv("LINGUA_MEDIA_GRANTS")); }

    @Bean TabAudioBridge tabAudioBridge(io.lingua.workspace.library.LibraryService library) {
        return new TabAudioBridge(library, serviceUi);
    }

    private static Path serviceUi;

    @Bean io.lingua.workspace.ai.LinkedRecognitionMedia linkedMedia() {
        return (user,key,size) -> {
            String folder = System.getenv("LINGUA_MEDIA_GRANTS");
            if (folder != null) {
                try {
                    Path grant = Path.of(folder, user + "-" + UUID.fromString(key));
                    Path media = Path.of(Files.readString(grant));
                    if (media.isAbsolute() && Files.isRegularFile(media, LinkOption.NOFOLLOW_LINKS)
                            && Files.size(media) == size && Files.isReadable(media)) return media;
                } catch (java.io.IOException | IllegalArgumentException unavailable) {
                    // Never expose native paths in a task error.
                }
            }
            throw io.lingua.workspace.common.ApiException.conflict("LOCAL_MEDIA_REQUIRED",
                    "无法读取本地视频，请重新关联文件并重新提交识别。");
        };
    }

    @Bean io.lingua.workspace.ai.LocalTranscriber localTranscriber(com.fasterxml.jackson.databind.ObjectMapper mapper) {
        return new WhisperCli(whisper, model, mapper);
    }

    @Bean io.lingua.workspace.ai.TranslationBudget translationBudget(JdbcClient db) {
        db.sql("CREATE TABLE IF NOT EXISTS translation_usage(day DATE PRIMARY KEY, used INT)").update();
        return new io.lingua.workspace.ai.TranslationBudget() {
            public synchronized boolean reserve(int count, int limit) {
                db.sql("INSERT IGNORE INTO translation_usage VALUES(CURRENT_DATE, 0)").update();
                return db.sql("UPDATE translation_usage SET used=used+? WHERE day=CURRENT_DATE AND used+?<=?")
                        .params(count,count,limit).update()==1;
            }
        };
    }

    @Bean FilterRegistrationBean<Filter> desktopAccess(HttpSessionSecurityContextRepository sessions) {
        Filter filter = (req, res, chain) -> {
            var request = (HttpServletRequest) req;
            var response = (HttpServletResponse) res;
            String host = "127.0.0.1:" + request.getLocalPort();
            String origin = request.getHeader("Origin");
            Cookie[] cookies = request.getCookies();
            if (owner == null || !host.equals(request.getHeader("Host")) ||
                origin != null && !origin.equals("http://" + host) ||
                cookies == null || Arrays.stream(cookies).noneMatch(c -> c.getName().equals("LINGUA_APP")
                        && ticket.equals(c.getValue()))) {
                response.setStatus(403);
                return;
            }
            String path = request.getRequestURI();
            if (path.startsWith("/api/v1/admin") || path.startsWith("/api/v1/auth/") &&
                !Set.of("/api/v1/auth/csrf","/api/v1/auth/capabilities").contains(path) ||
                lite && !path.equals("/api/v1/agent/models") && path.matches("/(?:api/v1/)?(?:documents|practice|agent)(?:/.*)?")) {
                response.setStatus(404);
                return;
            }
            if (!sessions.containsContext(request)) {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(owner, null, List.of()));
                sessions.saveContext(context,request,response);
            }
            chain.doFilter(req, res);
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(-120);
        return registration;
    }
}
