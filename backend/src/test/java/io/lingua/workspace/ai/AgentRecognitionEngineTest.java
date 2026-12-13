package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentRecognitionEngineTest {
    private final ObjectMapper json = new ObjectMapper();
    private final TesseractSubtitleAdapter noOcr = new TesseractSubtitleAdapter(false, "ffmpeg", "tesseract");

    @Test
    void rejectsOutsideAndUnsupportedCuesAndKeepsAnUntouchedSpeechCandidateForReview() {
        var engine = new AgentRecognitionEngine(json, null, noOcr, null, null, null);
        var speech = new AgentRecognitionEngine.Evidence("a1", "ASR", 1500, 3000, "Stay here.");
        var other = new AgentRecognitionEngine.Evidence("a2", "ASR", 3500, 4400, "Wait for me.");
        var read = engine.parse("""
                {
                  "cues":[
                    {"startMs":1500,"endMs":3000,"text":"Stay here!","speaker":"Captain",
                     "evidence":["a1"],"uncertain":false,
                     "terms":[{"term":"Stay here","explanation":"Ask someone to remain"},
                              {"term":"Wander","explanation":"This term was never said"}]},
                    {"startMs":1550,"endMs":3000,"text":"Electric sheep are expensive","evidence":["a1"]},
                    {"startMs":5000,"endMs":6500,"text":"Return to the bridge","evidence":["a2"]},
                    {"startMs":0,"endMs":1000,"text":"Out of range","evidence":["a99"]}
                  ]
                }
                """, Map.of("a1", speech, "a2", other), 1000, 5000, false);
        assertThat(read).singleElement().satisfies(cue -> {
            assertThat(cue.text()).isEqualTo("Stay here!");
            assertThat(cue.speaker()).isEqualTo("身份未明");
            assertThat(cue.terms()).extracting(AgentRecognitionEngine.Term::term).containsExactly("Stay here");
        });
        assertThat(engine.withSpeechFallback(read, List.of(speech, other)))
                .satisfiesExactly(cue -> assertThat(cue.uncertain()).isFalse(), cue -> {
                    assertThat(cue.text()).isEqualTo("Wait for me.");
                    assertThat(cue.uncertain()).isTrue();
                });
        assertThatThrownBy(() -> engine.parse("not subtitles", Map.of(), 0, 6000, false))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("AGENT_RESPONSE_INVALID"));
    }

    @Test
    void preciseRechecksAVisualCandidateUsingNewFramesAndAccountsForBothStages() throws Exception {
        var calls = new ArrayList<OpenAiClient.UsageContext>();
        var frames = new AgentFrames("ffmpeg") {
            @Override
            List<Frame> sample(Path media, List<Long> times, int width, Runnable checkCancelled) {
                return times.stream().map(time -> new Frame(time, "data:image/jpeg;base64,aW1hZ2U=")).toList();
            }
        };
        var provider = new OpenAiClient(json, null) {
            @Override
            String vision(ProviderService.Connection config, String model, String prompt, List<VisionImage> images,
                          UsageContext usage, Runnable checkCancelled, boolean jsonMode) {
                assertThat(jsonMode).isTrue();
                calls.add(usage);
                if (calls.size() == 1) {
                    assertThat(images).hasSize(8);
                    return "{\"cues\":";
                }
                if (calls.size() == 2) {
                    assertThat(images).hasSize(8);
                    assertThat(prompt).contains("Correction:");
                    return """
                           {"cues":[{"startMs":600,"endMs":1100,"text":"Too close.","translation":"好险。",
                                     "speaker":"身份未明","evidence":["f1"],"uncertain":true}]}
                           """;
                }
                assertThat(images).hasSize(9);
                return """
                       {"cues":[{"startMs":600,"endMs":1100,"text":"[GRUNT] [GUNSHOTS] Too close.","translation":"",
                                 "speaker":"身份未明","evidence":["f1","f9"],"uncertain":false,
                                 "terms":[{"term":"Too close","explanation":"表示险些出事。"}]},
                                {"startMs":600,"endMs":1100,"text":"[GUNSHOTS]","evidence":["f1"]}]}
                       """;
            }

            @Override
            String structured(ProviderService.Connection config, String model, String prompt, List<ChatImage> images,
                              UsageContext usage, Runnable checkCancelled, boolean jsonMode) {
                assertThat(model).isEqualTo("vision-model");
                assertThat(prompt).contains("Too close.").doesNotContain("GRUNT");
                assertThat(jsonMode).isTrue();
                calls.add(usage);
                return "{\"translations\":[\"（枪声）好险。\"]}";
            }
        };
        var engine = new AgentRecognitionEngine(json, null, noOcr, frames, provider, null);
        var connection = new ProviderService.Connection("https://example.com/v1", null, 5000, 0);
        var snapshot = json.createObjectNode();
        snapshot.putObject("AGENT").put("providerId", 42).put("providerName", "Fixture");
        var context = new RecognitionEngine.Context("9", Path.of("fixture.mp4"), 0, 12000, () -> {}, snapshot);
        var request = new RecognitionEngine.Request("zh-CN", "en", RecognitionEngine.Mode.ASR_OCR,
                null, null, null, 0, 12000L, null, Map.of());
        var stages = new ArrayList<String>();
        var rows = engine.recognizeWindow(request, context, 0, 12000, AgentRecognitionEngine.Profile.PRECISE,
                connection, "vision-model", true, 3, 9, stages::add);
        assertThat(stages).containsExactly("AGENT_EVIDENCE", "AGENT_RECOGNITION", "AGENT_REVIEW", "TRANSLATION");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.learningText()).isEqualTo("Too close.");
            assertThat(row.nativeText()).isEqualTo("好险。");
            assertThat(row.sources()).containsExactly("OCR");
            assertThat(row.evidenceRefs()).extracting(item -> item.path("atMs").asLong()).containsExactly(750L, 975L);
            var notes = json.valueToTree(row.metadata()).path("agent");
            assertThat(notes.path("needsReview").asBoolean()).isFalse();
            assertThat(notes.path("secondPass").asBoolean()).isTrue();
            assertThat(notes.path("terms").path(0).path("explanation").asText()).isEqualTo("表示险些出事。");
        });
        assertThat(calls).containsExactly(
                new OpenAiClient.UsageContext(3, 9L, 42L, "Fixture", "AGENT_RECOGNITION"),
                new OpenAiClient.UsageContext(3, 9L, 42L, "Fixture", "AGENT_RECOGNITION"),
                new OpenAiClient.UsageContext(3, 9L, 42L, "Fixture", "AGENT_REVIEW"),
                new OpenAiClient.UsageContext(3, 9L, 42L, "Fixture", "AGENT_TRANSLATION"));
    }
    @Test
    void localAudioKeepsOriginalOffsetAcrossSpeechWindowsAndSkipsSilentWindows() throws Exception {
        var snapshot = json.createObjectNode().put("whisperModel","fixture");
        snapshot.putObject("agent").put("audioOnly",true).put("excerptOffsetMs",87000);
        var whisper = new WhisperAsrAdapter(json,null,"","fixture","ffmpeg",10) {
            @Override boolean configured() { return true; }
            @Override List<RecognitionEngine.RawSegment> transcribe(Path file,long from,long to,String language,Runnable cancel,Long offset) {
                assertThat(offset).isEqualTo(87000L);
                assertThat(from).isEqualTo(132000L);
                return List.of();
            }
        };
        var engine = new AgentRecognitionEngine(json,whisper,null,null,null,null);
        var context = new RecognitionEngine.Context("10",Path.of("excerpt.m4a"),87000,177000,()->{},snapshot);
        var request = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR,null,null,null,87000,177000L,null,Map.of());
        var profile = AgentRecognitionEngine.Profile.BALANCED;
        var stages = new ArrayList<String>();
        assertThat(engine.recognizeWindow(request,context,87000+profile.windowMs(true),177000,profile,
                null,"text-only",false,1,10,stages::add)).isEmpty();
        assertThat(stages).containsExactly("AGENT_EVIDENCE");
    }

    @Test
    void audioUsesSpeechWithoutOcrOrFrameExtractionEvenInPreciseMode() throws Exception {
        var whisper = new WhisperAsrAdapter(json, null, "", "fixture-whisper", "ffmpeg", 10) {
            @Override boolean configured() { return true; }

            @Override
            List<RecognitionEngine.RawSegment> transcribe(Path media, long from, long to, String language, Runnable cancel, Long offset) {
                assertThat(offset).isNull();
                return List.of(new RecognitionEngine.RawSegment("1", 1000, 2500, "Listen carefully.", "ASR", null));
            }
        };
        var provider = new OpenAiClient(json, null) {
            @Override
            String structured(ProviderService.Connection config, String model, String prompt, List<ChatImage> images,
                              UsageContext usage, Runnable cancel, boolean jsonMode) {
                assertThat(images).isEmpty();
                assertThat(jsonMode).isTrue();
                assertThat(prompt).contains("audio interval", "Listen carefully.");
                return """
                    {"cues":[{"startMs":1000,"endMs":2500,"text":"Listen carefully.","translation":"请仔细听。",
                              "evidence":["a1"],"uncertain":false}]}
                    """;
            }
        };
        var snapshot = json.createObjectNode().put("whisperModel", "fixture-whisper");
        snapshot.putObject("agent").put("audioOnly", true);
        snapshot.putObject("AGENT").put("providerId", 42).put("providerName", "Fixture");
        // Both visual adapters are absent, so this also detects any accidental visual work.
        var engine = new AgentRecognitionEngine(json, whisper, null, null, provider, null);
        var connection = new ProviderService.Connection("https://example.com/v1", null, 5000, 0);
        var context = new RecognitionEngine.Context("9", Path.of("fixture.mp3"), 0, 5000, () -> {}, snapshot);
        var request = new RecognitionEngine.Request("zh-CN", "en", RecognitionEngine.Mode.ASR,
                null, null, null, 0, 5000L, null, Map.of());
        var stages = new ArrayList<String>();
        var rows = engine.recognizeWindow(request, context, 0, 5000, AgentRecognitionEngine.Profile.PRECISE,
                connection, "speech-editor", true, 3, 9, stages::add);
        assertThat(stages).containsExactly("AGENT_EVIDENCE", "AGENT_RECOGNITION");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.learningText()).isEqualTo("Listen carefully.");
            assertThat(row.nativeText()).isEqualTo("请仔细听。");
            assertThat(row.sources()).containsExactly("ASR");
        });
    }

}
