package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.ai.AgentRecognitionEngine.Cue;
import io.lingua.workspace.ai.AgentRecognitionEngine.Evidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static io.lingua.workspace.ai.AgentRecognitionEngine.comparable;

/** One decision per committed window. Never share film state between tasks or regard a failed call as a negative. */
final class CaptionTimeline {
    static final class Route {
        private int misses;
        private long probeAt;

        Route(JsonNode checkpoint) {
            misses = checkpoint.path("uncaptionedWindows").asInt();
            probeAt = checkpoint.path("probeAtMs").asLong();
        }

        boolean speechOnly(long from) { return from < probeAt; }

        void observe(CaptionTimeline window, long end, boolean hasSpeech) {
            if (!window.runs().isEmpty()) {
                misses = 0;
                probeAt = 0;
            } else if (hasSpeech) {
                if (!window.complete || window.frames.isEmpty()) misses = 0;
                else if (++misses >= 2) probeAt = end + 12_000;
            }
        }

        ObjectNode save(ObjectNode target) {
            return target.put("uncaptionedWindows", misses).put("probeAtMs", probeAt);
        }
    }

    // Labels refer to the frame IDs of a single model call. Only absolute times survive batching.
    private final TreeMap<Long, String> frames = new TreeMap<>();
    private boolean complete = true;

    void record(JsonNode response, Map<String, Evidence> evidence) {
        var labels = response.path("captions");
        for (var item : evidence.values()) {
            if (!item.kind().equals("FRAME")) continue;
            var label = labels.path(item.id());
            if (!label.isTextual() || label.textValue().length() > 500) {
                if (!frames.containsKey(item.startMs())) complete = false;
                continue;
            }
            String text = SpeechText.dialogue(label.textValue());
            if (comparable(text).isEmpty()) text = "";
            // A review that omits a previously observed line must not erase the first observation.
            if (text.isEmpty()) frames.putIfAbsent(item.startMs(), "");
            else frames.put(item.startMs(), text);
        }
    }

    void incomplete() { complete = false; }

    private record Run(long first, long last, String text) {}

    private List<Run> runs() {
        var result = new ArrayList<Run>();
        for (var entry : frames.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            var time = entry.getKey();
            if (!result.isEmpty() && comparable(result.getLast().text()).equals(comparable(entry.getValue()))) {
                var previous = result.removeLast();
                result.add(new Run(previous.first(), time, previous.text()));
            } else result.add(new Run(time, time, entry.getValue()));
        }
        return result;
    }

    // Probe between unlike readings inside one spoken line. Also look either side of a
    // partial subtitle when only the middle of a merged utterance was visible.
    List<Long> probes(List<Evidence> speech) {
        var points = new TreeSet<Long>();
        var lines = runs();
        for (var item : speech) {
            Run previous = null;
            for (var line : lines) {
                if (line.last() < item.startMs() || line.first() >= item.endMs()) continue;
                if (previous != null && line.first() - previous.last() >= 400) {
                    points.add((previous.last() + line.first()) / 2);
                }
                previous = line;
            }
            if (previous == null || item.endMs() - item.startMs() < 900) continue;
            String part = comparable(previous.text());
            String whole = comparable(item.text());
            if (whole.contains(part) && !whole.equals(part)) {
                if (!whole.startsWith(part)) points.add(item.startMs() + 180);
                if (!whole.endsWith(part)) points.add(item.endMs() - 181);
            }
        }
        points.removeIf(t -> !frames.subMap(t - 99, t + 99).isEmpty());
        return List.copyOf(points);
    }

    List<Cue> split(List<Cue> input, List<Evidence> verification) {
        var result = new ArrayList<Cue>();
        var observed = runs();
        for (var cue : input) {
            var lines = observed.stream().filter(r -> r.last() >= cue.startMs() && r.first() < cue.endMs()).toList();
            boolean visual = lines.size() >= 2;
            if (!visual) {
                // Only accept a second decode as a timing hint when it preserves the whole utterance.
                lines = verification.stream().filter(v -> v.startMs() >= cue.startMs() && v.endMs() <= cue.endMs())
                        .map(v -> new Run(v.startMs(), v.endMs() - 1, v.text())).toList();
            }
            if (lines.size() < 2 || !comparable(cue.text()).equals(comparable(String.join(" ",
                    lines.stream().map(Run::text).toList())))) {
                result.add(cue);
                continue;
            }
            var parts = new ArrayList<Cue>();
            long start = cue.startMs();
            for (int i = 0; i < lines.size(); i++) {
                var line = lines.get(i);
                long end = i + 1 == lines.size() ? cue.endMs() : (line.last() + lines.get(i+1).first() + 1) / 2;
                if (end - start < 160) break;
                var refs = new ArrayList<Evidence>();
                for (var ref : cue.evidence()) {
                    if (!ref.kind().equals("FRAME") && ref.startMs() < end && ref.endMs() > start) refs.add(ref);
                }
                if (visual) {
                    long time = Math.max(line.first(), start);
                    refs.add(new Evidence("frame-" + time, "FRAME", time, time + 1, line.text()));
                }
                if (refs.isEmpty()) break;
                // Whole-sentence translations/notes cannot safely be attached to a fragment.
                parts.add(new Cue(start, end, line.text(), "", cue.speaker(), refs, cue.uncertain(),
                        "", List.of()));
                start = end;
            }
            if (parts.size() == lines.size()) result.addAll(parts);
            else result.add(cue);
        }
        result.sort(java.util.Comparator.comparingLong(Cue::startMs));
        return result;
    }
}
