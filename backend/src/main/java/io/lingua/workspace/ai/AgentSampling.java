package io.lingua.workspace.ai;

import io.lingua.workspace.ai.AgentRecognitionEngine.Evidence;
import io.lingua.workspace.ai.AgentRecognitionEngine.Profile;
import java.util.List;
import java.util.TreeSet;

/** All timestamps are absolute milliseconds in the user's half-open selection. */
final class AgentSampling {
    private AgentSampling() {}

    static List<Long> plan(long from, long to, Profile profile, List<Evidence> speech) {
        var times = new TreeSet<Long>();
        if (to <= from) return List.of();
        for (var line : speech) {
            long start = Math.max(from, line.startMs());
            long end = Math.min(to, line.endMs());
            if (end <= start) continue;
            long duration = end - start;
            times.add(start + duration / 2);
            // Local OCR has already observed multiple frames of this card.
            if ("OCR".equals(line.kind()) && profile != Profile.ULTRA) continue;
            // One long ASR segment can span several distinct caption cards.
            long stride = profile == Profile.BALANCED ? 1800 : 1200;
            if (duration >= 1800) {
                long count = Math.max(2, (duration + stride - 1) / stride);
                for (int i=0; i<count; i++) times.add(start + duration * (2*i+1)/(2*count));
            }
            if (profile == Profile.PRECISE || profile == Profile.ULTRA) {
                // Sample just inside both edges, avoiding adjacent shots and zero-length spans.
                long inset = Math.min(120, duration / 6);
                times.add(start + inset);
                times.add(end - 1 - inset);
            }
        }
        if (profile == Profile.ULTRA) {
            for (long offset = 0; offset < to-from; offset += 1000) {
                times.add(from + offset + Math.min(1000, to-from-offset) / 2);
            }
        } else if (speech.isEmpty()) {
            // No usable sound. Still look for burned-in lines across this window.
            int count = (int)Math.min(profile == Profile.PRECISE ? 8 : 6, Math.max(1,(to-from)/240));
            for (int i=0; i<count; i++) times.add(from + (to-from)*(2*i+1)/(2*count));
        }
        return List.copyOf(times);
    }
}
