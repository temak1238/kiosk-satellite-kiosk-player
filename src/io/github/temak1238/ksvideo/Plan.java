// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * How one title is played: the original file, or converted by the server. Starts with the original and only gives up
 * what this device turned out not to play.
 */
final class Plan {
    /** A limit the user picked. */
    static final class Quality {
        final String label;
        final String size;
        final int kbps;

        Quality(String label, String size, int kbps) {
            this.label = label;
            this.size = size;
            this.kbps = kbps;
        }
    }

    static final List<Quality> QUALITIES = Collections.unmodifiableList(Arrays.asList(
        new Quality("1080p · 8 Mbit/s", "1920x1080", 8000),
        new Quality("720p · 4 Mbit/s", "1280x720", 4000),
        new Quality("480p · 1.5 Mbit/s", "854x480", 1500)));
    private static final Quality UNLIMITED = new Quality("", "3840x2160", 200_000);
    private static final Quality FALLBACK = new Quality("", "1920x1080", 12_000);

    /** Null means automatic. */
    Quality quality;
    boolean badAudio;
    boolean badVideo;
    boolean badSubtitle;

    boolean direct() {
        return quality == null && !badAudio && !badVideo && !badSubtitle;
    }

    Quality limit() {
        return quality != null ? quality : badVideo ? FALLBACK : UNLIMITED;
    }

    /** Whether the server may pass the picture through as it is. */
    boolean copyVideo() {
        return !badVideo;
    }

    /** The ways to ask for the stream, in the order to try them. Only "copy" lets HEVC through. */
    List<String> variants() {
        return quality == null && !badVideo ? Arrays.asList("copy", "android", "chrome", "minimal")
            : Arrays.asList("android", "chrome", "minimal");
    }
}
