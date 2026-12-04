package com.techgenius.tvoslauncher;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reads Nuvio's own "Continue watching" row, which it publishes to the Android TV provider
 * (Watch Next). Read-only; returns an empty list when Nuvio has published nothing or the
 * provider is unreadable.
 */
final class NuvioNext {
    static final String PKG = "com.nuvio.tv";

    static final class Row {
        String title, episode, art, intentUri;
        long durationMs, positionMs, engaged;

        float progress() {
            return durationMs > 0 && positionMs > 0 ? Math.min(1f, positionMs / (float) durationMs) : 0f;
        }

        int remainingMin() {
            return durationMs > 0 ? (int) Math.max(1, (durationMs - positionMs) / 60000) : -1;
        }
    }

    private NuvioNext() {}

    static List<Row> load(Context c) {
        List<Row> out = new ArrayList<>();
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Uri.parse("content://android.media.tv/watch_next_program"),
                    null, null, null, null);
            if (cur == null) return out;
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
                r.engaged = lng(cur, "last_engagement_time_utc_millis");
                out.add(r);
            }
        } catch (Throwable ignored) {
            // no permission / provider missing: behave as "nothing published"
        } finally {
            if (cur != null) cur.close();
        }
        Collections.sort(out, (a, b) -> Long.compare(b.engaged, a.engaged));
        return out;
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
