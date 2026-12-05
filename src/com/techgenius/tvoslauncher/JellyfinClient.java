package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Minimal Jellyfin audio client for Music mode.
 *
 * Uses Quick Connect instead of a password: the TV shows a six-digit code, the owner approves it from
 * an already signed-in Jellyfin session, and the token that comes back is all this app ever stores.
 *
 * Every call is one-shot and runs on its own thread; callbacks fire on a background thread, so the
 * caller hops to the main looper itself.
 */
final class JellyfinClient {

    static final String BASE = "http://192.168.1.50:8096";

    interface Cb<T> {
        void ok(T value);

        void fail(String error);
    }

    static final class Track {
        final String id;
        final String name;
        final String album;
        final String artist;
        final long ticks;

        Track(String id, String name, String album, String artist, long ticks) {
            this.id = id;
            this.name = name;
            this.album = album;
            this.artist = artist;
            this.ticks = ticks;
        }

        long durationMs() {
            return ticks / 10000L;
        }

        @Override
        public String toString() {
            String a = artist == null || artist.isEmpty() ? "" : " — " + artist;
            return name + a;
        }
    }

    private final SharedPreferences prefs;
    private final String deviceId;
    private String token;
    private String userId;
    private String userName;

    JellyfinClient(Context c) {
        prefs = c.getSharedPreferences("music_mode", Context.MODE_PRIVATE);
        String id = prefs.getString("device_id", null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString("device_id", id).apply();
        }
        deviceId = id;
        token = prefs.getString("token", null);
        userId = prefs.getString("user_id", null);
        userName = prefs.getString("user_name", null);
    }

    String userId() {
        return userId;
    }

    String getJsonBlocking(String path) throws Exception {
        return raw("GET", path, null, true);
    }

    boolean signedIn() {
        return token != null && !token.isEmpty() && userId != null && !userId.isEmpty();
    }

    String userName() {
        return userName;
    }

    String base() {
        return BASE;
    }

    void signOut() {
        token = null;
        userId = null;
        userName = null;
        prefs.edit().remove("token").remove("user_id").remove("user_name").apply();
    }

    // ---------------------------------------------------------------- quick connect

    /** Returns {code, secret}. */
    void quickConnectInitiate(final Cb<String[]> cb) {
        run(() -> {
            try {
                JSONObject o = new JSONObject(raw("POST", "/QuickConnect/Initiate", "{}", false));
                String code = o.optString("Code", "");
                String secret = o.optString("Secret", "");
                if (code.isEmpty() || secret.isEmpty()) throw new IllegalStateException("no code in reply");
                cb.ok(new String[]{code, secret});
            } catch (Exception e) {
                cb.fail(describe(e));
            }
        });
    }

    /** True once the code has been approved. */
    void quickConnectPoll(final String secret, final Cb<Boolean> cb) {
        run(() -> {
            try {
                JSONObject o = new JSONObject(raw("GET",
                        "/QuickConnect/Connect?secret=" + enc(secret), null, false));
                cb.ok(o.optBoolean("Authenticated", false));
            } catch (Exception e) {
                cb.fail(describe(e));
            }
        });
    }

    void quickConnectAuthenticate(final String secret, final Cb<Void> cb) {
        run(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("Secret", secret);
                JSONObject o = new JSONObject(raw("POST", "/Users/AuthenticateWithQuickConnect",
                        body.toString(), false));
                String t = o.optString("AccessToken", "");
                JSONObject u = o.optJSONObject("User");
                String uid = u == null ? "" : u.optString("Id", "");
                String name = u == null ? "" : u.optString("Name", "");
                if (t.isEmpty() || uid.isEmpty()) throw new IllegalStateException("no token in reply");
                token = t;
                userId = uid;
                userName = name;
                prefs.edit().putString("token", t).putString("user_id", uid)
                        .putString("user_name", name).apply();
                cb.ok(null);
            } catch (Exception e) {
                cb.fail(describe(e));
            }
        });
    }

    // ---------------------------------------------------------------- library

    void tracks(final Cb<List<Track>> cb) {
        run(() -> {
            try {
                // The api_key query parameter is rejected for /Items on Jellyfin 12.x; the token has
                // to ride in the Authorization header. The stream endpoint still accepts api_key.
                String path = "/Items?Recursive=true&IncludeItemTypes=Audio&SortBy=SortName"
                        + "&Fields=RunTimeTicks,Album,Artists&Limit=2000&userId=" + enc(userId);
                JSONObject o = new JSONObject(raw("GET", path, null, true));
                JSONArray items = o.optJSONArray("Items");
                List<Track> out = new ArrayList<>();
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.getJSONObject(i);
                        JSONArray artists = it.optJSONArray("Artists");
                        String artist = artists != null && artists.length() > 0
                                ? artists.optString(0, "") : it.optString("AlbumArtist", "");
                        out.add(new Track(it.optString("Id"), it.optString("Name"),
                                it.optString("Album"), artist, it.optLong("RunTimeTicks", 0)));
                    }
                }
                cb.ok(out);
            } catch (Exception e) {
                String m = describe(e);
                // An expired or revoked token must send the user back through Quick Connect
                // instead of dead-ending on a library error (401/403 from /Items).
                if (authError(m)) {
                    signOut();
                    cb.fail(SIGNED_OUT);
                } else {
                    cb.fail(m);
                }
            }
        });
    }

    String streamUrl(String itemId) {
        return BASE + "/Audio/" + itemId + "/stream?static=true&api_key=" + enc(token);
    }

    // ---------------------------------------------------------------- plumbing

    private String raw(String method, String path, String body, boolean useToken) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(6000);
        c.setReadTimeout(12000);
        c.setRequestProperty("Accept", "application/json");
        String auth = "MediaBrowser Client=\"tvOS Launcher\", Device=\"Hisense TV\","
                + " DeviceId=\"" + deviceId + "\", Version=\"1.0\"";
        if (useToken && token != null) auth += ", Token=\"" + token + "\"";
        c.setRequestProperty("Authorization", auth);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes("UTF-8"));
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
        }
        c.disconnect();
        if (code >= 400) throw new IllegalStateException("HTTP " + code + " " + sb);
        return sb.toString();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Failure code meaning the stored token was rejected and has been cleared. */
    static final String SIGNED_OUT = "signed_out";

    private static boolean authError(String m) {
        return m != null && (m.contains("HTTP 401") || m.contains("HTTP 403"));
    }

    private static String describe(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    private static void run(Runnable r) {
        Thread t = new Thread(r, "jellyfin");
        t.setDaemon(true);
        t.start();
    }
}
