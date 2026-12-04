package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Streaming page: a service rail (Netflix, Prime, Apple TV+ ...) over Top 10 / Popular / New rows
 * for the focused service, plus a Jellyfin entry with Continue Watching / Next Up / Latest.
 *
 * It is a second "page" of the home screen (Down from the cards row opens it, Back returns). It
 * never replaces the home. Data: TMDB watch-provider discovery for the service rows, the signed-in
 * Jellyfin session for the Jellyfin rows. Picking a TMDB title opens it in Nuvio.
 *
 * Config lives on the device, not in the APK: files/streaming.json (see docs/streaming-config).
 * The TMDB key is read from there and is never compiled in.
 */
public class StreamingActivity extends Activity {

    private static final String TMDB = "https://api.themoviedb.org/3";
    private static final String IMG = "https://image.tmdb.org/t/p/";

    static final class Svc {
        final String name;
        final int provider; // TMDB watch-provider id, -1 = Jellyfin
        final String region;
        final int color;

        Svc(String name, int provider, String region, int color) {
            this.name = name;
            this.provider = provider;
            this.region = region;
            this.color = color;
        }
    }

    static final class Item {
        String kind; // movie | tv | jf
        String id;
        String title;
        String overview = "";
        String year = "";
        double rating;
        String poster;
        String backdrop;
        String jfPackage;
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String k, Bitmap b) {
            return b.getByteCount();
        }
    };

    private final List<Svc> services = new ArrayList<>();
    private String tmdbKey = "";
    private String lang = "en-US";
    private String nuvioPrefix = "";
    private JellyfinClient jf;

    private ImageView backdrop;
    private TextView heroTitle;
    private TextView heroMeta;
    private TextView heroOverview;
    private LinearLayout rows;
    private ScrollView rowsScroll;
    private LinearLayout rail;
    private int loadGen = 0;
    private View lastPill;
    private Runnable pendingLoad;

    private float d;

    private int dp(int v) {
        return Math.round(v * d);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        d = getResources().getDisplayMetrics().density;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        jf = new JellyfinClient(this);
        loadConfig();
        buildUi();
        Log.i("TVOSSTREAM", "services=" + services.size() + " key=" + (!tmdbKey.isEmpty()) + " jf=" + jf.signedIn());
        if (rail.getChildCount() > 0) {
            int start = Math.max(0, Math.min(rail.getChildCount() - 1, getIntent().getIntExtra("svc", 0)));
            rail.post(() -> rail.getChildAt(start).requestFocus());
            loadService(services.get(start));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ config

    private void loadConfig() {
        JSONObject o = readConfig(this);
        if (o != null) {
            tmdbKey = o.optString("tmdb_key", "").trim();
            lang = o.optString("language", "en-US");
        }
        services.addAll(loadServices(this));
    }

    private static JSONObject readConfig(Context c) {
        try {
            File f = new File(c.getExternalFilesDir(null), "streaming.json");
            if (!f.isFile()) return null;
            FileInputStream in = new FileInputStream(f);
            String json = new String(readAll(in), "UTF-8");
            in.close();
            return new JSONObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    /** Service list shared by the Streaming page and the home-screen strip (config or defaults, Jellyfin last). */
    static List<Svc> loadServices(Context c) {
        List<Svc> out = new ArrayList<>();
        String region = "US";
        JSONObject o = readConfig(c);
        try {
            if (o != null) {
                region = o.optString("region", "US");
                JSONArray a = o.optJSONArray("services");
                if (a != null) {
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject s = a.getJSONObject(i);
                        out.add(new Svc(s.getString("name"), s.getInt("provider"),
                                s.optString("region", region), Color.parseColor(s.optString("color", "#444444"))));
                    }
                }
            }
        } catch (Exception ignored) {
            out.clear();
        }
        if (out.isEmpty()) {
            out.add(new Svc("Netflix", 8, region, 0xFFE50914));
            out.add(new Svc("Prime Video", 9, region, 0xFF00A8E1));
            out.add(new Svc("Apple TV+", 350, region, 0xFFB0B0B8));
            out.add(new Svc("Disney+", 337, region, 0xFF1B6BFF));
            out.add(new Svc("Max", 1899, region, 0xFF7A3CFF));
            out.add(new Svc("Hulu", 15, region, 0xFF1CE783));
            out.add(new Svc("Peacock", 386, region, 0xFFF5C518));
            out.add(new Svc("Crunchyroll", 283, region, 0xFFF47521));
        }
        out.add(new Svc("Jellyfin", -1, region, 0xFF00A4DC));
        return out;
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF05070C);

        backdrop = new ImageView(this);
        backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        backdrop.setAlpha(0.55f);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

        View scrim = new View(this);
        GradientDrawable sg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF205070C, 0xB005070C, 0x4005070C});
        scrim.setBackground(sg);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        View scrim2 = new View(this);
        scrim2.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0005070C, 0x0005070C, 0xE005070C}));
        root.addView(scrim2, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(32), dp(22), dp(32), 0);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        TextView head = text("Streaming", 13, 0x99FFFFFF, true);
        head.setLetterSpacing(0.18f);
        col.addView(head);

        HorizontalScrollView railScroll = new HorizontalScrollView(this);
        railScroll.setHorizontalScrollBarEnabled(false);
        railScroll.setClipChildren(false);
        railScroll.setClipToPadding(false);
        rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.HORIZONTAL);
        rail.setPadding(0, dp(8), 0, dp(8));
        railScroll.addView(rail);
        for (final Svc s : services) rail.addView(buildPill(s));
        col.addView(railScroll, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        heroTitle = text("", 30, 0xFFFFFFFF, true);
        heroTitle.setMaxLines(1);
        heroTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(760), ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = dp(10);
        col.addView(heroTitle, tl);
        heroMeta = text("", 13, 0xCCFFFFFF, false);
        col.addView(heroMeta, new LinearLayout.LayoutParams(dp(760), ViewGroup.LayoutParams.WRAP_CONTENT));
        heroOverview = text("", 13, 0xB3FFFFFF, false);
        heroOverview.setMaxLines(3);
        heroOverview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(dp(760), dp(58));
        ol.topMargin = dp(4);
        col.addView(heroOverview, ol);

        rowsScroll = new ScrollView(this);
        rowsScroll.setVerticalScrollBarEnabled(false);
        rowsScroll.setClipChildren(false);
        rowsScroll.setClipToPadding(false);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(6), 0, dp(40));
        rowsScroll.addView(rows);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, 0, 1f);
        col.addView(rowsScroll, rl);

        setContentView(root);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    private GradientDrawable glass(int fill, int stroke, int strokePx, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(strokePx, stroke);
        return g;
    }

    private View buildPill(final Svc s) {
        TextView t = text(s.name, 14, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), dp(9), dp(18), dp(9));
        t.setFocusable(true);
        t.setClickable(true);
        final GradientDrawable idle = glass(0x33FFFFFF, 0x22FFFFFF, 1, 24);
        final GradientDrawable on = glass(s.color & 0x00FFFFFF | 0xCC000000, 0xFFFFFFFF, dp(2), 24);
        t.setBackground(idle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(10);
        t.setLayoutParams(lp);
        t.setOnFocusChangeListener((v, f) -> {
            v.setBackground(f ? on : idle);
            v.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(120).start();
            if (f) scheduleLoad(s);
        });
        t.setOnClickListener(v -> scheduleLoad(s));
        t.setOnKeyListener((v, code, ev) -> {
            if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN && ev.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                lastPill = v;
                View first = firstPoster(0);
                if (first != null) first.requestFocus();
                return true;
            }
            return false;
        });
        return t;
    }

    private void scheduleLoad(final Svc s) {
        if (pendingLoad != null) h.removeCallbacks(pendingLoad);
        pendingLoad = () -> loadService(s);
        h.postDelayed(pendingLoad, 350);
    }

    // ------------------------------------------------------------------ rows

    private LinearLayout addRow(String label, final boolean ranked) {
        TextView lab = text(label, 15, 0xFFFFFFFF, true);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
        ll.topMargin = dp(10);
        ll.bottomMargin = dp(6);
        rows.addView(lab, ll);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(dp(6), dp(8), dp(6), dp(8));
        strip.setClipChildren(false);
        hs.addView(strip);
        rows.addView(hs, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        strip.setTag(ranked);
        return strip;
    }

    private void fill(LinearLayout strip, List<Item> items, int gen) {
        if (gen != loadGen) return;
        boolean ranked = Boolean.TRUE.equals(strip.getTag());
        int n = 0;
        for (Item it : items) {
            if (it.poster == null) continue;
            strip.addView(buildPoster(it, ranked ? ++n : 0));
            if (ranked && n >= 10) break;
        }
        if (strip.getChildCount() == 0) {
            View hs = (View) strip.getParent();
            hs.setVisibility(View.GONE);
            int idx = rows.indexOfChild(hs);
            if (idx > 0) rows.getChildAt(idx - 1).setVisibility(View.GONE);
        }
    }

    private View buildPoster(final Item it, int rank) {
        int w = dp(112), hgt = dp(168);
        final FrameLayout f = new FrameLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, hgt);
        lp.rightMargin = dp(12);
        f.setLayoutParams(lp);
        f.setFocusable(true);
        f.setClickable(true);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF1A1D26);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(8));
            }
        });
        iv.setClipToOutline(true);
        f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        loadImg(iv, it.poster, 342);
        if (rank > 0) {
            TextView r = text(String.valueOf(rank), 34, 0xFFFFFFFF, true);
            r.setShadowLayer(dp(6), 0, dp(2), 0xFF000000);
            FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            rp.leftMargin = dp(8);
            rp.bottomMargin = dp(4);
            f.addView(r, rp);
        }
        final GradientDrawable ring = glass(0x00000000, 0xFFFFFFFF, dp(2), 8);
        final GradientDrawable none = glass(0x00000000, 0x00000000, 0, 8);
        f.setForeground(none);
        f.setOnFocusChangeListener((v, focus) -> {
            f.setForeground(focus ? ring : none);
            v.animate().scaleX(focus ? 1.1f : 1f).scaleY(focus ? 1.1f : 1f).setDuration(120).start();
            if (focus) showHero(it);
        });
        f.setOnClickListener(v -> open(it));
        f.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            if (code == android.view.KeyEvent.KEYCODE_DPAD_UP || code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                int ri = rowIndexOf(v);
                int want = ri + (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                int col = ((ViewGroup) v.getParent()).indexOfChild(v);
                if (want < 0) {
                    if (lastPill != null) lastPill.requestFocus();
                    else if (rail.getChildCount() > 0) rail.getChildAt(0).requestFocus();
                    return true;
                }
                View t = firstPoster(want);
                if (t != null) {
                    ViewGroup strip = (ViewGroup) t.getParent();
                    View tgt = strip.getChildAt(Math.min(col, strip.getChildCount() - 1));
                    tgt.requestFocus();
                    int top = ((View) strip.getParent()).getTop();
                    rowsScroll.smoothScrollTo(0, Math.max(0, top - dp(40)));
                }
                return true;
            }
            return false;
        });
        return f;
    }

    /** Visible poster strips in order; returns the first poster of the n-th one. */
    private View firstPoster(int n) {
        int seen = 0;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View c = rows.getChildAt(i);
            if (c instanceof HorizontalScrollView && c.getVisibility() == View.VISIBLE) {
                ViewGroup strip = (ViewGroup) ((HorizontalScrollView) c).getChildAt(0);
                if (strip.getChildCount() == 0) continue;
                if (seen == n) return strip.getChildAt(0);
                seen++;
            }
        }
        return null;
    }

    private int rowIndexOf(View poster) {
        View strip = (View) poster.getParent();
        View hs = (View) strip.getParent();
        int seen = 0;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View c = rows.getChildAt(i);
            if (c instanceof HorizontalScrollView && c.getVisibility() == View.VISIBLE
                    && ((ViewGroup) ((HorizontalScrollView) c).getChildAt(0)).getChildCount() > 0) {
                if (c == hs) return seen;
                seen++;
            }
        }
        return 0;
    }

    private void showHero(Item it) {
        heroTitle.setText(it.title);
        StringBuilder m = new StringBuilder();
        m.append("movie".equals(it.kind) ? "Movie" : "tv".equals(it.kind) ? "Series" : "Jellyfin");
        if (!it.year.isEmpty()) m.append("  \u00B7  ").append(it.year);
        if (it.rating > 0) m.append("  \u00B7  \u2605 ").append(String.format(Locale.US, "%.1f", it.rating));
        heroMeta.setText(m.toString());
        heroOverview.setText(it.overview);
        if (it.backdrop != null) loadImg(backdrop, it.backdrop, 960);
    }

    // ------------------------------------------------------------------ loading

    private void loadService(final Svc s) {
        loadGen++;
        final int gen = loadGen;
        rows.removeAllViews();
        rowsScroll.scrollTo(0, 0);
        heroTitle.setText(s.name);
        heroMeta.setText("");
        heroOverview.setText("");
        if (s.provider < 0) {
            loadJellyfin(gen);
            return;
        }
        if (tmdbKey.isEmpty()) {
            heroOverview.setText("Add the TMDB key to files/streaming.json to show streaming rows.");
            return;
        }
        final LinearLayout top = addRow("Top 10 on " + s.name, true);
        final LinearLayout pm = addRow("Popular movies", false);
        final LinearLayout ps = addRow("Popular series", false);
        final LinearLayout nm = addRow("New movies", false);
        final LinearLayout ns = addRow("New series", false);
        final String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        final String base = "&with_watch_providers=" + s.provider + "&watch_region=" + s.region
                + "&with_watch_monetization_types=flatrate";
        io.execute(() -> {
            final List<Item> movies = discover("movie", base + "&sort_by=popularity.desc");
            final List<Item> series = discover("tv", base + "&sort_by=popularity.desc");
            final List<Item> mix = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                if (i < movies.size() && mix.size() < 10 && i % 2 == 0) mix.add(movies.get(i / 2 < movies.size() ? i / 2 : i));
            }
            mix.clear();
            int mi = 0, si = 0;
            while (mix.size() < 14 && (mi < movies.size() || si < series.size())) {
                if (si < series.size()) mix.add(series.get(si++));
                if (mi < movies.size()) mix.add(movies.get(mi++));
            }
            final List<Item> newM = discover("movie", base + "&sort_by=primary_release_date.desc&primary_release_date.lte=" + today + "&vote_count.gte=15");
            final List<Item> newS = discover("tv", base + "&sort_by=first_air_date.desc&first_air_date.lte=" + today + "&vote_count.gte=8");
            h.post(() -> {
                fill(top, mix, gen);
                fill(pm, movies, gen);
                fill(ps, series, gen);
                fill(nm, newM, gen);
                fill(ns, newS, gen);
            });
        });
    }

    private List<Item> discover(String kind, String params) {
        List<Item> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(get(TMDB + "/discover/" + kind + "?api_key=" + tmdbKey
                    + "&language=" + lang + params));
            JSONArray a = o.optJSONArray("results");
            if (a == null) return out;
            for (int i = 0; i < a.length() && out.size() < 20; i++) {
                JSONObject r = a.getJSONObject(i);
                Item it = new Item();
                it.kind = kind;
                it.id = String.valueOf(r.getInt("id"));
                it.title = r.optString("title", r.optString("name", ""));
                it.overview = r.optString("overview", "");
                String dt = r.optString("release_date", r.optString("first_air_date", ""));
                it.year = dt.length() >= 4 ? dt.substring(0, 4) : "";
                it.rating = r.optDouble("vote_average", 0);
                String p = r.optString("poster_path", "");
                String bd = r.optString("backdrop_path", "");
                it.poster = p.isEmpty() || "null".equals(p) ? null : IMG + "w342" + p;
                it.backdrop = bd.isEmpty() || "null".equals(bd) ? null : IMG + "w1280" + bd;
                out.add(it);
            }
        } catch (Exception e) {
            Log.w("TVOSSTREAM", "discover " + kind + ": " + e.getMessage());
        }
        return out;
    }

    private void loadJellyfin(final int gen) {
        if (!jf.signedIn()) {
            heroOverview.setText("Sign in to Jellyfin from Music mode (Quick Connect) to show your library here.");
            return;
        }
        final LinearLayout cw = addRow("Continue watching", false);
        final LinearLayout nu = addRow("Next up", false);
        final LinearLayout lm = addRow("Latest movies", false);
        final LinearLayout ls = addRow("Latest series", false);
        final String uid = jf.userId();
        io.execute(() -> {
            final List<Item> a = jfItems("/Users/" + uid + "/Items/Resume?Limit=16&MediaTypes=Video&Fields=Overview,ProductionYear");
            final List<Item> b = jfItems("/Shows/NextUp?userId=" + uid + "&Limit=16&Fields=Overview,ProductionYear");
            final List<Item> c = jfItems("/Users/" + uid + "/Items/Latest?IncludeItemTypes=Movie&Limit=16&Fields=Overview,ProductionYear");
            final List<Item> e = jfItems("/Users/" + uid + "/Items/Latest?IncludeItemTypes=Series&Limit=16&Fields=Overview,ProductionYear");
            h.post(() -> {
                fill(cw, a, gen);
                fill(nu, b, gen);
                fill(lm, c, gen);
                fill(ls, e, gen);
            });
        });
    }

    private List<Item> jfItems(String path) {
        List<Item> out = new ArrayList<>();
        try {
            String body = jf.getJsonBlocking(path);
            JSONArray a;
            if (body.trim().startsWith("[")) a = new JSONArray(body);
            else a = new JSONObject(body).optJSONArray("Items");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i);
                String posterId = r.optString("SeriesId", r.optString("Id"));
                Item it = new Item();
                it.kind = "jf";
                it.id = r.optString("Id");
                String series = r.optString("SeriesName", "");
                it.title = series.isEmpty() ? r.optString("Name") : series;
                it.overview = r.optString("Overview", "");
                it.year = r.optInt("ProductionYear", 0) > 0 ? String.valueOf(r.optInt("ProductionYear")) : "";
                it.poster = JellyfinClient.BASE + "/Items/" + posterId + "/Images/Primary?maxHeight=450&quality=85";
                it.backdrop = JellyfinClient.BASE + "/Items/" + posterId + "/Images/Backdrop?maxWidth=1280&quality=80";
                it.jfPackage = "org.jellyfin.androidtv";
                out.add(it);
            }
        } catch (Exception e) {
            Log.w("TVOSSTREAM", "jellyfin " + path + ": " + e.getMessage());
        }
        return out;
    }

    // ------------------------------------------------------------------ actions

    private void open(final Item it) {
        if ("jf".equals(it.kind)) {
            launch(it.jfPackage);
            return;
        }
        io.execute(() -> {
            String imdb = null;
            try {
                JSONObject o = new JSONObject(get(TMDB + "/" + it.kind + "/" + it.id + "/external_ids?api_key=" + tmdbKey));
                imdb = o.optString("imdb_id", "");
            } catch (Exception ignored) {
            }
            final String id = imdb;
            h.post(() -> {
                if (id == null || id.isEmpty() || "null".equals(id)) {
                    launch("com.nuvio.tv");
                    return;
                }
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW,
                            Uri.parse("nuvio://meta?type=" + ("movie".equals(it.kind) ? "movie" : "series") + "&id=" + id));
                    i.setPackage("com.nuvio.tv");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    Log.i("TVOSSTREAM", "open nuvio " + it.kind + " " + id);
                } catch (Exception e) {
                    launch("com.nuvio.tv");
                }
            });
        });
    }

    private void launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) startActivity(i);
    }

    // ------------------------------------------------------------------ plumbing

    private void loadImg(final ImageView iv, final String url, final int reqW) {
        iv.setTag(url);
        Bitmap hit = cache.get(url);
        if (hit != null) {
            iv.setImageBitmap(hit);
            return;
        }
        io.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                InputStream in = c.getInputStream();
                byte[] data = readAll(in);
                in.close();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, o);
                int sample = 1;
                while (o.outWidth / (sample * 2) >= reqW) sample *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                final Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (bm == null) return;
                cache.put(url, bm);
                h.post(() -> {
                    if (url.equals(iv.getTag())) iv.setImageBitmap(bm);
                });
            } catch (Exception ignored) {
            }
        });
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        InputStream in = c.getInputStream();
        String s = new String(readAll(in), "UTF-8");
        in.close();
        return s;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    /** android.util.Log shim so the file reads like the rest of the app. */
    private static final class Log {
        static void i(String t, String m) {
            android.util.Log.i(t, m);
        }

        static void w(String t, String m) {
            android.util.Log.w(t, m);
        }
    }
}
