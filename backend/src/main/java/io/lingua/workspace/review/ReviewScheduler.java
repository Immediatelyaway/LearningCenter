package io.lingua.workspace.review;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

@Component
class ReviewScheduler {
    static final String VERSION = "interval-v2";
    private static final int DAY = 1440;
    private static final int MAX_INTERVAL = 365 * DAY;

    enum Rating { AGAIN, HARD, GOOD, EASY }
    record State(int intervalMinutes, int streak, int reviews, int lapses) {
        static State initial() { return new State(0, 0, 0, 0); }
    }
    record Plan(Instant dueAt, State state) {}

    Plan schedule(State previous, Rating rating, Instant now) {
        int interval = switch (rating) {
            case AGAIN -> 10;
            case HARD -> previous.streak() == 0 ? 6 * 60
                    : Math.max(6 * 60, Math.toIntExact((previous.intervalMinutes() * 5L + 3) / 4));
            case GOOD -> previous.streak() == 0 ? DAY : Math.max(DAY, 2 * previous.intervalMinutes());
            case EASY -> previous.streak() == 0 ? 3 * DAY : Math.max(3 * DAY, 3 * previous.intervalMinutes());
        };
        // Keep the short learning steps predictable. Once the card graduates,
        // repeated lapses slow interval growth, with less weight as recall improves.
        if (previous.streak() > 0 && previous.lapses() > 0 && rating != Rating.AGAIN) {
            int penalty = (int) Math.min(40, 80L * previous.lapses() / Math.max(1, previous.reviews()));
            int minimum = rating == Rating.HARD ? 360 : rating == Rating.GOOD ? DAY : 3 * DAY;
            interval = Math.max(minimum, (int) (interval * (100L - penalty) / 100));
        }
        interval = Math.min(interval, MAX_INTERVAL);
        boolean lapse = rating == Rating.AGAIN;
        var state = new State(interval, lapse ? 0 : previous.streak() + 1,
                previous.reviews() + 1, previous.lapses() + (lapse ? 1 : 0));
        return new Plan(now.plus(interval, ChronoUnit.MINUTES), state);
    }

    java.util.Map<Rating, Integer> intervals(State state) {
        var minutes = new java.util.EnumMap<Rating, Integer>(Rating.class);
        for (var rating : Rating.values()) {
            minutes.put(rating, schedule(state, rating, Instant.EPOCH).state().intervalMinutes());
        }
        return minutes;
    }
}
