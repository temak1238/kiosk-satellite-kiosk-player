// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

/** Decides whether and when a broken playback starts again at the same place. */
final class Recovery {
    private static final long[] DELAYS = {500, 2_000, 5_000, 10_000, 20_000};
    /** A playback that ran this long counts as healthy again. */
    private static final long HEALTHY_MS = 30_000;

    private int attempts;
    private int total;
    private long playingSince = -1;

    /** @param status the HTTP status, or 0 when the connection itself broke */
    static boolean worthRetrying(int status, boolean converted) {
        if (status == 0 || status >= 500 || status == 408 || status == 429) return true;
        // A conversion that Plex has thrown away answers "not found". A new one can take its place.
        return converted && (status == 400 || status == 404 || status == 410);
    }

    /** Milliseconds until the next attempt, or -1 to give up. */
    long next() {
        playingSince = -1;
        if (attempts >= DELAYS.length) return -1;
        total++;
        return DELAYS[attempts++];
    }

    void tick(boolean playing, long now) {
        if (!playing) playingSince = -1;
        else if (playingSince < 0) playingSince = now;
        else if (now - playingSince >= HEALTHY_MS) attempts = 0;
    }

    int total() {
        return total;
    }
}
