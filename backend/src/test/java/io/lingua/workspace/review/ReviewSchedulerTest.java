package io.lingua.workspace.review;

import static io.lingua.workspace.review.ReviewScheduler.Rating.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ReviewSchedulerTest {
    private final ReviewScheduler scheduler = new ReviewScheduler();
    private final Instant now = Instant.parse("2026-12-07T01:00:00Z");

    @Test
    void adaptsAfterRepeatedLapsesAndPreviewsExactlyTheCommittedIntervals() {
        var struggling = new ReviewScheduler.State(4320, 1, 6, 3);
        var consistent = new ReviewScheduler.State(4320, 1, 6, 0);
        assertThat(scheduler.intervals(struggling).get(GOOD)).isBetween(4321,8639);
        assertThat(scheduler.intervals(consistent).get(GOOD)).isEqualTo(8640);
        for (var state : java.util.List.of(struggling, consistent, ReviewScheduler.State.initial())) {
            for (var rating : ReviewScheduler.Rating.values()) {
                var plan=scheduler.schedule(state,rating,now);
                assertThat(plan.dueAt()).isEqualTo(now.plusSeconds(scheduler.intervals(state).get(rating)*60L));
                assertThat(plan.state().reviews()).isEqualTo(state.reviews()+1);
            }
        }
    }

    @Test
    void givesDeterministicIntervalsAndResetsStreakAfterALapse() {
        var first = ReviewScheduler.State.initial();
        assertThat(scheduler.schedule(first, AGAIN, now).dueAt()).isEqualTo(now.plusSeconds(600));
        assertThat(scheduler.schedule(first, HARD, now).dueAt()).isEqualTo(now.plusSeconds(21600));
        assertThat(scheduler.schedule(first, EASY, now).dueAt()).isEqualTo(now.plusSeconds(259200));
        var good = scheduler.schedule(first, GOOD, now);
        assertThat(good.dueAt()).isEqualTo(now.plusSeconds(86400));
        assertThat(scheduler.schedule(good.state(), GOOD, now).dueAt()).isEqualTo(now.plusSeconds(172800));
        var lapse = scheduler.schedule(good.state(), AGAIN, now);
        assertThat(lapse.state()).isEqualTo(new ReviewScheduler.State(10, 0, 2, 1));
        assertThat(scheduler.schedule(lapse.state(), GOOD, now).dueAt()).isEqualTo(now.plusSeconds(86400));
        assertThat(scheduler.schedule(new ReviewScheduler.State(365 * 1440, 6, 6, 0), EASY, now)
                .state().intervalMinutes()).isEqualTo(365 * 1440);
    }
}
