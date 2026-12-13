package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import org.junit.jupiter.api.Test;

class WhisperSubtitleTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void addsWindowOffsetKeepsBoundsAndDiscardsNonSpeech() throws Exception {
        var results = WhisperAsrAdapter.parse(json.readTree("""
                {"segments":[
                  {"start":0.12,"end":1.25,"text":"  Language practice. "},
                  {"start":1.3,"end":1.8,"text":"[Music]"},
                  {"start":1.81,"end":3.94,"text":"Second sentence."},
                  {"start":3.8,"end":4.5,"text":"Outside this window."}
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
        var translator = new SubtitleTranslation(json, null, null);
        assertThat(translator.parse("```json\n[\"第一句\", \"第二句\"]\n```", 2)).containsExactly("第一句", "第二句");
        assertThatThrownBy(() -> translator.parse("[\"只有一句\"]", 2)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> translator.parse("[true, \"第二句\"]", 2)).isInstanceOf(ApiException.class);
    }
}
