package me.rerere.rikkahub.service.background;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;

/** Device-free policy shared by scheduling and delivery. All timestamps are epoch milliseconds. */
public final class BackgroundPolicy {
    public static final long HOUR = 3_600_000L;
    public static final long DAY = 24 * HOUR;

    // Conversation follow-ups may be scheduled through tomorrow. The approval dialog
    // shows the exact cutoff. No retries or renewed grants once the six-hour grace ends.
    public static final long FOLLOW_UP_WINDOW = 2 * DAY;
    public static final long GRACE = 6 * HOUR;

    public static long followUpExpiry(long now, long dueAt) {
        if (dueAt < now + 60_000 || dueAt > now + FOLLOW_UP_WINDOW) {
            throw new IllegalArgumentException("Invalid follow-up time");
        }
        return dueAt + GRACE;
    }

    private BackgroundPolicy() {}

    public static boolean authorized(boolean enabled, long approvedAt, long expiresAt, long now) {
        // Clock rollback and expired consent fail closed; waking a worker never renews consent.
        return enabled && approvedAt > 0 && now >= approvedAt && now < expiresAt
                && expiresAt - approvedAt <= FOLLOW_UP_WINDOW + GRACE;
    }

    public static long nextAllowed(long now, String zone, int quietStart, int quietEnd,
                                   long[] attempts, int dailyLimit) {
        if (quietStart < 0 || quietStart > 23 || quietEnd < 0 || quietEnd > 23
                || dailyLimit < 1 || dailyLimit > 4) {
            throw new IllegalArgumentException("Invalid background policy");
        }
        long next = now;
        long[] sorted = attempts.clone();
        Arrays.sort(sorted);
        if (sorted.length > 0) next = Math.max(next, sorted[sorted.length - 1] + HOUR);
        // A true sliding 24-hour window, also when the user lowers the limit.
        if (sorted.length >= dailyLimit) next = Math.max(next, sorted[sorted.length - dailyLimit] + DAY);
        ZonedDateTime local = Instant.ofEpochMilli(next).atZone(ZoneId.of(zone));
        int hour = local.getHour();
        boolean quiet = quietStart != quietEnd && (quietStart < quietEnd
                ? hour >= quietStart && hour < quietEnd : hour >= quietStart || hour < quietEnd);
        if (quiet) {
            ZonedDateTime end = local.toLocalDate().atTime(quietEnd, 0).atZone(local.getZone());
            if (!end.isAfter(local)) end = local.toLocalDate().plusDays(1).atTime(quietEnd, 0).atZone(local.getZone());
            next = end.toInstant().toEpochMilli();
        }
        return next;
    }
}
