// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One Plex server: library, pictures, track choice, converted streams and progress. */
final class PlexServer {
    interface Log {
        void line(String text);
    }

    static final class Shelf {
        final String title;
        final boolean resume;
        final List<Item> items;

        Shelf(String title, boolean resume, List<Item> items) {
            this.title = title;
            this.resume = resume;
            this.items = items;
        }
    }

    static final class Section {
        String key;
        String title;
        String type;
    }

    static final class Page {
        List<Item> items;
        int total;
    }

    static final class Converted {
        String url;
        String session;
        String variant;
    }

    final String base;
    final String token;
    final String clientId;

    PlexServer(String base, String token, String clientId) {
        this.base = base;
        this.token = token;
        this.clientId = clientId;
    }

    private JSONObject container(String path) throws IOException {
        JSONObject mc = PlexHttp.json("GET", base + path, PlexHttp.headers(clientId, token), 15000)
            .optJSONObject("MediaContainer");
        if (mc == null) throw new IOException("Unexpected response from the server");
        return mc;
    }

    private static List<Item> items(JSONArray meta) {
        List<Item> out = new ArrayList<>();
        for (int i = 0; meta != null && i < meta.length(); i++) {
            Item item = Item.parse(meta.optJSONObject(i));
            if (item != null) out.add(item);
        }
        return out;
    }

    // Library

    /** Movie and show libraries. */
    List<Section> sections() throws IOException {
        List<Section> out = new ArrayList<>();
        JSONArray dirs = container("/library/sections").optJSONArray("Directory");
        for (int i = 0; dirs != null && i < dirs.length(); i++) {
            JSONObject d = dirs.optJSONObject(i);
            if (d == null || !"movie".equals(d.optString("type")) && !"show".equals(d.optString("type"))) continue;
            Section s = new Section();
            s.key = d.optString("key");
            s.title = d.optString("title");
            s.type = d.optString("type");
            out.add(s);
        }
        return out;
    }

    List<Shelf> home() throws IOException {
        List<Shelf> out = new ArrayList<>();
        List<Item> deck = continueWatching();
        if (!deck.isEmpty()) out.add(new Shelf(T.s("Weiterschauen", "Continue watching"), true, deck));
        for (Section s : sections()) {
            if (out.size() >= 9) break;
            List<Item> fresh = recent(s);
            if (!fresh.isEmpty()) out.add(new Shelf(T.s("Neu in ", "New in ") + s.title, false, fresh));
        }
        return out;
    }

    /**
     * The list the Plex apps show. The older "On Deck" list also holds titles the user removed from
     * "Continue watching", so it only steps in on servers that do not know the new one.
     */
    private List<Item> continueWatching() throws IOException {
        String range = "?X-Plex-Container-Start=0&X-Plex-Container-Size=20";
        JSONObject list;
        try {
            list = container("/hubs/continueWatching/items" + range);
        } catch (PlexHttp.StatusException e) {
            if (e.code != 400 && e.code != 404) throw e;
            list = container("/library/onDeck" + range);
        }
        return items(list.optJSONArray("Metadata"));
    }

    private List<Item> recent(Section s) throws IOException {
        if ("show".equals(s.type)) {
            try {
                return page(s, "episode.addedAt:desc", 0, 20).items;
            } catch (PlexHttp.StatusException e) {
                // Older servers do not sort shows by their newest episode.
            }
        }
        return page(s, "addedAt:desc", 0, 20).items;
    }

    Page page(Section s, String sort, int from, int size) throws IOException {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("type", "movie".equals(s.type) ? "1" : "2");
        p.put("sort", sort);
        p.put("X-Plex-Container-Start", String.valueOf(from));
        p.put("X-Plex-Container-Size", String.valueOf(size));
        JSONObject mc = container("/library/sections/" + s.key + "/all?" + PlexHttp.query(p));
        Page page = new Page();
        page.items = items(mc.optJSONArray("Metadata"));
        page.total = mc.optInt("totalSize", from + page.items.size());
        return page;
    }

    List<Item> search(String text) throws IOException {
        JSONArray hubs = container("/hubs/search?limit=30&query="
            + PlexHttp.encode(text)).optJSONArray("Hub");
        List<Item> out = new ArrayList<>();
        for (int i = 0; hubs != null && i < hubs.length(); i++) {
            JSONObject h = hubs.optJSONObject(i);
            if (h != null && ("movie".equals(h.optString("type")) || "show".equals(h.optString("type")))) {
                out.addAll(items(h.optJSONArray("Metadata")));
            }
        }
        return out;
    }

    /** Everything about one title, its tracks included. */
    Item details(String key) throws IOException {
        Item it = Item.parse(Item.first(container("/library/metadata/" + key + "?includeMarkers=1").optJSONArray("Metadata")));
        if (it == null) throw new IOException("Title not found");
        return it;
    }

    List<Item> children(String key) throws IOException {
        return items(container("/library/metadata/" + key + "/children").optJSONArray("Metadata"));
    }

    /** The episode after this one, across seasons, or null after the last one. Specials lead nowhere. */
    Item following(Item episode) throws IOException {
        boolean found = false;
        for (Item e : children(episode.seasonKey)) {
            if (found && e.playable()) return details(e.key);
            found |= e.key.equals(episode.key);
        }
        if (!found || episode.season == 0) return null;
        Item next = null;
        for (Item s : children(episode.showKey)) {
            if (s.index > episode.season && (next == null || s.index < next.index)) next = s;
        }
        if (next == null) return null;
        for (Item e : children(next.key)) if (e.playable()) return details(e.key);
        return null;
    }

    /** The episode Plex would go on with, or null when it names none. */
    String nextEpisode(String showKey) throws IOException {
        JSONObject show = Item.first(container("/library/metadata/" + showKey + "?includeOnDeck=1").optJSONArray("Metadata"));
        JSONObject deck = show == null ? null : show.optJSONObject("OnDeck");
        if (deck == null) return null;
        JSONObject next = deck.optJSONObject("Metadata");
        if (next == null) next = Item.first(deck.optJSONArray("Metadata"));
        return next == null || next.optString("ratingKey").isEmpty() ? null : next.optString("ratingKey");
    }

    /** The title somebody asked for, with its file and tracks when it is clear which one was meant. */
    Voice.Found find(Voice.Request r) throws IOException {
        List<Item> results = search(r.title);
        // Plex finds "Cars 2", but not "Cars two".
        String digits = String.join(" ", Voice.words(r.title));
        if (results.isEmpty() && !digits.isEmpty()) results = search(digits);
        Voice.Found f = Voice.pick(results, r);
        if (f.play != null) f.play = "show".equals(f.play.type) ? goOn(f.play.key) : details(f.play.key);
        if (f.play != null && !f.play.playable()) f.play = null;
        return f;
    }

    /** Where to go on with a show: what Plex names, else the first episode not watched, else the first one. */
    Item goOn(String showKey) throws IOException {
        String next = nextEpisode(showKey);
        if (next != null) return details(next);
        List<Item> seasons = new ArrayList<>();
        // Nobody starts a show with its specials.
        for (Item s : children(showKey)) if (s.index > 0) seasons.add(s);
        seasons.sort((a, b) -> Integer.compare(a.index, b.index));
        Item first = null;
        for (Item s : seasons) {
            if (first != null && s.watched) continue;
            for (Item e : children(s.key)) {
                if (!e.playable()) continue;
                if (!e.watched) return details(e.key);
                if (first == null) first = e;
            }
        }
        return first == null ? null : details(first.key);
    }

    /** Saves the track choice in the Plex account, as the Plex apps do. A subtitle ID of 0 turns subtitles off. */
    void selectStream(Item item, int type, long id) throws IOException {
        String name = type == Item.AUDIO ? "audioStreamID" : "subtitleStreamID";
        PlexHttp.text("PUT", base + "/library/parts/" + item.partId + "?allParts=1&" + name + "=" + id,
            PlexHttp.headers(clientId, token), "*/*", 8000);
    }

    String imageUrl(String path, int width, int height) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("width", String.valueOf(width));
        p.put("height", String.valueOf(height));
        p.put("minSize", "1");
        p.put("upscale", "1");
        p.put("url", path);
        return base + "/photo/:/transcode?" + PlexHttp.query(p);
    }

    // Playback

    String directUrl(Item item) {
        return base + item.partKey;
    }

    /** Address of a separate subtitle file as text. */
    String subtitleUrl(Item.Stream s) {
        return base + s.key + (s.key.contains("?") ? "&" : "?") + "encoding=utf-8";
    }

    /**
     * Starts a conversion. Plex answers some players with HTTP 400 and gives no reason, so each variant is tried
     * and logged. The result names the one that worked.
     */
    Converted convert(Item item, Plan plan, long fromMs, Log log) throws IOException {
        IOException last = null;
        for (String variant : plan.variants()) {
            String session = UUID.randomUUID().toString();
            String query = PlexHttp.query(conversionParams(item, plan, variant, session, fromMs));
            Map<String, String> headers = conversionHeaders(variant, session);
            try {
                if (!"minimal".equals(variant)) {
                    log.line("decision (" + variant + "): " + decision(PlexHttp.json("GET",
                        base + "/video/:/transcode/universal/decision?" + query, headers, 20000)));
                }
                String start = base + "/video/:/transcode/universal/start.m3u8?" + query;
                Converted c = new Converted();
                c.url = mediaPlaylist(start, PlexHttp.text("GET", start, headers, "*/*", 30000));
                c.session = session;
                c.variant = variant;
                return c;
            } catch (IOException e) {
                log.line("conversion (" + variant + ") failed: " + e.getMessage());
                last = e;
                stopConversion(session);
            }
        }
        throw last == null ? new IOException("No variant") : last;
    }

    Map<String, String> sessionHeaders(String session) {
        Map<String, String> h = PlexHttp.headers(clientId, token);
        h.put("X-Plex-Session-Identifier", session);
        return h;
    }

    Map<String, String> conversionHeaders(String variant, String session) {
        Map<String, String> h = sessionHeaders(session);
        if ("chrome".equals(variant) || "minimal".equals(variant)) h.put("X-Plex-Platform", "Chrome");
        return h;
    }

    Map<String, String> conversionParams(Item item, Plan plan, String variant, String session, long fromMs) {
        boolean minimal = "minimal".equals(variant);
        Map<String, String> p = new LinkedHashMap<>();
        p.put("path", "/library/metadata/" + item.key);
        p.put("mediaIndex", "0");
        p.put("partIndex", "0");
        p.put("protocol", "hls");
        p.put("fastSeek", "1");
        p.put("offset", String.valueOf(fromMs / 1000));
        p.put("copyts", "1");
        p.put("maxVideoBitrate", String.valueOf(plan.limit().kbps));
        p.put("videoResolution", plan.limit().size);
        p.put("session", session);
        // The converted stream has no subtitle track of its own, so the chosen subtitle becomes part of the picture.
        p.put("subtitles", item.selected(Item.SUBTITLE) == null ? "none" : "burn");
        if (!minimal) {
            p.put("hasMDE", "1");
            p.put("directPlay", "0");
            p.put("directStream", plan.copyVideo() ? "1" : "0");
            p.put("directStreamAudio", "1");
            p.put("location", "lan");
            p.put("videoQuality", "100");
            p.put("X-Plex-Client-Profile-Name", "Generic");
            p.put("X-Plex-Client-Profile-Extra",
                "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts&videoCodec="
                    + ("copy".equals(variant) ? "h264,hevc" : "h264") + "&audioCodec=aac&replace=true)");
        }
        // Plex reads these from the address on some versions and from the headers on others. Never the token.
        p.put("X-Plex-Platform", "chrome".equals(variant) || minimal ? "Chrome" : "Android");
        p.put("X-Plex-Product", PlexHttp.PRODUCT);
        p.put("X-Plex-Client-Identifier", clientId);
        return p;
    }

    /** The playlist with the segments, which the start playlist points to. */
    static String mediaPlaylist(String start, String body) throws IOException {
        if (!body.trim().startsWith("#EXTM3U")) throw new IOException("Not a playlist");
        if (body.contains("#EXTINF")) return start;
        for (String line : body.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            URI from = URI.create(start);
            URI to = from.resolve(s);
            // The player sends the token with every request, so stay on this server.
            if (!from.getScheme().equals(to.getScheme()) || !from.getAuthority().equals(to.getAuthority())) {
                throw new IOException("Playlist points to another server");
            }
            return to.toString();
        }
        throw new IOException("Empty playlist");
    }

    static String decision(JSONObject o) {
        JSONObject mc = o.optJSONObject("MediaContainer");
        if (mc == null) return "no answer";
        StringBuilder sb = new StringBuilder(mc.optString("generalDecisionCode"));
        JSONObject m = Item.first(mc.optJSONArray("Metadata"));
        JSONObject media = m == null ? null : Item.first(m.optJSONArray("Media"));
        JSONObject part = media == null ? null : Item.first(media.optJSONArray("Part"));
        JSONArray streams = part == null ? null : part.optJSONArray("Stream");
        for (int i = 0; streams != null && i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            if (s == null || !s.has("decision")) continue;
            int type = s.optInt("streamType");
            sb.append(type == 1 ? "; video " : type == 2 ? "; audio " : "; subtitle ").append(s.optString("decision"))
                .append(' ').append(s.optString("codec"));
        }
        return sb.toString();
    }

    /**
     * Tells Plex what plays and where. Plex ends a playback it hears nothing about after about ten minutes.
     * Returns the reason when Plex wants the playback to end, otherwise null.
     */
    String timeline(Item item, String session, String state, long timeMs, long durationMs) throws IOException {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("ratingKey", item.key);
        p.put("key", "/library/metadata/" + item.key);
        p.put("identifier", "com.plexapp.plugins.library");
        p.put("state", state);
        p.put("time", String.valueOf(timeMs));
        p.put("duration", String.valueOf(durationMs > 0 ? durationMs : item.durationMs));
        String body = PlexHttp.text("GET", base + "/:/timeline?" + PlexHttp.query(p), sessionHeaders(session),
            "application/json", 5000);
        try {
            JSONObject mc = new JSONObject(body).optJSONObject("MediaContainer");
            if (mc == null || !mc.has("terminationCode")) return null;
            return mc.optString("terminationCode") + " " + mc.optString("terminationText");
        } catch (JSONException e) {
            return null;
        }
    }

    /** Keeps a paused conversion alive. */
    void ping(String session) throws IOException {
        control("ping", session);
    }

    void stopConversion(String session) {
        try {
            control("stop", session);
        } catch (IOException ignored) {
            // Plex ends an unused conversion by itself after a while.
        }
    }

    private void control(String command, String session) throws IOException {
        PlexHttp.text("GET", base + "/video/:/transcode/universal/" + command + "?session=" + session,
            PlexHttp.headers(clientId, token), "*/*", 5000);
    }
}
