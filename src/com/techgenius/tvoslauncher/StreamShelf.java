package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Top-10 poster data for the home page below the cards (same source as the Streaming page). */
final class StreamShelf {
    static final class Poster {
        String kind;   // movie | tv
        String id;     // TMDB id
        String title;
        String path;   // TMDB poster path, e.g. /abc.jpg
        String backdropUrl;
    }

    private static final String TMDB = "https://api.themoviedb.org/3";

    private StreamShelf() {}

    /** Blocking; call off the main thread. Empty list when there is no key or the call fails. */
    static List<Poster> top10(Context c, StreamingActivity.Svc s) {
        List<Poster> out = new ArrayList<>();
        try {
            JSONObject cfg = StreamingActivity.readConfig(c);
            String key = cfg == null ? "" : cfg.optString("tmdb_key", "").trim();
            String lang = cfg == null ? "en-US" : cfg.optString("language", "en-US");
            if (key.isEmpty() || s.provider < 0) return out;
            String base = "&with_watch_providers=" + s.provider + "&watch_region=" + s.region
                    + "&with_watch_monetization_types=flatrate&sort_by=popularity.desc";
            List<Poster> movies = discover(key, lang, "movie", base);
            List<Poster> series = discover(key, lang, "tv", base);
            int mi = 0, si = 0;
            while (out.size() < 10 && (mi < movies.size() || si < series.size())) {
                if (si < series.size() && out.size() < 10) out.add(series.get(si++));
                if (mi < movies.size() && out.size() < 10) out.add(movies.get(mi++));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Public discovery only. Never request, persist or infer a Nuvio profile here. */
    static Poster regional(Context c, String language) {
        try {
            JSONObject cfg = StreamingActivity.readConfig(c);
            if (cfg == null) return null;
            String key = cfg.optString("tmdb_key", "").trim();
            if (key.isEmpty()) return null;
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
            String today = fmt.format(new java.util.Date());
            List<Poster> picks = discover(key, "en-US", "movie", "&with_original_language=" + language
                    + "&include_adult=false&sort_by=popularity.desc&primary_release_date.lte=" + today);
            List<Poster> usable = new ArrayList<>();
            for (Poster p : picks) if (p.backdropUrl != null && !p.title.isEmpty()) usable.add(p);
            if (!usable.isEmpty()) return usable.get(java.util.Calendar.getInstance().get(
                    java.util.Calendar.DAY_OF_YEAR) % Math.min(5, usable.size()));
        } catch (Exception unavailable) { /* Offline: keep the local home controls. */ }
        return null;
    }

    private static List<Poster> discover(String key, String lang, String kind, String params) throws Exception {
        List<Poster> out = new ArrayList<>();
        JSONObject o = new JSONObject(get(TMDB + "/discover/" + kind + "?api_key=" + key + "&language=" + lang + params));
        JSONArray a = o.optJSONArray("results");
        if (a == null) return out;
        for (int i = 0; i < a.length() && out.size() < 10; i++) {
            JSONObject r = a.getJSONObject(i);
            String p = r.optString("poster_path", "");
            if (p.isEmpty() || "null".equals(p)) continue;
            Poster x = new Poster();
            x.kind = kind;
            x.id = String.valueOf(r.getInt("id"));
            x.title = r.optString("title", r.optString("name", ""));
            x.path = p;
            String backdrop = r.optString("backdrop_path", "");
            if (backdrop.startsWith("/")) x.backdropUrl = "https://image.tmdb.org/t/p/w1280" + backdrop;
            out.add(x);
        }
        return out;
    }

    /** Opens the title's Nuvio detail page (resolves the IMDb id first); falls back to launching Nuvio. */
    static void openInNuvio(final Context c, final Poster p) {
        new Thread(() -> {
            String imdb = "";
            try {
                JSONObject cfg = StreamingActivity.readConfig(c);
                String key = cfg == null ? "" : cfg.optString("tmdb_key", "").trim();
                imdb = new JSONObject(get(TMDB + "/" + p.kind + "/" + p.id + "/external_ids?api_key=" + key))
                        .optString("imdb_id", "");
            } catch (Exception ignored) {
            }
            Intent i;
            if (imdb.isEmpty() || "null".equals(imdb)) {
                i = c.getPackageManager().getLaunchIntentForPackage(NuvioNext.PKG);
            } else {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://meta?type="
                        + ("movie".equals(p.kind) ? "movie" : "series") + "&id=" + imdb)).setPackage(NuvioNext.PKG);
            }
            if (i != null) Suggestions.start(c, i);
        }, "nuvio-open").start();
    }

    private static String get(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(8000);
        con.setReadTimeout(15000);
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } finally {
            con.disconnect();
        }
    }
}
