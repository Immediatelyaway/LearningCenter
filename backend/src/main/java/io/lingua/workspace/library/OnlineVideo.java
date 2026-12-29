package io.lingua.workspace.library;

import io.lingua.workspace.common.ApiException;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Retain canonical video links, never pasted HTML, account credentials or signed media URLs. */
public record OnlineVideo(String platform, String url, String embedUrl, int startSeconds) {
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\\p{Z}<>\"'，。；！【】《》（）「」“”\\u200b\\ufeff]+");
    private static final Pattern BILI = Pattern.compile("/video/(BV[A-Za-z0-9]{10}|av[1-9][0-9]{0,18})/?");
    private static final Pattern DOUYIN = Pattern.compile("/(?:share/)?video/([0-9]{10,22})/?");
    private static final Pattern YOUTUBE = Pattern.compile("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})/?");
    private static final Pattern TIME = Pattern.compile("(?:(\\d{1,3})h)?(?:(\\d{1,4})m)?(?:(\\d{1,6})(?:\\.\\d+)?s?)?", Pattern.CASE_INSENSITIVE);

    public static OnlineVideo parse(String input) {
        var found = URL.matcher(input);
        if (!found.find()) throw invalid();
        String url = found.group().replaceFirst("[.,;!?）)\\]]+$", "").replace("&amp;", "&");
        if (found.find() || URL.matcher(url).find(1)) throw ApiException.badRequest("MULTIPLE_LINKS", "请一次添加一个视频链接。");
        try {
            return parseUri(URI.create(url));
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static OnlineVideo parseUri(URI uri) {
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getPort()!=-1
                || !uri.getHost().equalsIgnoreCase(uri.getRawAuthority())) throw invalid();
        String host=uri.getHost().toLowerCase(Locale.ROOT);
        String path=uri.getRawPath();
        String fragment = uri.getRawFragment();
        String time = first(param(uri,"t"),param(uri,"start"));
        if (time.isEmpty() && fragment != null && fragment.startsWith("t=")) time = fragment.substring(2).split("&",2)[0];
        int start=seconds(time.replaceAll("(?i)%3a", ":"));
        if (host.equals("b23.tv") || host.equals("v.douyin.com")) {
            if (!path.matches("/[A-Za-z0-9_-]{3,60}/?")) throw invalid();
            String page = host.equals("b23.tv") ? page(uri) : "";
            return new OnlineVideo(host.equals("b23.tv") ? "哔哩哔哩" : "抖音",
                    "https://"+host+path.replaceFirst("/$","")+(host.equals("b23.tv")?"":"/")+(page.isEmpty()?"":"?p="+page),null,start);
        }
        if (Set.of("www.bilibili.com","m.bilibili.com","bilibili.com","player.bilibili.com").contains(host)) {
            var series=Pattern.compile("/(bangumi|cheese)/play/(ep|ss)([1-9][0-9]{0,17})/?").matcher(path);
            if (series.matches()) {
                String player=null;
                if (series.group(1).equals("bangumi") && series.group(2).equals("ep"))
                    player="https://player.bilibili.com/player.html?episodeId="+series.group(3)+"&autoplay=0&danmaku=0";
                return new OnlineVideo("哔哩哔哩","https://www.bilibili.com"+path.replaceFirst("/$",""),player,start);
            }
            if (path.equals("/player.html") && param(uri,"episodeId").matches("[1-9][0-9]{0,17}"))
                return parse("https://www.bilibili.com/bangumi/play/ep"+param(uri,"episodeId")+"?t="+start);
            if (host.equals("player.bilibili.com") && path.equals("/player.html") && param(uri,"seasonId").matches("[1-9][0-9]{0,17}"))
                return parse("https://www.bilibili.com/bangumi/play/ss"+param(uri,"seasonId")+"?t="+start);
            var match=BILI.matcher(path);
            String id;
            if (match.matches()) id=match.group(1);
            else if (host.equals("player.bilibili.com") && path.equals("/player.html")) {
                id=first(param(uri,"bvid"),"av"+param(uri,"aid"));
                if (!BILI.matcher("/video/"+id).matches()) throw invalid();
            } else throw invalid();
            String p=page(uri);
            boolean multi=!p.isEmpty();
            String key=id.startsWith("BV") ? "bvid="+id : "aid="+id.substring(2);
            return new OnlineVideo("哔哩哔哩","https://www.bilibili.com/video/"+id+"/"+(multi?"?p="+p:""),
                    "https://player.bilibili.com/player.html?"+key+(multi?"&p="+p:"")+"&autoplay=0&danmaku=0",start);
        }
        if (Set.of("douyin.com","www.douyin.com","m.douyin.com","www.iesdouyin.com","iesdouyin.com","open.douyin.com").contains(host)) {
            var match=DOUYIN.matcher(path);
            String id=match.matches()?match.group(1):param(uri,path.equals("/player/video")?"vid":"modal_id");
            if (id.isEmpty() && path.equals("/share/video/")) id=param(uri,"aweme_id");
            if (id.isEmpty() && path.matches("/jingxuan/[0-9]{10,22}/?")) id=path.split("/")[2];
            if (!id.matches("[0-9]{10,22}")) throw invalid();
            return new OnlineVideo("抖音","https://www.douyin.com/video/"+id,
                    "https://open.douyin.com/player/video?vid="+id+"&autoplay=0",start);
        }
        if (Set.of("youtube.com","www.youtube.com","m.youtube.com","youtu.be","www.youtube-nocookie.com").contains(host)) {
            var match=YOUTUBE.matcher(path);
            String id=host.equals("youtu.be")?path.replaceFirst("^/","").replaceFirst("/$",""):
                    match.matches()?match.group(1):path.equals("/watch")?param(uri,"v"):"";
            if (!id.matches("[A-Za-z0-9_-]{11}")) throw invalid();
            return new OnlineVideo("YouTube","https://www.youtube.com/watch?v="+id,
                    "https://www.youtube-nocookie.com/embed/"+id+"?playsinline=1",start);
        }
        if (Set.of("vimeo.com","www.vimeo.com","player.vimeo.com").contains(host)) {
            var match=Pattern.compile("/(?:video/)?([1-9][0-9]{0,14})(?:/([a-fA-F0-9]{10}))?/?").matcher(path);
            if (!match.matches()) throw invalid();
            String id=match.group(1), hash=match.group(2)==null ? param(uri,"h") : match.group(2);
            if (!hash.isEmpty() && !hash.matches("[a-fA-F0-9]{10}")) throw invalid();
            return new OnlineVideo("Vimeo","https://vimeo.com/"+id+(hash.isEmpty()?"":"/"+hash),
                    "https://player.vimeo.com/video/"+id+(hash.isEmpty()?"":"?h="+hash),start);
        }
        throw invalid();
    }

    private static String page(URI uri) {
        String p=first(param(uri,"p"),param(uri,"page"));
        if (!p.isEmpty() && !p.matches("[1-9][0-9]{0,4}")) throw invalid();
        return p.equals("1") ? "" : p;
    }

    private static String param(URI uri, String name) {
        if (uri.getRawQuery()!=null) for (String part:uri.getRawQuery().split("&")) {
            if (part.startsWith(name+"=")) return part.substring(name.length()+1);
        }
        return "";
    }

    private static int seconds(String value) {
        if (value.matches("\\d{1,5}(:[0-5]\\d){1,2}")) {
            int total = 0;
            for (var part : value.split(":")) total = total * 60 + Integer.parseInt(part);
            return total <= 604800 ? total : 0;
        }
        var parts=TIME.matcher(value);
        if (!parts.matches()) return 0;
        int total=0;
        for (int i=1;i<=3;i++) total=total*60+(parts.group(i)==null?0:Integer.parseInt(parts.group(i)));
        return total<=604800 ? total : 0;
    }

    private static String first(String a,String b) { return a.isEmpty()?b:a; }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_VIDEO_LINK","请粘贴哔哩哔哩、抖音、YouTube 或 Vimeo 的视频详情页或分享链接。");
    }

    static OnlineVideo stored(String url,int seconds) {
        var video=parse(url);
        return new OnlineVideo(video.platform,video.url,video.embedUrl,seconds);
    }

    String defaultTitle() {
        URI canonical = URI.create(url);
        String path = canonical.getPath().replaceFirst("/$", "");
        String id = first(param(canonical,"v"),path.substring(path.lastIndexOf('/')+1));
        if (platform.equals("Vimeo")) id = path.split("/")[1];
        String page = param(canonical,"p");
        return platform + " · " + id + (page.isEmpty() ? "" : " · P" + page);
    }

    boolean shortLink() {
        return url.startsWith("https://b23.tv/") || url.startsWith("https://v.douyin.com/");
    }

    OnlineVideo expand(Function<URI,String> redirect) {
        if (!shortLink()) return this;
        var visited=new HashSet<String>();
        String page=param(URI.create(url),"p");
        var current=this;
        int start=startSeconds;
        try {
            // Resolve at most two hops. Only canonical HTTPS short links reach the network.
            // A final video page is parsed locally, never fetched.
            while (visited.size()<2 && visited.add(current.url)) {
                var from=URI.create(current.url);
                String location=redirect.apply(from);
                if (location==null || location.isBlank() || location.length()>8192) return this;
                var next=from.resolve(location.replace("&amp;","&"));
                if (!"https".equalsIgnoreCase(next.getScheme())) return this;
                var target=parseUri(next);
                if (!platform.equals(target.platform)) return this;
                if (start==0) start=target.startSeconds;
                if (!target.shortLink()) {
                    String canonical=target.url;
                    if (!page.isEmpty() && canonical.startsWith("https://www.bilibili.com/video/"))
                        canonical=canonical.split("\\?",2)[0]+"?p="+page;
                    return stored(canonical,start);
                }
                if (page.isEmpty()) page=param(URI.create(target.url),"p");
                current=target;
            }
        } catch (ApiException | IllegalArgumentException ignored) {
            // Keep the short link usable when a redirect cannot be safely recognized.
        }
        return this;
    }
}
