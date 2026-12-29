package io.lingua.workspace.library;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Explicitly requested public lookups. No browser session or application headers are forwarded. */
final class OnlineLookup {
    private static final Duration TIMEOUT=Duration.ofSeconds(2);
    private static final HttpClient CLIENT=HttpClient.newBuilder()
            .connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final ObjectMapper JSON=new ObjectMapper();

    private static HttpRequest get(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("User-Agent","Lingua").GET().build();
    }

    static String redirect(URI from) {
        if (!Set.of("b23.tv","v.douyin.com").contains(from.getRawAuthority())
                || !"https".equals(from.getScheme()) || !from.getRawPath().matches("/[A-Za-z0-9_-]{3,60}/?")) return null;
        try {
            // Never forward copied tracking parameters, even on the second hop.
            var uri=URI.create("https://"+from.getHost()+from.getRawPath());
            var response=CLIENT.send(get(uri),HttpResponse.BodyHandlers.ofInputStream());
            try (var ignored=response.body()) {
                return response.statusCode()/100==3 ? response.headers().firstValue("Location").orElse(null) : null;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {}
        return null;
    }

    static URI metadata(OnlineVideo video) {
        String url=video.url();
        var bili=Pattern.compile("https://www\\.bilibili\\.com/video/(BV[A-Za-z0-9]{10}|av[1-9][0-9]{0,18})/(?:\\?p=[1-9][0-9]{0,4})?").matcher(url);
        if (bili.matches()) {
            String id=bili.group(1);
            return URI.create("https://api.bilibili.com/x/web-interface/view?"+(id.startsWith("BV")?"bvid="+id:"aid="+id.substring(2)));
        }
        String endpoint;
        if (url.matches("https://www\\.youtube\\.com/watch\\?v=[A-Za-z0-9_-]{11}")) endpoint="https://www.youtube.com/oembed";
        else if (url.matches("https://vimeo\\.com/[1-9][0-9]{0,14}")) endpoint="https://vimeo.com/api/oembed.json";
        else return null; // Includes non-public Vimeo URLs. Never submit access codes.
        return URI.create(endpoint+"?format=json&url="+URLEncoder.encode(url,StandardCharsets.UTF_8));
    }

    static String title(OnlineVideo link) {
        var uri=metadata(link);
        if (uri==null) return null;
        var pending=CLIENT.sendAsync(get(uri),info->new SmallBody());
        try {
            var response=pending.get(TIMEOUT.toMillis(),TimeUnit.MILLISECONDS);
            if (response.statusCode()==200) return readTitle(link,response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
            // A blocked or slow metadata endpoint must never prevent a user saving a link.
        } finally {
            pending.cancel(true);
        }
        return null;
    }

    static String readTitle(OnlineVideo link,byte[] data) throws IOException {
        var json=JSON.readTree(data);
        String title;
        if (link.url().startsWith("https://www.bilibili.com/")) {
            if (json.path("code").asInt(-1)!=0) return null;
            var video=json.path("data");
            title=video.path("title").asText("");
            String query=URI.create(link.url()).getQuery();
            if (query!=null && query.startsWith("p=")) {
                String p=query.substring(2);
                String part=video.path("pages").path(Integer.parseInt(p)-1).path("part").asText("");
                title="P"+p+" · "+(part.isBlank() || part.equals(title) ? title : part+" · "+title);
            }
        } else title=json.path("title").asText("");
        title=title.replaceAll("[\\p{Cc}\\p{Z}]+"," ").strip();
        if (title.isBlank()) return null;
        if (title.length()<=200) return title;
        return title.substring(0,Character.isHighSurrogate(title.charAt(198))?198:199)+"…";
    }

    // Limit actual bytes rather than trusting Content-Length on streamed responses.
    private static final class SmallBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long remaining=256*1024;
        public CompletionStage<byte[]> getBody(){ return body.getBody(); }
        public void onSubscribe(Flow.Subscription s){ subscription=s; body.onSubscribe(s); }
        public void onNext(List<ByteBuffer> buffers){
            for (var b:buffers) remaining-=b.remaining();
            if (remaining<0) {
                subscription.cancel();
                body.onError(new IOException("Metadata response too large"));
            } else body.onNext(buffers);
        }
        public void onComplete(){ body.onComplete(); }
        public void onError(Throwable t){ body.onError(t); }
    }
}
