// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Sign-in with a code entered at plex.tv/link, then the search for a server this kiosk can reach. */
final class PlexAccount {
    static final class Pin {
        long id;
        String code;
        int expiresIn;
    }

    static final class Choice {
        String url;
        String token;
        String accountToken;
        String machineId;
        String name;
    }

    static final class HomeUser {
        String id;
        String name;
        boolean pin;
        /** Access to the server, only after {@link #userAccess}. */
        String token;
    }

    /** The Plex user has a PIN and none or a wrong one was given. */
    static final class PinException extends IOException {
        final boolean wrong;

        PinException(boolean wrong) {
            super(wrong ? T.s("Die PIN stimmt nicht", "The PIN is wrong") : T.s("PIN nötig", "PIN needed"));
            this.wrong = wrong;
        }
    }

    private final String base;
    private final String clientId;

    PlexAccount(String base, String clientId) {
        this.base = base;
        this.clientId = clientId;
    }

    Pin createPin() throws IOException {
        JSONObject o = PlexHttp.json("POST", base + "/api/v2/pins?strong=false", PlexHttp.headers(clientId, null), 8000);
        Pin p = new Pin();
        p.id = o.optLong("id", -1);
        p.code = o.optString("code");
        p.expiresIn = o.optInt("expiresIn", 900);
        if (p.id < 0 || p.code.isEmpty()) throw new IOException("plex.tv sent no code");
        return p;
    }

    /** The account token once the code was entered, otherwise null. */
    String poll(Pin pin) throws IOException {
        JSONObject o = PlexHttp.json("GET", base + "/api/v2/pins/" + pin.id, PlexHttp.headers(clientId, null), 8000);
        return o.isNull("authToken") || o.optString("authToken").isEmpty() ? null : o.optString("authToken");
    }

    /**
     * Picks the first server that answers with the right identity, own servers before shared ones. The identity
     * check runs without a token, so the token never goes to a device that only happens to use the same address.
     */
    Choice findServer(String accountToken, String wantedUrl) throws IOException {
        Choice c = findServer(resources(accountToken), wantedUrl);
        c.accountToken = accountToken;
        return c;
    }

    private JSONArray resources(String accountToken) throws IOException {
        try {
            return new JSONArray(PlexHttp.text("GET", base + "/api/v2/resources?includeHttps=1&includeRelay=0",
                PlexHttp.headers(clientId, accountToken), "application/json", 10000));
        } catch (JSONException e) {
            throw new IOException("Unexpected response from plex.tv");
        }
    }

    /** The users of the account's Plex Home. */
    List<HomeUser> homeUsers(String accountToken) throws IOException {
        JSONArray list = PlexHttp.json("GET", base + "/api/v2/home/users", PlexHttp.headers(clientId, accountToken), 10000)
            .optJSONArray("users");
        List<HomeUser> out = new ArrayList<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null || o.optString("uuid").isEmpty()) continue;
            HomeUser u = new HomeUser();
            u.id = o.optString("uuid");
            u.name = o.optString("title");
            u.pin = o.optBoolean("protected");
            out.add(u);
        }
        return out;
    }

    /**
     * Access to one server as a user of the Plex Home, with that user's libraries and limits.
     *
     * @param pin null when none was entered
     */
    HomeUser userAccess(String accountToken, String userId, String pin, String machineId) throws IOException {
        HomeUser user = null;
        for (HomeUser u : homeUsers(accountToken)) if (u.id.equals(userId)) user = u;
        if (user == null) {
            throw new IOException(T.s("Diesen Plex-Benutzer gibt es nicht mehr", "This Plex user no longer exists"));
        }
        if (user.pin && pin == null) throw new PinException(false);
        String token;
        try {
            token = PlexHttp.json("POST", base + "/api/v2/home/users/" + PlexHttp.encode(userId) + "/switch"
                + (pin == null ? "" : "?pin=" + PlexHttp.encode(pin)), PlexHttp.headers(clientId, accountToken), 10000)
                .optString("authToken");
        } catch (PlexHttp.StatusException e) {
            if (user.pin && e.code >= 400 && e.code < 500 && e.code != 429) throw new PinException(true);
            throw e;
        }
        if (token.isEmpty() || "null".equals(token)) throw new IOException("plex.tv sent no access for this user");
        JSONArray list = resources(token);
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.optJSONObject(i);
            if (r != null && machineId.equals(r.optString("clientIdentifier")) && !r.optString("accessToken").isEmpty()) {
                user.token = r.optString("accessToken");
                return user;
            }
        }
        throw new IOException(T.s("Dieser Plex-Benutzer darf den Server nicht nutzen", "This Plex user may not use the server"));
    }

    private Choice findServer(JSONArray list, String wantedUrl) throws IOException {
        String wantedId = wantedUrl.isEmpty() ? null : identity(wantedUrl, clientId);
        if (!wantedUrl.isEmpty() && wantedId == null) throw new IOException("No Plex server at " + wantedUrl);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject r = list.optJSONObject(i);
                if (r == null || !r.optString("provides").contains("server")) continue;
                if (r.optBoolean("owned") != (pass == 0)) continue;
                String id = r.optString("clientIdentifier");
                if (id.isEmpty()) continue;
                if (wantedId != null) {
                    if (wantedId.equals(id)) return choice(r, id, wantedUrl);
                    continue;
                }
                for (String url : addresses(r.optJSONArray("connections"))) {
                    if (id.equals(identity(url, clientId))) return choice(r, id, url);
                }
            }
        }
        throw new IOException("No Plex server of this account is reachable");
    }

    private static Choice choice(JSONObject r, String id, String url) {
        Choice c = new Choice();
        c.url = url;
        c.token = r.optString("accessToken");
        c.machineId = id;
        c.name = r.optString("name");
        return c;
    }

    /**
     * Local HTTPS, then the plain local address, then remote HTTPS. The plain address is needed because many
     * home routers refuse to resolve plex.direct names that point into the home network.
     */
    static List<String> addresses(JSONArray connections) {
        Set<String> local = new LinkedHashSet<>();
        Set<String> plain = new LinkedHashSet<>();
        Set<String> remote = new LinkedHashSet<>();
        for (int i = 0; connections != null && i < connections.length(); i++) {
            JSONObject c = connections.optJSONObject(i);
            if (c == null || c.optBoolean("relay")) continue;
            String uri = c.optString("uri");
            if (c.optBoolean("local")) {
                if (uri.startsWith("https://")) local.add(uri);
                String host = c.optString("address");
                if (!host.isEmpty()) {
                    plain.add("http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + c.optInt("port", 32400));
                }
            } else if (uri.startsWith("https://")) {
                remote.add(uri);
            }
        }
        List<String> all = new ArrayList<>(local);
        all.addAll(plain);
        all.addAll(remote);
        return all;
    }

    static String identity(String url, String clientId) {
        try {
            JSONObject mc = PlexHttp.json("GET", url + "/identity", PlexHttp.headers(clientId, null), 3000)
                .optJSONObject("MediaContainer");
            String id = mc == null ? "" : mc.optString("machineIdentifier");
            return id.isEmpty() ? null : id;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
