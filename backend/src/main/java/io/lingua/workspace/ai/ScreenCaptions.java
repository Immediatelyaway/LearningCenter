package io.lingua.workspace.ai;

import io.lingua.workspace.ai.RecognitionEngine.RawSegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static io.lingua.workspace.ai.AgentRecognitionEngine.comparable;
import static io.lingua.workspace.ai.CaptionFusion.similarity;

/** Reconstruct changing lines of dialogue from whole-frame OCR, without a fixed subtitle region. */
final class ScreenCaptions {
    private ScreenCaptions() {}

    private static final Pattern SPEAKER = Pattern.compile("^(?:[A-Z][a-zA-Z.'-]* ){0,2}[A-Z][a-zA-Z.'-]*:\\s+");
    private static final Pattern ENGLISH = Pattern.compile("[\\x20-\\x7E‘’“”…–—]+");

    private record Sample(int frame, int x, int y, int height, String text) {}
    record Cue(long start, long end, String text, boolean stable, boolean corroborated) {}

    private static Sample parse(String line, long frames) {
        String[] fields = line.split("\t",6);
        if (fields.length!=6) return null;
        int frame=Integer.parseInt(fields[1]), x=Integer.parseInt(fields[2]), y=Integer.parseInt(fields[3]);
        int height=Integer.parseInt(fields[4]);
        if (frame<0 || frame>=frames || x<0 || x>1000 || y<0 || y>1000 || height<1 || height>200) return null;
        String text=SpeechText.dialogue(fields[5].replace("•••","...").replace('•','\''));
        if (text.length()>220 || !ENGLISH.matcher(text).matches() || text.endsWith(":")) return null;
        text=SPEAKER.matcher(text).replaceFirst("").strip();
        if (!text.matches(".*[A-Za-z]{2}.*") || text.matches(".*[a-zA-Z][0-9][a-zA-Z].*")) return null;
        return new Sample(frame,x,y,height,text);
    }

    // A track is one line, not a whole frame. A second speaker can enter while
    // the first line is still visible, and a wrapped line can disappear early.
    private static final class Track {
        final Sample first;
        final Map<String,Integer> votes=new HashMap<>();
        int last, count;
        boolean moved;
        String text;
        boolean anchored, aligned;

        Track(Sample sample) {
            first=sample;
            text=sample.text;
            add(sample);
        }

        void add(Sample sample) {
            int n=votes.merge(sample.text,1,Integer::sum);
            if (n>votes.get(text) || n==votes.get(text) && sample.text.length()>text.length()) text=sample.text;
            if (Math.abs(first.y-sample.y)>first.height) moved=true;
            last=sample.frame;
            count++;
        }

        boolean sameBand(Sample s) {
            return Math.abs(first.x-s.x)<=100 && Math.abs(first.y-s.y)<=Math.max(12,first.height*2/3)
                    && Math.max(first.height,s.height)<=2*Math.min(first.height,s.height);
        }

        boolean stable() {
            if (votes.get(text)>=2) return true;
            String key=comparable(text);
            return votes.keySet().stream().filter(s -> comparable(s).equals(key)).limit(2).count()>=2;
        }

        boolean sentence() {
            return stable() && text.matches(".*[a-z]{2,}.* [a-zA-Z].*[.!?…]$");
        }

        boolean matchesAudio(List<RawSegment> speech,long start,long end) {
            String heard=speech.stream().filter(r -> r.startMs()<end+900 && start-900<r.endMs())
                    .map(RawSegment::text).collect(Collectors.joining(" "));
            String key=comparable(text), audio=comparable(heard);
            if (key.length()<4) return (" "+heard.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z]+"," ")+" ")
                    .contains(" "+key+" ");
            if (audio.contains(key) || similarity(text,heard)>=.54) return true;
            // Check for an ordered match inside a longer speech segment. A menu
            // sharing a noun with the dialogue must not win by word count alone.
            if (key.length()>=8 && audio.length()>key.length()) {
                int span=key.length();
                for (int i=0; i+span<=audio.length() && i<600; i+=Math.max(1,span/8)) {
                    if (similarity(key,audio.substring(i,i+span))>=.74) return true;
                }
            }
            return false;
        }
    }

    static List<Cue> find(List<String> lines,List<RawSegment> speech,long from,long to,int fps) {
        var active=new ArrayList<Track>();
        var all=new ArrayList<Track>();
        for (var line:lines) {
            if (!line.startsWith("R\t")) continue;
            Sample sample=parse(line,((to-from)*fps+999)/1000);
            if (sample==null) continue;
            // Some players move an entire line out of the way of an overlay.
            active.removeIf(t -> sample.frame-t.last>(t.moved ? 2*fps : 1+fps/2));
            var match=active.stream().filter(t -> t.last<sample.frame && (
                    t.sameBand(sample) && similarity(t.text,sample.text)>=.80
                    || t.text.equals(sample.text) && Math.abs(t.first.x-sample.x)<=90
                    && Math.abs(t.first.y-sample.y)<=5*t.first.height)).findFirst();
            if (match.isPresent()) match.get().add(sample);
            else {
                Track t=new Track(sample);
                all.add(t);
                active.add(t);
            }
        }
        all.removeIf(t -> t.count<2 || t.last-t.first.frame+1>18*fps || t.count*2<t.last-t.first.frame+1);
        for (Track t:all) {
            long start=from+t.first.frame*1000L/fps, end=Math.min(to,from+(t.last+1)*1000L/fps);
            t.anchored=t.matchesAudio(speech,start,end);
            String key=comparable(t.text);
            t.aligned=t.stable() && speech.stream().anyMatch(r -> r.startMs()<end+12000
                    && start<r.endMs()+12000 && (similarity(t.text,r.text())>=.72
                    || key.length()>=7 && comparable(r.text()).contains(key)));
        }

        var result=new ArrayList<Cue>();
        Track previous=null;
        for (Track t:all) {
            long start=from+t.first.frame*1000L/fps, end=Math.min(to,from+(t.last+1)*1000L/fps);
            // An isolated overlay, title or player notification is not evidence of speech.
            // Learn a location from changing, speech-matched captions in this window.
            long peers=all.stream().filter(p -> p!=t && (p.anchored || p.aligned) && p.sameBand(t.first)
                    && Math.abs(p.first.frame-t.first.frame)<=fps*60 && !p.text.equals(t.text)).limit(2).count();
            boolean trusted=t.stable() && peers>=2;
            if (!t.anchored && !t.text.matches(".*[a-z.!?…].*")) continue;
            boolean wrapped=all.stream().anyMatch(p -> p!=t && p.anchored && adjacent(p,t,fps));
            // Without audio, require a sequence of distinct sentence-like lines
            // in one location. Static watermarks and isolated menus are excluded.
            boolean silent=speech.isEmpty() && t.sentence() && all.stream().filter(p -> p!=t && p.sentence()
                    && p.sameBand(t.first) && Math.abs(p.first.frame-t.first.frame)<fps*30)
                    .map(p -> comparable(p.text)).filter(s -> !s.equals(comparable(t.text))).distinct().limit(2).count()==2;
            if (!t.anchored && !(trusted || wrapped && t.stable() || silent || t.aligned && peers>0)) continue;
            Cue cue=new Cue(start,end,t.text,t.stable(),trusted);
            if (!result.isEmpty()) {
                Cue prev=result.getLast();
                if (prev.end>start) {
                    long overlap=Math.min(end,prev.end)-start;
                    long shorter=Math.min(prev.end-prev.start,end-start);
                    if (overlap*2>=shorter && adjacent(previous,t,fps)) {
                        String joined=previous.first.y>t.first.y ? t.text+" "+prev.text : prev.text+" "+t.text;
                        result.set(result.size()-1,new Cue(prev.start,Math.max(end,prev.end),joined,
                                prev.stable && t.stable(),prev.corroborated || trusted));
                        continue;
                    }
                    if (prev.start==start || prev.end>=end) {
                        if (!t.anchored || previous.anchored || previous.sameBand(t.first) || start-prev.start<500) continue;
                    }
                    result.set(result.size()-1,new Cue(prev.start,start,prev.text,prev.stable,prev.corroborated));
                }
            }
            result.add(cue);
            previous=t;
        }
        return result;
    }

    private static boolean adjacent(Track a,Track b,int fps) {
        int gap=Math.abs(a.first.y-b.first.y);
        return Math.abs(a.first.frame-b.first.frame)<=fps/2 && Math.abs(a.last-b.last)<=fps
                && gap>=Math.min(a.first.height,b.first.height) && gap<=3*Math.max(a.first.height,b.first.height)
                && Math.abs(a.first.x-b.first.x)<=140;
    }
}
