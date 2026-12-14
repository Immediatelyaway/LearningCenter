package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.*;
import static io.lingua.workspace.ai.AgentRecognitionEngine.Profile.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.ai.AgentRecognitionEngine.Evidence;
import io.lingua.workspace.common.ApiException;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentSamplingTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void cumulativeSpeechAnchorsAndEverySecondIncludeTheLastFraction() {
        var rows = List.of(new Evidence("a1","ASR",5010,6010,"First"),
                new Evidence("a2","ASR",7260,7300,"Short"));
        var mid = AgentSampling.plan(5000,7300,BALANCED,rows,List.of());
        assertThat(mid).containsExactly(5510L,7280L);
        var high = AgentSampling.plan(5000,7300,PRECISE,rows,List.of());
        assertThat(high).containsAll(mid).containsExactly(5130L,5510L,5889L,7266L,7280L,7293L);
        assertThat(AgentSampling.plan(5000,7300,ULTRA,rows,List.of()))
                .containsAll(high).contains(5500L,6500L,7150L).doesNotHaveDuplicates().isSorted();
        assertThat(AgentSampling.plan(5000,5001,ULTRA,List.of(),List.of())).containsExactly(5000L);
    }

    @Test void samplingNeverLeavesTheSelectionOrLosesDenseAnchors() {
        var random = new Random(44);
        for (int i=0;i<150;i++) {
            long from = 1_000_000 + random.nextInt(1000), to = from + 1 + random.nextInt(10000);
            List<Evidence> lines = new ArrayList<>();
            for (int j=0;j<38;j++) {
                long start = random.nextLong(from,to);
                lines.add(new Evidence("a"+j,"ASR",start,Math.min(to,start+random.nextInt(1,600)),"word"));
            }
            var all = AgentSampling.plan(from,to,ULTRA,lines,List.of());
            assertThat(all).isSorted().doesNotHaveDuplicates().allMatch(t -> t>=from && t<to);
            for (var line : lines) assertThat(all).contains((line.startMs()+line.endMs())/2);
            for (long at=from;at<to;at+=1000) {
                long start=at;
                assertThat(all).anyMatch(t -> t>=start && t<start+1000);
            }
        }
    }

    @Test void rejectsUnrelatedSpeechEvenWithAnExtraFrameIdAndPreservesMissingLines() {
        var engine = new AgentRecognitionEngine(json,null,null,null,null,null);
        var a = new Evidence("a1","ASR",100,810,"Hold on");
        var f = new Evidence("f1","FRAME",455,456,"");
        assertThat(engine.parse("""
                {"cues":[{"startMs":100,"endMs":810,"text":"Electric sheep","evidence":["f1","a1"]}]}
                """,Map.of("a1",a,"f1",f),0,1000,false)).isEmpty();
        var first = engine.withSpeechFallback(List.of(),List.of(a));
        assertThat(AgentRecognitionEngine.reconcile(first,List.of())).isEqualTo(first);
    }

    @Test void ultraRechecksWithWhisperResamplesAndRestoresOmittedSpeech() throws Exception {
        var calls = new ArrayList<String>();
        var whisper = new WhisperAsrAdapter(json,null,"","base","ffmpeg",10) {
            @Override boolean configured() { return true; }
            @Override List<RecognitionEngine.RawSegment> transcribe(Path p,long start,long end,String lang,Runnable cancel,Long offset) {
                calls.add("primary");
                return List.of(new RecognitionEngine.RawSegment("a",5000,7000,"Turn left","ASR",null),
                        new RecognitionEngine.RawSegment("b",7100,8000,"Go on","ASR",null));
            }
            @Override List<RecognitionEngine.RawSegment> verify(Path p,long start,long end,String lang,Runnable cancel,Long offset) {
                calls.add("verify");
                assertThat(start).isEqualTo(5000);
                return List.of(new RecognitionEngine.RawSegment("v",5000,7000,"Turn right","ASR",null));
            }
        };
        var samples = new ArrayList<Long>();
        var frames = new AgentFrames("ffmpeg") {
            @Override List<Frame> sample(Path p,List<Long> times,int width,Runnable cancel) {
                samples.addAll(times);
                return times.stream().map(t -> new Frame(t,"data:image/jpeg;base64,fixture")).toList();
            }
        };
        var provider = new OpenAiClient(json,null) {
            @Override String vision(ProviderService.Connection config,String model,String prompt,List<VisionImage> images,
                                    UsageContext usage,Runnable cancel,boolean jsonMode) {
                calls.add("vision");
                assertThat(prompt).contains("Turn right");
                assertThat(images.size()).isLessThanOrEqualTo(24);
                if (calls.size()==4) {
                    assertThat(prompt).contains("Recheck these speech IDs","a1");
                    return "{\"cues\":[]}";
                }
                return """
                    {"cues":[{"startMs":5000,"endMs":7000,"text":"Turn left.","evidence":["a1"],"uncertain":false}]}
                    """;
            }
        };
        var engine = new AgentRecognitionEngine(json,whisper,
                new TesseractSubtitleAdapter(false,"ffmpeg","tesseract"),frames,provider,null);
        var snapshot = json.createObjectNode().put("whisperModel","base").put("verificationWhisper","base");
        var ctx = new RecognitionEngine.Context("1",Path.of("test.mkv"),5000,8000,()->{},snapshot);
        var request = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR_OCR,
                null,null,null,5000,8000L,null,Map.of());
        var stages = new ArrayList<String>();
        var rows = engine.recognizeWindow(request,ctx,5000,8000,ULTRA,
                new ProviderService.Connection("https://example.org",null,5000,0),"fixture",false,1,1,stages::add);
        assertThat(calls).containsExactly("primary","verify","vision","vision");
        assertThat(stages).containsExactly("AGENT_EVIDENCE","AGENT_VERIFY","AGENT_RECOGNITION","AGENT_REVIEW");
        assertThat(samples).contains(5500L,6500L,7500L,6000L,5120L,6879L).doesNotHaveDuplicates();
        assertThat(samples.size()).isGreaterThan(9);
        assertThat(rows).extracting(r -> r.learningText()).containsExactly("Turn left.","Go on");
        assertThat(rows).allMatch(row -> json.valueToTree(row.metadata()).path("agent").path("needsReview").asBoolean());
    }

    @Test void aShortFragmentDoesNotReplaceAnEntireSentenceEvenWithFullTiming() {
        var engine = new AgentRecognitionEngine(json,null,null,null,null,null);
        var a = new Evidence("a1","ASR",100,3100,"Look at the mountains beyond the river.");
        var partial = engine.parse("""
                {"cues":[{"startMs":100,"endMs":3100,"text":"Look at the mountains","evidence":["a1"],"uncertain":false}]}
                """,Map.of("a1",a),0,3200,false);
        assertThat(partial).hasSize(1);
        var restored = engine.withSpeechFallback(partial,List.of(a));
        assertThat(restored).hasSize(1);
        assertThat(restored.get(0).text()).isEqualTo(a.text());
        assertThat(restored.get(0).uncertain()).isTrue();
    }

    @Test void reducesRejectedBatchesWithoutDroppingOrRepeatingTimestamps() throws Exception {
        var accepted = new ArrayList<String>();
        var rejected = new ArrayList<Integer>();
        var frames = new AgentFrames("ffmpeg") {
            @Override List<Frame> sample(Path p,List<Long> times,int width,Runnable cancel) {
                return times.stream().map(t -> new Frame(t,t.toString())).toList();
            }
        };
        var provider = new OpenAiClient(json,null) {
            @Override String vision(ProviderService.Connection config,String model,String prompt,List<VisionImage> images,
                                    UsageContext usage,Runnable cancel,boolean jsonMode) {
                if (images.size()>2) {
                    rejected.add(images.size());
                    throw new ProviderHttpClient.RemoteStatus(413);
                }
                images.forEach(image -> accepted.add(image.dataUrl()));
                return "{\"cues\":[]}";
            }
        };
        var engine = new AgentRecognitionEngine(json,null,
                new TesseractSubtitleAdapter(false,"ffmpeg","tesseract"),frames,provider,null);
        var ctx = new RecognitionEngine.Context("1",Path.of("video.mkv"),0,6000,()->{},json.createObjectNode());
        var request = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR_OCR,
                null,null,null,0,6000L,null,Map.of());
        engine.recognizeWindow(request,ctx,0,6000,BALANCED,
                new ProviderService.Connection("https://example.org",null,5000,0),"fixture",false,1,1,s->{});
        assertThat(rejected).containsExactly(6,3);
        assertThat(accepted).containsExactly("500","1500","2500","3500","4500","5500");
    }

    @Test void invalidProfileFailsBeforeExtraction() {
        assertThatThrownBy(() -> AgentRecognitionEngine.profile("NONE")).isInstanceOf(ApiException.class);
    }
}
