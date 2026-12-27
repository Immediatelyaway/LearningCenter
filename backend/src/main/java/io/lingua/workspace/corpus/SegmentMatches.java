package io.lingua.workspace.corpus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Page through one search without scanning or tokenizing the corpus on every click.
 * Callers resolve permissions, filters, track order and revisions afresh, then fetch
 * only the selected rows (and their current metadata) from that same snapshot.
 */
@Component
public class SegmentMatches {
    public record Track(long id, long revision) {}
    public record Key(long user, List<Track> tracks, String mode, List<String> terms, List<String> forms) {
        public Key {
            tracks=List.copyOf(tracks);
            terms=List.copyOf(terms);
            forms=List.copyOf(forms);
        }
    }
    public record Page(List<Long> ids, long total, long occurrences, int videos) {}
    private record Entry(long created, long[] ids, long total, long occurrences, int videos, long weight) {}

    private static final int MAX_HITS = 250_000;
    private static final long LIMIT = 16L * 1024 * 1024;
    private static final long TTL = Duration.ofMinutes(10).toNanos();
    private final LinkedHashMap<Key, Entry> recent = new LinkedHashMap<>(32, .75f, true);
    private long used;

    public static final class Window {
        private final long first;
        private final int size;
        private final List<Long> page = new ArrayList<>();
        private long total, occurrences;
        private long[] hits = new long[64];
        private final java.util.Set<Long> videos = new java.util.HashSet<>();

        private Window(long first, int size) {
            this.first=first;
            this.size=size;
        }

        public void accept(long id, long video, int count) {
            if (total>=first && page.size()<size) page.add(id);
            if (total<MAX_HITS) {
                if (total==hits.length) hits=Arrays.copyOf(hits, Math.min(MAX_HITS, hits.length*2));
                hits[(int)total]=id;
            }
            if (video>0) videos.add(video);
            total++;
            occurrences+=count;
        }
    }

    public Page page(Key key, int number, int size, Consumer<Window> scan) {
        long first=(number-1L)*size;
        // A search nested inside a write transaction may see uncommitted revisions.
        boolean cacheable=key.tracks().size()<=20_000 && (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly());
        Entry hit=cacheable ? find(key) : null;
        if (hit!=null && (first>=hit.total() || Math.min(first+size,hit.total())<=hit.ids().length)) {
            var ids=new ArrayList<Long>(size);
            for (long i=first; i<Math.min(first+size,hit.total()); i++) ids.add(hit.ids()[(int)i]);
            return new Page(ids,hit.total(),hit.occurrences(),hit.videos());
        }
        var result=new Window(first,size);
        scan.accept(result);
        if (cacheable && hit==null) remember(key,result);
        return new Page(result.page,result.total,result.occurrences,result.videos.size());
    }

    private synchronized Entry find(Key key) {
        Entry hit=recent.get(key);
        if (hit==null || System.nanoTime()-hit.created()<TTL) return hit;
        used-=recent.remove(key).weight();
        return null;
    }

    private synchronized void remember(Key key, Window result) {
        int count=(int)Math.min(result.total, MAX_HITS);
        long weight=512L+8L*count+48L*key.tracks().size()+textWeight(key.terms())+textWeight(key.forms());
        if (weight>LIMIT) return;
        var entry=new Entry(System.nanoTime(),Arrays.copyOf(result.hits,count),result.total,
                result.occurrences,result.videos.size(),weight);
        var old=recent.put(key,entry);
        used+=weight-(old==null ? 0 : old.weight());
        while (used>LIMIT || recent.size()>256) used-=recent.pollFirstEntry().getValue().weight();
    }

    private static long textWeight(List<String> text) {
        return text.stream().mapToLong(s->64L+2L*s.length()).sum();
    }
}
