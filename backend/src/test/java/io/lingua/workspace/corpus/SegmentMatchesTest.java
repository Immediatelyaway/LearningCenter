package io.lingua.workspace.corpus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class SegmentMatchesTest {
    private final SegmentMatches matches=new SegmentMatches();
    private final SegmentMatches.Track first=new SegmentMatches.Track(7,4);
    private final SegmentMatches.Track last=new SegmentMatches.Track(8,2);
    private final SegmentMatches.Key original=key(1,List.of(first,last),"PHRASE","hat");
    private final AtomicInteger scans=new AtomicInteger();
    private final Consumer<SegmentMatches.Window> scan=window->{
        scans.incrementAndGet();
        window.accept(11,5,2);
        window.accept(6,5,1);
        window.accept(3,6,1);
    };

    private static SegmentMatches.Key key(long user,List<SegmentMatches.Track> tracks,String mode,String term) {
        return new SegmentMatches.Key(user,tracks,mode,List.of(term),List.of(term));
    }

    @Test
    void cachesOrderedIdsAndCountersOnlyForTheSameScopeRevisionAndAccount() {
        var page=matches.page(original,1,2,scan);
        assertThat(page.ids()).containsExactly(11L,6L);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.occurrences()).isEqualTo(4);
        assertThat(page.videos()).isEqualTo(2);
        assertThat(matches.page(original,2,2,scan).ids()).containsExactly(3L);
        assertThat(matches.page(original,2,1,scan).ids()).containsExactly(6L);
        assertThat(matches.page(original,Integer.MAX_VALUE,100,scan).ids()).isEmpty();
        assertThat(scans.get()).isOne();
        for(var other:List.of(
                key(2,List.of(first,last),"PHRASE","hat"),
                key(1,List.of(last,first),"PHRASE","hat"),
                key(1,List.of(first),"PHRASE","hat"),
                key(1,List.of(first,new SegmentMatches.Track(8,3)),"PHRASE","hat"),
                key(1,List.of(first,last),"PHRASE","hats"),
                key(1,List.of(first,last),"LEMMA","hat"),
                new SegmentMatches.Key(1,List.of(first,last),"PHRASE",List.of("hat"),List.of("hat","hats")))) {
            matches.page(other,1,1,scan);
        }
        assertThat(scans.get()).isEqualTo(8);
    }

    @Test
    void writesDoNotReadFromOrPublishToTheCache() {
        matches.page(original,1,1,scan);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(matches.page(original,1,1,w->w.accept(1,5,1)).ids()).containsExactly(1L);
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        assertThat(matches.page(original,1,1,scan).ids()).containsExactly(11L);
    }

    @Test
    void keepsDeepPagesCorrectBeyondTheCacheLimitAndEvictsOldSearches() {
        Consumer<SegmentMatches.Window> many=w->{
            scans.incrementAndGet();
            for(int i=1;i<=250005;i++) w.accept(i,2,1);
        };
        matches.page(original,1,100,many);
        var deep=matches.page(original,2501,100,many);
        assertThat(deep.total()).isEqualTo(250005);
        assertThat(deep.ids()).containsExactly(250001L,250002L,250003L,250004L,250005L);
        assertThat(matches.page(original,2500,100,many).ids()).endsWith(250000L);
        assertThat(scans.get()).isEqualTo(2);
        for(int i=0;i<256;i++) matches.page(key(1,List.of(first),"LEMMA","term"+i),1,1,scan);
        assertThat(matches.page(original,1,1,scan).ids()).containsExactly(11L);
    }
}
