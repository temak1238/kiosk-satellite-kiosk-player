// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** One Plex server: a short library listing, direct file addresses and converted streams. */
final class PlexServer {
    interface Log {
        void line(String text);
    }

    static final class Item {
        String key;
        String title;
        String partKey;
        String container;
        String videoCodec;
        String audioCodec;
        String resolution;
        int bitrate;
        long durationMs;
        /** Where Plex says the user stopped watching. */
        long resumeMs;

        String tech() {
            StringBuilder sb = new StringBuilder();
            for (String s : new String[] {resolution, videoCodec, audioCodec, container}) {
                if (s != null && !s.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(s);
            }
            if (bitrate > 0) sb.append(String.format(Locale.ROOT, " · %.1f Mbit/s", bitrate / 1000f));
            return sb.toString();
        }
    }

    static final class Shelf {
        final String title;
        final List<Item> items;

        Shelf(String title, List<Item> items) {
            this.title = title;
            this.items = items;
        }
    }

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

    static final Quality[] QUALITIES = {
        new Quality("1080p · 8 Mbit/s", "1920x1080", 8000),
        new Quality("720p · 4 Mbit/s", "1280x720", 4000),
        new Quality("480p · 1.5 Mbit/s", "854x480", 1500),
    };

    static final class Stream {
        String url;
        String session;
        String variant;
    }

    /** The ways to ask for a converted stream, tried in this order. */
    static final String[] VARIANTS = {"android", "chrome", "minimal"};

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

    List<Shelf> shelves() throws IOException {
        List<Shelf> out = new ArrayList<>();
        add(out, T.s("Weiterschauen", "Continue watching"),
            "/library/onDeck?X-Plex-Container-Start=0&X-Plex-Container-Size=20");
        JSONArray sections = container("/library/sections").optJSONArray("Directory");
        for (int i = 0; sections != null && i < sections.length() && out.size() < 8; i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s == null) continue;
            String type = s.optString("type");
            if (!"movie".equals(type) && !"show".equals(type)) continue;
            add(out, s.optString("title"), "/library/sections/" + s.optString("key") + "/all?type="
                + ("movie".equals(type) ? 1 : 4) + "&sort=addedAt%3Adesc&X-Plex-Container-Start=0&X-Plex-Container-Size=40");
        }
        return out;
    }

    private void add(List<Shelf> out, String title, String path) throws IOException {
        List<Item> items = new ArrayList<>();
        JSONArray meta = container(path).optJSONArray("Metadata");
        for (int i = 0; meta != null && i < meta.length(); i++) {
            Item item = item(meta.optJSONObject(i));
            if (item != null) items.add(item);
        }
        if (!items.isEmpty()) out.add(new Shelf(title, items));
    }

    /** Null for anything that is not a playable movie or episode. */
    static Item item(JSONObject m) {
        if (m == null) return null;
        JSONArray media = m.optJSONArray("Media");
        JSONObject first = media == null ? null : media.optJSONObject(0);
        JSONArray parts = first == null ? null : first.optJSONArray("Part");
        JSONObject part = parts == null ? null : parts.optJSONObject(0);
        if (part == null || part.optString("key").isEmpty() || m.optString("ratingKey").isEmpty()) return null;
        Item it = new Item();
        it.key = m.optString("ratingKey");
        it.title = m.optString("title");
        if ("episode".equals(m.optString("type"))) {
            it.title = String.format(Locale.ROOT, "%s S%02dE%02d – %s", m.optString("grandparentTitle"),
                m.optInt("parentIndex"), m.optInt("index"), it.title);
        } else if (m.optInt("year") > 0) {
            it.title += " (" + m.optInt("year") + ")";
        }
        it.partKey = part.optString("key");
        it.container = first.optString("container");
        it.videoCodec = first.optString("videoCodec");
        it.audioCodec = first.optString("audioCodec");
        String res = first.optString("videoResolution");
        it.resolution = res.matches("\\d+") ? res + "p" : res;
        it.bitrate = first.optInt("bitrate");
        it.durationMs = m.optLong("duration");
        it.resumeMs = m.optLong("viewOffset");
        return it;
    }

    String directUrl(Item item) {
        return base + item.partKey;
    }

    /**
     * Starts a conversion. Plex answers some players with HTTP 400 and gives no reason, so each variant is tried
     * and logged. The result names the one that worked.
     */
    Stream startConversion(Item item, Quality quality, long fromMs, Log log) throws IOException {
        IOException last = null;
        for (String variant : VARIANTS) {
            String session = UUID.randomUUID().toString();
            Map<String, String> p = conversionParams(item, quality, variant, session, fromMs);
            String query = PlexHttp.query(p);
            Map<String, String> headers = conversionHeaders(variant, session);
            try {
                if (!"minimal".equals(variant)) {
                    log.line("decision (" + variant + "): " + decision(PlexHttp.json("GET",
                        base + "/video/:/transcode/universal/decision?" + query, headers, 20000)));
                }
                String start = base + "/video/:/transcode/universal/start.m3u8?" + query;
                String url = mediaPlaylist(start, PlexHttp.text("GET", start, headers, "*/*", 30000));
                Stream s = new Stream();
                s.url = url;
                s.session = session;
                s.variant = variant;
                log.line("start (" + variant + "): ok");
                return s;
            } catch (IOException e) {
                log.line("conversion (" + variant + ") failed: " + e.getMessage());
                last = e;
                stopConversion(session);
            }
        }
        throw last == null ? new IOException("No variant") : last;
    }

    Map<String, String> conversionHeaders(String variant, String session) {
        Map<String, String> h = PlexHttp.headers(clientId, token);
        if (!"android".equals(variant)) h.put("X-Plex-Platform", "Chrome");
        h.put("X-Plex-Session-Identifier", session);
        return h;
    }

    Map<String, String> conversionParams(Item item, Quality q, String variant, String session, long fromMs) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("path", "/library/metadata/" + item.key);
        p.put("mediaIndex", "0");
        p.put("partIndex", "0");
        p.put("protocol", "hls");
        p.put("fastSeek", "1");
        p.put("offset", String.valueOf(fromMs / 1000));
        p.put("copyts", "1");
        p.put("maxVideoBitrate", String.valueOf(q.kbps));
        p.put("videoResolution", q.size);
        p.put("session", session);
        if (!"minimal".equals(variant)) {
            p.put("hasMDE", "1");
            p.put("directPlay", "0");
            p.put("directStream", "1");
            p.put("directStreamAudio", "1");
            p.put("subtitles", "none");
            p.put("location", "lan");
            p.put("videoQuality", "100");
            p.put("X-Plex-Client-Profile-Name", "Generic");
            p.put("X-Plex-Client-Profile-Extra",
                "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts"
                    + "&videoCodec=h264&audioCodec=aac&replace=true)");
        }
        // Plex reads these from the address on some versions and from the headers on others. Never the token.
        p.put("X-Plex-Platform", "android".equals(variant) ? "Android" : "Chrome");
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
        StringBuilder sb = new StringBuilder();
        for (String k : new String[] {"generalDecisionCode", "generalDecisionText", "transcodeDecisionCode",
                "transcodeDecisionText"}) {
            if (mc.has(k)) sb.append(sb.length() > 0 ? ", " : "").append(mc.optString(k));
        }
        JSONArray meta = mc.optJSONArray("Metadata");
        JSONObject m = meta == null ? null : meta.optJSONObject(0);
        JSONArray media = m == null ? null : m.optJSONArray("Media");
        JSONObject md = media == null ? null : media.optJSONObject(0);
        JSONArray parts = md == null ? null : md.optJSONArray("Part");
        JSONObject part = parts == null ? null : parts.optJSONObject(0);
        JSONArray streams = part == null ? null : part.optJSONArray("Stream");
        for (int i = 0; streams != null && i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            if (s == null || s.optInt("streamType") > 2 || !s.has("decision")) continue;
            sb.append(s.optInt("streamType") == 1 ? "; video " : "; audio ").append(s.optString("decision"))
                .append(' ').append(s.optString("codec"));
        }
        return sb.length() == 0 ? "empty" : sb.toString();
    }

    /**
     * Tells Plex what plays and where. Returns the reason when Plex wants the playback to end, otherwise null.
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
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    Map<String, String> sessionHeaders(String session) {
        Map<String, String> h = PlexHttp.headers(clientId, token);
        h.put("X-Plex-Session-Identifier", session);
        return h;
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
