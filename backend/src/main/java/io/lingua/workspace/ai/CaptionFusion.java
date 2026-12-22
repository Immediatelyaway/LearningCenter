package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.BooleanNode;
import io.lingua.workspace.ai.RecognitionEngine.RawSegment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static io.lingua.workspace.ai.AgentRecognitionEngine.comparable;

/** Match one stable on-screen turn to zero or more nearby speech fragments. */
final class CaptionFusion {
    private CaptionFusion() {}

    private record Turn(long start, long end, List<String> readings, List<RawSegment> audio) {
        String text() { return readings.getFirst(); }
    }

    private static List<Turn> parse(List<String> lines, long from, long to, int fps) {
        var turns = new ArrayList<Turn>();
        for (var line : lines) {
            String[] fields = line.split("\t");
            if (fields.length < 3 || fields.length > 5) continue;
            int first = Integer.parseInt(fields[0]), after = Integer.parseInt(fields[1]);
            if (first < 0 || after > (to-from)*fps/1000+1 || after-first < 2) continue;
            long start = from + first*1000L/fps, end = Math.min(to, from + after*1000L/fps);
            if (end-start < 250 || end-start > 18_000) continue;
            var readings = new ArrayList<String>();
            for (int i=2; i<fields.length; i++) {
                String text = SpeechText.dialogue(fields[i]);
                if (text.length()>400 || !text.matches("[\\x20-\\x7E‘’“”…–—]+") || !text.matches(".*[a-zA-Z]{2}.*")) continue;
                readings.add(text);
            }
            if (readings.isEmpty()) continue;
            // Brief occlusions, fading and camera motion can split the same printed turn.
            if (!turns.isEmpty()) {
                var last = turns.getLast();
                if (start<last.end) continue;
                if (start-last.end<=750 && end-last.start<=18_000
                        && similarity(last.text(),readings.getFirst())>=.91) {
                    turns.removeLast();
                    start = last.start;
                    readings.addAll(0,last.readings);
                }
            }
            turns.add(new Turn(start, end, readings, new ArrayList<>()));
        }
        return turns;
    }

    static List<RawSegment> combine(List<RawSegment> speech,List<String> lines,long from,long to,int fps) {
        var turns = parse(lines,from,to,fps);
        if (turns.isEmpty()) return speech;
        var output = new ArrayList<RawSegment>();
        // A single decode can span several caption changes, and one printed turn can span
        // several utterances. Connect substantial overlaps before replacing either side.
        var groups = new java.util.LinkedHashMap<RawSegment,List<Turn>>();
        for (var row : speech) {
            var group = new ArrayList<Turn>();
            for (var turn : turns) {
                long overlap=Math.min(row.endMs(),turn.end)-Math.max(row.startMs(),turn.start);
                long shorter=Math.min(row.endMs()-row.startMs(),turn.end-turn.start);
                if (overlap*3 < shorter || overlap<120) continue;
                group.add(turn);
                turn.audio.add(row);
            }
            if (group.isEmpty()) output.add(row);
            else groups.put(row,group);
        }
        var visited = new java.util.HashSet<Turn>();
        for (var turn : turns) {
            if (!visited.add(turn)) continue;
            var connected = new ArrayList<Turn>();
            var utterances = new java.util.LinkedHashSet<RawSegment>();
            connected.add(turn);
            for (int i=0; i<connected.size(); i++) {
                for (var row : connected.get(i).audio) {
                    if (!utterances.add(row)) continue;
                    for (var neighbor : groups.get(row)) if (visited.add(neighbor)) connected.add(neighbor);
                }
            }
            String heard=utterances.stream().map(RawSegment::text).collect(Collectors.joining(" "));
            String seen=connected.stream().map(Turn::text).collect(Collectors.joining(" "));
            boolean printedOnly=utterances.isEmpty();
            // A very weak decode may be wholly wrong. Require repeated visual agreement,
            // aligned boundaries and an untruncated, multi-word caption before overruling it.
            if (printedOnly) {
                String key=comparable(seen);
                boolean stable=turn.readings.stream().filter(t -> comparable(t).equals(key)).count()>=2;
                if (!stable || key.length()<5 || turn.end-turn.start<750
                        || speech.stream().anyMatch(r -> r.startMs()<turn.end && r.endMs()>turn.start)) continue;
            } else if (similarity(seen,heard)<.37 || comparable(seen).length()*3<comparable(heard).length()*2) {
                var only=utterances.iterator().next();
                String key=comparable(seen);
                boolean weak = utterances.size()==1 && connected.size()==1 && key.length()>=12
                        && seen.split(" ").length>=3 && only.evidence()!=null && only.evidence().isNumber()
                        && only.evidence().asDouble()<.45 && Math.abs(turn.start-only.startMs())<=650
                        && Math.abs(turn.end-only.endMs())<=650 && key.length()*3>=comparable(heard).length()*2
                        && turn.readings.stream().filter(t -> comparable(t).equals(key)).count()>=2;
                if (!weak) {
                    output.addAll(utterances);
                    continue;
                }
                printedOnly=true;
            }
            for (var part : connected) {
                String cue=printedOnly ? part.text() : select(part);
                output.add(new RawSegment("caption-"+part.start,part.start,part.end,cue,"OCR",
                        BooleanNode.valueOf(!printedOnly)));
            }
        }
        output.sort(Comparator.comparingLong(RawSegment::startMs));
        return output;
    }

    private static String select(Turn turn) {
        String heard=turn.audio.stream().map(RawSegment::text).collect(Collectors.joining(" "));
        String choice=turn.text();
        double highest=-1;
        for (String candidate : turn.readings) {
            double score=similarity(heard,candidate)+turn.readings.stream()
                    .mapToDouble(other -> similarity(candidate,other)).average().orElse(0);
            if (score>highest) { highest=score; choice=candidate; }
        }
        return repair(choice,heard);
    }

    private static String repair(String text, String heard) {
        // A vertical mark read as lower-case L after a dropped final g is usually an apostrophe.
        text=text.replaceAll("\\b([A-Za-z]{2,}in)l\\b","$1'");
        String[] words=text.split(" ");
        var confirmed = List.of(heard.toLowerCase(Locale.ROOT).replaceAll("[^a-z']+"," ").split(" "));
        for (int i=0;i<words.length;i++) {
            String word=words[i].replaceAll("[^a-zA-Z']","");
            String lower=word.toLowerCase(Locale.ROOT);
            if (word.length()<2) continue;
            // Require a matching neighbour before changing a lookalike or restoring a missing "I".
            String next = i+1<words.length ? comparable(words[i+1]) : "";
            String prev = i>0 ? comparable(words[i-1]) : "";
            for (int j=0; j+1<confirmed.size() && next.length()>1; j++) {
                String spoken=confirmed.get(j);
                if (spoken.equals(lower) && j>0 && !prev.isEmpty() && comparable(confirmed.get(j-1)).equals(prev)
                        && j+2<confirmed.size() && confirmed.get(j+1).equals("i")
                        && comparable(confirmed.get(j+2)).equals(next)) {
                    words[i]+=" I";
                    break;
                }
                if (spoken.length()<2 || !comparable(confirmed.get(j+1)).equals(next)) continue;
                boolean lookalike = lower.replace('l','i').equals(spoken.replace('l','i'))
                        || (j>0 && !prev.isEmpty() && comparable(confirmed.get(j-1)).equals(prev)
                            && lower.replace('t','f').equals(spoken.replace('t','f')));
                boolean punctuation = lower.equals(spoken+"r") && heard.toLowerCase(Locale.ROOT).contains(spoken+",");
                if (!confirmed.contains(lower) && (lookalike || punctuation)) {
                    String token=Character.isUpperCase(word.charAt(0))
                            ? Character.toUpperCase(spoken.charAt(0))+spoken.substring(1) : spoken;
                    words[i]=words[i].replace(word,token+(punctuation ? "," : ""));
                    break;
                }
            }
            if (confirmed.contains(lower)) {
                if(word.matches("[A-Z]+[a-z]+[A-Z]+[a-z]*|[A-Z]{2,}[a-z]+"))words[i]=words[i].replace(word,lower);
                continue;
            }
            String corrected = lower.replaceFirst("^i[l1]+(d|m|ve)$","i'$1")
                    .replaceFirst("^l(d|m)$","i'$1");
            if (lower.endsWith("ini") && confirmed.contains(lower.substring(0,lower.length()-1)+"g")) {
                words[i]=words[i].replace(word,word.substring(0,word.length()-1)+"'");
                continue;
            }
            if (!corrected.equals(lower) && confirmed.contains(corrected)) {
                if (corrected.startsWith("i'")) corrected="I"+corrected.substring(1);
                words[i]=words[i].replace(word,corrected);
            }
        }
        return String.join(" ",words);
    }

    // Normalized edit similarity. Bound both dimensions for arbitrary provider responses.
    static double similarity(String a,String b) {
        String left=comparable(a), right=comparable(b);
        int n=left.length(), m=right.length();
        if (n==0 || m==0 || n>600 || m>600) return 0;
        if (left.equals(right) || left.contains(right) || right.contains(left)) return (double)Math.min(n,m)/Math.max(n,m);
        int[] cost=new int[m+1];
        for(int j=0;j<=m;j++)cost[j]=j;
        for(int i=1;i<=n;i++) {
            int diagonal=cost[0];
            cost[0]=i;
            for(int j=1;j<=m;j++) {
                int old=cost[j];
                cost[j]=Math.min(1+Math.min(cost[j-1],old),diagonal+(left.charAt(i-1)==right.charAt(j-1)?0:1));
                diagonal=old;
            }
        }
        return 1.0-(double)cost[m]/Math.max(n,m);
    }
}