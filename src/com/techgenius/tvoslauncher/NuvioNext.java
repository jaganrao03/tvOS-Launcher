package com.techgenius.tvoslauncher;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reads Nuvio's own "Continue watching" row, which it publishes to the Android TV provider
 * (Preview Programs on 1.2 and Watch Next on older clients). Read-only; returns an empty list when Nuvio has published nothing or the
 * provider is unreadable.
 */
final class NuvioNext {
    static final String PKG = "com.nuvio.tv";

    static final class Row {
        String title, episode, art, intentUri;
        long durationMs, positionMs, engaged, weight;

        float progress() {
            return durationMs > 0 && positionMs > 0 ? Math.min(1f, positionMs / (float) durationMs) : 0f;
        }

        int remainingMin() {
            // Nuvio uses a 100,000 ms placeholder for percentage-only progress.
            if (weight > 0 && durationMs == 100_000) return -1;
            return durationMs > 0 ? (int) Math.max(1, (durationMs - positionMs) / 60000) : -1;
        }
    }

    private NuvioNext() {}

    // The 1.2 parser accepts a TMDB parameter; no extra network lookup is needed on OK.
    static String titleUri(String kind, String id) {
        if (id == null || !id.matches("[1-9][0-9]*")) return null;
        if (!"movie".equals(kind) && !"tv".equals(kind)) return null;
        return "nuvio://meta?type=" + ("tv".equals(kind) ? "series" : "movie") + "&tmdb=" + id;
    }

    static List<Row> load(Context c) {
        List<Row> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        read(c, "preview_program", out, seen);
        read(c, "watch_next_program", out, seen);
        // Nuvio ranks its preview channel by weight, not Watch Next's engagement clock.
        Collections.sort(out, (a, b) -> a.weight == b.weight
                ? Long.compare(b.engaged, a.engaged) : Long.compare(b.weight, a.weight));
        return out;
    }

    private static void read(Context c, String table, List<Row> out, java.util.Set<String> seen) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Uri.parse("content://android.media.tv/" + table),
                    null, null, null, null);
            if (cur == null) return;
            while (cur.moveToNext()) {
                if (!PKG.equals(str(cur, "package_name"))) continue;
                Row r = new Row();
                r.title = str(cur, "title");
                if (r.title == null || r.title.isEmpty()) continue;
                String sn = str(cur, "season_display_number"), en = str(cur, "episode_display_number");
                if (sn != null && en != null && !sn.isEmpty() && !en.isEmpty()) r.episode = "S" + sn + " E" + en;
                String poster = str(cur, "poster_art_uri"), thumb = str(cur, "thumbnail_uri");
                r.art = thumb != null && !thumb.isEmpty() ? thumb : poster;
                r.intentUri = str(cur, "intent_uri");
                r.durationMs = lng(cur, "duration_millis");
                r.positionMs = lng(cur, "last_playback_position_millis");
                if ("preview_program".equals(table)) r.weight = lng(cur, "weight");
                else r.engaged = lng(cur, "last_engagement_time_utc_millis");
                if (seen.add(r.title + "\u0000" + r.episode)) out.add(r);
            }
        } catch (RuntimeException ignored) {
            // no permission / provider missing: behave as "nothing published"
        } finally {
            if (cur != null) cur.close();
        }
    }

    private static String str(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        try { return i < 0 ? null : c.getString(i); } catch (Throwable t) { return null; }
    }

    private static long lng(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        try { return i < 0 || c.isNull(i) ? 0 : c.getLong(i); } catch (Throwable t) { return 0; }
    }
}
