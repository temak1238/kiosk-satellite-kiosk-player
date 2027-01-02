// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs the Plex code against a pretend server on this computer. */
public final class PlexTest {
    private static final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> leaks = Collections.synchronizedList(new ArrayList<>());
    /** Start calls the pretend server refuses before it accepts one. */
    private static volatile int refuse;
    private static volatile String playlist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nsession/abc/base/index.m3u8\n";
    private static String url;

    public static void main(String[] args) throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", PlexTest::answer);
        http.start();
        url = "http://127.0.0.1:" + http.getAddress().getPort();
        try {
            signIn();
            homeUsers();
            viewers();
            youtube();
            google();
            library();
            tracks();
            following();
            conversion();
            playlists();
            timeline();
            recovery();
            music();
            countdown();
            voice();
            same("Short", BrowseView.clip(" Short "));
            same("", BrowseView.clip(null));
            Item season = Item.parse(new JSONObject("{'ratingKey':'1','type':'season','title':'Season 4','index':4}"));
            same(T.s("Staffel 4", "Season 4"), season.seasonName());
            season.title = "Specials";
            same("Specials", season.seasonName());
            check(BrowseView.clip(new String(new char[90]).replace('\0', 'x')).length() == 40, "header text length");
        } finally {
            http.stop(0);
        }
        check(leaks.isEmpty(), "token in an address or sent without need: " + leaks);
        System.out.println("PlexTest: all tests passed");
    }

    private static void signIn() throws Exception {
        PlexAccount a = new PlexAccount(url, "client");
        PlexAccount.Pin pin = a.createPin();
        same("AB12", pin.code);
        check(a.poll(pin) == null, "first poll has no token");
        same("ACCOUNT", a.poll(pin));
        PlexAccount.Choice c = a.findServer("ACCOUNT", "");
        same(url, c.url);
        same("SERVER", c.token);
        same("mine", c.machineId);
        same("SERVER", a.findServer("ACCOUNT", url).token);
        try {
            a.findServer("ACCOUNT", "http://127.0.0.1:1");
            check(false, "unreachable address must fail");
        } catch (IOException expected) {
            // Fine.
        }
        JSONArray conns = new JSONArray("[{'local':false,'uri':'https://r'},{'local':true,'uri':'https://l',"
            + "'address':'10.0.0.5','port':32400},{'relay':true,'uri':'https://relay'},{'local':false,'uri':'http://bad'}]");
        same(Arrays.asList("https://l", "http://10.0.0.5:32400", "https://r"), PlexAccount.addresses(conns));
    }

    private static void homeUsers() throws Exception {
        PlexAccount a = new PlexAccount(url, "client");
        List<PlexAccount.HomeUser> users = a.homeUsers("ACCOUNT");
        same(2, users.size());
        same("Children", users.get(0).name);
        check(!users.get(0).pin && users.get(1).pin, "who has a PIN");
        same("SERVER", a.userAccess("ACCOUNT", "kid", null, "mine").token);
        same("Children", a.userAccess("ACCOUNT", "kid", null, "mine").name);
        requests.clear();
        for (String pin : new String[] {null, "0000"}) {
            try {
                a.userAccess("ACCOUNT", "adult", pin, "mine");
                check(false, "needs the right PIN");
            } catch (PlexAccount.PinException e) {
                same(pin != null, e.wrong);
            }
        }
        check(requests.stream().filter(r -> r.contains("/switch")).count() == 1, "no switch without a PIN");
        same("SERVER", a.userAccess("ACCOUNT", "adult", "1234", "mine").token);
        for (String[] bad : new String[][] {{"gone", "mine"}, {"kid", "elsewhere"}}) {
            try {
                a.userAccess("ACCOUNT", bad[0], null, bad[1]);
                check(false, "must fail for " + bad[0]);
            } catch (PlexAccount.PinException e) {
                check(false, "not a PIN problem");
            } catch (IOException expected) {
                // Fine.
            }
        }
    }

    private static Map<String, Object> row(String person, String plex, Object locks) {
        Map<String, Object> m = new HashMap<>();
        m.put("person", person);
        m.put("plexUser", plex);
        m.put("locks", locks);
        return m;
    }

    private static void viewers() {
        same(Viewer.Kind.ACCOUNT, Viewer.of(null, "", "person.a").kind);
        same(Viewer.Kind.ACCOUNT, Viewer.of(new ArrayList<>(), "", null).kind);
        List<Object> rows = Arrays.asList(row("person.child", "kid", true), row("person.adult", "adult", false),
            row("person.second_child", "kid", null), row("", "adult", false), row("person.half", "", false));
        Viewer child = Viewer.of(rows, "", "person.child");
        same("kid", child.plexUser);
        check(child.locks && Viewer.of(rows, "", "person.second_child").locks, "the lock counts for children");
        check(child.same(Viewer.of(rows, "", "person.second_child")), "both share one Plex user");
        check(!Viewer.of(rows, "", "person.adult").locks, "but not for adults");
        same(Viewer.Kind.UNKNOWN, Viewer.of(rows, "", null).kind);
        // Guests, unknown people and half-filled rows never reach the main account.
        for (String who : new String[] {"", "person.other", "person.half", Viewer.GUEST}) {
            same(Viewer.Kind.NOBODY, Viewer.of(rows, "", who).kind);
            check(Viewer.of(rows, "", who).locks, "locked for " + who);
        }
        // A guest gets exactly what was chosen, always with the lock.
        same("kid", Viewer.of(rows, "kid", Viewer.GUEST).plexUser);
        check(Viewer.of(rows, "adult", Viewer.GUEST).locks, "the lock counts for guests");
        same(Viewer.Kind.NOBODY, Viewer.of(rows, Viewer.NONE, Viewer.GUEST).kind);
        same(Viewer.Kind.NOBODY, Viewer.of(null, Viewer.NONE, Viewer.GUEST).kind);
        same(Viewer.Kind.NOBODY, Viewer.of(rows, "kid", "").kind);
        same(Viewer.Kind.ACCOUNT, Viewer.of(null, "kid", "person.adult").kind);
        same(Viewer.Kind.NOBODY, Viewer.of(Arrays.asList(row("", "", null)), "", "person.adult").kind);
    }

    private static void youtube() throws Exception {
        String base = "https://www.youtube.com/feeds/videos.xml?";
        String id = "UCabcdefghijklmnopqrstuv";
        for (String in : new String[] {id, " " + id + " ", "https://www.youtube.com/channel/" + id + "/videos"}) {
            same(base + "channel_id=" + id, YouTube.feed(in));
        }
        same(base + "playlist_id=PL0123456789", YouTube.feed("https://www.youtube.com/watch?v=abcdefghijk&list=PL0123456789&index=2"));
        same(base + "playlist_id=PL0123456789", YouTube.feed("PL0123456789"));
        for (String in : new String[] {"", "https://www.youtube.com/@name", "UCtooshort", "PL0123456789&x=<"}) {
            check(YouTube.feed(in) == null, "no feed for " + in);
        }
        String entry = "<entry><yt:videoId>%s</yt:videoId><title>A &amp; B</title><link rel=\"alternate\" href=\"https://www.youtube.com/%s\"/>"
            + "<author><name>Channel</name></author><published>2026-12-23T20:00:01+00:00</published></entry>";
        List<YouTube.Video> videos = YouTube.parse("<?xml version=\"1.0\"?><feed xmlns:yt=\"http://www.youtube.com/xml/schemas/2015\" "
            + "xmlns=\"http://www.w3.org/2005/Atom\"><title>Feed</title>" + String.format(entry, "abcdefghi-_", "watch?v=abcdefghi-_")
            + String.format(entry, "ABCDEFGHIJK", "shorts/ABCDEFGHIJK") + String.format(entry, "';alert(1)", "watch") + "</feed>");
        same(2, videos.size());
        same("A & B", videos.get(0).title);
        same("Channel", videos.get(0).channel);
        same("2026-12-23", videos.get(0).day());
        check(!videos.get(0).isShort && videos.get(1).isShort, "Shorts are known by their link");
        try {
            YouTube.page("';alert(1)//", 0, "de");
            check(false, "must refuse an odd ID");
        } catch (IllegalArgumentException expected) {
            // Fine.
        }

        Map<String, Object> all = new HashMap<>();
        all.put("name", "For all");
        all.put("source", id);
        Map<String, Object> adults = new HashMap<>(all);
        adults.put("name", "Adults");
        adults.put("adults", true);
        List<Object> rows = Arrays.asList(all, adults);
        List<Object> people = Arrays.asList(row("person.child", "kid", true), row("person.adult", "adult", false));
        same(1, YouTube.sources(rows, Viewer.of(people, "kid", "person.child")).size());
        same(1, YouTube.sources(rows, Viewer.of(people, "kid", Viewer.GUEST)).size());
        same(2, YouTube.sources(rows, Viewer.of(people, "kid", "person.adult")).size());
        same(0, YouTube.sources(rows, Viewer.of(people, "", "person.other")).size());
        same(0, YouTube.sources(rows, Viewer.of(people, "", null)).size());
        same(2, YouTube.sources(rows, Viewer.of(null, "", "person.child")).size());
    }

    private static void google() throws Exception {
        java.io.File file = java.io.File.createTempFile("google", ".json");
        file.delete();
        Google g = new Google(url + "/auth", url + "/api", file);
        check(!g.configured(), "nothing set up yet");
        g.client("ID", "GSECRET");
        Google.Code code = g.start();
        same("ABCD-EFGH", code.user);
        check(!g.poll(code, "person.a"), "still waiting");
        check(g.poll(code, "person.a") && g.signedIn("person.a"), "signed in");
        same("My channel", g.name("person.a"));
        check(!g.signedIn("person.b"), "only that person");

        // A new start reads the account back and gets a new access with it.
        g = new Google(url + "/auth", url + "/api", file);
        g.client("ID", "GSECRET");
        check(g.signedIn("person.a"), "kept after a restart");
        List<Google.Collection> subs = g.subscriptions("person.a");
        same(1, subs.size());
        same("UCabcdefghijklmnopqrstuv", subs.get(0).id);
        same("LL", g.playlists("person.a").get(0).id);
        same("PLmine", g.playlists("person.a").get(1).id);
        List<YouTube.Video> list = g.playlist("person.a", "PLmine");
        same(1, list.size());
        same("2026-01-02", list.get(0).day());
        same("Tom & \"Jerry\"", g.search("person.a", "tom & jerry").get(0).title);
        same("UCabcdefghijklmnopqrstuv", g.channelId("somebody"));
        requests.clear();
        same("UCabcdefghijklmnopqrstuv", g.channelId("somebody"));
        check(requests.isEmpty(), "a name is only looked up once");
        check(new Google(url, url, null).channelId("somebody") == null, "no lookup without an account");
        try {
            g.playlist("person.a", "QUOTA");
            check(false, "must fail");
        } catch (IOException e) {
            check(e.getMessage().contains("Google"), e.getMessage());
        }
        try {
            g.subscriptions("person.b");
            check(false, "no account");
        } catch (Google.SignedOutException expected) {
            // Fine.
        }
        g.signOut("person.a");
        check(!g.signedIn("person.a") && requests.stream().anyMatch(r -> r.endsWith("/revoke")), "access is given back");
        check(!new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8").contains("REFRESH"), "and gone from the file");
        file.delete();

        same("name.x", YouTube.handle("https://www.youtube.com/@name.x/videos"));
        same("name", YouTube.handle("@name"));
        check(YouTube.handle("someone@example.com") == null, "a mail address is no channel");
        check(YouTube.isPicture("https://i.ytimg.com/vi/a/b.jpg") && YouTube.isPicture("https://yt3.ggpht.com/a"), "pictures");
        check(!YouTube.isPicture("https://evil.example/i.ytimg.com/") && !YouTube.isPicture("http://i.ytimg.com/a"), "foreign pictures");

        List<Object> people = Arrays.asList(row("person.child", "kid", true), row("person.adult", "adult", false));
        same("person.adult", Viewer.of(people, "adult", "person.adult").googleAccount());
        for (String who : new String[] {"person.child", Viewer.GUEST, "", "person.other"}) {
            check(Viewer.of(people, "adult", who).googleAccount() == null, "no Google account for " + who);
        }
        same("everyone", Viewer.of(null, "", "person.child").googleAccount());
    }

    private static void library() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        List<PlexServer.Shelf> home = s.home();
        same("9", home.get(0).items.get(0).key);
        check(requests.stream().noneMatch(r -> r.contains("onDeck")), "removed titles stay away");
        oldServer = true;
        home = s.home();
        oldServer = false;
        same(3, home.size());
        check(home.get(0).resume && !home.get(1).resume, "only the first shelf continues");
        Item ep = home.get(0).items.get(0);
        check(ep.fullTitle().startsWith("Show · S1 ") && ep.fullTitle().endsWith("2 · Pilot"), ep.fullTitle());
        same("20", ep.showKey);
        same("/show-thumb", ep.poster);
        same("Film", home.get(1).items.get(0).title);
        same("Series", home.get(2).items.get(0).title);
        check(requests.stream().anyMatch(r -> r.contains("sort=episode.addedAt")), "newest episodes first");
        PlexServer.Page page = s.page(s.sections().get(0), "titleSort", 60, 60);
        same(200, page.total);
        same(1, s.search("fi lm").size());
        check(requests.stream().anyMatch(r -> r.endsWith("query=fi%20lm")), "search text");
        same("8", s.nextEpisode("20"));
        check(s.nextEpisode("21") == null, "no next episode");
        same(url + "/photo/:/transcode?width=10&height=20&minSize=1&upscale=1&url=%2Fa%3Fb", s.imageUrl("/a?b", 10, 20));
    }

    private static void tracks() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        Item it = s.details("7");
        check(it.playable(), "playable");
        same(url + "/library/parts/1/file.mkv", s.directUrl(it));
        same(2, it.embedded(Item.AUDIO));
        same("dca", it.selected(Item.AUDIO).codec);
        same(1, it.ordinal(it.selected(Item.AUDIO)));
        check(it.selected(Item.SUBTITLE) == null, "no subtitle chosen");
        it.select(Item.SUBTITLE, 14);
        same(-1, it.ordinal(it.selected(Item.SUBTITLE)));
        same(url + "/library/streams/14?encoding=utf-8", s.subtitleUrl(it.selected(Item.SUBTITLE)));
        it.select(Item.SUBTITLE, 13);
        same(0, it.ordinal(it.selected(Item.SUBTITLE)));
        requests.clear();
        s.selectStream(it, Item.SUBTITLE, 0);
        same("/library/parts/1?allParts=1&subtitleStreamID=0", requests.get(0));
    }

    private static void following() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        Item one = s.details("e11");
        // A half marker without an end is left out.
        same(3, one.markers.size());
        check(one.markerAt(4_000) == null && one.markerAt(5_000).intro && one.markerAt(88_000).intro, "during the intro");
        check(one.markerAt(89_000) == null, "too late to be worth it");
        Item.Marker first = one.markerAt(800_000);
        Item.Marker second = one.markerAt(900_000);
        check(!first.intro && !one.last(first, one.durationMs), "a scene follows the first credits");
        check(one.last(second, one.durationMs), "nothing follows the last ones");
        check(!one.last(one.markerAt(5_000), 90_000), "an intro never ends an episode");
        Item two = s.following(one);
        same("e12", two.key);
        Item three = s.following(two);
        same("e21", three.key);
        check(three.playable(), "comes with its file");
        check(s.following(three) == null, "nothing after the last one");
        check(s.following(s.details("e01")) == null, "specials lead nowhere");
    }

    private static void conversion() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        Item item = s.details("7");
        Plan plan = new Plan();
        check(plan.direct(), "starts with the original");
        plan.badAudio = true;
        check(!plan.direct() && plan.copyVideo(), "only the audio is converted");
        List<String> order = plan.variants();
        for (int n = 0; n < order.size(); n++) {
            refuse = n;
            requests.clear();
            List<String> log = new ArrayList<>();
            PlexServer.Converted c = s.convert(item, plan, 90_500, log::add);
            same(order.get(n), c.variant);
            same(url + "/video/:/transcode/universal/session/abc/base/index.m3u8", c.url);
            same((long) n, requests.stream().filter(r -> r.contains("/universal/stop")).count());
            check(requests.stream().anyMatch(r -> r.contains("start.m3u8") && r.contains("&offset=90&")
                && r.contains("subtitles=none") && r.contains("path=%2Flibrary%2Fmetadata%2F7")), "start parameters");
            if (n < 3) check(log.toString().contains("video transcode h264; audio copy aac"), "decision: " + log);
        }
        check(s.conversionParams(item, plan, "copy", "x", 0).toString().contains("videoCodec=h264,hevc"), "HEVC passes");
        plan.quality = Plan.QUALITIES.get(1);
        same("android", plan.variants().get(0));
        same("1280x720", s.conversionParams(item, plan, "android", "x", 0).get("videoResolution"));
        plan.quality = null;
        plan.badVideo = true;
        item.select(Item.SUBTITLE, 13);
        same("0", s.conversionParams(item, plan, "android", "x", 0).get("directStream"));
        same("burn", s.conversionParams(item, plan, "android", "x", 0).get("subtitles"));
        refuse = 3;
        try {
            s.convert(item, plan, 0, x -> { });
            check(false, "must fail when every variant is refused");
        } catch (IOException e) {
            same("HTTP 400", e.getMessage());
        }
        refuse = 0;
    }

    private static void playlists() throws Exception {
        same("http://a:1/x/start.m3u8?q=1",
            PlexServer.mediaPlaylist("http://a:1/x/start.m3u8?q=1", "#EXTM3U\n#EXTINF:3,\n0.ts\n"));
        for (String bad : new String[] {"<html>", "#EXTM3U\n", "#EXTM3U\nhttp://evil/index.m3u8\n"}) {
            try {
                PlexServer.mediaPlaylist("http://a:1/start.m3u8", bad);
                check(false, "must refuse " + bad);
            } catch (IOException expected) {
                // Fine.
            }
        }
    }

    private static void timeline() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        Item item = s.details("7");
        same(500L, item.resumeMs);
        requests.clear();
        check(s.timeline(item, "abc", "playing", 700, -1) == null, "playing goes on");
        same("/:/timeline?ratingKey=7&key=%2Flibrary%2Fmetadata%2F7&identifier=com.plexapp.plugins.library"
            + "&state=playing&time=700&duration=1000", requests.get(0));
        same("2006 Ended by the server", s.timeline(item, "abc", "paused", 700, 900));
    }

    private static void recovery() {
        for (int status : new int[] {0, 500, 503}) check(Recovery.worthRetrying(status, false), "retry " + status);
        for (int status : new int[] {401, 403, 404}) check(!Recovery.worthRetrying(status, false), "no retry " + status);
        check(Recovery.worthRetrying(404, true), "a lost conversion starts again");
        check(!Recovery.worthRetrying(401, true), "a refused token does not");
        Recovery r = new Recovery();
        for (int i = 0; i < 5; i++) check(r.next() > 0, "attempt " + i);
        same(-1L, r.next());
        r.tick(true, 0);
        r.tick(true, 29_000);
        same(-1L, r.next());
        r.tick(true, 30_000);
        r.tick(true, 60_000);
        same(500L, r.next());
        same(6, r.total());
    }

    private static void music() {
        List<String> done = new ArrayList<>();
        Music m = new Music(new Music.Control() {
            @Override public void music(String command) { done.add(command); }
            @Override public void pauseVideo() { done.add("pause video"); }
        });
        // Music, then a short video: pause once, then go on.
        m.music(true, 0);
        m.videoPlays(1_000);
        m.videoPlays(1_500);
        m.music(false, 2_000);
        m.videoClosed(true, 60_000);
        same(Arrays.asList("pause", "play"), done);
        // A video without music changes nothing.
        done.clear();
        m.music(false, 0);
        m.videoPlays(0);
        m.videoClosed(true, 10);
        same(Arrays.asList(), done);
        // The music comes back neither after a long movie nor when it is not wanted.
        for (long end : new long[] {20 * 60_000, 5_000}) {
            done.clear();
            m.music(true, 0);
            m.videoPlays(0);
            m.music(false, 100);
            m.videoClosed(end > 5_000, end);
            same(Arrays.asList("pause"), done);
        }
        // Music asked for during a video wins and is left alone afterwards.
        done.clear();
        m.videoPlays(0);
        m.music(true, 10_000);
        m.videoPaused();
        m.videoClosed(true, 20_000);
        same(Arrays.asList("pause video"), done);
        // Going on with that video pauses the music again. A late "playing" right after that is no new wish.
        done.clear();
        m.videoPlays(30_000);
        m.music(false, 30_100);
        m.music(true, 30_200);
        same(Arrays.asList("pause"), done);
    }

    private static void asked(String command, String title, String type) {
        Voice.Request r = Voice.parse(command);
        check(r != null, "not understood: " + command);
        same(title, r.title);
        same(String.valueOf(type), String.valueOf(r.type));
    }

    private static Item named(String key, String type, String title) {
        return Item.parse(new JSONObject().put("ratingKey", key).put("type", type).put("title", title));
    }

    private static String picked(String asked, Item... results) {
        Voice.Found f = Voice.pick(Arrays.asList(results), Voice.parse(asked));
        return f.play == null ? "of " + f.choices.size() : f.play.key;
    }

    private static void voice() throws Exception {
        asked("Spiele Sintel im Player.", "Sintel", null);
        asked("spiel mir bitte die Serie Paw Patrol auf dem Kiosk-Player ab", "Paw Patrol", "show");
        asked("Starte den Film Die Eiskönigin zwei im Kioskplayer", "Die Eiskönigin zwei", "movie");
        asked("Play Catch Me If You Can on the player!", "Catch Me If You Can", null);
        asked("Please play the movie The Player on the Kiosk Player", "The Player", "movie");
        asked("Spiele „Ready Player One“ im Player", "Ready Player One", null);
        for (String other : new String[] {"", "Spiele Sintel", "Spiele Musik von Queen", "Schalte das Licht im Büro an",
                "Wie spät ist es?", "Spiele im Player", "Was läuft im Player", "Player", "Spiele Musik im Wohnzimmer"}) {
            check(Voice.parse(other) == null, "not for the player: " + other);
        }
        check(Voice.parse("Spiele " + new String(new char[300]).replace('\0', 'x') + " im Player") == null, "far too long");
        Item one = named("1", "movie", "Die Eiskönigin – Völlig unverfroren");
        Item two = named("2", "movie", "Die Eiskönigin II");
        Item show = named("3", "show", "Sintel");
        Item film = named("4", "movie", "Sintel");
        same("2", picked("Spiele Eiskönigin zwei im Player", one, two));
        same("of 2", picked("Spiele Eiskönigin im Player", one, two));
        same("1", picked("Spiele Eiskönigin im Player", one));
        // The same title in two places of the answer is still one title.
        same("4", picked("Spiele Sintel im Player", film, film, two));
        same("of 2", picked("Spiele Sintel im Player", film, show));
        same("3", picked("Spiele die Serie Sintel im Player", film, show));
        // Speech recognition writes what it knows.
        Item opal = named("5", "show", "Outback Opal Hunters");
        same("5", picked("Spiele Outback Opel Hunters im Player ab.", opal));
        same("5", picked("Spiele Outback Opel Hunters im Player", film, opal));
        same("of 2", picked("Spiele Outback Opel Hunters im Player", opal, named("6", "show", "Outback Opels Hunters")));
        same("6", picked("Spiele Titanik im Player", named("6", "movie", "Titanic")));
        same("6", picked("Spiele Paw Petrol im Player", named("6", "show", "PAW Patrol – Helfer auf vier Pfoten")));
        same("6", picked("Spiele Spiderman im Player", named("6", "movie", "Spider-Man"), named("7", "movie", "Spider-Man 2")));
        same("of 1", picked("Spiele Cars im Player", named("6", "movie", "Cats")));
        same("of 1", picked("Spiele Cars zwei im Player", named("6", "movie", "Cars 3")));
        same("of 1", picked("Spiele Cars zwei im Player", named("6", "movie", "Cars")));
        same("of 1", picked("Spiele Hunters Outback im Player", opal));
        // Plex also finds what only sounds alike.
        same("of 1", picked("Spiele Titanic im Player", film));
        same("of 0", picked("Spiele Titanic im Player"));

        PlexServer s = new PlexServer(url, "SERVER", "client");
        Voice.Found f = s.find(new Voice.Request("film", null));
        same("7", f.play.key);
        check(f.play.playable() && f.play.resumeMs == 500, "comes with its file and place");
        same("8", s.goOn("20").key);
        same("e11", s.goOn("show").key);
        check(s.goOn("21") == null, "a show without episodes");
    }

    private static void countdown() {
        Countdown c = new Countdown();
        check(!c.running() && !c.due(0) && !c.alert(0) && c.minutes(0) == 0, "no countdown");
        long min = 60_000;
        c.start(10 * min, 1_000);
        same(10, c.minutes(1_000));
        same(10, c.minutes(1_500));
        same(9, c.minutes(1_000 + min));
        // At the start, five minutes before the end and during the last minute.
        check(c.alert(1_000) && c.alert(10_000) && !c.alert(11_000), "notice at the start");
        long end = 1_000 + 10 * min;
        check(!c.alert(end - 5 * min - 1) && c.alert(end - 5 * min) && !c.alert(end - 5 * min + 10_000), "notice at five minutes");
        check(!c.alert(end - min - 1) && c.alert(end - min) && c.alert(end), "notice in the last minute");
        same(T.s("Noch 5 min, dann ist Schluss", "Videos end in 5 min"), c.text(end - 5 * min));
        same(T.s("Noch 1 min, dann ist Schluss", "Videos end in 1 min"), c.text(end - min));
        same(T.s("Noch 45 s, dann ist Schluss", "Videos end in 45 s"), c.text(end - 45_000));
        same(1, c.minutes(end - 1));
        check(!c.due(end - 1) && c.due(end), "due at the end");
        // A video that starts meanwhile shows it again.
        c.remind(end - 3 * min);
        check(c.alert(end - 3 * min) && !c.alert(end - 3 * min + 10_000), "notice for a new video");
        c.cancel();
        check(!c.running() && !c.due(end) && c.minutes(end) == 0, "called off");
        // A restart after the end closes the lock at once, and a changed clock cannot stretch it for ever.
        c.start(0, 5_000);
        check(c.due(5_000), "due after a restart");
        c.start(Long.MAX_VALUE / 2, 0);
        same(Countdown.MAX_MINUTES, c.minutes(0));
    }

    private static String episode(String key) {
        String season = key.substring(1, 2);
        return "{'ratingKey':'" + key + "','type':'episode','title':'T','grandparentRatingKey':'show','parentRatingKey':'s" + season
            + "','parentIndex':" + season + ",'index':" + key.substring(2) + ",'Marker':[{'type':'intro','startTimeOffset':5000,'endTimeOffset':90000},{'type':'intro','startTimeOffset':5},"
            + "{'type':'credits','startTimeOffset':800000,'endTimeOffset':820000},{'type':'credits','startTimeOffset':900000,'endTimeOffset':995000}],'duration':1000000,"
            + "'Media':[{'Part':[{'id':3,'key':'/f'}]}]}";
    }

    private static int googlePolls;

    private static String[] google(String path, String query, String form, String bearer) {
        String ok = "200";
        if (path.equals("/auth/device/code")) {
            return new String[] {form.contains("client_id=ID") && form.contains("youtube.readonly") ? ok : "401",
                "{'device_code':'DEV','user_code':'ABCD-EFGH','verification_url':'https://www.google.com/device','expires_in':1800,'interval':5}"};
        }
        if (path.equals("/auth/token")) {
            if (!form.contains("client_secret=GSECRET")) return new String[] {"401", "{'error':'invalid_client'}"};
            if (form.contains("device_code=DEV")) {
                return googlePolls++ == 0 ? new String[] {"428", "{'error':'authorization_pending'}"}
                    : new String[] {ok, "{'access_token':'GACCESS','refresh_token':'REFRESH','expires_in':3600}"};
            }
            return form.contains("refresh_token=REFRESH") ? new String[] {ok, "{'access_token':'GACCESS','expires_in':3600}"}
                : new String[] {"400", "{'error':'invalid_grant'}"};
        }
        if (path.equals("/auth/revoke")) return new String[] {ok, "{}"};
        if (!bearer.equals("Bearer GACCESS")) return new String[] {"401", "{'error':{'status':'UNAUTHENTICATED'}}"};
        String id = "UCabcdefghijklmnopqrstuv";
        switch (path.substring(path.lastIndexOf('/') + 1)) {
            case "channels": return new String[] {ok, query.contains("forHandle=@somebody") ? "{'items':[{'id':'" + id + "'}]}"
                : "{'items':[{'id':'x','snippet':{'title':'My channel'}}]}"};
            case "subscriptions": return new String[] {ok, "{'items':[{'id':'sub','snippet':{'title':'Channel','resourceId':{'channelId':'"
                + id + "'},'thumbnails':{'default':{'url':'https://yt3.ggpht.com/a'}}}}]}"};
            case "playlists": return new String[] {ok, "{'items':[{'id':'PLmine','snippet':{'title':'Mine'}}]}"};
            case "playlistItems": return query.contains("QUOTA")
                ? new String[] {"403", "{'error':{'errors':[{'reason':'quotaExceeded'}]}}"}
                : new String[] {ok, "{'items':[{'snippet':{'title':'Private video'},'contentDetails':{'videoId':'abcdefghij1'}},"
                    + "{'snippet':{'title':'V','videoOwnerChannelTitle':'C'},'contentDetails':{'videoId':'abcdefghij2','videoPublishedAt':'2026-01-02T00:00:00Z'}}]}"};
            case "search": return new String[] {ok, "{'items':[{'id':{'videoId':'abcdefghij3'},'snippet':{'title':'Tom &amp; &quot;Jerry&quot;','channelTitle':'C'}}]}"};
            default: return new String[] {"404", "{}"};
        }
    }

    private static int polls;
    /** Answers like a server that only knows the "On Deck" list. */
    private static volatile boolean oldServer;

    private static void answer(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String full = x.getRequestURI().toString();
        String token = x.getRequestHeaders().getFirst("X-Plex-Token");
        requests.add(full);
        if (full.contains("SERVER") || full.contains("ACCOUNT") || full.contains("USERTOKEN")) leaks.add(full);
        if (full.contains("GSECRET") || full.contains("REFRESH") || full.contains("GACCESS")) leaks.add(full);
        if (path.equals("/identity") && token != null) leaks.add("identity");
        String film = "{'ratingKey':'7','type':'movie','title':'Film','year':1999,'duration':1000,'viewOffset':500,'Media':[{"
            + "'Part':[{'id':1,'key':'/library/parts/1/file.mkv','Stream':[{'id':10,'streamType':1,'codec':'h264'},"
            + "{'id':11,'streamType':2,'codec':'ac3'},{'id':12,'streamType':2,'codec':'dca','selected':true},"
            + "{'id':13,'streamType':3,'codec':'pgs'},{'id':14,'streamType':3,'codec':'srt','key':'/library/streams/14'}]}]}]}";
        int code = 200;
        String body;
        if (path.startsWith("/auth/") || path.startsWith("/api/youtube/")) {
            String form = new String(x.getRequestBody().readAllBytes(), "UTF-8");
            String bearer = String.valueOf(x.getRequestHeaders().getFirst("Authorization"));
            String[] answer = google(path, String.valueOf(x.getRequestURI().getQuery()), form, bearer);
            code = Integer.parseInt(answer[0]);
            body = answer[1];
        } else if (path.equals("/api/v2/pins")) body = "{'id':5,'code':'AB12','expiresIn':900}";
        else if (path.equals("/api/v2/pins/5")) body = polls++ == 0 ? "{'authToken':null}" : "{'authToken':'ACCOUNT'}";
        else if (path.equals("/api/v2/home/users")) {
            body = "{'users':[{'uuid':'kid','title':'Children','protected':false},"
                + "{'uuid':'adult','title':'Adult','protected':true},{'title':'no id'}]}";
        } else if (path.endsWith("/switch")) {
            boolean ok = "ACCOUNT".equals(token) && (path.contains("/kid/") || full.endsWith("?pin=1234"));
            code = ok ? 201 : 403;
            body = ok ? "{'authToken':'USERTOKEN'}" : "";
        } else if (path.equals("/api/v2/resources") && "USERTOKEN".equals(token)) {
            body = "[{'provides':'server','owned':false,'clientIdentifier':'other','accessToken':'WRONG'},"
                + "{'provides':'server','owned':false,'clientIdentifier':'mine','accessToken':'SERVER'}]";
        } else if (path.equals("/api/v2/resources")) {
            String conn = "'connections':[{'local':true,'uri':'https://127.0.0.1:1','address':'127.0.0.1','port':"
                + x.getLocalAddress().getPort() + "}]}";
            body = "[{'provides':'client'},{'provides':'server','owned':false,'clientIdentifier':'mine','accessToken':'WRONG',"
                + conn + ",{'provides':'server','owned':true,'clientIdentifier':'other','accessToken':'WRONG'," + conn
                + ",{'provides':'server','owned':true,'name':'Home','clientIdentifier':'mine','accessToken':'SERVER'," + conn + "]";
        } else if (path.equals("/identity")) body = "{'MediaContainer':{'machineIdentifier':'mine'}}";
        else if (!"SERVER".equals(token)) {
            code = 401;
            body = "";
        } else if (path.equals("/hubs/continueWatching/items")) {
            code = oldServer ? 404 : 200;
            body = oldServer ? "" : "{'MediaContainer':{'Metadata':[{'ratingKey':'9','type':'movie','title':'Kept'}]}}";
        } else if (path.equals("/library/onDeck")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'8','type':'episode','title':'Pilot',"
                + "'grandparentRatingKey':'20','grandparentThumb':'/show-thumb','grandparentTitle':'Show','parentIndex':1,'index':2,'Media':[{'Part':[{'key':'/p'}]}]}]}}";
        } else if (path.equals("/library/sections")) {
            body = "{'MediaContainer':{'Directory':[{'key':'1','type':'movie','title':'Films'},"
                + "{'key':'2','type':'artist','title':'Music'},{'key':'3','type':'show','title':'Series'}]}}";
        } else if (path.equals("/library/sections/1/all")) {
            body = "{'MediaContainer':{'totalSize':200,'Metadata':[" + film + ",{'ratingKey':'9','title':'Odd'}]}}";
        } else if (path.equals("/library/sections/3/all")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'20','type':'show','title':'Series'}]}}";
        } else if (path.equals("/hubs/search")) {
            body = "{'MediaContainer':{'Hub':[{'type':'actor','Metadata':[" + film + "]},{'type':'movie','Metadata':[" + film + "]}]}}";
        } else if (path.equals("/library/metadata/7")) {
            body = "{'MediaContainer':{'Metadata':[" + film + "]}}";
        } else if (path.equals("/library/metadata/20")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'20','OnDeck':{'Metadata':{'ratingKey':'8'}}}]}}";
        } else if (path.equals("/library/metadata/8")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'8','type':'episode','title':'Pilot','Media':[{'Part':[{'key':'/p'}]}]}]}}";
        } else if (path.equals("/library/metadata/show")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'show'}]}}";
        } else if (path.equals("/library/metadata/21/children")) {
            body = "{'MediaContainer':{'size':0}}";
        } else if (path.equals("/library/metadata/show/children")) {
            // Not in order, and with a season that has no files yet.
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'s0','type':'season','index':0},{'ratingKey':'s2','type':'season','index':2},"
                + "{'ratingKey':'s1','type':'season','index':1},{'ratingKey':'s3','type':'season','index':3}]}}";
        } else if (path.matches("/library/metadata/s[0-3]/children")) {
            String season = path.substring(19, 20);
            body = "{'MediaContainer':{'Metadata':[" + ("0".equals(season) ? episode("e01") : "1".equals(season)
                ? episode("e11") + "," + episode("e12") : "2".equals(season) ? episode("e21") : "") + "]}}";
        } else if (path.matches("/library/metadata/e[0-9]{2}")) {
            body = "{'MediaContainer':{'Metadata':[" + episode(path.substring(18)) + "]}}";
        } else if (path.equals("/library/metadata/21")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'21'}]}}";
        } else if (path.endsWith("/decision")) {
            body = "{'MediaContainer':{'generalDecisionCode':1001,'Metadata':[{'Media':[{'Part':[{'Stream':["
                + "{'streamType':1,'decision':'transcode','codec':'h264'},{'streamType':2,'decision':'copy','codec':'aac'}]}]}]}]}}";
        } else if (path.equals("/:/timeline")) {
            if (!"abc".equals(x.getRequestHeaders().getFirst("X-Plex-Session-Identifier"))) leaks.add("no session");
            body = full.contains("paused")
                ? "{'MediaContainer':{'terminationCode':2006,'terminationText':'Ended by the server'}}"
                : "{'MediaContainer':{'size':0}}";
        } else if (path.endsWith("/start.m3u8")) {
            code = refuse-- > 0 ? 400 : 200;
            body = playlist;
        } else body = "";
        if (body.startsWith("{") || body.startsWith("[")) {
            body = body.startsWith("{") ? new JSONObject(body).toString() : new JSONArray(body).toString();
        }
        byte[] data = body.getBytes("UTF-8");
        x.sendResponseHeaders(code, data.length == 0 ? -1 : data.length);
        if (data.length > 0) x.getResponseBody().write(data);
        x.close();
    }

    private static void same(Object expected, Object actual) {
        check(expected.equals(actual), "expected " + expected + " but got " + actual);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
