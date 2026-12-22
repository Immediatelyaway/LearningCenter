package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.DoubleNode;
import io.lingua.workspace.ai.RecognitionEngine.RawSegment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScreenCaptionsTest {
    private static RawSegment heard(long start,long end,String text) {
        return new RawSegment("audio"+start,start,end,text,"ASR",DoubleNode.valueOf(.84));
    }

    private static String line(int index,int x,int y,String text) {
        return "R\t"+index+"\t"+x+"\t"+y+"\t24\t"+text;
    }

    private static List<String> words(List<RawSegment> result) {
        return result.stream().map(RawSegment::text).toList();
    }

    @Test void readsWrappedRowsInSpatialOrderAtAnyHeightAndKeepsTheOffset() {
        for (int y:new int[]{50,460,900}) {
            var lines=new ArrayList<String>();
            for (int i=0;i<8;i++) {
                lines.add(line(i,810,y+42,"in the distance."));
                lines.add(line(i,810,y,i==2 ? "Sam: Look at tha lights" : "Sam: Look at the lights"));
                lines.add(line(i,100,350,"Unrelated video logo"));
            }
            var result=CaptionFusion.combine(List.of(heard(3000,5000,"Look at the lights in the distance.")),
                    lines,3000,5000,4);
            assertEquals(List.of("Look at the lights in the distance."),words(result));
            assertEquals("OCR",result.getFirst().source());
            assertEquals(3000,result.getFirst().startMs());
            assertEquals(5000,result.getFirst().endMs());
        }
    }

    @Test void ignoresUnrelatedOverlayEvenWithWordsSharedBySpeech() {
        var lines=new ArrayList<String>();
        for(int i=0;i<16;i++){
            lines.add(line(i,500,80,"Follow the northern road"));
            if(i>=3) lines.add(line(i,500,520,"We should take the road to the north."));
        }
        var result=CaptionFusion.combine(List.of(heard(0,4000,"We should take the road to the north.")),
                lines,0,4000,4);
        assertEquals(List.of("We should take the road to the north."),words(result));
        assertEquals(750,result.getFirst().startMs());
    }

    @Test void shiftingCaptionsAndAnInterveningKeyPromptDoNotCreateExtraDialogue() {
        var lines=new ArrayList<String>();
        var speech=List.of(heard(0,1600,"What happened?"),heard(1600,5000,"Take cover!"),
                heard(5000,7000,"This way."));
        for(int i=0;i<14;i++){
            var overlay=i>4 && i<8;
            lines.add(line(i,500,overlay?660:750,i<3?"What happened?":i<10?"Take cover!":"This way."));
            if (overlay) lines.add(line(i,490,750,"HOLD"));
        }
        var result=CaptionFusion.combine(speech,lines,0,7000,2);
        assertEquals(words(speech),words(result));
        assertTrue(result.stream().allMatch(r -> r.source().equals("OCR")));
    }

    @Test void realignsSeveralConsecutiveDelayedCaptionsWithoutDuplicatingTheSpeech() {
        var speech=List.of(heard(1000,2500,"Get ready."),heard(2500,4000,"Open the gate."),
                heard(4000,5500,"There we go!"),heard(17000,19000,"An uncaptioned line."));
        var lines=new ArrayList<String>();
        for (int i=0;i<18;i++) lines.add(line(28+i,270,280,speech.get(i/6).text()));
        var result=CaptionFusion.combine(speech,lines,0,19000,4);
        assertEquals(words(speech),words(result));
        assertEquals(7000,result.getFirst().startMs());
        assertEquals(11500,result.get(2).endMs());
        assertEquals(speech.getLast(),result.getLast());
    }

    @Test void uncaptionedSpeechAndStaticTitlesAreNotReplaced() {
        var speech=List.of(heard(0,6000,"We are alone in the forest."));
        var lines=new ArrayList<String>();
        for (int i=0;i<12;i++) lines.add(line(i,500,150,"Welcome to your weekly show."));
        assertEquals(speech,CaptionFusion.combine(speech,lines,0,6000,2));
        assertTrue(CaptionFusion.combine(List.of(),lines,0,6000,2).isEmpty());
        assertEquals("",SpeechText.dialogue("(suspenseful music)"));
        assertEquals("",SpeechText.dialogue("[Growling]"));
        assertEquals("I hear growling.",SpeechText.dialogue("I hear growling."));
    }

    @Test void canReadRepeatedChangingSentencesWhenAudioIsAbsent() {
        var captions=List.of("The journey begins.","The bus is here.","We can leave.");
        var lines=new ArrayList<String>();
        for (int i=0;i<24;i++) lines.add(line(i,440,170,captions.get(i/8)));
        assertEquals(captions,words(CaptionFusion.combine(List.of(),lines,0,6000,4)));
    }

    @Test void oneLineAppearingInBothDecodersIsEmittedOnlyOnce() {
        var lines=List.of(line(0,450,780,"Thank you."),line(1,450,780,"Thank you."),
                "0\t2\tThank you.\tThank you.");
        var result=CaptionFusion.combine(List.of(heard(0,1000,"Thank you.")),lines,0,1000,2);
        assertEquals(List.of("Thank you."),words(result));
    }
}