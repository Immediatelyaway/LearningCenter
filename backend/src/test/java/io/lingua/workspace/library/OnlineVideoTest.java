package io.lingua.workspace.library;

import io.lingua.workspace.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OnlineVideoTest {
    @Test void canonicalLinksRetainPageAndPositionOnly() {
        var v=OnlineVideo.parse("【口语】 “https://player.bilibili.com/player.html?bvid=BV1xx411c7mD&amp;page=4&t=01%3A02&token=secret”");
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD/?p=4",v.url());
        assertTrue(v.embedUrl().contains("&p=4&"));
        assertEquals(62,v.startSeconds());
        assertEquals("https://api.bilibili.com/x/web-interface/view?bvid=BV1xx411c7mD",OnlineLookup.metadata(v).toString());
        assertThrows(ApiException.class,()->OnlineVideo.parse("https://b23.tv/abc,https://v.douyin.com/test/"));
        assertThrows(ApiException.class,()->OnlineVideo.parse("https://b23.tv@localhost/abc"));
        assertThrows(ApiException.class,()->OnlineVideo.parse("https://b23.tv/../abc"));
        assertThrows(ApiException.class,()->OnlineVideo.parse("https://b23.tv/abc?p=bad"));
    }

    @Test void shortLinksAreBoundedAndKeepExplicitPageAndTime() {
        var v=OnlineVideo.parse("https://b23.tv/abc?p=2&t=23&tracking=private");
        var requests=new ArrayList<String>();
        var target=v.expand(uri->{
            requests.add(uri.toString());
            return requests.size()==1 ? "/xyz?tracking=private" : "//m.bilibili.com/video/av1234?p=3&t=4";
        });
        assertEquals(java.util.List.of("https://b23.tv/abc?p=2","https://b23.tv/xyz"),requests);
        assertEquals("https://www.bilibili.com/video/av1234/?p=2",target.url());
        assertEquals(23,target.startSeconds());
        for(String bad:new String[]{"https://b23.tv/abc?p=2","https://b23.tv:443/abc","http://b23.tv/xyz","https://localhost/video/av123",
                "https://b23.tv@localhost/abc","https://v.douyin.com/abc/","https://vimeo.com/123","javascript:void(0)"}) {
            requests.clear();
            assertSame(v,v.expand(uri->{ requests.add(uri.toString());return bad; }));
            assertEquals(1,requests.size());
        }
        var douyin=OnlineVideo.parse("复制打开抖音 https://v.douyin.com/abc/ 试试");
        assertSame(douyin,douyin.expand(uri->null));
        var full=douyin.expand(uri->"https://www.iesdouyin.com/share/video/7355012345678901267/?t=05&token=private");
        assertEquals("https://www.douyin.com/video/7355012345678901267",full.url());
        assertEquals(5,full.startSeconds());
    }

    @Test void metadataIsOptionalAndNeverIncludesPrivateAccessCodes() throws Exception {
        assertNull(OnlineLookup.metadata(OnlineVideo.parse("https://vimeo.com/1234/abcde12345")));
        assertNull(OnlineLookup.metadata(OnlineVideo.parse("https://b23.tv/abc")));
        var v=OnlineVideo.parse("https://www.bilibili.com/video/av1234?p=2");
        assertEquals("P2 · Lesson 2 · 口语课",OnlineLookup.readTitle(v,
                "{\"code\":0,\"data\":{\"title\":\"口语课\",\"pages\":[{},{\"part\":\"Lesson\\n2\"}]}}".getBytes(StandardCharsets.UTF_8)));
        assertNull(OnlineLookup.readTitle(v,"{\"code\":-1}".getBytes(StandardCharsets.UTF_8)));
        var youtube=OnlineVideo.parse("https://youtu.be/abcdefghijk?t=120&token=hidden");
        assertFalse(OnlineLookup.metadata(youtube).toString().contains("hidden"));
        assertEquals("Hello",OnlineLookup.readTitle(youtube,"{\"title\":\"Hello\"}".getBytes(StandardCharsets.UTF_8)));
    }
}
