// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Google accounts, one for each person, with read access to YouTube through the official interface. The user brings
 * their own Google Cloud project. Accounts are kept in the private folder of the plugin and never leave the kiosk.
 */
final class Google {
    private static final String SCOPE = "https://www.googleapis.com/auth/youtube.readonly";

    static final class Code {
        String device;
        String user;
        String url;
        long expiresIn;
        long interval;
    }

    /** A channel or a playlist of the account. */
    static final class Collection {
        String id;
        String title;
        String picture;
    }

    /** Google no longer accepts the saved sign-in. */
    static final class SignedOutException extends IOException {
        SignedOutException() {
            super(T.s("Die Google-Anmeldung ist abgelaufen. Bitte neu anmelden.", "The Google sign-in expired. Please sign in again."));
        }
    }

    private static final class Answer {
        int status;
        JSONObject json;
    }

    private static final class Access {
        String token;
        long until;
    }

    private final String authBase;
    private final String apiBase;
    private final File file;
    private final Map<String, Access> access = new HashMap<>();
    private volatile String clientId = "";
    private volatile String clientSecret = "";
    private JSONObject saved = new JSONObject();

    /** @param file where the accounts are kept, or null to keep them in memory only */
    Google(String authBase, String apiBase, File file) {
        this.authBase = authBase;
        this.apiBase = apiBase;
        this.file = file;
        if (file == null || !file.isFile()) return;
        try (InputStream in = new FileInputStream(file)) {
            saved = new JSONObject(new String(read(in), "UTF-8"));
        } catch (IOException | JSONException e) {
            // A damaged file only means signing in again.
        }
    }

    synchronized void client(String id, String secret) {
        if (id.equals(clientId) && secret.equals(clientSecret)) return;
        clientId = id;
        clientSecret = secret;
        access.clear();
    }

    boolean configured() {
        return !clientId.isEmpty() && !clientSecret.isEmpty();
    }

    // Accounts

    private JSONObject part(String name) {
        JSONObject o = saved.optJSONObject(name);
        if (o == null) {
            o = new JSONObject();
            put(saved, name, o);
        }
        return o;
    }

    private static void put(JSONObject o, String key, Object value) {
        try {
            o.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    synchronized boolean signedIn(String person) {
        return configured() && part("accounts").has(person);
    }

    synchronized String name(String person) {
        JSONObject a = part("accounts").optJSONObject(person);
        return a == null ? "" : a.optString("name");
    }

    private synchronized void save() throws IOException {
        if (file == null) return;
        file.getParentFile().mkdirs();
        File next = new File(file.getPath() + ".new");
        try (OutputStream out = new FileOutputStream(next)) {
            out.write(saved.toString().getBytes("UTF-8"));
        }
        if (!next.renameTo(file) && !(file.delete() && next.renameTo(file))) throw new IOException("Cannot save the sign-in");
    }

    Code start() throws IOException {
        Answer a = post("/device/code", "client_id", clientId, "scope", SCOPE);
        if (a.status != 200) {
            throw new IOException(T.s("Google lehnt die Client-ID ab. Der Typ muss „Fernseher und Geräte mit begrenzter Eingabe“ sein.",
                "Google refuses the client ID. Its type must be \"TVs and Limited Input devices\".") + reason(a));
        }
        Code c = new Code();
        c.device = a.json.optString("device_code");
        c.user = a.json.optString("user_code");
        c.url = a.json.optString("verification_url", "https://www.google.com/device");
        c.expiresIn = a.json.optLong("expires_in", 1800);
        c.interval = Math.max(5, a.json.optLong("interval", 5));
        if (c.device.isEmpty() || c.user.isEmpty()) throw new IOException("Google sent no code");
        return c;
    }

    /** True once the person entered the code. Then the account is saved. */
    boolean poll(Code code, String person) throws IOException {
        Answer a = post("/token", "client_id", clientId, "client_secret", clientSecret, "device_code", code.device,
            "grant_type", "urn:ietf:params:oauth:grant-type:device_code");
        String error = a.json.optString("error");
        if ("authorization_pending".equals(error)) return false;
        if ("slow_down".equals(error)) {
            code.interval += 5;
            return false;
        }
        if ("access_denied".equals(error)) throw new IOException(T.s("Die Anmeldung wurde abgelehnt", "The sign-in was refused"));
        if ("expired_token".equals(error)) throw new IOException(T.s("Der Code ist abgelaufen", "The code expired"));
        String refresh = a.json.optString("refresh_token");
        if (a.status != 200 || refresh.isEmpty()) {
            throw new IOException(T.s("Google hat die Anmeldung nicht bestätigt", "Google did not confirm the sign-in") + reason(a));
        }
        JSONObject account = new JSONObject();
        put(account, "refresh", refresh);
        synchronized (this) {
            put(part("accounts"), person, account);
            remember(person, a.json);
        }
        try {
            JSONObject me = Item.first(get(person, "channels", "part", "snippet", "mine", "true").optJSONArray("items"));
            JSONObject snippet = me == null ? null : me.optJSONObject("snippet");
            put(account, "name", snippet == null ? "Google" : snippet.optString("title"));
        } catch (IOException e) {
            // Without this the interface is not turned on in the project, so nothing else would work either.
            forget(person);
            throw e;
        }
        save();
        return true;
    }

    private void remember(String person, JSONObject json) {
        Access x = new Access();
        x.token = json.optString("access_token");
        x.until = System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 60) * 1000;
        access.put(person, x);
    }

    private synchronized void forget(String person) {
        part("accounts").remove(person);
        access.remove(person);
    }

    /** Takes the access back at Google too. */
    void signOut(String person) throws IOException {
        String refresh;
        synchronized (this) {
            JSONObject a = part("accounts").optJSONObject(person);
            refresh = a == null ? "" : a.optString("refresh");
            forget(person);
            save();
        }
        if (!refresh.isEmpty()) post("/revoke", "token", refresh);
    }

    private String token(String person) throws IOException {
        String refresh;
        synchronized (this) {
            Access x = access.get(person);
            if (x != null && System.currentTimeMillis() < x.until) return x.token;
            JSONObject a = part("accounts").optJSONObject(person);
            if (a == null) throw new SignedOutException();
            refresh = a.optString("refresh");
        }
        Answer a = post("/token", "client_id", clientId, "client_secret", clientSecret, "refresh_token", refresh,
            "grant_type", "refresh_token");
        if ("invalid_grant".equals(a.json.optString("error"))) {
            forget(person);
            save();
            throw new SignedOutException();
        }
        if (a.status != 200) throw new IOException(T.s("Google antwortet nicht wie erwartet", "Unexpected answer from Google") + reason(a));
        synchronized (this) {
            remember(person, a.json);
            return access.get(person).token;
        }
    }

    // YouTube

    /** The channels the person follows, those with something new first. */
    List<Collection> subscriptions(String person) throws IOException {
        return collections(get(person, "subscriptions", "part", "snippet", "mine", "true", "maxResults", "50", "order", "unread"));
    }

    /** The person's own playlists, liked videos first. */
    List<Collection> playlists(String person) throws IOException {
        List<Collection> out = new ArrayList<>();
        Collection liked = new Collection();
        liked.id = "LL";
        liked.title = T.s("Videos, die ich mag", "Liked videos");
        liked.picture = "";
        out.add(liked);
        out.addAll(collections(get(person, "playlists", "part", "snippet", "mine", "true", "maxResults", "50")));
        return out;
    }

    private static List<Collection> collections(JSONObject answer) {
        List<Collection> out = new ArrayList<>();
        JSONArray items = answer.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            JSONObject s = it == null ? null : it.optJSONObject("snippet");
            if (s == null) continue;
            Collection c = new Collection();
            JSONObject target = s.optJSONObject("resourceId");
            c.id = target != null ? target.optString("channelId") : it.optString("id");
            c.title = s.optString("title");
            JSONObject pictures = s.optJSONObject("thumbnails");
            JSONObject p = pictures == null ? null : pictures.optJSONObject("medium");
            if (p == null && pictures != null) p = pictures.optJSONObject("default");
            c.picture = p == null ? "" : p.optString("url");
            if (!c.id.isEmpty()) out.add(c);
        }
        return out;
    }

    /** Up to 50 videos of a playlist, private ones of the person included. */
    List<YouTube.Video> playlist(String person, String id) throws IOException {
        List<YouTube.Video> out = new ArrayList<>();
        JSONArray items = get(person, "playlistItems", "part", "snippet,contentDetails", "playlistId", id, "maxResults", "50")
            .optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            JSONObject s = it == null ? null : it.optJSONObject("snippet");
            JSONObject d = it == null ? null : it.optJSONObject("contentDetails");
            // Deleted and foreign private videos come without a channel.
            if (s == null || d == null || s.optString("videoOwnerChannelTitle").isEmpty()) continue;
            add(out, d.optString("videoId"), s.optString("title"), s.optString("videoOwnerChannelTitle"),
                d.optString("videoPublishedAt"));
        }
        return out;
    }

    /** Google allows 100 searches a day for each project, so this only runs when the person asks for it. */
    List<YouTube.Video> search(String person, String text) throws IOException {
        List<YouTube.Video> out = new ArrayList<>();
        JSONArray items = get(person, "search", "part", "snippet", "type", "video", "videoEmbeddable", "true",
            "safeSearch", "moderate", "maxResults", "50", "q", text).optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            JSONObject s = it == null ? null : it.optJSONObject("snippet");
            JSONObject id = it == null ? null : it.optJSONObject("id");
            if (s == null || id == null) continue;
            add(out, id.optString("videoId"), plain(s.optString("title")), plain(s.optString("channelTitle")), s.optString("publishedAt"));
        }
        return out;
    }

    private static void add(List<YouTube.Video> out, String id, String title, String channel, String published) {
        if (!YouTube.validId(id)) return;
        YouTube.Video v = new YouTube.Video();
        v.id = id;
        v.title = title;
        v.channel = channel;
        v.published = published;
        out.add(v);
    }

    /** Search results come with HTML entities in their titles. */
    static String plain(String s) {
        return s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** The channel ID behind an @name, looked up once with any account of this kiosk. Null when nobody is signed in. */
    String channelId(String handle) throws IOException {
        String person;
        synchronized (this) {
            String known = part("handles").optString(handle);
            if (!known.isEmpty()) return known;
            if (!configured() || !part("accounts").keys().hasNext()) return null;
            person = part("accounts").keys().next();
        }
        JSONObject c = Item.first(get(person, "channels", "part", "id", "forHandle", "@" + handle).optJSONArray("items"));
        if (c == null) throw new IOException(T.s("Diesen Kanal gibt es nicht: @", "This channel does not exist: @") + handle);
        synchronized (this) {
            put(part("handles"), handle, c.optString("id"));
            save();
        }
        return c.optString("id");
    }

    // Requests

    private JSONObject get(String person, String what, String... params) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token(person));
        Answer a = request("GET", apiBase + "/youtube/v3/" + what + "?" + PlexHttp.query(map(params)), headers, null);
        if (a.status == 200) return a.json;
        if (a.status == 401) {
            synchronized (this) {
                access.remove(person);
            }
        }
        String why = reason(a);
        if (why.contains("quota") || why.contains("rateLimit")) {
            throw new IOException(T.s("Das Tageslimit von Google ist erreicht. Morgen geht es weiter.",
                "Google's daily limit is reached. It works again tomorrow."));
        }
        if (why.contains("accessNotConfigured") || why.contains("SERVICE_DISABLED")) {
            throw new IOException(T.s("Im Google-Projekt ist die „YouTube Data API v3“ nicht eingeschaltet.",
                "The \"YouTube Data API v3\" is not turned on in the Google project."));
        }
        throw new IOException(T.s("YouTube hat die Anfrage abgelehnt", "YouTube refused the request") + why);
    }

    private Answer post(String path, String... params) throws IOException {
        return request("POST", authBase + path, new HashMap<>(), PlexHttp.query(map(params)));
    }

    private static Map<String, String> map(String... params) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < params.length; i += 2) m.put(params[i], params[i + 1]);
        return m;
    }

    /** Only the short code of an error. Never the whole answer, which could hold something secret. */
    private static String reason(Answer a) {
        Object e = a.json.opt("error");
        String r = e instanceof String ? (String) e : "";
        if (e instanceof JSONObject) {
            JSONObject first = Item.first(((JSONObject) e).optJSONArray("errors"));
            r = first == null ? ((JSONObject) e).optString("status") : first.optString("reason");
        }
        return " (" + a.status + (r.matches("[A-Za-z_]{1,40}") ? ", " + r : "") + ")";
    }

    private static Answer request(String method, String url, Map<String, String> headers, String form) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(15_000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            if (form != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(form.getBytes("UTF-8"));
                }
            }
            Answer a = new Answer();
            a.status = c.getResponseCode();
            a.json = new JSONObject();
            try (InputStream in = a.status < 400 ? c.getInputStream() : c.getErrorStream()) {
                if (in != null) a.json = new JSONObject(new String(read(in), "UTF-8"));
            } catch (JSONException e) {
                if (a.status == 200 && !url.endsWith("/revoke")) throw new IOException("Unexpected answer from Google");
            }
            return a;
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() > 4 * 1024 * 1024) throw new IOException("Answer too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
