package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.task.TaskExecution;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

/** Private loopback RPC. Only the authenticated task worker can drive a graph. */
@Component
final class AgentRuntimeClient {
    private final ObjectMapper json;
    private final String python=System.getProperty("lingua.agent.python",System.getenv("LINGUA_AGENT_PYTHON"));
    private final String externalPort=System.getenv("LINGUA_AGENT_PORT");
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private Process child;
    private Endpoint current;
    private record Endpoint(URI url,String token) {}
    static final class Offline extends RuntimeException {
        Offline(Exception cause) {super("智能体服务暂不可用",cause);}
    }

    AgentRuntimeClient(ObjectMapper json) { this.json=json; }
    boolean enabled() {return python!=null || externalPort!=null;}

    private synchronized Endpoint endpoint() throws Exception {
        if (externalPort!=null) {
            var key=System.getenv("LINGUA_AGENT_SECRET");
            if(key==null || key.length()<32) throw new IOException("Missing agent secret");
            return new Endpoint(url(externalPort),key);
        }
        if(child!=null && child.isAlive() && current!=null) return current;
        close();
        byte[] bytes=new byte[32];
        new SecureRandom().nextBytes(bytes);
        String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var start=new ProcessBuilder(Path.of(python).toAbsolutePath().toString(),"-B","-m","lingua_agent")
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        var env=start.environment();
        env.keySet().removeIf(k->!Set.of("SYSTEMROOT","WINDIR","TMP","TEMP","PATH","LANG","HOME",
                "USERPROFILE","LOCALAPPDATA","LINGUA_AGENT_STATE").contains(k.toUpperCase(Locale.ROOT)));
        var process=start.start();
        child=process;
        try {
            var stream=process.getOutputStream();
            stream.write((token+"\n").getBytes(StandardCharsets.UTF_8));
            stream.flush();
            var line=CompletableFuture.supplyAsync(()->{
                try {return process.inputReader().readLine();}
                catch(IOException ignored){return null;}
            }).get(50,TimeUnit.SECONDS);
            current=new Endpoint(url(line),token);
            return current;
        } catch (Exception error) {
            close();
            throw error;
        }
    }

    private static URI url(String value) {
        int port=Integer.parseInt(value);
        if(port<1 || port>65535) throw new IllegalArgumentException();
        return URI.create("http://127.0.0.1:"+port+"/v1/step");
    }

    JsonNode advance(JsonNode request,TaskExecution execution) {
        if(execution!=null)execution.checkCancelled();
        CompletableFuture<HttpResponse<String>> result;
        try {
            var target=endpoint();
            var post=HttpRequest.newBuilder(target.url()).header("Authorization","Bearer "+target.token())
                    .header("Content-Type","application/json").timeout(Duration.ofSeconds(25))
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request))).build();
            result=http.sendAsync(post,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch(Exception ex) {throw new Offline(ex);}
        try {
            while(true) {
                if(execution!=null) execution.checkCancelled();
                try {
                    var response=result.get(400,TimeUnit.MILLISECONDS);
                    if(response.statusCode()!=200) throw new IOException("agent status "+response.statusCode());
                    return json.readTree(response.body());
                } catch(TimeoutException waiting) { /* poll cancellation */ }
            }
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Offline(ex);
        } catch (IOException | ExecutionException ex) { throw new Offline(ex); }
        finally { if(!result.isDone()) result.cancel(true); }
    }

    @PreDestroy
    synchronized void close() {
        current=null;
        if(child==null)return;
        try {child.getOutputStream().close();} catch(IOException ignored) {}
        child=null;
    }
}
