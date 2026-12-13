package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static io.lingua.workspace.subtitle.SubtitleFormats.ExportMode.BILINGUAL;
import static io.lingua.workspace.subtitle.SubtitleFormats.Format.JSON;
import static io.lingua.workspace.subtitle.SubtitleFormats.ImportMode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubtitleFormatsTest {
    private final SubtitleFormats formats = new SubtitleFormats(new ObjectMapper());

    @Test
    void bilingualImportReportsBadCueAndPreservesOverlapAndOrder() {
        var parsed = parse("clip.srt", "\uFEFF" + """
                1
                00:00:02,000 --> 00:00:04,000
                We observed a bridge.
                我们观察到了一座桥。

                2
                00:00:01,000 --> 00:00:03,000
                Look closely.
                仔细看。

                3
                00:00:04,000 --> 00:00:07,000
                This cue is too long.
                此条字幕超出视频范围。
                """, BILINGUAL_LEARNING_FIRST);
        assertThat(parsed.total()).isEqualTo(3);
        assertThat(parsed.errors()).extracting(SubtitleFormats.ImportError::entry).containsExactly(3);
        assertThat(parsed.segments()).extracting(SubtitleDocument.Segment::startMs).containsExactly(1000L, 2000L);
        assertThat(parsed.segments().getFirst().nativeText()).isEqualTo("仔细看。");
    }

    @Test
    void supportsNativeFirstGbkAndVttCueSettings() {
        var parsed = formats.parse("clip.vtt", """
                WEBVTT

                NOTE sample comment

                cue-0
                00:01.000 --> 00:02.000 line:85% position:50%
                早上好。|<i>Good morning.</i>
                """.getBytes(Charset.forName("GB18030")), "GB18030", null, "zh-CN", "en",
                BILINGUAL_NATIVE_FIRST, "|", 5000L);
        assertThat(parsed.errors()).isEmpty();
        assertThat(parsed.segments()).singleElement().satisfies(item -> {
            assertThat(item.learningText()).isEqualTo("Good morning.");
            assertThat(item.nativeText()).isEqualTo("早上好。");
            assertThat(item.endMs()).isEqualTo(2000);
        });
    }

    @Test
    void jsonRoundTripPreservesUtf16AlignedWordTimingsAndBothLanguages() {
        String json = """
                {
                  "schemaVersion":"1.0",
                  "track":{"title":"交流","learningLanguage":"en","nativeLanguage":"zh-CN","source":"AI","durationMs":5000},
                  "segments":[{
                    "id":"first","startMs":1000,"endMs":3000,"learningText":"📚 Look","nativeText":"看",
                    "sources":["ASR"],"speaker":"Host","confidence":0.75,"status":"final","revision":2,
                    "wordTimings":[{"tokenIndex":0,"text":"Look","charStart":3,"charEnd":7,"startMs":2000,"endMs":2500}],
                    "evidenceRefs":[{"id":"sample","kind":"speech"}],"metadata":{"verified":true}
                  }]
                }
                """;
        var first = parse("clip.json", json, LEARNING);
        assertThat(first.errors()).isEmpty();
        byte[] exported = formats.export(first.track(), first.segments(), JSON, BILINGUAL, false);
        var again = parse("export.json", new String(exported, StandardCharsets.UTF_8), LEARNING);
        assertThat(again).isEqualTo(first);
    }

    @Test
    void jsonUsesEmbeddedLanguagesUntilImportOptionsOverrideThem() {
        byte[] json = """
                {"schemaVersion":"1.0","track":{"title":"字幕","learningLanguage":"fr","nativeLanguage":"zh-TW"},
                 "segments":[{"startMs":0,"endMs":1000,"learningText":"Bonjour","nativeText":"你好"}]}
                """.getBytes(StandardCharsets.UTF_8);
        var embedded = formats.parse("clip.json", json, "UTF-8", null, null, null, LEARNING, null, 5000L);
        assertThat(embedded.track().learningLanguage()).isEqualTo("fr");
        assertThat(embedded.track().nativeLanguage()).isEqualTo("zh-TW");
        var overridden = formats.parse("clip.json", json, "UTF-8", "法语字幕",
                "zh-CN", "fr-CA", LEARNING, null, 5000L);
        assertThat(overridden.track().title()).isEqualTo("法语字幕");
        assertThat(overridden.track().learningLanguage()).isEqualTo("fr-CA");
        assertThat(overridden.track().nativeLanguage()).isEqualTo("zh-CN");
        assertThat(overridden.segments().getFirst().learningText()).isEqualTo("Bonjour");
    }

    @Test
    void acceptsTimedJsonArraysSecondsAndRecognitionCuesWithoutInventingTimings() {
        var samples = java.util.List.of(
                """
                [{"startMs":200,"endMs":785,"text":"Hello","translation":"你好"}]
                """,
                """
                {"segments":[{"start":0.2,"end":0.785,"text":"Hello","translation":"你好"}]}
                """,
                """
                {"cues":[{"startMs":200,"endMs":785,"learningText":"Hello","nativeText":"你好"}]}
                """);
        for (var input : samples) {
            var parsed = parse("test.json", input, AUTO);
            assertThat(parsed.errors()).isEmpty();
            assertThat(parsed.segments()).singleElement().satisfies(cue -> {
                assertThat(cue.startMs()).isEqualTo(200);
                assertThat(cue.endMs()).isEqualTo(785);
                assertThat(cue.learningText()).isEqualTo("Hello");
                assertThat(cue.nativeText()).isEqualTo("你好");
            });
        }
        var bad = parse("test.json", """
                [{"text":"No timing"},{"start":0.1,"endMs":200,"text":"Mixed units"},
                 {"startMs":0.5,"endMs":2,"text":"Fractional milliseconds"},{"start":0,"end":80,"text":"Too long"},
                 {"start":0,"end":1,"text":{}},{"startMs":0,"endMs":500,"start":0,"end":10,"text":"Conflicting times"}]
                """, AUTO);
        assertThat(bad.segments()).isEmpty();
        assertThat(bad.errors()).extracting(SubtitleFormats.ImportError::entry).containsExactly(1, 2, 3, 4, 5, 6);
        assertThatThrownBy(() -> parse("test.json", """
                {"schemaVersion":"2.0","segments":[{"start":0,"end":1,"text":"Future format"}]}
                """, AUTO)).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsInvalidUnicodeOffsetsAndFractionalTimestamps() {
        var fractional = parse("clip.json", """
                {"schemaVersion":"1.0","track":{"title":"测试"},"segments":[
                  {"id":"a","startMs":0.5,"endMs":1000,"learningText":"Hello"},
                  {"id":"b","startMs":0,"endMs":1000,"learningText":"Hello","wordTimings":[
                    {"tokenIndex":0,"text":"ell","charStart":2,"charEnd":4,"startMs":100,"endMs":200}
                  ]}
                ]}
                """, LEARNING);
        assertThat(fractional.errors()).extracting(SubtitleFormats.ImportError::entry).containsExactly(1, 2);
        assertThat(fractional.segments()).isEmpty();
    }

    @Test
    void malformedCharsetCannotSilentlyChangeText() {
        assertThatThrownBy(() -> formats.parse("clip.srt", new byte[]{(byte) 0xbd}, "UTF-8", null,
                null, null, LEARNING, null, 5000L)).isInstanceOf(ApiException.class)
                .hasMessageContaining("编码");
    }

    private SubtitleFormats.Parsed parse(String name, String body, SubtitleFormats.ImportMode mode) {
        return formats.parse(name, body.getBytes(StandardCharsets.UTF_8), "UTF-8", null,
                "zh-CN", "en", mode, null, 5000L);
    }
}
