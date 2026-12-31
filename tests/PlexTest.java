// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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
            library();
            conversion();
            playlists();
            timeline();
            recovery();
            same("Short", TestView.clip(" Short "));
            same("", TestView.clip(null));
            check(TestView.clip(new String(new char[90]).replace('\0', 'x')).length() == 40, "header text length");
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

    private static void library() throws Exception {
        List<PlexServer.Shelf> shelves = new PlexServer(url, "SERVER", "client").shelves();
        same(2, shelves.size());
        PlexServer.Item ep = shelves.get(0).items.get(0);
        same("Show S01E02 – Pilot", ep.title);
        PlexServer.Item movie = shelves.get(1).items.get(0);
        same(1, shelves.get(1).items.size());
        same("Film (1999)", movie.title);
        same("1080p · h264 · ac3 · mkv · 8.5 Mbit/s", movie.tech());
        same(url + "/library/parts/1/file.mkv", new PlexServer(url, "SERVER", "client").directUrl(movie));
    }

    private static void conversion() throws Exception {
        PlexServer s = new PlexServer(url, "SERVER", "client");
        PlexServer.Item item = s.shelves().get(1).items.get(0);
        for (int n = 0; n < 3; n++) {
            refuse = n;
            requests.clear();
            List<String> log = new ArrayList<>();
            PlexServer.Stream st = s.startConversion(item, PlexServer.QUALITIES[1], 90_500, log::add);
            same(PlexServer.VARIANTS[n], st.variant);
            same(url + "/video/:/transcode/universal/session/abc/base/index.m3u8", st.url);
            same((long) n, requests.stream().filter(r -> r.contains("/universal/stop")).count());
            if (n < 2) check(log.toString().contains("video transcode h264; audio copy aac"), "decision: " + log);
            check(requests.stream().anyMatch(r -> r.contains("start.m3u8") && r.contains("videoResolution=1280x720") && r.contains("&offset=90&")
                && r.contains("path=%2Flibrary%2Fmetadata%2F7")), "start parameters");
        }
        refuse = 3;
        try {
            s.startConversion(item, PlexServer.QUALITIES[1], 0, x -> { });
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
        PlexServer.Item item = s.shelves().get(1).items.get(0);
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

    private static void answer(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String full = x.getRequestURI().toString();
        String token = x.getRequestHeaders().getFirst("X-Plex-Token");
        requests.add(full);
        if (full.contains("SERVER") || full.contains("ACCOUNT")) leaks.add(full);
        if (path.equals("/identity") && token != null) leaks.add("identity");
        String film = "{'ratingKey':'7','type':'movie','title':'Film','year':1999,'duration':1000,'viewOffset':500,'Media':[{'bitrate':8500,"
            + "'videoCodec':'h264','audioCodec':'ac3','container':'mkv','videoResolution':'1080',"
            + "'Part':[{'key':'/library/parts/1/file.mkv'}]}]}";
        int code = 200;
        String body;
        if (path.equals("/api/v2/pins")) body = "{'id':5,'code':'AB12','expiresIn':900}";
        else if (path.equals("/api/v2/pins/5")) body = polls++ == 0 ? "{'authToken':null}" : "{'authToken':'ACCOUNT'}";
        else if (path.equals("/api/v2/resources")) {
            String conn = "'connections':[{'local':true,'uri':'https://127.0.0.1:1','address':'127.0.0.1','port':"
                + x.getLocalAddress().getPort() + "}]}";
            body = "[{'provides':'client'},{'provides':'server','owned':false,'clientIdentifier':'mine','accessToken':'WRONG',"
                + conn + ",{'provides':'server','owned':true,'clientIdentifier':'other','accessToken':'WRONG'," + conn
                + ",{'provides':'server','owned':true,'name':'Home','clientIdentifier':'mine','accessToken':'SERVER'," + conn + "]";
        } else if (path.equals("/identity")) body = "{'MediaContainer':{'machineIdentifier':'mine'}}";
        else if (!"SERVER".equals(token)) {
            code = 401;
            body = "";
        } else if (path.equals("/library/onDeck")) {
            body = "{'MediaContainer':{'Metadata':[{'ratingKey':'8','type':'episode','title':'Pilot',"
                + "'grandparentTitle':'Show','parentIndex':1,'index':2,'Media':[{'Part':[{'key':'/p'}]}]}]}}";
        } else if (path.equals("/library/sections")) {
            body = "{'MediaContainer':{'Directory':[{'key':'1','type':'movie','title':'Films'},"
                + "{'key':'2','type':'artist','title':'Music'}]}}";
        } else if (path.equals("/library/sections/1/all")) {
            body = "{'MediaContainer':{'Metadata':[" + film + ",{'ratingKey':'9','title':'No file'}]}}";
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
