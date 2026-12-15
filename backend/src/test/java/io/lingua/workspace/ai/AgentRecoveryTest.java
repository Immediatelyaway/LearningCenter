package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.subtitle.SubtitleDocument;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class AgentRecoveryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> prompts = new ArrayList<>();

    @Test void skipsSingingAnnotationsWithoutRemovingLyrics() {
        for (String label : List.of("(singing in foreign language)", "[SPEAKING IN A FOREIGN LANGUAGE]",
                "(chanting in another language)", "（外语演唱）", "[music]")) {
            assertThat(SpeechText.dialogue(label)).isEmpty();
            assertThat(SpeechText.dialogue(label+" Hello!")).isEqualTo("Hello!");
        }
        assertThat(SpeechText.dialogue("I am singing in a foreign language.")).isEqualTo("I am singing in a foreign language.");
        assertThat(SpeechText.dialogue("♪ Let us go ♪")).isEqualTo("Let us go");
    }

    @Test void keepsGoodLinesAndRetriesOnlyTheBlankPosition() throws Exception {
        var rows = recognize(p -> {
            if (p.contains("audio interval")) return "{\"cues\":[]}";
            if (p.contains("First.")) return "{\"translations\":[\"第一句。\",\"\"]}";
            assertThat(p).contains("Second.", "Correction:");
            return "译文如下\n```json\n[\"第二句。\"]\n```";
        });
        assertThat(rows).extracting(SubtitleDocument.Segment::nativeText).containsExactly("第一句。","第二句。");
        assertThat(prompts).hasSize(3);
    }

    @Test void malformedCaptionsAndWrongTranslationCountRetainTimedOriginals() throws Exception {
        var rows = recognize(p -> {
            if (p.contains("audio interval")) return "{\"cues\":";
            if (p.contains("First.") && p.contains("Second.")) return "{\"translations\":[\"错位\"]}";
            return p.contains("Second.") ? "{\"translations\":[\"第二句\"]}" : "{\"translations\":[]}";
        });
        assertThat(rows).extracting(SubtitleDocument.Segment::learningText).containsExactly("First.","Second.");
        assertThat(rows).extracting(SubtitleDocument.Segment::nativeText).containsExactly("","第二句");
        assertThat(json.valueToTree(rows.getFirst().metadata()).path("agent").path("needsReview").asBoolean()).isTrue();
        assertThat(prompts).hasSize(10);
    }

    @Test void refusesToGuessAmbiguousAnswersOrRetryPermanentErrors() {
        var translator = new SubtitleTranslation(json,null,null,null,null);
        for (String response : List.of("[\"A\"][\"B\"]", "{\"lines\":[\"A\"],\"texts\":[\"B\"]}", "[\"A\"", "[null]"))
            assertThatThrownBy(() -> translator.parse(response,1)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> recognize(p -> { throw ApiException.badRequest("INVALID_KEY","credential error"); }))
                .isInstanceOf(ApiException.class).hasMessageContaining("credential error");
        assertThat(prompts).hasSize(1);
    }

    private List<SubtitleDocument.Segment> recognize(Function<String,String> answer) throws Exception {
        var whisper = new WhisperAsrAdapter(json,null,"","fixture","ffmpeg",10) {
            @Override boolean configured() { return true; }
            @Override List<RecognitionEngine.RawSegment> transcribe(Path file,long from,long to,String language,Runnable cancel,Long offset) {
                return List.of(new RecognitionEngine.RawSegment("0",12000,13000,"(singing in foreign language)","ASR",null),
                        new RecognitionEngine.RawSegment("1",14000,15000,"First.","ASR",null),
                        new RecognitionEngine.RawSegment("2",16000,17000,"Second.","ASR",null));
            }
        };
        var provider = new OpenAiClient(json,null) {
            @Override String structured(ProviderService.Connection config,String model,String prompt,List<ChatImage> images,
                                        UsageContext usage,Runnable cancel,boolean jsonMode) {
                prompts.add(prompt);
                assertThat(prompt).doesNotContain("singing in foreign language");
                return answer.apply(prompt);
            }
        };
        var engine = new AgentRecognitionEngine(json,whisper,null,null,provider,null);
        var snapshot = json.createObjectNode().put("whisperModel","fixture");
        snapshot.putObject("agent").put("audioOnly",true);
        var context = new RecognitionEngine.Context("3",Path.of("fixture"),0,36000,()->{},snapshot);
        var request = new RecognitionEngine.Request("zh","en",RecognitionEngine.Mode.ASR,null,null,null,0,36000L,null,Map.of());
        return engine.recognizeWindow(request,context,12000,24000,AgentRecognitionEngine.Profile.FAST,
                new ProviderService.Connection("https://example.test",null,10000,0),"test",true,1,3,stage->{});
    }
}
