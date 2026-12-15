package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WhisperSubtitleTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void addsWindowOffsetKeepsBoundsAndDiscardsNonSpeech() throws Exception {
        var results = WhisperAsrAdapter.parse(json.readTree("""
                {"segments":[
                  {"start":0.12,"end":1.25,"text":"  [GUNSHOTS] Language practice. "},
                  {"start":1.3,"end":1.8,"text":"[Music]"},
                  {"start":1.81,"end":3.94,"text":"Second sentence."},
                  {"start":3.8,"end":4.5,"text":"Outside this window."},
                  {"start":2.0,"end":2.1,"text":"（枪声）"}
                ]}
                """), 90000, 92500);
        assertThat(results).extracting(RecognitionEngine.RawSegment::id)
                .containsExactly("whisper-90000-0", "whisper-90000-2");
        assertThat(results.getFirst().startMs()).isEqualTo(90120);
        assertThat(results.getFirst().text()).isEqualTo("Language practice.");
        assertThat(results.getLast().endMs()).isEqualTo(92500);
    }

    @Test
    void failsClearlyOnAnUntimedRecognitionResponse() throws Exception {
        var response = json.readTree("{\"text\":\"Only text\"}");
        assertThatThrownBy(() -> WhisperAsrAdapter.parse(response, 0, 1000)).isInstanceOf(ApiException.class);
    }

    @Test
    void translationRequiresExactlyOneTextResultPerCue() {
        var translator = new SubtitleTranslation(json, null, null, null, null);
        assertThat(translator.parse("```json\n[\"第一句\", \"第二句\"]\n```", 2)).containsExactly("第一句", "第二句");
        assertThatThrownBy(() -> translator.parse("[\"只有一句\"]", 2)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> translator.parse("[true, \"第二句\"]", 2)).isInstanceOf(ApiException.class);
    }

    @Test
    void proofreadsThroughTheTextModelAndRejectsMisalignedOutput() {
        var providers = mock(ProviderService.class);
        var remote = mock(OpenAiClient.class);
        var model = json.createObjectNode().put("modelIdentifier", "proofread-fixture");
        var connection = new ProviderService.Connection("https://example.test", "fixture", 1000, 0);
        when(providers.subtitleConnection(14, model, "ASSISTANT")).thenReturn(connection);
        var measure = new OpenAiClient.UsageContext(14, null, null, null, "ASSISTANT");
        when(remote.structured(eq(connection), eq("proofread-fixture"), contains("english language lesson"),
                eq(List.of()), eq(measure), isNull(), eq(true)))
                .thenReturn("[]", "truncated", "{\"lines\":[\"English language lesson.\"]}", "[]");
        var request = new RecognitionEngine.Request("en", "en", RecognitionEngine.Mode.ASR,
                null, null, null, 0, null, "NEW_TRACK", Map.of("engine", "WHISPER"));
        var lines = List.of(SubtitleDocument.Segment.recognized("1", 0, 1000, "english language lesson",
                "", List.of("ASR"), "final", 1));
        var translator = new SubtitleTranslation(json, providers, remote, null, null);
        assertThat(translator.proofread(14, model, request, lines)).containsExactly("English language lesson.");
        assertThatThrownBy(() -> translator.proofread(14, model, request, lines))
                .isInstanceOf(ApiException.class).hasMessageContaining("已保留识别原文");
    }
}
