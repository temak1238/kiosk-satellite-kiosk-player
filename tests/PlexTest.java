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
            library();
            tracks();
            conversion();
            playlists();
            timeline();
            recovery();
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
        same("2026-12-23", videos.get(0).day);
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

    private static int polls;
    /** Answers like a server that only knows the "On Deck" list. */
    private static volatile boolean oldServer;

    private static void answer(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String full = x.getRequestURI().toString();
        String token = x.getRequestHeaders().getFirst("X-Plex-Token");
        requests.add(full);
        if (full.contains("SERVER") || full.contains("ACCOUNT") || full.contains("USERTOKEN")) leaks.add(full);
        if (path.equals("/identity") && token != null) leaks.add("identity");
        String film = "{'ratingKey':'7','type':'movie','title':'Film','year':1999,'duration':1000,'viewOffset':500,'Media':[{"
            + "'Part':[{'id':1,'key':'/library/parts/1/file.mkv','Stream':[{'id':10,'streamType':1,'codec':'h264'},"
            + "{'id':11,'streamType':2,'codec':'ac3'},{'id':12,'streamType':2,'codec':'dca','selected':true},"
            + "{'id':13,'streamType':3,'codec':'pgs'},{'id':14,'streamType':3,'codec':'srt','key':'/library/streams/14'}]}]}]}";
        int code = 200;
        String body;
        if (path.equals("/api/v2/pins")) body = "{'id':5,'code':'AB12','expiresIn':900}";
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
