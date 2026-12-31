// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Chosen YouTube channels and playlists. Reads the public feeds YouTube offers for them, which need no key and hold
 * the latest 15 videos. Nothing here searches YouTube or reads its pages.
 */
final class YouTube {
    static final class Video {
        String id;
        String title;
        String channel;
        /** Time of publication, such as 2026-12-23T20:00:01+00:00. */
        String published = "";
        boolean isShort;

        String day() {
            return published.length() >= 10 ? published.substring(0, 10) : "";
        }

        String picture() {
            return "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg";
        }
    }

    /** One row of the "youtube" setting. */
    static final class Source {
        String name;
        /** Null when the link names no channel or playlist. */
        String feed;
        /** The name of a link such as youtube.com/@name, which needs a lookup. */
        String handle;
    }

    static final class Shelf {
        String title;
        /** Set instead of videos when the feed could not be read. */
        String problem;
        List<Video> videos = new ArrayList<>();
    }

    private static final class Cached {
        long at;
        List<Video> videos;
    }

    private static final long FRESH_MS = 10 * 60_000;
    private static final Pattern LIST = Pattern.compile("[?&]list=([A-Za-z0-9_-]{10,64})");
    private static final Pattern CHANNEL = Pattern.compile("(?:^|/channel/)(UC[A-Za-z0-9_-]{22})(?:[/?#]|$)");
    private static final Pattern PLAYLIST = Pattern.compile("^(?:PL|UU|OL|FL)[A-Za-z0-9_-]{8,62}$");
    private static final Pattern VIDEO = Pattern.compile("[A-Za-z0-9_-]{11}");

    private static final Pattern HANDLE = Pattern.compile("(?:^|youtube\\.com/)@([^/?#\\s]{3,60})");

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final Google google;
    /** Reads many feeds at once without flooding the kiosk's network. */
    private final ExecutorService readers = Executors.newFixedThreadPool(8);

    YouTube(Google google) {
        this.google = google;
    }

    void close() {
        readers.shutdownNow();
    }

    static boolean validId(String id) {
        return VIDEO.matcher(id).matches();
    }

    /** Pictures only come from the servers YouTube uses for them. */
    static boolean isPicture(String url) {
        return url.matches("https://(i[0-9]*\\.ytimg\\.com|yt[0-9]*\\.(ggpht|googleusercontent)\\.com)/.*");
    }

    static String handle(String text) {
        Matcher m = HANDLE.matcher(text.trim());
        return m.find() ? m.group(1) : null;
    }

    /** The feed for a link or an ID, or null. Handles such as @name do not name the channel ID a feed needs. */
    static String feed(String text) {
        String t = text.trim();
        Matcher m = LIST.matcher(t);
        if (m.find()) return "https://www.youtube.com/feeds/videos.xml?playlist_id=" + m.group(1);
        m = CHANNEL.matcher(t);
        if (m.find()) return "https://www.youtube.com/feeds/videos.xml?channel_id=" + m.group(1);
        return PLAYLIST.matcher(t).matches() ? "https://www.youtube.com/feeds/videos.xml?playlist_id=" + t : null;
    }

    /** What one viewer may see. "Adults only" rows are for people without the parental lock. */
    static List<Source> sources(Object rows, Viewer viewer) {
        List<Source> out = new ArrayList<>();
        if (!(rows instanceof List) || viewer.kind == Viewer.Kind.NOBODY || viewer.kind == Viewer.Kind.UNKNOWN) return out;
        for (Object o : (List<?>) rows) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> row = (Map<?, ?>) o;
            boolean adults = Boolean.TRUE.equals(row.get("adults"));
            if (adults && viewer.kind == Viewer.Kind.USER && viewer.locks) continue;
            Source s = new Source();
            s.name = String.valueOf(row.get("name")).trim();
            s.feed = feed(String.valueOf(row.get("source")));
            if (s.feed == null) s.handle = handle(String.valueOf(row.get("source")));
            out.add(s);
        }
        return out;
    }

    static List<Video> parse(String xml) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            NodeList entries = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")))
                .getElementsByTagNameNS("*", "entry");
            List<Video> out = new ArrayList<>();
            for (int i = 0; i < entries.getLength(); i++) {
                Element e = (Element) entries.item(i);
                Video v = new Video();
                v.id = child(e, "videoId");
                v.title = child(e, "title");
                Node author = e.getElementsByTagNameNS("*", "author").item(0);
                v.channel = author == null ? "" : child((Element) author, "name");
                v.published = child(e, "published");
                NodeList links = e.getElementsByTagNameNS("*", "link");
                for (int k = 0; k < links.getLength(); k++) {
                    v.isShort |= ((Element) links.item(k)).getAttribute("href").contains("/shorts/");
                }
                if (VIDEO.matcher(v.id).matches()) out.add(v);
            }
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unexpected answer from YouTube");
        }
    }

    private static String child(Element e, String name) {
        Node n = e.getElementsByTagNameNS("*", name).item(0);
        return n == null || n.getTextContent() == null ? "" : n.getTextContent().trim();
    }

    /** The latest videos of one feed. */
    List<Video> videos(String feed, boolean hideShorts) throws IOException {
        Cached c = cache.get(feed);
        if (c == null || System.currentTimeMillis() - c.at > FRESH_MS) {
            c = new Cached();
            c.videos = parse(PlexHttp.text("GET", feed, Collections.emptyMap(), "application/atom+xml", 10000));
            c.at = System.currentTimeMillis();
            cache.put(feed, c);
        }
        List<Video> out = new ArrayList<>();
        for (Video v : c.videos) if (!hideShorts || !v.isShort) out.add(v);
        return out;
    }

    /** The newest videos of several channels, mixed. Channels that cannot be read are left out. */
    List<Video> newest(List<Google.Collection> channels, boolean hideShorts, int most) {
        List<Future<List<Video>>> asked = new ArrayList<>();
        for (Google.Collection c : channels) {
            String feed = feed(c.id);
            if (feed != null) asked.add(readers.submit(() -> videos(feed, hideShorts)));
        }
        List<Video> all = new ArrayList<>();
        for (Future<List<Video>> f : asked) {
            try {
                all.addAll(f.get());
            } catch (ExecutionException e) {
                // One unreadable channel does not matter here.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // All feeds use the same time zone, so the text sorts by time.
        Collections.sort(all, (a, b) -> b.published.compareTo(a.published));
        return all.size() > most ? new ArrayList<>(all.subList(0, most)) : all;
    }

    /** Runs on a background thread. A problem with one row leaves the others alone. */
    Shelf shelf(Source s, boolean hideShorts) {
        Shelf out = new Shelf();
        out.title = s.name;
        String feed = s.feed;
        if (feed == null && s.handle != null) {
            try {
                String id = google.channelId(s.handle);
                if (id != null) feed = feed(id);
            } catch (IOException e) {
                out.problem = e.getMessage();
                return out;
            }
        }
        if (feed == null) {
            out.problem = T.s("Der Link nennt keine Kanal-ID. Du findest sie in YouTube auf der Kanalseite unter „mehr“ > „Kanal teilen“ > „Kanal-ID kopieren“.",
                "The link has no channel ID. In YouTube, open the channel page and choose \"more\" > \"Share channel\" > \"Copy channel ID\".");
            return out;
        }
        try {
            out.videos.addAll(videos(feed, hideShorts));
            if (out.videos.isEmpty()) out.problem = T.s("Keine Videos", "No videos");
        } catch (PlexHttp.StatusException e) {
            out.problem = e.code == 404 ? T.s("Diesen Kanal oder diese Wiedergabeliste gibt es nicht, oder sie ist privat.",
                "This channel or playlist does not exist, or it is private.") : "YouTube: " + e.getMessage();
        } catch (IOException e) {
            out.problem = T.s("YouTube ist nicht erreichbar", "YouTube cannot be reached");
        }
        return out;
    }

    /**
     * The page around the official player. It only passes on what the player reports, and nothing covers the player.
     */
    static String page(String videoId, int startSeconds, String language) {
        if (!VIDEO.matcher(videoId).matches()) throw new IllegalArgumentException("Not a video ID");
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<meta name=\"referrer\" content=\"strict-origin-when-cross-origin\">"
            + "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{display:block;width:100%;height:100%;border:0}"
            + "</style></head><body><div id=\"p\"></div><script>\n"
            + "var p, id = '" + videoId + "';\n"
            + "function say(k, v) { try { Kiosk.event(k, String(v)); } catch (e) {} }\n"
            + "function onYouTubeIframeAPIReady() {\n"
            + "  p = new YT.Player('p', {host: 'https://www.youtube-nocookie.com', width: '100%', height: '100%', videoId: id,\n"
            + "    playerVars: {autoplay: 1, playsinline: 1, rel: 0, fs: 1, start: " + Math.max(0, startSeconds) + ", hl: '"
            + ("de".equals(language) ? "de" : "en") + "', origin: location.origin},\n"
            + "    events: {onReady: function () { say('ready', ''); },\n"
            + "      onStateChange: function (e) { say('state', e.data); },\n"
            + "      onError: function (e) { say('error', e.data); }}});\n"
            + "}\n"
            + "setInterval(function () {\n"
            + "  if (!p || !p.getCurrentTime || !p.getVideoData) return;\n"
            + "  say('time', Math.floor(p.getCurrentTime()));\n"
            + "  var d = p.getVideoData();\n"
            + "  if (d && d.video_id && d.video_id !== id) say('other', d.video_id);\n"
            + "}, 1000);\n"
            + "</script><script src=\"https://www.youtube.com/iframe_api\" onerror=\"say('error', 'load')\"></script></body></html>";
    }

    static String errorText(String code) {
        switch (code) {
            case "100": return T.s("Dieses Video gibt es nicht mehr, oder es ist privat.", "This video is gone or private.");
            case "101": case "150": return T.s("Der Kanal erlaubt dieses Video nur auf YouTube selbst.",
                "The channel only allows this video on YouTube itself.");
            case "load": return T.s("YouTube ist nicht erreichbar", "YouTube cannot be reached");
            default: return T.s("YouTube kann das Video nicht abspielen (Fehler ", "YouTube cannot play this video (error ") + code + ")";
        }
    }
}
