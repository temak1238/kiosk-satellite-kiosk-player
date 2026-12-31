// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Small HTTP client. The token only ever travels as a header, so it cannot end up in a logged address. */
final class PlexHttp {
    static final String PRODUCT = "Video Player for Kiosk Satellite";
    static final String VERSION = "0.1.1";
    private static final int MAX_BYTES = 16 * 1024 * 1024;

    static final class StatusException extends IOException {
        final int code;

        StatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    private PlexHttp() {}

    static Map<String, String> headers(String clientId, String token) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-Plex-Product", PRODUCT);
        h.put("X-Plex-Version", VERSION);
        h.put("X-Plex-Client-Identifier", clientId);
        h.put("X-Plex-Platform", "Android");
        h.put("X-Plex-Device", "Kiosk Satellite");
        h.put("X-Plex-Device-Name", "Kiosk Satellite");
        if (token != null && !token.isEmpty()) h.put("X-Plex-Token", token);
        return h;
    }

    static String text(String method, String url, Map<String, String> headers, String accept, int timeoutMs)
            throws IOException {
        return new String(bytes(method, url, headers, accept, timeoutMs), "UTF-8");
    }

    static byte[] bytes(String method, String url, Map<String, String> headers, String accept, int timeoutMs)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            // A redirect could carry the token to another host.
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", accept);
            for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new StatusException(code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > MAX_BYTES) throw new IOException("Response too large");
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    static JSONObject json(String method, String url, Map<String, String> headers, int timeoutMs) throws IOException {
        try {
            return new JSONObject(text(method, url, headers, "application/json", timeoutMs));
        } catch (JSONException e) {
            throw new IOException("Unexpected response");
        }
    }

    static String query(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> p : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(encode(p.getKey())).append('=').append(encode(p.getValue()));
        }
        return sb.toString();
    }

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
