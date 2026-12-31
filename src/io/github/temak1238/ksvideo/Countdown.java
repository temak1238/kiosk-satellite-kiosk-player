// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

/** The time left until the parental lock closes, as Home Assistant started it. All times in ms of one clock. */
final class Countdown {
    static final int MAX_MINUTES = 120;
    private static final long SHOW_MS = 10_000;
    private static final long FIVE = 5 * 60_000;
    private static final long LAST = 60_000;

    private long end = -1;
    private long shownAt;

    void start(long leftMs, long now) {
        end = now + Math.min(leftMs, MAX_MINUTES * 60_000L);
        shownAt = now;
    }

    void cancel() {
        end = -1;
    }

    boolean running() {
        return end >= 0;
    }

    long left(long now) {
        return running() ? Math.max(0, end - now) : 0;
    }

    boolean due(long now) {
        return running() && now >= end;
    }

    /** For Home Assistant: started minutes, so 1 stays until the lock closes. 0 means no countdown. */
    int minutes(long now) {
        return (int) ((left(now) + LAST - 1) / LAST);
    }

    /** Shows the notice again, for a video that starts during the countdown. */
    void remind(long now) {
        shownAt = now;
    }

    /** Whether the notice shows by itself: at the start, five minutes before the end and during the last minute. */
    boolean alert(long now) {
        long left = left(now);
        return running() && (now - shownAt < SHOW_MS || left <= LAST || left <= FIVE && left > FIVE - SHOW_MS);
    }

    String text(long now) {
        long left = left(now);
        if (left < LAST) {
            long s = (left + 999) / 1000;
            return T.s("Noch " + s + " s, dann ist Schluss", "Videos end in " + s + " s");
        }
        int m = minutes(now);
        return T.s("Noch " + m + " min, dann ist Schluss", "Videos end in " + m + " min");
    }
}
