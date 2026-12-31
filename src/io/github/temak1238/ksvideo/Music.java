// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

/** Keeps the kiosk's music and a video from playing at the same time. The one that starts last wins. */
final class Music {
    interface Control {
        /** "pause" or "play", for the player Now Playing shows. */
        void music(String command);

        void pauseVideo();
    }

    /** After a long movie nobody expects the music from before to come back. */
    private static final long RESUME_MS = 15 * 60_000;
    /** The player may still report "playing" for a moment after it was told to pause. */
    private static final long SETTLE_MS = 3_000;

    private final Control control;
    private boolean music;
    private boolean video;
    private long pausedAt = -1;

    Music(Control control) {
        this.control = control;
    }

    /** The player reported whether music plays. */
    void music(boolean playing, long now) {
        boolean started = playing && !music;
        music = playing;
        if (!started || !video || pausedAt >= 0 && now - pausedAt < SETTLE_MS) return;
        // Somebody asked for music during the video, so it also stays on afterwards.
        pausedAt = -1;
        video = false;
        control.pauseVideo();
    }

    /** A video starts, goes on or loads. */
    void videoPlays(long now) {
        if (video) return;
        video = true;
        if (!music) return;
        pausedAt = now;
        control.music("pause");
    }

    void videoPaused() {
        video = false;
    }

    void videoClosed(boolean resume, long now) {
        video = false;
        boolean ours = pausedAt >= 0 && now - pausedAt < RESUME_MS;
        pausedAt = -1;
        if (resume && ours && !music) control.music("play");
    }
}
