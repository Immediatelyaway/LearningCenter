package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.ai.AgentRecognitionEngine.Evidence;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static io.lingua.workspace.ai.AgentRecognitionEngine.Profile.*;
import static org.assertj.core.api.Assertions.*;

class CaptionTimelineTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<Long> sampled = new ArrayList<>();
    private int listens, visual, text;
    private boolean subtitled;

    private final WhisperAsrAdapter speech = new WhisperAsrAdapter(json,null,"","base","ffmpeg",10) {
        @Override boolean configured() { return true; }
        @Override List<RecognitionEngine.RawSegment> transcribe(Path p,long start,long end,String lang,Runnable cancel,Long offset) {
            return List.of(new RecognitionEngine.RawSegment("a",start,end,"Come here. Sit down.","ASR",null));
        }
        @Override List<RecognitionEngine.RawSegment> verify(Path p,long start,long end,String lang,Runnable cancel,Long offset) {
            listens++;
            long mid = (start + end) / 2;
            return List.of(new RecognitionEngine.RawSegment("b",start,mid,"Come here.","ASR",null),
                    new RecognitionEngine.RawSegment("c",mid,end,"Sit down.","ASR",null));
        }
    };
    private final AgentFrames frames = new AgentFrames("ffmpeg") {
        @Override List<Frame> sample(Path p,List<Long> times,int width,Runnable cancel) {
            sampled.addAll(times);
            return times.stream().map(t -> new Frame(t,t.toString())).toList();
        }
    };
    private long at;
    private final OpenAiClient model = new OpenAiClient(json,null) {
        String merged() {
            return "{\"cues\":[{\"startMs\":" + at + ",\"endMs\":" + (at+4000)
                    + ",\"text\":\"Come here. Sit down.\",\"translation\":\"merged\",\"evidence\":[\"a1\"],\"uncertain\":false}]}";
        }
        @Override String vision(ProviderService.Connection config,String name,String prompt,List<VisionImage> images,
                                UsageContext usage,Runnable cancel,boolean jsonMode) {
            visual++;
            assertThat(prompt).contains("captions").doesNotContain("OCR");
            var labels = json.createObjectNode();
            for (var image : images) {
                long time = Long.parseLong(image.dataUrl()) - at;
                labels.put(image.label().split(" ")[0], !subtitled ? "" : time < 1800 ? "Come here." : "Sit down.");
            }
            return "{\"captions\":" + labels + "," + merged().substring(1);
        }
        @Override String structured(ProviderService.Connection config,String name,String prompt,List<ChatImage> images,
                                    UsageContext usage,Runnable cancel,boolean jsonMode) {
            assertThat(images).isEmpty();
            if (prompt.contains("Translate these")) return "{\"translations\":[\"过来。\",\"坐下。\"]}";
            text++;
            assertThat(prompt).contains("timed speech evidence only");
            return merged();
        }
    };

    private List<io.lingua.workspace.subtitle.SubtitleDocument.Segment> recognize(
            CaptionTimeline.Route route, long start, boolean translate) throws Exception {
        at = start;
        var engine = new AgentRecognitionEngine(json,speech,frames,model,null);
        var ctx = new RecognitionEngine.Context("1",Path.of("test.mp4"),start,start+4000,()->{},
                json.createObjectNode().put("whisperModel","base"));
        var request = new RecognitionEngine.Request("zh","en",RecognitionEngine.Mode.ASR_OCR,
                null,null,null,start,start+4000,null,Map.of());
        return engine.recognizeWindow(request,ctx,start,start+4000,BALANCED,
                new ProviderService.Connection("https://example.invalid",null,5000,0),"test",
                translate,1,1,s->{},route);
    }

    @Test void mergedUtteranceIsSplitAtObservedChangeAndRetranslatedAfterReview() throws Exception {
        subtitled = true;
        var lines = recognize(new CaptionTimeline.Route(json.createObjectNode()),5000,true);
        assertThat(visual).isEqualTo(2);
        assertThat(sampled).contains(7000L).allMatch(t -> t>=5000 && t<9000);
        assertThat(lines).extracting(r -> r.learningText()).containsExactly("Come here.", "Sit down.");
        assertThat(lines).extracting(r -> r.nativeText()).containsExactly("过来。","坐下。");
        assertThat(lines.getFirst().endMs()).isBetween(6500L,7000L).isEqualTo(lines.getLast().startMs());
        assertThat(lines).allMatch(r -> r.sources().containsAll(List.of("ASR","FRAME")));
    }

    @Test void noSubtitlesUsesAlternateListeningAndResumesProbingAfterCheckpoint() throws Exception {
        var route = new CaptionTimeline.Route(json.createObjectNode());
        recognize(route,0,false);
        assertThat(route.speechOnly(4000)).isFalse();
        recognize(route,4000,false);
        var resumed = new CaptionTimeline.Route(route.save(json.createObjectNode()));
        assertThat(resumed.speechOnly(8000)).isTrue();
        sampled.clear();
        var lines = recognize(resumed,8000,false);
        assertThat(sampled).isEmpty();
        assertThat(listens).isOne();
        assertThat(text).isOne();
        assertThat(lines).hasSize(2).allMatch(r -> r.sources().equals(List.of("ASR")));
        subtitled = true;
        assertThat(recognize(resumed,68000,false)).hasSize(2);
        assertThat(sampled).isNotEmpty();
        assertThat(resumed.speechOnly(72000)).isFalse();
    }

    @Test void emptyFramesCannotSupportInventedDialogueOrActivateSuppressionOnPartialReplies() throws Exception {
        var engine = new AgentRecognitionEngine(json,null,null,null,null);
        var evidence = Map.of("f1", new Evidence("f1","FRAME",500,501,""));
        assertThat(engine.parse("""
                {"captions":{"f1":""},"cues":[{"startMs":1,"endMs":900,"text":"ghost","evidence":["f1"]}]}
                """,evidence,0,1000,false)).isEmpty();
        var route = new CaptionTimeline.Route(json.createObjectNode());
        for (int i=0;i<4;i++) {
            var window = new CaptionTimeline();
            window.record(json.readTree("{\"cues\":[]}"),evidence);
            route.observe(window,1000,true);
        }
        assertThat(route.speechOnly(1500)).isFalse();
    }

    @Test void partialOrTranslatedCaptionsCannotReplaceSourceDialogue() throws Exception {
        var window = new CaptionTimeline();
        window.record(json.readTree("""
                {"captions":{"f1":"你好","f2":"再见"}}
                """),Map.of("f1", new Evidence("f1","FRAME",200,201,""),"f2",new Evidence("f2","FRAME",800,801,"")));
        var a = new Evidence("a1","ASR",0,1000,"Stay here.");
        var cue = new AgentRecognitionEngine.Cue(0,1000,a.text(),"","身份未明",List.of(a),false,"",List.of());
        assertThat(window.split(List.of(cue),List.of())).containsExactly(cue);
    }
}
