package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.DoubleNode;
import io.lingua.workspace.ai.RecognitionEngine.RawSegment;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CaptionFusionTest {
    private static RawSegment spoken(long start,long end,String text,double mean) {
        return new RawSegment("speech-"+start,start,end,text,"ASR",DoubleNode.valueOf(mean));
    }

    @Test void splitsOneSpeechObservationAndMergesRepeatedFramesAtAbsoluteTimes() {
        var audio=List.of(spoken(9000,14000,"Are you ready? Get started.",.8));
        var result=CaptionFusion.combine(audio,List.of("0\t4\tAre you ready?", "4\t9\tAre you ready?",
                "10\t20\tGet started."),9000,14000,4);
        assertEquals(List.of("Are you ready?","Get started."),result.stream().map(RawSegment::text).toList());
        assertEquals(9000,result.getFirst().startMs());
        assertEquals(11500,result.getLast().startMs());
        assertEquals(14000,result.getLast().endMs());
    }

    @Test void mergesSpeechFragmentsWithoutLosingUncaptionedDialogue() {
        var audio=List.of(spoken(0,1200,"It was",.6), spoken(1200,3000,"a lovely day.",.8),
                spoken(5000,6000,"Hello",.6));
        var result=CaptionFusion.combine(audio,List.of("0\t12\tIt was a lovely day."),0,6000,4);
        assertEquals(2,result.size());
        assertEquals("It was a lovely day.",result.getFirst().text());
        assertEquals(audio.getLast(),result.getLast());
    }

    @Test void skipsStrayReadingsAndPreservesConfidentSpeechAgainstUnrelatedText() {
        var audio=List.of(spoken(0,3000,"Please close the window.",.9));
        var labels=List.of("0\t12\tPress here to load\tPress here to load",
                "12\t13\tVery short", "14\t18\tSingle reading", "-2\t10\tBad offset", "5\t600\tPast end");
        assertEquals(audio,CaptionFusion.combine(audio,labels,0,7000,4));
        assertSame(audio,CaptionFusion.combine(audio,List.of(),0,7000,4));
    }

    @Test void requiresConsistentVisualReadingsToRescueAWeakDecode() {
        var audio=List.of(spoken(0,3000,"Can't be sure",.24));
        String text="Bright and early.";
        assertEquals(audio,CaptionFusion.combine(audio,List.of("0\t12\t"+text),0,3000,4));
        var result=CaptionFusion.combine(audio,List.of("0\t12\t"+text+"\t"+text),0,3000,4);
        assertEquals(text,result.getFirst().text());
        assertFalse(result.getFirst().evidence().asBoolean());
    }

    @Test void preventsShortOrFinalWindowsFromReplayingAndRemovesOnlySoundLabels() {
        assertTrue(RecognitionTaskHandler.carryTail(0,18000,24000,15750,18000));
        assertFalse(RecognitionTaskHandler.carryTail(0,18000,18000,15750,18000));
        assertFalse(RecognitionTaskHandler.carryTail(0,18000,24000,250,18000));
        assertEquals("",SpeechText.dialogue("(gunfire crackling)"));
        assertEquals("I can hear thunder rumbling.",SpeechText.dialogue("[thunder rumbling] I can hear thunder rumbling."));
    }
}