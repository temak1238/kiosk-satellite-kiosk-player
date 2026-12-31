// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** A movie, show, season or episode. File details are only there for movies and episodes. */
final class Item {
    static final int AUDIO = 2;
    static final int SUBTITLE = 3;

    /** One audio or subtitle track as Plex knows it. */
    static final class Stream {
        long id;
        int type;
        String codec;
        String language;
        String title;
        boolean selected;
        /** Address of a separate subtitle file, empty for a track inside the video file. */
        String key;
    }

    /** An intro or a stretch of credits that Plex found in the file. */
    static final class Marker {
        boolean intro;
        long startMs;
        long endMs;
    }

    /** Credits that end this close to the end of the file have no scene after them. */
    private static final long TAIL_MS = 10_000;

    String key;
    String type;
    String title;
    String showKey;
    String showTitle;
    String seasonKey;
    int season;
    int index;
    int year;
    String rating;
    String summary;
    String thumb;
    String poster;
    String art;
    long durationMs;
    /** Where Plex says the user stopped watching. */
    long resumeMs;
    boolean watched;
    final List<Marker> markers = new ArrayList<>();
    int childCount;

    long partId;
    String partKey = "";
    final List<Stream> streams = new ArrayList<>();

    boolean playable() {
        return !partKey.isEmpty();
    }

    boolean episode() {
        return "episode".equals(type);
    }

    String shortNumber() {
        return T.s("S" + season + " F" + index, "S" + season + " E" + index);
    }

    /** Plex names seasons in the language of the library, mostly "Season 4". */
    String seasonName() {
        return title.equalsIgnoreCase("Season " + index) ? T.s("Staffel ", "Season ") + index : title;
    }

    /** The name for the player and for Home Assistant. */
    String fullTitle() {
        return episode() ? showTitle + " · " + shortNumber() + " · " + title : title;
    }

    /** The intro or credits at a place, or null. The last moment does not count, since skipping it gains nothing. */
    Marker markerAt(long positionMs) {
        for (Marker m : markers) if (positionMs >= m.startMs && positionMs < m.endMs - 1500) return m;
        return null;
    }

    /** Whether the credits run to the end, so nothing is missed by leaving. */
    boolean last(Marker m, long durationMs) {
        return !m.intro && durationMs > 0 && m.endMs >= durationMs - TAIL_MS;
    }

    /** The chosen track of a type, or null when there is none. */
    Stream selected(int streamType) {
        for (Stream s : streams) if (s.type == streamType && s.selected) return s;
        return null;
    }

    void select(int streamType, long id) {
        for (Stream s : streams) if (s.type == streamType) s.selected = s.id == id;
    }

    /** Position of a track among the tracks of its type inside the file, or -1 for a separate file. */
    int ordinal(Stream wanted) {
        if (wanted == null || !wanted.key.isEmpty()) return -1;
        int at = 0;
        for (Stream s : streams) {
            if (s == wanted) return at;
            if (s.type == wanted.type && s.key.isEmpty()) at++;
        }
        return -1;
    }

    int embedded(int streamType) {
        int n = 0;
        for (Stream s : streams) if (s.type == streamType && s.key.isEmpty()) n++;
        return n;
    }

    /** Null for anything that is not a movie, show, season or episode. */
    static Item parse(JSONObject m) {
        if (m == null || m.optString("ratingKey").isEmpty()) return null;
        String type = m.optString("type");
        if (!"movie".equals(type) && !"show".equals(type) && !"season".equals(type) && !"episode".equals(type)) return null;
        Item it = new Item();
        it.type = type;
        it.key = m.optString("ratingKey");
        it.title = m.optString("title");
        it.year = m.optInt("year");
        it.rating = m.optString("contentRating");
        it.summary = m.optString("summary");
        it.thumb = m.optString("thumb");
        it.poster = it.thumb;
        it.art = m.optString("art");
        it.index = m.optInt("index");
        it.durationMs = m.optLong("duration");
        it.resumeMs = m.optLong("viewOffset");
        it.childCount = m.optInt("leafCount");
        it.watched = m.optInt("viewCount") > 0;
        if (it.childCount > 0) it.watched = m.optInt("viewedLeafCount") >= it.childCount;
        if (it.episode()) {
            it.showKey = m.optString("grandparentRatingKey");
            it.showTitle = m.optString("grandparentTitle");
            it.seasonKey = m.optString("parentRatingKey");
            it.season = m.optInt("parentIndex");
            it.poster = m.optString("grandparentThumb", it.thumb);
        }
        JSONArray markers = m.optJSONArray("Marker");
        for (int i = 0; markers != null && i < markers.length(); i++) {
            JSONObject k = markers.optJSONObject(i);
            if (k == null) continue;
            Marker mark = new Marker();
            mark.intro = "intro".equals(k.optString("type"));
            mark.startMs = k.optLong("startTimeOffset");
            mark.endMs = k.optLong("endTimeOffset");
            if ((mark.intro || "credits".equals(k.optString("type"))) && mark.endMs > mark.startMs) it.markers.add(mark);
        }
        JSONObject media = first(m.optJSONArray("Media"));
        JSONObject part = media == null ? null : first(media.optJSONArray("Part"));
        if (part == null) return it;
        it.partId = part.optLong("id");
        it.partKey = part.optString("key");
        JSONArray streams = part.optJSONArray("Stream");
        for (int i = 0; streams != null && i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            int kind = s == null ? 0 : s.optInt("streamType");
            if (kind != AUDIO && kind != SUBTITLE) continue;
            Stream t = new Stream();
            t.id = s.optLong("id");
            t.type = kind;
            t.codec = s.optString("codec").toLowerCase(Locale.ROOT);
            t.language = s.optString("languageCode");
            t.title = s.optString("extendedDisplayTitle", s.optString("displayTitle", s.optString("language")));
            t.selected = s.optBoolean("selected") || s.optInt("selected") == 1;
            t.key = s.optString("key");
            it.streams.add(t);
        }
        return it;
    }

    static JSONObject first(JSONArray a) {
        return a == null ? null : a.optJSONObject(0);
    }
}
