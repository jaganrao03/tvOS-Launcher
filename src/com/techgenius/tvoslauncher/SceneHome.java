package com.techgenius.tvoslauncher;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Couch-TV "Night scenes" Home Screen layout and interactions:
 * - Multi-layer scene background with giant refractive glass clock & foreground depth cutouts
 * - Top-left profile pill switcher ("Person 1 | Person 2")
 * - Top-right frosted glass Moon sleep timer / quick controls button
 * - "Keep watching" horizontal frosted glass notification cards with artwork & progress bars
 * - Bottom frosted glass dock with rounded-square app icons, Settings gear popup, and More (...)
 */
final class SceneHome {

    static final String GEAR_KEY = "scene:gear";
    static final String MORE_KEY = "scene:more";

    final MainActivity host;
    final Scenes.SceneView sceneView;
    final FrameLayout overlay;

    LinearLayout whoBar;
    LinearLayout weatherBtn;
    ImageView weatherIcon;
    LinearLayout moonBtn;
    ImageView moonIcon;
    TextView moonText;

    private static final String KEY_WEATHER_SHORTCUT = "home_weather_shortcut";

    static boolean isWeatherShortcutEnabled(android.content.Context c) {
        if (c == null) return true;
        return Profiles.homePrefs(c).getBoolean(KEY_WEATHER_SHORTCUT, true);
    }

    static void setWeatherShortcutEnabled(android.content.Context c, boolean enabled) {
        if (c == null) return;
        Profiles.homePrefs(c).edit().putBoolean(KEY_WEATHER_SHORTCUT, enabled).apply();
    }

    /** Editorial Home layout (pref home_editorial, default on). Re-read in applyEditorialLayout(). */
    boolean editorial;
    /** Cards Home: centred glass clock + three glass cards (pref home_cards). */
    boolean cards;
    private final boolean cinemaGlass;
    private final List<View> picks = new ArrayList<>();
    private static final String GLASS_PREF = "cinema_glass_v1";
    LinearLayout cardsRow;
    View cardWatch, cardMid;
    final List<View> cardAppTiles = new ArrayList<>();
    final List<WatchCardData> cardItems = new ArrayList<>();
    View cardsLastFocus;
    private FrameLayout.LayoutParams shelfLp;
    private FrameLayout.LayoutParams dockLp;

    LinearLayout shelfBox;
    TextView shelfHeader;
    LinearLayout shelfRow;
    final List<View> shelfCards = new ArrayList<>();

    LinearLayout dockContainer;
    LinearLayout dockBox;
    TextView dockLabel;
    final List<View> dockTiles = new ArrayList<>();
    final List<MainActivity.AppEntry> dockEntries = new ArrayList<>();

    private final Map<String, Bitmap> logoCache = new HashMap<>();
    private Bitmap demoArt1, demoArt2, demoArt3;

    boolean moreExpanded = false;
    boolean dockHasOverflow = false;
    boolean backDownInHome = false;
    int focusedDockIdx = 0;
    int focusedShelfIdx = 0;
    int moveDockIdx = -1;
    int currentDockCols = 12;
    int currentMaxSingleRowApps = 10;
    ObjectAnimator moveWiggle;
    FrameLayout sheetLayer;
    View sheetReturnFocus;

    static final class WatchCardData {
        String key;
        String pkg;
        String appName;
        String title;
        String subtitle;
        float progress;
        Bitmap thumb;
        String backdropUrl;
        Suggestions.Item sourceItem;
        String intentUri;
        boolean removable;
    }

    SceneHome(MainActivity host) {
        this.host = host;
        this.editorial = Scenes.isHomeEditorial(host);
        this.cards = Scenes.isHomeCards(host) && this.editorial;
        cinemaGlass = cards && Profiles.homePrefs(host).getBoolean(GLASS_PREF, false);
        this.focusedDockIdx = host.prefs.getInt("last_dock_idx", 0);
        this.sceneView = new Scenes.SceneView(host);
        this.sceneView.setOnSceneChangedListener(bg -> {
            if (bg != null && Scenes.isScenesLook(host)) {
                host.io.execute(() -> {
                    Bitmap blurred = Ui.glassBackdrop(bg, 192, 108);
                    host.handler.post(() -> {
                        if (blurred != null && Scenes.isScenesLook(host)) {
                            host.glassBg = blurred;
                            host.invalidateGlass();
                            invalidateSceneGlass();
                        }
                    });
                });
            }
        });

        this.overlay = new FrameLayout(host);
        this.overlay.setClipChildren(false);
        this.overlay.setClipToPadding(false);

        buildTopBar();
        if (cards) {
            buildCardsRow();
        } else {
            buildKeepWatchingShelf();
            buildBottomDock();
        }
    }

    void invalidateSceneGlass() {
        if (whoBar != null) whoBar.invalidate();
        if (weatherBtn != null) weatherBtn.invalidate();
        if (moonBtn != null) moonBtn.invalidate();
        if (dockBox != null) dockBox.invalidate();
        if (cardsRow != null) {
            cardsRow.invalidate();
            for (View card : new View[]{cardWatch, cardMid, cardNow, cardsDock}) {
                if (card != null) card.invalidate();
            }
        }
        for (View c : shelfCards) c.invalidate();
    }

    private int dp(float u) {
        return host.dp(u);
    }

    // ---------------------------------------------------------------- Top Bar (Profile pill & Control Panel in top-right)

    private void buildTopBar() {
        LinearLayout topRightRow = new LinearLayout(host);
        topRightRow.setOrientation(LinearLayout.HORIZONTAL);
        topRightRow.setGravity(Gravity.CENTER_VERTICAL);
        topRightRow.setClipChildren(false);
        topRightRow.setClipToPadding(false);
        int grow = cards ? 0 : dp(6);
        topRightRow.setPadding(grow, grow, grow, grow);

        // Top-right Profile Switcher Pill (next to Control Panel button; hidden if only 1 person)
        whoBar = new LinearLayout(host);
        whoBar.setOrientation(LinearLayout.HORIZONTAL);
        whoBar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(3);
        whoBar.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass whoGlass = new MainActivity.LiquidGlass(
                dp(22), cards ? 0x00000000 : (editorial ? 0x7A12141A : 0x6614161C), host.glassSource, host.screenW, host.screenH, host.unit);
        whoGlass.lens = cards ? 0 : dp(5);
        whoGlass.rimStrength = cards ? 0f : 0.45f;
        whoBar.setBackground(cards ? null : whoGlass);
        whoBar.setFocusable(true);
        whoBar.setClickable(true);
        whoBar.setLongClickable(true);

        GradientDrawable whoFocusRing = new GradientDrawable();
        whoFocusRing.setCornerRadius(dp(22));
        whoFocusRing.setColor(Color.TRANSPARENT);
        whoFocusRing.setStroke(dp(2), Color.WHITE);

        whoBar.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? whoFocusRing : null);
            v.animate().scaleX(has ? 1.09f : 1f).scaleY(has ? 1.09f : 1f)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        whoBar.setOnClickListener(v -> {
            List<Profiles.Profile> ps = Profiles.list(host);
            if (ps.size() == 2) {
                String cur = Profiles.current(host).id;
                String next = ps.get(0).id.equals(cur) ? ps.get(1).id : ps.get(0).id;
                host.switchProfile(next);
                refreshWhoBar();
                refreshKeepWatching();
                rebuildDock();
                whoBar.requestFocus();
            } else {
                host.showProfilePicker(false);
            }
        });
        whoBar.setOnLongClickListener(v -> {
            host.showProfilePicker(false);
            return true;
        });

        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.rightMargin = dp(10);
        if (cards) {
            // Cards home: the profile switcher becomes a row of avatar circles, top-left.
            FrameLayout.LayoutParams wlpCards = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            wlpCards.leftMargin = dp(44);
            wlpCards.topMargin = dp(27);
            overlay.addView(whoBar, wlpCards);
        } else {
            topRightRow.addView(whoBar, wlp);
        }
        refreshWhoBar();

        // Top-right Weather Shortcut Button (icon only; opens 5-day forecast UI like Classic Home)
        int mSize = dp(cards ? 29 : 42);
        weatherBtn = new LinearLayout(host);
        weatherBtn.setOrientation(LinearLayout.HORIZONTAL);
        weatherBtn.setGravity(Gravity.CENTER);
        MainActivity.LiquidGlass weatherGlass = new MainActivity.LiquidGlass(
                mSize / 2f, editorial ? 0x7A12141A : 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        weatherGlass.lens = dp(5);
        weatherGlass.rimStrength = 0.45f;
        weatherBtn.setBackground(weatherGlass);
        weatherBtn.setFocusable(true);
        weatherBtn.setClickable(true);
        weatherBtn.setLongClickable(true);

        weatherIcon = new ImageView(host);
        weatherIcon.setImageBitmap(Glyphs.get("cloud", dp(19), 0xFFF4F4F6));
        weatherBtn.addView(weatherIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));

        GradientDrawable weatherFocusRing = new GradientDrawable();
        weatherFocusRing.setCornerRadius(mSize / 2f);
        weatherFocusRing.setColor(Color.TRANSPARENT);
        weatherFocusRing.setStroke(dp(2), Color.WHITE);

        weatherBtn.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? weatherFocusRing : null);
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        weatherBtn.setOnClickListener(v -> host.showWeather());
        weatherBtn.setOnLongClickListener(v -> {
            host.showWeather();
            return true;
        });

        LinearLayout.LayoutParams wxlp = new LinearLayout.LayoutParams(mSize, mSize);
        wxlp.rightMargin = dp(10);
        topRightRow.addView(weatherBtn, wxlp);
        refreshWeatherBtn();

        if (cards) {
            // Inputs stays in the dock; the top bar groups Cast and Control Center.
            cardsGlass(topRightRow, 14, 0x5E0F1525);
            ImageView cast = new ImageView(host);
            cast.setImageBitmap(Glyphs.get("cast", dp(14), 0xFFF4F8FF));
            cast.setScaleType(ImageView.ScaleType.CENTER);
            cast.setFocusable(true);
            cast.setContentDescription(I18n.s(host, "Cast to this TV", "Bu TV'ye yayınla"));
            cardsFocus(cast, 14);
            cast.setOnClickListener(v -> new android.app.AlertDialog.Builder(host)
                    .setTitle(I18n.s(host, "Cast to this TV", "Bu TV'ye yayınla"))
                    .setMessage(I18n.s(host, "Connect your phone and TV to the same Wi-Fi. In a Cast-enabled app on your phone, tap Cast and select this TV.",
                            "Telefonunuzu ve TV'nizi aynı Wi-Fi ağına bağlayın. Telefonunuzdaki desteklenen bir uygulamada Yayınla'ya dokunun ve bu TV'yi seçin."))
                    .setPositiveButton(android.R.string.ok, null).show());
            topRightRow.addView(cast, new LinearLayout.LayoutParams(dp(38), mSize));
        }

        // Top-right Control Panel Button
        moonBtn = new LinearLayout(host);
        moonBtn.setOrientation(LinearLayout.HORIZONTAL);
        moonBtn.setGravity(Gravity.CENTER);
        MainActivity.LiquidGlass moonGlass = new MainActivity.LiquidGlass(
                mSize / 2f, editorial ? 0x7A12141A : 0x6614161C, host.glassSource, host.screenW, host.screenH, host.unit);
        moonGlass.lens = dp(5);
        moonGlass.rimStrength = 0.45f;
        moonBtn.setBackground(cards ? null : moonGlass);
        moonBtn.setContentDescription(I18n.s(host, "Control Center", "Denetim Merkezi"));
        moonBtn.setFocusable(true);
        moonBtn.setClickable(true);
        moonBtn.setLongClickable(true);

        moonIcon = new ImageView(host);
        moonIcon.setImageBitmap(Glyphs.get(cards ? "sliders" : "controls", dp(cards ? 14 : 19), 0xFFF4F4F6));
        moonBtn.addView(moonIcon, new LinearLayout.LayoutParams(dp(cards ? 14 : 19), dp(cards ? 14 : 19)));

        moonText = new TextView(host);
        Ui.textSize(moonText, 11f);
        moonText.setTypeface(Ui.font(host, "semibold"));
        moonText.setTextColor(0xFFF4F4F6);
        moonText.setVisibility(View.GONE);
        LinearLayout.LayoutParams mtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtlp.leftMargin = dp(6);
        moonBtn.addView(moonText, mtlp);

        GradientDrawable moonFocusRing = new GradientDrawable();
        moonFocusRing.setCornerRadius(mSize / 2f);
        moonFocusRing.setColor(Color.TRANSPARENT);
        moonFocusRing.setStroke(dp(2), Color.WHITE);

        moonBtn.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? moonFocusRing : null);
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        moonBtn.setOnClickListener(v -> host.showControlCenter());
        moonBtn.setOnLongClickListener(v -> {
            host.showControlCenter();
            return true;
        });

        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, mSize);
        topRightRow.addView(moonBtn, mlp);
        refreshMoonBtn();

        FrameLayout.LayoutParams trlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        trlp.rightMargin = dp(cards ? 44 : 40) - grow;
        trlp.topMargin = dp(cards ? 27 : 28) - grow;
        overlay.addView(topRightRow, trlp);
    }

    void refreshWhoBar() {
        if (whoBar == null) return;
        whoBar.removeAllViews();
        List<Profiles.Profile> ps = Profiles.list(host);
        if (cards && ps.size() <= 1) {
            whoBar.setVisibility(View.VISIBLE);
            whoBar.setPadding(0, 0, 0, 0);
            whoBar.setGravity(Gravity.CENTER);
            whoBar.setContentDescription(I18n.s(host, "Profiles", "Profiller"));
            cardsGlass(whoBar, 14.5f, 0x560F1525);
            cardsFocus(whoBar, 14.5f);
            ImageView icon = new ImageView(host);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            icon.setImageBitmap(Glyphs.get("person", dp(14), 0xFFF4F8FF));
            whoBar.addView(icon, new LinearLayout.LayoutParams(dp(29), dp(29)));
            return;
        }
        if (ps.size() <= 1) {
            whoBar.setVisibility(View.GONE);
            return;
        }
        whoBar.setVisibility(View.VISIBLE);
        String curId = Profiles.current(host).id;
        if (cards) {
            // tvOS-style avatar circles: the profile's own emoji picture, active one ringed white.
            for (Profiles.Profile p : ps) {
                boolean active = p.id.equals(curId);
                int d = dp(42);
                int disc = dp(36);
                ImageView av = new ImageView(host);
                av.setScaleType(ImageView.ScaleType.FIT_CENTER);
                av.setImageBitmap(Profiles.avatar(host, p, disc));
                av.setPadding((d - disc) / 2, (d - disc) / 2, (d - disc) / 2, (d - disc) / 2);
                av.setContentDescription(I18n.profileName(host, p.name));
                // The ring is the view background: the padding keeps it visible around the disc.
                GradientDrawable ring = new GradientDrawable();
                ring.setShape(GradientDrawable.OVAL);
                ring.setColor(Color.TRANSPARENT);
                if (active) ring.setStroke(dp(2), Color.WHITE);
                av.setBackground(ring);
                // Even row, no name tag, no size jump: the signed-in profile keeps full
                // brightness and a clean 2 dp ring, the others sit back at 60%.
                av.setAlpha(1f);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(d, d);
                if (whoBar.getChildCount() > 0) lp.leftMargin = dp(10);
                whoBar.addView(av, lp);
            }
            return;
        }
        for (Profiles.Profile p : ps) {
            boolean active = p.id.equals(curId);
            TextView pill = new TextView(host);
            Ui.textSize(pill, 11f);
            pill.setTypeface(Ui.font(host, "semibold"));
            pill.setText(I18n.profileName(host, p.name));
            pill.setPadding(dp(13), dp(6), dp(13), dp(6));
            pill.setSingleLine(true);
            if (active) {
                GradientDrawable abg = new GradientDrawable();
                abg.setCornerRadius(dp(18));
                abg.setColor(0xF2FFFFFF);
                pill.setBackground(abg);
                pill.setTextColor(0xFF111114);
            } else {
                pill.setTextColor(0xB8F4F4F6);
            }
            whoBar.addView(pill, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static String initialsOf(String name) {
        if (name == null || name.trim().isEmpty()) return "?";
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) return parts[0].substring(0, 1).toUpperCase();
        return (parts[0].substring(0, 1) + parts[1].substring(0, 1)).toUpperCase();
    }

    private static int avatarColor(String name) {
        int[] palette = {0xFFF2A65A, 0xFFE86A6A, 0xFF5BC98C, 0xFFF5C95B,
                0xFFB98BE8, 0xFF74B9E8, 0xFFEF8FB5};
        int h = name == null ? 0 : name.hashCode();
        return palette[Math.abs(h) % palette.length];
    }

    void refreshWeatherBtn() {
        if (weatherBtn == null) return;
        boolean show = !cards && isWeatherShortcutEnabled(host) && Weather.enabled(host);
        weatherBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        if (cardsWeatherView != null) {
            cardsWeatherView.setData(Weather.enabled(host) ? Weather.cached(host) : null);
        }
    }

    void refreshMoonBtn() {
        if (moonBtn == null) return;
        int left = SleepReceiver.timerLeft(host);
        int mSize = dp(cards ? 38 : 42);
        if (left > 0) {
            moonText.setText(left + I18n.s(host, "m", " dk"));
            moonText.setVisibility(View.VISIBLE);
            moonBtn.setPadding(dp(13), 0, dp(14), 0);
        } else {
            moonText.setVisibility(View.GONE);
            moonBtn.setPadding(dp(11.5f), 0, dp(11.5f), 0);
        }
        moonBtn.setMinimumWidth(mSize);
    }

    // ---------------------------------------------------------------- Keep Watching Glass Shelf

    // ------------------------------------------------------------------ Cards Home
    WeatherView cardsWeatherView;
    private LinearLayout cardsDock;
    private LinearLayout compactModules;
    private TextView compactMusicTitle;
    private FrameLayout compactMusicToggle;
    private final List<View> cardServices = new ArrayList<>();

    private String lastCardsSig = "";
    private String lastNowSig = "";
    private String lastCompactWatchSig;
    private Integer returningService;

    /** Update transport without replacing the dock, services, or the focused transport button. */
    private final Runnable cardsPoll = new Runnable() {
        @Override public void run() {
            if (!cards || cardsRow == null || !cardsRow.isAttachedToWindow()) return;
            if (host.resumed) updateCompactMusic();
            host.handler.postDelayed(this, 4000);
        }
    };

    private void buildCardsRow() {
        cardsRow = new LinearLayout(host);
        cardsRow.setOrientation(LinearLayout.VERTICAL);
        cardsRow.setClipChildren(false);
        cardsRow.setClipToPadding(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(44);
        lp.rightMargin = dp(44);
        lp.bottomMargin = dp(9);
        overlay.addView(cardsRow, lp);
        reloadCards();
        host.handler.removeCallbacks(cardsPoll);
        host.handler.postDelayed(cardsPoll, 4000);
    }

    private GradientDrawable glassRim(float radius, int color, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(radius));
        shape.setColor(color);
        if (stroke != 0) shape.setStroke(dp(.75f), stroke);
        return shape;
    }

    private void cardsGlass(View view, float radius, int color) {
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(radius), color, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = cinemaGlass ? dp(3) : 0f;
        glass.rimStrength = cinemaGlass ? .84f : .24f;
        view.setBackground(glass);
    }

    private void cardsFocus(View view, float radius) {
        view.setDefaultFocusHighlightEnabled(false);
        GradientDrawable ring = glassRim(radius, 0, 0xE6FFFFFF);
        if (cinemaGlass) ring.setStroke(dp(2.25f), Color.WHITE);
        view.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? ring : null);
            v.animate().withLayer().scaleX(has ? 1.03f : 1f).scaleY(has ? 1.03f : 1f)
                    .setDuration(130).setInterpolator(MainActivity.LIFT).start();
        });
    }

    private TextView cardLine(String text, float size, String weight, int color) {
        TextView label = new TextView(host);
        Ui.textSize(label, size);
        label.setTypeface(Ui.font(host, weight));
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setText(text);
        return label;
    }

    /** Provider artwork is bundled so home renders without a network request. */
    private View serviceTile(StreamingActivity.Svc svc, int index) {
        FrameLayout tile = new FrameLayout(host);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setContentDescription(svc.name);
        tile.setDefaultFocusHighlightEnabled(false);
        GradientDrawable idle = glassRim(9, Color.TRANSPARENT, 0);
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(0x48445D78);
        focus.setCornerRadius(dp(10));
        focus.setStroke(dp(1.5f), 0xFFE7F3FF);
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, focus);
        states.addState(new int[]{}, idle);
        tile.setBackground(states);

        String path = "streaming-logos/" + svc.provider + ".webp";
        Bitmap logo = providerLogos.get(svc.provider);
        if (logo == null) {
            try (java.io.InputStream in = host.getAssets().open(path)) {
                logo = BitmapFactory.decodeStream(in);
                if (logo != null) providerLogos.put(svc.provider, logo);
            } catch (java.io.IOException ignored) {
                // Custom providers may not have bundled artwork.
            }
        }
        if (logo != null) {
            ImageView image = new ImageView(host);
            image.setImageBitmap(logo);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setOutlineProvider(host.roundedOutline(new float[]{dp(9)}));
            image.setClipToOutline(true);
            tile.addView(image, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        } else {
            TextView name = shelfTitle(svc.name);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(dp(3), 0, dp(3), 0);
            tile.addView(name, new FrameLayout.LayoutParams(-1, -1));
        }
        tile.setOnClickListener(v -> {
            Intent it = new Intent(host, StreamingActivity.class);
            it.putExtra("svc", index);
            returningService = svc.provider;
            host.startActivity(it);
        });
        tile.setTag(svc.provider);
        return tile;
    }

    private final android.util.SparseArray<Bitmap> providerLogos = new android.util.SparseArray<>();

    private TextView homeSection(String label) {
        TextView title = shelfTitle(label);
        Ui.textSize(title, 12f);
        title.setTextColor(0xFFF4F8FF);
        title.setGravity(Gravity.CENTER_VERTICAL);
        return title;
    }

    private void reloadCards() {
        updateCompactMusic();
        host.io.execute(() -> {
            List<WatchCardData> list = host.cwEnabled() ? loadWatchCards() : new ArrayList<>();
            host.handler.post(() -> populateCards(list));
        });
    }

    private void populateCards(List<WatchCardData> list) {
        if (cardsRow == null) return;
        WatchCardData watch = list.isEmpty() ? null : list.get(0);
        String watchSig = watch == null ? "" : watch.key + "|" + watch.title + "|" + watch.progress;
        StringBuilder sb = new StringBuilder();
        List<MainActivity.AppEntry> apps = cardAppEntries();
        sb.append("apps=");
        for (MainActivity.AppEntry app : apps) sb.append(app.key).append('|').append(app.label).append(';');
        String sig = sb.toString();
        if (sig.equals(lastCardsSig) && cardWatch != null) {
            if (!watchSig.equals(lastCompactWatchSig)) {
                lastCompactWatchSig = watchSig;
                bindCompactWatch((LinearLayout) cardWatch, watch);
            }
            return;
        }
        lastCardsSig = sig;
        lastCompactWatchSig = watchSig;

        View focus = host.getCurrentFocus();
        Object dockKey = cardAppTiles.contains(cardsLastFocus) ? cardsLastFocus.getTag() : null;
        Object returnKey = cardAppTiles.contains(drawerReturnFocus) ? drawerReturnFocus.getTag() : null;
        int serviceIndex = cardServices.indexOf(focus);
        int musicIndex = isInside(focus, cardNow) ? ((LinearLayout) cardNow).indexOfChild(focus) : -1;
        boolean watchFocused = cardWatch != null && focus == cardWatch;
        boolean weatherFocused = cardMid != null && focus == cardMid;
        boolean dockFocused = cardAppTiles.contains(focus);
        cardsRow.removeAllViews();
        cardAppTiles.clear();
        cardItems.clear();

        cardWatch = buildCompactWatch(watch);
        cardMid = buildCompactWeather();
        cardNow = null;
        lastNowSig = "";

        LinearLayout modules = compactModules = new LinearLayout(host);
        modules.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        modules.setClipChildren(false);
        picks.clear();
        cardsRow.addView(modules, new LinearLayout.LayoutParams(-1, dp(cinemaGlass ? 86 : 51)));
        int moduleWidth = Math.max(1, host.screenW - dp(88));
        modules.addView(cardWatch, new LinearLayout.LayoutParams(Math.round(moduleWidth * (cinemaGlass ? .221f : .278f)), -1));
        if (cinemaGlass) {
            addPick(modules, "Telugu", "te");
            addPick(modules, "Tamil", "ta");
            addPick(modules, "Hindi", "hi");
        }
        LinearLayout.LayoutParams weather = new LinearLayout.LayoutParams(Math.round(moduleWidth * .182f), -1);
        weather.leftMargin = dp(9);
        modules.addView(cardMid, weather);
        updateCompactMusic();

        List<StreamingActivity.Svc> services = StreamingActivity.loadServices(host);
        cardServices.clear();
        LinearLayout.LayoutParams heading = new LinearLayout.LayoutParams(-1, dp(20));
        heading.topMargin = dp(cinemaGlass ? 8 : 12);
        cardsRow.addView(homeSection(I18n.s(host, "Browse by service", "Servise göre göz at")), heading);
        LinearLayout platforms = new LinearLayout(host);
        platforms.setGravity(Gravity.CENTER_VERTICAL);
        if (cinemaGlass) cardsGlass(platforms, 15, 0x57142437);
        int count = 0;
        for (StreamingActivity.Svc svc : services) if (svc.provider > 0) count++;
        boolean scroll = count > 12;
        cardsRow.addView(scroll ? shelfScroller(platforms) : platforms, new LinearLayout.LayoutParams(-1, dp(46)));
        for (int i = 0; i < services.size(); i++) {
            StreamingActivity.Svc svc = services.get(i);
            // Keep the original index: the Streaming page includes Jellyfin in its own list.
            if (svc.provider <= 0) continue;
            View tile = serviceTile(svc, i);
            cardServices.add(tile);
            platforms.addView(tile, scroll ? new LinearLayout.LayoutParams(dp(67), dp(46))
                    : new LinearLayout.LayoutParams(0, dp(46), 1f));
        }

        LinearLayout.LayoutParams pinnedTitle = new LinearLayout.LayoutParams(-1, dp(23));
        pinnedTitle.topMargin = dp(8);
        cardsRow.addView(homeSection(I18n.s(host, "Pinned apps", "Sabitlenen uygulamalar")), pinnedTitle);
        cardsDock = new LinearLayout(host);
        cardsDock.setGravity(Gravity.CENTER);
        cardsDock.setClipChildren(false);
        cardsGlass(cardsDock, cinemaGlass ? 19 : 13.5f, cinemaGlass ? 0x6412243A : 0x72131C2C);
        cardsRow.addView(cardsDock, new LinearLayout.LayoutParams(-1, dp(71)));
        for (MainActivity.AppEntry app : apps) {
            View tile = buildAppTile(app, 37, 10f);
            tile.setTag(app.key);
            cardsDock.addView(tile, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        TextView discover = cardLine(I18n.s(host, "⌄  Discover", "⌄  Keşfet"), 10f, "medium", 0xFFBECADE);
        discover.setGravity(Gravity.CENTER);
        discover.setContentDescription(I18n.s(host, "Press Down from pinned apps to Discover", "Keşfetmek için aşağı basın"));
        LinearLayout.LayoutParams hint = new LinearLayout.LayoutParams(-1, dp(23));
        hint.topMargin = dp(5);
        cardsRow.addView(discover, hint);

        View previousDock = dockKey != null ? cardsDock.findViewWithTag(dockKey) : null;
        cardsLastFocus = previousDock != null ? previousDock : cardsDock.getChildCount() > 1 ? cardsDock.getChildAt(1) : cardWatch;
        if (cinemaGlass && previousDock == null) cardsLastFocus = cardWatch;
        if (returnKey != null) drawerReturnFocus = cardsDock.findViewWithTag(returnKey);
        if (cardsDrawer == null) {
            View restore = null;
            if (watchFocused) restore = cardWatch;
            else if (weatherFocused) restore = cardMid;
            else if (dockFocused) restore = cardsLastFocus;
            else if (serviceIndex >= 0 && serviceIndex < cardServices.size()) restore = cardServices.get(serviceIndex);
            else if (musicIndex >= 0) restore = cardNow == null ? cardMid : ((LinearLayout) cardNow).getChildAt(musicIndex);
            if (restore != null) restore.requestFocus();
        }
        cardsRow.post(() -> {
            View f = host.getCurrentFocus();
            if (cardsDrawer == null && (f == null || f == whoBar)) focusCardsPrimary();
        });
    }

    /** Populate in fixed language order without moving focus as artwork arrives. */
    private void addPick(LinearLayout parent, String language, String code) {
        FrameLayout tile = new FrameLayout(host);
        tile.setVisibility(View.GONE);
        tile.setOutlineProvider(host.roundedOutline(new float[]{dp(15)}));
        tile.setClipToOutline(true);
        cardsGlass(tile, 15, 0x73112035);
        cardsFocus(tile, 15);
        picks.add(tile);
        LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, -1, 1f);
        slot.leftMargin = dp(9);
        parent.addView(tile, slot);
        host.io.execute(() -> {
            StreamShelf.Poster p = StreamShelf.regional(host, code);
            if (p == null) return;
            String uri = NuvioNext.titleUri(p.kind, p.id);
            if (uri == null) return;
            Bitmap art = Suggestions.image(host, p.backdropUrl.replace("/w1280/", "/w780/"), "w780", 340);
            host.handler.post(() -> {
                if (host.isDestroyed() || parent != compactModules) return;
                if (art != null) {
                    ImageView image = new ImageView(host);
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    image.setImageBitmap(art);
                    tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
                }
                View shade = new View(host);
                GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0x13051222, 0x1D051222, 0xE9030915});
                fade.setStroke(dp(1), 0x65E3F2FF);
                fade.setCornerRadius(dp(15));
                shade.setBackground(fade);
                tile.addView(shade, new FrameLayout.LayoutParams(-1, -1));
                TextView badge = cardLine(language, 9.5f, "medium", Color.WHITE);
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                badge.setBackground(glassRim(10, 0x9B091525, 0x55E8F6FF));
                FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                corner.setMargins(dp(9), dp(8), 0, 0);
                tile.addView(badge, corner);
                TextView title = cardLine(p.title, 12f, "semibold", Color.WHITE);
                title.setSingleLine(false);
                title.setMaxLines(2);
                title.setShadowLayer(dp(3), 0, dp(1), Color.BLACK);
                title.setPadding(dp(10), 0, dp(9), dp(8));
                tile.addView(title, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                tile.setFocusable(true);
                tile.setContentDescription("Open in Nuvio: " + language + " · " + p.title);
                tile.setOnClickListener(v -> {
                    Intent link = new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(NuvioNext.PKG);
                    if (!Suggestions.start(host, link)) openAppByPackage(NuvioNext.PKG, v);
                });
                setPickVisibility();
            });
        });
    }

    private void setPickVisibility() {
        for (int i = 0; i < picks.size(); i++) {
            View v = picks.get(i);
            boolean show = v.isFocusable() && (cardNow == null || i == 0);
            if (!show && v.hasFocus()) cardWatch.requestFocus();
            v.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private View buildCompactWatch(WatchCardData item) {
        LinearLayout tile = new LinearLayout(host);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(11), 0, dp(9), 0);
        cardsGlass(tile, cinemaGlass ? 15 : 11, cinemaGlass ? 0x80323767 : 0x96101723);
        cardsFocus(tile, cinemaGlass ? 15 : 11);
        tile.setFocusable(true);
        // Long-pressing Weather with a pointer leaves Android in touch mode on recreation.
        if (cinemaGlass) tile.setFocusableInTouchMode(true);
        bindCompactWatch(tile, item);
        return tile;
    }

    /** Refresh only the contents of the focusable tile; its siblings are not media views. */
    private void bindCompactWatch(LinearLayout tile, WatchCardData item) {
        tile.removeAllViews();
        ImageView art = new ImageView(host);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setOutlineProvider(host.roundedOutline(new float[]{dp(8)}));
        art.setClipToOutline(true);
        if (item != null && item.thumb != null) art.setImageBitmap(item.thumb);
        else {
            art.setImageBitmap(Glyphs.get("play", dp(16), 0xFFF4F8FF));
            art.setPadding(dp(6), dp(6), dp(6), dp(6));
            art.setBackground(glassRim(8, 0xB4463672, 0x2AD8CFFF));
        }
        tile.addView(art, new LinearLayout.LayoutParams(dp(28), dp(28)));
        LinearLayout lines = new LinearLayout(host);
        lines.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(0, -2, 1f);
        lineParams.leftMargin = dp(10);
        tile.addView(lines, lineParams);
        String action = cinemaGlass && item == null ? "Nuvio" : I18n.s(host, "Continue Watching", "İzlemeye devam");
        lines.addView(cardLine(action, cinemaGlass && item == null ? 18f : 12f, "semibold", 0xFFF4F8FF));
        TextView detail = cardLine(item == null ? (cinemaGlass ? "Movies & series" : I18n.s(host, "Nothing in progress", "Devam eden bir şey yok")) : item.title,
                10f, "regular", 0xFFB9C4D7);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-1, -2);
        detailParams.topMargin = dp(3);
        lines.addView(detail, detailParams);
        if (cinemaGlass && item != null && NuvioNext.PKG.equals(item.pkg) && item.subtitle != null) {
            lines.addView(cardLine(item.subtitle, 9f, "medium", 0xFFE3DDFB));
        }
        if (item != null && HomeComposition.progressVisible(item.progress)) {
            android.widget.ProgressBar progress = new android.widget.ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            progress.setMax(1000);
            progress.setProgress(Math.round(1000 * item.progress));
            progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFD8CFFF));
            lines.addView(progress, new LinearLayout.LayoutParams(-1, dp(2)));
        }
        ImageView arrow = new ImageView(host);
        arrow.setImageBitmap(Glyphs.get("chevron", dp(12), 0xFFBECADE));
        tile.addView(arrow, new LinearLayout.LayoutParams(dp(12), dp(12)));
        tile.setOnClickListener(v -> {
            if (item == null) openAppByPackage("com.nuvio.tv", v);
            else openWatchCard(item);
        });
        tile.setOnLongClickListener(item == null ? null : v -> {
            showWatchCardMenu(v, item);
            return true;
        });
        tile.setLongClickable(item != null);
    }

    private View buildCompactWeather() {
        cardsWeatherView = new WeatherView(host, false, host.unit, true);
        cardsWeatherView.setContentDescription(I18n.s(host, "Weather forecast", "Hava tahmini"));
        cardsGlass(cardsWeatherView, cinemaGlass ? 15 : 11, cinemaGlass ? 0x78182840 : 0x96101723);
        cardsFocus(cardsWeatherView, cinemaGlass ? 15 : 11);
        // A reversible, profile-local choice; a normal click still shows the forecast.
        cardsWeatherView.setOnLongClickListener(v -> {
            Profiles.homePrefs(host).edit().putBoolean(GLASS_PREF, !cinemaGlass).apply();
            host.recreate();
            return true;
        });
        cardsWeatherView.setFocusable(true);
        cardsWeatherView.setOnClickListener(v -> host.showWeather());
        refreshWeatherBtn();
        return cardsWeatherView;
    }

    private void updateCompactMusic() {
        if (compactModules == null) return;
        MediaWatchService.Now now = MediaWatchService.nowPlaying();
        if (now == null || !now.live()) {
            if (cardNow != null) {
                if (cardNow.hasFocus()) cardMid.requestFocus();
                compactModules.removeView(cardNow);
                cardNow = null;
                setPickVisibility();
                compactMusicTitle = null;
                compactMusicToggle = null;
            }
            lastNowSig = "";
            return;
        }
        String sig = now.title + "#" + now.playing;
        if (cardNow != null && sig.equals(lastNowSig)) return;
        lastNowSig = sig;
        if (cardNow == null) {
            cardNow = buildCompactMusic(now);
            setPickVisibility();
            LinearLayout.LayoutParams media = new LinearLayout.LayoutParams(
                    Math.round(Math.max(1, host.screenW - dp(88)) * .278f), -1);
            media.leftMargin = dp(9);
            compactModules.addView(cardNow, media);
        }
        compactMusicTitle.setText(now.title);
        TpIcon icon = (TpIcon) compactMusicToggle.getChildAt(0);
        icon.kind = now.playing ? 3 : 1;
        icon.invalidate();
        compactMusicToggle.setContentDescription(now.playing ? I18n.s(host, "Pause", "Duraklat")
                : I18n.s(host, "Play", "Oynat"));
    }

    private View buildCompactMusic(MediaWatchService.Now now) {
        LinearLayout tile = new LinearLayout(host);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(10), 0, dp(7), 0);
        cardsGlass(tile, 11, 0x96101723);
        TextView title = compactMusicTitle = cardLine(now.title, 11f, "semibold", 0xFFF4F8FF);
        tile.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        tile.addView(musicButton(0, () -> MediaWatchService.transport("prev")), new LinearLayout.LayoutParams(dp(28), dp(28)));
        compactMusicToggle = musicButton(now.playing ? 3 : 1, () -> {
            MediaWatchService.transport("toggle");
            host.handler.postDelayed(this::updateCompactMusic, 400);
        });
        tile.addView(compactMusicToggle, new LinearLayout.LayoutParams(dp(28), dp(28)));
        tile.addView(musicButton(2, () -> MediaWatchService.transport("next")), new LinearLayout.LayoutParams(dp(28), dp(28)));
        return tile;
    }

    /** Full-bleed artwork card (tvOS "Continue Watching" tile). */
    private View buildArtCard(WatchCardData d, int index) {
        FrameLayout card = new FrameLayout(host);
        card.setFocusable(true);
        card.setClickable(true);
        card.setLongClickable(true);
        card.setElevation(dp(6));
        float r = dp(18);
        card.setOutlineProvider(host.roundedOutline(new float[]{r}));
        card.setClipToOutline(true);

        MainActivity.LiquidGlass cwGlass = new MainActivity.LiquidGlass(
                r, 0xAF131C29, host.glassSource, host.screenW, host.screenH, host.unit);
        cwGlass.lens = dp(8);
        cwGlass.rimStrength = 0.5f;
        card.setBackground(cwGlass);
        if (d != null && d.thumb != null) {
            ImageView art = new ImageView(host);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setImageBitmap(d.thumb);
            card.addView(art, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        if (d == null) {
            // Empty state: a dimmed Nuvio mark keeps the tile from reading as a black hole.
            MainActivity.AppEntry nv = null;
            for (MainActivity.AppEntry e : host.all.values()) {
                if ("com.nuvio.tv".equals(e.pkg)) { nv = e; break; }
            }
            Bitmap mark = nv != null ? getCircleAppIcon(nv) : null;
            if (mark != null) {
                ImageView wm = new ImageView(host);
                wm.setImageBitmap(mark);
                wm.setAlpha(0.55f);
                FrameLayout.LayoutParams wlp2 = new FrameLayout.LayoutParams(dp(54), dp(54));
                wlp2.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                wlp2.topMargin = dp(24);
                card.addView(wm, wlp2);
            }
        }

        View vig = new View(host);
        GradientDrawable vg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0006080E, 0x1A06080E, 0xC806080E, 0xE806080E});
        vg.setCornerRadius(r);
        vig.setBackground(vg);
        if (d != null) card.addView(vig, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.BOTTOM);
        body.setPadding(dp(15), dp(13), dp(15), dp(d == null ? 13 : 20));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        card.addView(body, blp);

        LinearLayout kicker = new LinearLayout(host);
        kicker.setOrientation(LinearLayout.HORIZONTAL);
        kicker.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setCornerRadius(dp(1f));
        dotBg.setColor(0xF2FFFFFF);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(3.5f), dp(3.5f));
        dotLp.rightMargin = dp(5);
        kicker.addView(dot, dotLp);
        TextView kickerTxt = new TextView(host);
        Ui.textSize(kickerTxt, 8.5f);
        kickerTxt.setTypeface(Ui.font(host, "semibold"));
        kickerTxt.setLetterSpacing(0.14f);
        kickerTxt.setTextColor(0xC7FFFFFF);
        kickerTxt.setSingleLine(true);
        kickerTxt.setText(d == null
                ? I18n.s(host, "CONTINUE WATCHING", "İZLEMEYE DEVAM")
                : (d.appName != null ? d.appName.toUpperCase(I18n.locale(host)) : I18n.s(host, "KEEP WATCHING", "İZLEMEYE DEVAM")));
        kicker.addView(kickerTxt);
        body.addView(kicker);

        TextView titleTxt = new TextView(host);
        Ui.textSize(titleTxt, 15.5f);
        titleTxt.setTypeface(Ui.font(host, "semibold"));
        titleTxt.setTextColor(0xFFF7F8FA);
        titleTxt.setSingleLine(true);
        titleTxt.setEllipsize(TextUtils.TruncateAt.END);
        titleTxt.setText(d == null ? I18n.s(host, "Nothing in progress", "Devam eden bir şey yok") : d.title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(4);
        body.addView(titleTxt, tlp);

        TextView subTxt = new TextView(host);
        Ui.textSize(subTxt, 10.2f);
        subTxt.setTypeface(Ui.font(host, "regular"));
        subTxt.setTextColor(0xB8F4F4F6);
        subTxt.setSingleLine(true);
        subTxt.setEllipsize(TextUtils.TruncateAt.END);
        subTxt.setText(d == null
                ? I18n.s(host, "Open Nuvio", "Nuvio’yu aç")
                : d.subtitle);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.topMargin = dp(1);
        body.addView(subTxt, slp2);

        if (d != null && HomeComposition.progressVisible(d.progress)) {
            FrameLayout track = new FrameLayout(host);
            GradientDrawable tb = new GradientDrawable();
            tb.setCornerRadius(dp(1.5f));
            tb.setColor(0x3DFFFFFF);
            track.setBackground(tb);
            View fill = new View(host);
            GradientDrawable fb = new GradientDrawable();
            fb.setCornerRadius(dp(1.5f));
            fb.setColor(0xEBFFFFFF);
            fill.setBackground(fb);
            track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
            final FrameLayout trackRef = track;
            final View fillRef = fill;
            pendingBars.add(() -> {
                int w = trackRef.getWidth();
                if (w > 0) {
                    FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                            HomeComposition.progressFillPx(w, d.progress),
                            ViewGroup.LayoutParams.MATCH_PARENT);
                    fillRef.setLayoutParams(flp);
                }
            });
            FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(3f));
            trLp.gravity = Gravity.BOTTOM;
            trLp.leftMargin = dp(15);
            trLp.rightMargin = dp(15);
            trLp.bottomMargin = dp(13);
            card.addView(track, trLp);
        }

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(r);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(1.5f), 0xD9FFFFFF);
        card.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? ring : null);
            v.animate().withLayer().scaleX(has ? 1.02f : 1f).scaleY(has ? 1.02f : 1f)
                    .translationZ(has ? dp(12) : 0)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
            flushPendingBars();
        });
        card.setOnClickListener(v -> {
            if (d != null) {
                openWatchCard(d);
            } else {
                openAppByPackage("com.nuvio.tv", v);
            }
        });
        card.setOnLongClickListener(v -> {
            if (d != null) showWatchCardMenu(v, d);
            return d != null;
        });
        return card;
    }

    // ---- Now playing card (live media session) ---------------------------------------------

    private View cardNow;
    private TextView nowSubTxt;
    private View nowFill;
    private FrameLayout nowTrack;

    private final Runnable nowTick = new Runnable() {
        @Override public void run() {
            if (!cards || cardNow == null) return;
            paintNow(MediaWatchService.nowPlaying());
            host.handler.postDelayed(this, 1000);
        }
    };

    private void startNowTick() {
        host.handler.removeCallbacks(nowTick);
        host.handler.postDelayed(nowTick, 1000);
    }

    private void paintNow(MediaWatchService.Now n) {
        if (n == null || nowSubTxt == null) return;
        StringBuilder sb = new StringBuilder();
        if (n.sub != null && !n.sub.isEmpty()) sb.append(n.sub).append("  ");
        sb.append(clock(n.pos));
        if (n.dur > 0) sb.append(" / ").append(clock(n.dur));
        nowSubTxt.setText(sb.toString());
        if (nowFill != null && nowTrack != null) {
            int w = nowTrack.getWidth();
            float f = n.dur > 0 ? Math.min(1f, n.pos / (float) n.dur) : 0f;
            if (w > 0) {
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        Math.max(0, Math.min(w, (int) (w * f))), ViewGroup.LayoutParams.MATCH_PARENT);
                nowFill.setLayoutParams(lp);
            }
        }
    }

    private static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private Bitmap decodeArt(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(path, probe);
            int sample = 1;
            while (probe.outWidth / (sample * 2) >= dp(320)) sample *= 2;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeFile(path, o);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Artwork card for the session that is playing right now; OK toggles play/pause. */
    private View buildNowCard(MediaWatchService.Now n) {
        FrameLayout card = new FrameLayout(host);
        card.setFocusable(true);
        card.setClickable(true);
        card.setElevation(dp(6));
        float r = dp(18);
        card.setOutlineProvider(host.roundedOutline(new float[]{r}));
        card.setClipToOutline(true);

        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF232833, 0xFF101318});
        bg.setCornerRadius(r);
        card.setBackground(bg);

        Bitmap art = decodeArt(n.artPath);
        if (art != null) {
            ImageView iv = new ImageView(host);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(art);
            card.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        View vig = new View(host);
        GradientDrawable vg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x3306080E, 0x1A06080E, 0xC806080E, 0xF006080E});
        vg.setCornerRadius(r);
        vig.setBackground(vg);
        card.addView(vig, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // State chip, top-right: pause bars while playing, a play triangle while paused.
        FrameLayout chip = new FrameLayout(host);
        MainActivity.LiquidGlass cg = new MainActivity.LiquidGlass(
                dp(13), 0x00000000, host.glassSource, host.screenW, host.screenH, host.unit);
        cg.lens = dp(3);
        cg.rimStrength = 0.35f;
        chip.setBackground(cg);
        final boolean playing = n.playing;
        chip.addView(new NowIcon(playing), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams chlp = new FrameLayout.LayoutParams(dp(26), dp(26));
        chlp.gravity = Gravity.TOP | Gravity.RIGHT;
        chlp.topMargin = dp(12);
        chlp.rightMargin = dp(12);
        card.addView(chip, chlp);

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.BOTTOM);
        body.setPadding(dp(15), dp(13), dp(15), dp(20));
        card.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout kicker = new LinearLayout(host);
        kicker.setOrientation(LinearLayout.HORIZONTAL);
        kicker.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setCornerRadius(dp(1f));
        dotBg.setColor(0xFFF04E6B);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(3.5f), dp(3.5f));
        dotLp.rightMargin = dp(5);
        kicker.addView(dot, dotLp);
        TextView kt = new TextView(host);
        Ui.textSize(kt, 8.5f);
        kt.setTypeface(Ui.font(host, "semibold"));
        kt.setLetterSpacing(0.14f);
        kt.setTextColor(0xC7FFFFFF);
        kt.setSingleLine(true);
        kt.setText(I18n.s(host, "NOW PLAYING", "ŞİMDİ ÇALIYOR")
                + (n.appLabel != null && !n.appLabel.isEmpty() ? " · " + n.appLabel.toUpperCase(I18n.locale(host)) : ""));
        kicker.addView(kt);
        body.addView(kicker);

        TextView title = new TextView(host);
        Ui.textSize(title, 15.5f);
        title.setTypeface(Ui.font(host, "semibold"));
        title.setTextColor(0xFFF7F8FA);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setText(n.title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(4);
        body.addView(title, tlp);

        nowSubTxt = new TextView(host);
        Ui.textSize(nowSubTxt, 10.2f);
        nowSubTxt.setTypeface(Ui.font(host, "regular"));
        nowSubTxt.setTextColor(0xB8F4F4F6);
        nowSubTxt.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(1);
        body.addView(nowSubTxt, slp);

        nowTrack = new FrameLayout(host);
        GradientDrawable tb = new GradientDrawable();
        tb.setCornerRadius(dp(1.5f));
        tb.setColor(0x3DFFFFFF);
        nowTrack.setBackground(tb);
        nowFill = new View(host);
        GradientDrawable fb = new GradientDrawable();
        fb.setCornerRadius(dp(1.5f));
        fb.setColor(0xEBFFFFFF);
        nowFill.setBackground(fb);
        nowTrack.addView(nowFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3f));
        trLp.gravity = Gravity.BOTTOM;
        trLp.leftMargin = dp(15);
        trLp.rightMargin = dp(15);
        trLp.bottomMargin = dp(13);
        card.addView(nowTrack, trLp);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(r);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(1.5f), 0xD9FFFFFF);
        card.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? ring : null);
            v.animate().withLayer().scaleX(has ? 1.02f : 1f).scaleY(has ? 1.02f : 1f)
                    .translationZ(has ? dp(12) : 0)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        card.setOnLongClickListener(v -> {
            showNowMenu(v);
            return true;
        });
        card.setOnClickListener(v -> {
            MediaWatchService.transport("toggle");
            host.handler.postDelayed(() -> {
                lastCardsSig = "";
                reloadCards();
            }, 420);
        });

        paintNow(n);
        startNowTick();
        return card;
    }

    /** Two pause bars or a play triangle, drawn rather than glyphed (no font dependency). */
    private final class NowIcon extends View {
        private final boolean playing;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path tri = new android.graphics.Path();

        NowIcon(boolean playing) {
            super(host);
            this.playing = playing;
            p.setColor(0xFFF4F4F6);
            p.setStyle(android.graphics.Paint.Style.FILL);
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            if (playing) {
                float bh = h * 0.34f, bw = w * 0.09f, gap = w * 0.10f;
                c.drawRoundRect(cx - bw - gap / 2, cy - bh / 2, cx - gap / 2, cy + bh / 2, bw, bw, p);
                c.drawRoundRect(cx + gap / 2, cy - bh / 2, cx + bw + gap / 2, cy + bh / 2, bw, bw, p);
            } else {
                float bh = h * 0.36f, bw = w * 0.30f;
                tri.reset();
                tri.moveTo(cx - bw * 0.45f, cy - bh / 2);
                tri.lineTo(cx + bw * 0.55f, cy);
                tri.lineTo(cx - bw * 0.45f, cy + bh / 2);
                tri.close();
                c.drawPath(tri, p);
            }
        }
    }

    /** Inputs switcher, used for card 2 when there is no second in-progress title. */
    private View buildInputsCard() {
        FrameLayout card = new FrameLayout(host);
        card.setFocusable(true);
        card.setClickable(true);
        card.setElevation(dp(6));
        float r = dp(18);
        card.setBackground(null);

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.BOTTOM);
        body.setPadding(dp(15), dp(13), dp(15), dp(15));

        ImageView bigGlyph = new ImageView(host);
        bigGlyph.setImageBitmap(Glyphs.get("input", dp(46), 0x59FFFFFF));
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        bgLp.bottomMargin = dp(10);
        body.addView(bigGlyph, bgLp);
        card.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout kicker = new LinearLayout(host);
        kicker.setOrientation(LinearLayout.HORIZONTAL);
        kicker.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(host);
        ic.setImageBitmap(Glyphs.get("input", dp(12), 0xC7FFFFFF));
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(dp(12), dp(12));
        iclp.rightMargin = dp(5);
        kicker.addView(ic, iclp);
        TextView kt = new TextView(host);
        Ui.textSize(kt, 8.5f);
        kt.setTypeface(Ui.font(host, "semibold"));
        kt.setLetterSpacing(0.14f);
        kt.setTextColor(0xC7FFFFFF);
        kt.setShadowLayer(dp(4), 0f, dp(1), 0xB3000000);
        kt.setText(I18n.s(host, "INPUTS", "GİRİŞLER"));
        kicker.addView(kt);
        body.addView(kicker);

        TextView titleTxt = new TextView(host);
        Ui.textSize(titleTxt, 15.5f);
        titleTxt.setTypeface(Ui.font(host, "semibold"));
        titleTxt.setTextColor(0xFFF7F8FA);
        titleTxt.setShadowLayer(dp(5), 0f, dp(1), 0xCC000000);
        titleTxt.setText(I18n.s(host, "Switch source", "Kaynak değiştir"));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(4);
        body.addView(titleTxt, tlp);

        TextView sub = new TextView(host);
        Ui.textSize(sub, 10.2f);
        sub.setTypeface(Ui.font(host, "regular"));
        sub.setTextColor(0xC4F4F4F6);
        sub.setShadowLayer(dp(4), 0f, dp(1), 0xB3000000);
        sub.setText(I18n.s(host, "HDMI 1  ·  HDMI 2  ·  TV", "HDMI 1  ·  HDMI 2  ·  TV"));
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.topMargin = dp(1);
        body.addView(sub, slp2);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(r);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(1.5f), 0xD9FFFFFF);
        card.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? ring : null);
            v.animate().withLayer().scaleX(has ? 1.02f : 1f).scaleY(has ? 1.02f : 1f)
                    .translationZ(has ? dp(12) : 0)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        card.setOnClickListener(v ->
                ControlPanelOverlay.openInputs(host, () -> host.showInputs(card)));
        return card;
    }

    /** Round transport button. */
    private FrameLayout musicButton(int kind, Runnable action) {
        FrameLayout b = new FrameLayout(host);
        b.setFocusable(true);
        b.setClickable(true);
        if (kind == 0) b.setContentDescription(I18n.s(host, "Previous", "Önceki"));
        if (kind == 2) b.setContentDescription(I18n.s(host, "Next", "Sonraki"));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x26FFFFFF);
        b.setBackground(bg);
        b.addView(new TpIcon(host, kind), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        b.setOnClickListener(v -> action.run());
        b.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.14f : 1f).scaleY(has ? 1.14f : 1f)
                    .setDuration(110).setInterpolator(MainActivity.LIFT).start();
            if (v.getBackground() != null) v.getBackground().setAlpha(has ? 255 : 100);
        });
        return b;
    }

    /** Transport glyph drawn in code so it never depends on an emoji font. */
    private static final class TpIcon extends View {
        private int kind;

        TpIcon(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h) * 0.30f;
            float cx = w / 2f, cy = h / 2f;
            float th = s * 1.05f;
            float rw = s * 0.30f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFFF2F4F8);
            android.graphics.Path t = new android.graphics.Path();
            if (kind == 1) {
                t.moveTo(cx - s * 0.42f, cy - th);
                t.lineTo(cx - s * 0.42f, cy + th);
                t.lineTo(cx + s * 0.82f, cy);
                t.close();
                cv.drawPath(t, p);
            } else if (kind == 3) {
                float half = s * 0.24f;
                cv.drawRect(cx - s * 0.58f - half, cy - th, cx - s * 0.58f + half, cy + th, p);
                cv.drawRect(cx + s * 0.58f - half, cy - th, cx + s * 0.58f + half, cy + th, p);
            } else if (kind == 0) {
                t.moveTo(cx + s * 0.52f, cy - th);
                t.lineTo(cx + s * 0.52f, cy + th);
                t.lineTo(cx - s * 0.48f, cy);
                t.close();
                cv.drawPath(t, p);
                cv.drawRect(cx - s * 0.86f, cy - th, cx - s * 0.86f + rw, cy + th, p);
            } else {
                t.moveTo(cx - s * 0.52f, cy - th);
                t.lineTo(cx - s * 0.52f, cy + th);
                t.lineTo(cx + s * 0.48f, cy);
                t.close();
                cv.drawPath(t, p);
                cv.drawRect(cx + s * 0.86f - rw, cy - th, cx + s * 0.86f, cy + th, p);
            }
        }
    }

    /** Glass panel with a 2x3 grid of the first six launcher apps. */
    private View buildAppTile(MainActivity.AppEntry e, int iconDp, float labelSp) {
        LinearLayout tile = new LinearLayout(host);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setDefaultFocusHighlightEnabled(false);
        tile.setPadding(dp(2), dp(3), dp(2), dp(3));

        final boolean moreTile = MORE_KEY.equals(e.key);
        ImageView icon = new ImageView(host);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap bmp = !moreTile && e.icon != null ? getCircleAppIcon(e) : null;
        if (bmp != null) {
            icon.setImageBitmap(bmp);
        } else {
            icon.setImageBitmap(Glyphs.get("apps", dp(iconDp - 4), 0xFFF4F4F6));
        }
        final boolean pinnedTile = iconDp == 37;
        FrameLayout iconWell = new FrameLayout(host);
        icon.setOutlineProvider(host.roundedOutline(new float[]{dp(8)}));
        icon.setClipToOutline(true);
        iconWell.addView(icon, new FrameLayout.LayoutParams(dp(iconDp - 4), dp(iconDp - 4), Gravity.CENTER));
        tile.addView(iconWell, new LinearLayout.LayoutParams(dp(iconDp + 12), dp(iconDp + 6)));

        TextView label = new TextView(host);
        Ui.textSize(label, labelSp);
        label.setTypeface(Ui.font(host, "regular"));
        label.setTextColor(0xE6F4F4F6);
        label.setShadowLayer(dp(4), 0f, dp(1), 0xB3000000);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setText(e.label);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(4);
        tile.addView(label, llp);

        GradientDrawable selected = glassRim(12, 0x3DFFFFFF, 0xCCFFFFFF);
        tile.setOnFocusChangeListener((v, has) -> {
            if (has && pinnedTile) cardsLastFocus = v;
            if (cinemaGlass && pinnedTile) host.tintEdge(has && !moreTile ? e.color : 0, true);
            if (pinnedTile) iconWell.setBackground(has ? selected : null);
            // The library cell supplies its own outline; don’t draw an inner ring too.
            float scale = has ? (pinnedTile ? 1.06f : 1.025f) : 1f;
            tile.animate().withLayer().scaleX(scale).scaleY(scale)
                    .setDuration(140).setInterpolator(MainActivity.LIFT).start();
            label.setTextColor(has ? 0xFFFFFFFF : 0xFFB9C4D7);
            label.setTypeface(Ui.font(host, has ? "semibold" : "regular"));
        });
        tile.setOnClickListener(v -> {
            if (moreTile) {
                showCardsDrawer();
            } else {
                hideCardsDrawer();
                host.launchAnimated(v, e);
            }
        });
        tile.setOnLongClickListener(v -> {
            if (moreTile) {
                showCardsDrawer();
                return true;
            }
            int realIdx = host.apps.indexOf(e);
            if (realIdx >= 0) {
                showDockAppMenu(realIdx, e, v);
                return true;
            }
            return false;
        });
        if (moreTile) cardAppsTile = tile;
        if (iconDp == 37) cardAppTiles.add(tile);
        return tile;
    }

    // ---------------------------------------------------------------- Cards: resume / drawer / transport

    private View cardsDrawer;
    private View drawerFirstApp;
    private View drawerReturnFocus;
    private boolean drawerFromDown;
    private View cardAppsTile;

    /** Card 1 when there is no watch history: the app used last, so the slot is never blank. */
    private View buildResumeCard() {
        final MainActivity.AppEntry last = lastUsedApp();
        if (last == null) return null;

        FrameLayout card = new FrameLayout(host);
        card.setFocusable(true);
        card.setClickable(true);
        card.setElevation(dp(6));
        float r = dp(18);
        card.setOutlineProvider(host.roundedOutline(new float[]{r}));
        card.setClipToOutline(true);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                r, 0x7A12141A, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(6);
        glass.rimStrength = 0.45f;
        card.setBackground(glass);

        ImageView icon = new ImageView(host);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap bmp = last.icon != null ? getCircleAppIcon(last) : null;
        if (bmp != null) icon.setImageBitmap(bmp);
        else icon.setImageBitmap(Glyphs.get("apps", dp(44), 0xFFF4F4F6));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(56), dp(56));
        ilp.gravity = Gravity.TOP | Gravity.START;
        ilp.leftMargin = dp(15);
        ilp.topMargin = dp(14);
        card.addView(icon, ilp);

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.BOTTOM);
        body.setPadding(dp(15), dp(13), dp(15), dp(15));
        card.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView kicker = new TextView(host);
        Ui.textSize(kicker, 8.5f);
        kicker.setTypeface(Ui.font(host, "semibold"));
        kicker.setLetterSpacing(0.14f);
        kicker.setTextColor(0xC7FFFFFF);
        kicker.setSingleLine(true);
        kicker.setEllipsize(TextUtils.TruncateAt.END);
        kicker.setText(I18n.s(host, "PICK UP WHERE YOU LEFT OFF", "KALDIĞIN YERDEN DEVAM ET"));
        body.addView(kicker);

        TextView title = new TextView(host);
        Ui.textSize(title, 15.5f);
        title.setTypeface(Ui.font(host, "semibold"));
        title.setTextColor(0xFFF7F8FA);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setText(last.label);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(3);
        body.addView(title, tlp);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(r);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(1.5f), 0xD9FFFFFF);
        card.setOnFocusChangeListener((v, has) -> {
            v.setForeground(has ? ring : null);
            v.animate().withLayer().scaleX(has ? 1.02f : 1f).scaleY(has ? 1.02f : 1f)
                    .translationZ(has ? dp(12) : 0)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        card.setOnClickListener(v -> host.launchAnimated(v, last));
        card.setOnLongClickListener(v -> {
            int realIdx = host.apps.indexOf(last);
            if (realIdx >= 0) {
                showDockAppMenu(realIdx, last, v);
                return true;
            }
            return false;
        });
        return card;
    }

    /** Most recently used launchable app, this launcher excluded. */
    private MainActivity.AppEntry lastUsedApp() {
        // What this launcher launched last is the most reliable signal; getUsageStats is only
        // a seed for the very first run.
        String key = host.prefs.getString("cards_last_launch", null);
        if (key != null) {
            for (MainActivity.AppEntry e : host.apps) {
                if (e != null && key.equals(e.key)) return e;
            }
        }
        try {
            UsageStatsManager usm = (UsageStatsManager) host.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST,
                    now - 604800000L, now);
            if (stats == null || stats.isEmpty()) return null;
            UsageStats best = null;
            for (UsageStats us : stats) {
                if (us == null || us.getLastTimeUsed() <= 0) continue;
                if (host.getPackageName().equals(us.getPackageName())) continue;
                if (best == null || us.getLastTimeUsed() > best.getLastTimeUsed()) best = us;
            }
            if (best == null) return null;
            String pkg = best.getPackageName();
            for (MainActivity.AppEntry e : host.apps) {
                if (e == null || e.pkg == null) continue;
                if (MORE_KEY.equals(e.key) || GEAR_KEY.equals(e.key)) continue;
                if (e.pkg.equals(pkg)) return e;
            }
        } catch (Throwable ignored) {
            // Usage-access not granted: the card simply stays on the empty state.
        }
        return null;
    }

    /** Full app drawer for cards mode, six across. */
    private void showCardsDrawer() {
        showCardsDrawer(false);
    }

    private static final class DiscoverTitle {
        final String name, art;

        DiscoverTitle(String name, String art) {
            this.name = name;
            this.art = art;
        }
    }

    /** A non-interactive preview behind the scroller, owned by one Discover drawer. */
    private final class DiscoverBackdrop implements ViewTreeObserver.OnGlobalFocusChangeListener {
        final FrameLayout drawer, surface;
        final ImageView image, incoming;
        final TextView heading;
        final ExecutorService images = Executors.newFixedThreadPool(2,
                task -> new Thread(task, "discover-art"));
        final LruCache<String, Bitmap> cache = new LruCache<>(3);
        final Runnable requestArt = this::load;
        String selectedArt;
        Future<?> inFlight;
        int generation;

        DiscoverBackdrop(FrameLayout drawer, TextView heading) {
            this.drawer = drawer;
            this.heading = heading;
            surface = new FrameLayout(host);
            surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            surface.setAlpha(0f);
            image = new ImageView(host);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            surface.addView(image, new FrameLayout.LayoutParams(-1, -1));
            // Second layer for the cross-fade: the previous title's art stays up until the next one is
            // decoded, so scrubbing never dips to black.
            incoming = new ImageView(host);
            incoming.setScaleType(ImageView.ScaleType.CENTER_CROP);
            incoming.setAlpha(0f);
            surface.addView(incoming, new FrameLayout.LayoutParams(-1, -1));
            addShade(GradientDrawable.Orientation.LEFT_RIGHT,
                    0xEB090D15, 0x6A090D15, 0x20090D15, 0x22090D15);
            addShade(GradientDrawable.Orientation.TOP_BOTTOM,
                    0x14090D15, 0x23090D15, 0xAD090D15, 0xF5090D15);
            drawer.addView(surface, drawer.getChildCount() - 1, new FrameLayout.LayoutParams(-1, -1));
            drawer.getViewTreeObserver().addOnGlobalFocusChangeListener(this);
            drawer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { }
                @Override public void onViewDetachedFromWindow(View v) {
                    ViewTreeObserver observer = drawer.getViewTreeObserver();
                    if (observer.isAlive()) observer.removeOnGlobalFocusChangeListener(DiscoverBackdrop.this);
                    v.removeOnAttachStateChangeListener(this);
                    host.handler.removeCallbacks(requestArt);
                    images.shutdownNow();
                    cache.evictAll();
                }
            });
        }

        private void addShade(GradientDrawable.Orientation direction, int... colors) {
            View shade = new View(host);
            shade.setBackground(new GradientDrawable(direction, colors));
            surface.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        }

        @Override public void onGlobalFocusChanged(View previous, View focus) {
            if (cardsDrawer != drawer) return;
            DiscoverTitle show = isInside(focus, drawer) && focus.getTag() instanceof DiscoverTitle
                    ? (DiscoverTitle) focus.getTag() : null;
            heading.setText(show == null || TextUtils.isEmpty(show.name) ? "Discover" : show.name);
            String nextArt = show == null ? null : show.art;
            if (TextUtils.equals(nextArt, selectedArt)) return;
            selectedArt = nextArt;
            generation++;
            host.handler.removeCallbacks(requestArt);
            if (inFlight != null) inFlight.cancel(true);
            // Settle-first: the previous art stays readable while the new title is only a keypress
            // away. Nothing goes black until we know the new title has no art at all.
            if (TextUtils.isEmpty(nextArt)) {
                surface.animate().cancel();
                surface.animate().alpha(0f).setDuration(140).start();
                return;
            }
            Bitmap cached = cache.get(nextArt);
            if (cached != null) reveal(cached);
            else host.handler.postDelayed(requestArt, 150);
        }

        private void load() {
            if (cardsDrawer != drawer || !drawer.isAttachedToWindow()) return;
            String url = selectedArt;
            int request = generation;
            inFlight = images.submit(() -> {
                Bitmap art = Suggestions.image(host, url, "w1280", 1280);
                // Watch Next may publish a vertical poster instead of a landscape backdrop.
                if (art == null || art.getWidth() < 1.3f * art.getHeight()) {
                    // No usable art: drop the previous title's backdrop rather than leave it lying.
                    host.handler.post(() -> {
                        if (cardsDrawer != drawer || !drawer.isAttachedToWindow() || request != generation) return;
                        surface.animate().cancel();
                        surface.animate().alpha(0f).setDuration(140).start();
                    });
                    return;
                }
                host.handler.post(() -> {
                    if (cardsDrawer != drawer || !drawer.isAttachedToWindow() || request != generation) return;
                    cache.put(url, art);
                    reveal(art);
                });
            });
        }

        private void reveal(Bitmap art) {
            incoming.animate().cancel();
            incoming.setImageBitmap(art);
            incoming.setAlpha(0f);
            incoming.animate().alpha(1f).setDuration(220).withEndAction(() -> {
                image.setImageBitmap(art);
                incoming.setAlpha(0f);
                incoming.setImageDrawable(null);
            }).start();
            surface.animate().cancel();
            surface.animate().alpha(1f).setDuration(160).start();
        }
    }

    private void showCardsDrawer(boolean fromDown) {
        if (cardsDrawer != null) return;
        FrameLayout layer = new FrameLayout(host);
        layer.setBackgroundColor(0xFF090D15);
        if (host.glassBg != null && !host.glassBg.isRecycled()) {
            ImageView backdrop = new ImageView(host);
            backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
            backdrop.setImageBitmap(host.glassBg);
            backdrop.setColorFilter(0xC0090D15, android.graphics.PorterDuff.Mode.SRC_OVER);
            layer.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        }
        layer.setClickable(true);
        layer.setFocusable(false);

        ScrollView scroller = new ScrollView(host);
        scroller.setFocusable(false);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        layer.addView(scroller, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(host);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(38), dp(30), dp(38), dp(28));
        scroller.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView eyebrow = shelfTitle(fromDown ? "HOME  /  DISCOVER" : "HOME  /  LIBRARY");
        eyebrow.setTextColor(0xFFB6CBE0);
        eyebrow.setLetterSpacing(0.13f);
        col.addView(eyebrow);
        TextView pageTitle = shelfTitle(fromDown ? "Discover" : "All Apps");
        Ui.textSize(pageTitle, 27f);
        if (fromDown) {
            pageTitle.setMaxWidth(Math.round(host.screenW * .51f));
            pageTitle.setSingleLine(true);
            pageTitle.setEllipsize(TextUtils.TruncateAt.END);
        }
        LinearLayout.LayoutParams pageLp = new LinearLayout.LayoutParams(-1, -2);
        if (fromDown) pageLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        pageLp.bottomMargin = dp(fromDown ? 59 : 16);
        col.addView(pageTitle, pageLp);
        View firstShelfItem = fromDown ? buildHomeShelves(col, scroller) : null;

        TextView head = new TextView(host);
        Ui.textSize(head, 16f);
        head.setTypeface(Ui.font(host, "semibold"));
        head.setTextColor(0xFFF4F4F6);
        head.setText(I18n.s(host, "All Apps", "Uygulamalar"));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(10);
        if (fromDown) col.addView(head, hlp);

        List<MainActivity.AppEntry> all = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        MainActivity.AppEntry dockOnly = dockJellyfin();
        if (dockOnly != null) seenKeys.add(dockOnly.key);
        for (MainActivity.AppEntry e : host.apps) {
            if (e == null || e.key == null) continue;
            if (GEAR_KEY.equals(e.key) || MORE_KEY.equals(e.key)) continue;
            if (!seenKeys.add(e.key)) continue;
            all.add(e);
        }
        for (MainActivity.AppEntry e : host.otherApps) {
            if (e == null || e.key == null) continue;
            if (GEAR_KEY.equals(e.key) || MORE_KEY.equals(e.key)) continue;
            if (!seenKeys.add(e.key)) continue;
            all.add(e);
        }

        final int perRow = 6;
        View first = null;
        LinearLayout rowView = null;
        for (int i = 0; i < all.size(); i++) {
            if (i % perRow == 0) {
                rowView = new LinearLayout(host);
                rowView.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(104));
                rlp.bottomMargin = dp(8);
                col.addView(rowView, rlp);
            }
            View tile = buildAppTile(all.get(i), 52, 11.5f);
            if (first == null) first = tile;
            tile.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable cell = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0x28FFFFFF, 0x10000000});
            cell.setCornerRadius(dp(16));
            cell.setStroke(dp(1), 0x25E7F2FF);
            GradientDrawable selected = new GradientDrawable();
            selected.setColor(0x25CBE8FF);
            selected.setCornerRadius(dp(16));
            selected.setStroke(dp(1.5f), 0xFFD9ECFF);
            android.graphics.drawable.StateListDrawable surface = new android.graphics.drawable.StateListDrawable();
            surface.addState(new int[]{android.R.attr.state_focused}, selected);
            surface.addState(new int[]{}, cell);
            tile.setBackground(surface);
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            cellLp.leftMargin = dp(5);
            cellLp.rightMargin = dp(5);
            rowView.addView(tile, cellLp);
        }
        if (rowView != null) {
            for (int i = all.size() % perRow; i > 0 && i < perRow; i++) {
                LinearLayout.LayoutParams filler = new LinearLayout.LayoutParams(0, -1, 1f);
                filler.setMargins(dp(5), 0, dp(5), 0);
                rowView.addView(new View(host), filler);
            }
        }


        overlay.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        addSettingsRow(col);
        drawerReturnFocus = host.getCurrentFocus();
        cardsDrawer = layer;
        drawerFirstApp = first;
        drawerFromDown = fromDown;
        if (fromDown) new DiscoverBackdrop(layer, pageTitle).onGlobalFocusChanged(null, host.getCurrentFocus());
        final View target = fromDown && firstShelfItem != null ? firstShelfItem
                : first != null ? first : cardAppsTile;
        layer.setTranslationY(host.screenH);
        layer.animate().translationY(0).setDuration(260).setInterpolator(MainActivity.LIFT).start();
        cardsRow.animate().translationY(-dp(60)).alpha(0f).setDuration(220).start();
        layer.post(() -> {
            if (cardsDrawer == layer && target != null && !isInside(host.getCurrentFocus(), layer))
                target.requestFocus();
            if (firstShelfItem != null) showDiscoverHeader(scroller, firstShelfItem);
        });
    }

    private void showDiscoverHeader(ScrollView scroller, View first) {
        // The initial app fallback may have scrolled down before the first shelf finished loading.
        scroller.post(() -> {
            if (first.hasFocus() && isInside(first, cardsDrawer)) scroller.scrollTo(0, 0);
        });
    }

    /** Apple TV-style Settings row: glass tiles that jump straight to the common panels. */
    private void addSettingsRow(LinearLayout col) {
        TextView h = shelfTitle(I18n.s(host, "Settings", "Ayarlar"));
        LinearLayout.LayoutParams hl0 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hl0.topMargin = dp(16);
        col.addView(h, hl0);
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Object[][] tiles = {
                {"Home", "sliders", null},
                {"Network", "gear", Settings.ACTION_WIFI_SETTINGS},
                {"Display", "gear", Settings.ACTION_DISPLAY_SETTINGS},
                {"Sound", "gear", Settings.ACTION_SOUND_SETTINGS},
                {"Bluetooth", "gear", Settings.ACTION_BLUETOOTH_SETTINGS},
                {"All settings", "gear", Settings.ACTION_SETTINGS},
        };
        for (final Object[] t : tiles) {
            TextView tv = new TextView(host);
            Ui.textSize(tv, 10f);
            tv.setTypeface(Ui.font(host, "semibold"));
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(0xFFF4F4F6);
            tv.setText((String) t[0]);
            final GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(0x33FFFFFF);
            tv.setBackground(bg);
            focusable(tv);
            tv.setOnClickListener(v -> {
                if (t[2] == null) {
                    host.returningFromSettings = true;
                    host.startActivity(new Intent(host, SettingsActivity.class));
                } else {
                    if (Settings.ACTION_BLUETOOTH_SETTINGS.equals(t[2])) ControlPanelOverlay.openBluetoothSettings(host);
                    else host.startSafe(new Intent((String) t[2]));
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(120), dp(52));
            lp.rightMargin = dp(10);
            row.addView(tv, lp);
        }
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.topMargin = dp(6);
        col.addView(shelfScroller(row), rl);
    }

    private static boolean isInside(View v, View parent) {
        if (v == null) return false;
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p == parent) return true;
            p = p.getParent();
        }
        return false;
    }

    private TextView shelfTitle(String t) {
        TextView h = new TextView(host);
        Ui.textSize(h, 13f);
        h.setTypeface(Ui.font(host, "semibold"));
        h.setTextColor(0xFFF4F4F6);
        h.setText(t);
        return h;
    }

    private HorizontalScrollView shelfScroller(LinearLayout row) {
        HorizontalScrollView hs = new HorizontalScrollView(host);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return hs;
    }

    private View focusable(View v) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setDefaultFocusHighlightEnabled(false);
        final GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(9));
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(Math.max(2, dp(2)), 0xEBFFFFFF);
        v.setOnFocusChangeListener((x, has) -> {
            x.setForeground(has ? ring : null);
            x.animate().withLayer()
                    .scaleX(has ? 1.09f : 1f).scaleY(has ? 1.09f : 1f)
                    .translationZ(has ? dp(16) : 0)
                    .setDuration(150).setInterpolator(MainActivity.LIFT).start();
            if (x instanceof ImageView) {
                ((ImageView) x).setColorFilter(has ? LIFT_FILTER : null);
            }
        });
        return v;
    }

    /** Slight luminance lift so the focused poster reads as lit, not outlined. */
    private static final ColorFilter LIFT_FILTER = new ColorMatrixColorFilter(new float[]{
            1.08f, 0, 0, 0, 6f,
            0, 1.08f, 0, 0, 6f,
            0, 0, 1.08f, 0, 6f,
            0, 0, 0, 1f, 0});

    /** Continue watching (Nuvio) and Top 10 shelves above the apps grid; returns the first focusable one. */
    private View buildHomeShelves(LinearLayout col, ScrollView scroller) {
        View first = null;
        final int mTop = dp(6);

        List<NuvioNext.Row> nuvio = host.cwEnabled() ? NuvioNext.load(host) : new ArrayList<>();
        if (!nuvio.isEmpty()) {
            col.addView(shelfTitle(I18n.s(host, "Continue watching", "İzlemeye devam et")));
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (final NuvioNext.Row r : nuvio) {
                LinearLayout item = new LinearLayout(host);
                item.setOrientation(LinearLayout.VERTICAL);
                final ImageView img = new ImageView(host);
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                img.setBackgroundColor(0x33FFFFFF);
                item.addView(img, new LinearLayout.LayoutParams(dp(150), dp(84)));
                TextView t = new TextView(host);
                Ui.textSize(t, 9.5f);
                t.setTextColor(0xFFF4F4F6);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setText(r.title);
                TextView sub = new TextView(host);
                Ui.textSize(sub, 8.5f);
                sub.setTextColor(0xB0F4F4F6);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                int left = r.remainingMin();
                sub.setText((r.episode != null ? r.episode + " \u00b7 " : "")
                        + (left > 0 ? left + " min left" + doneBy(left) : "Resume"));
                item.addView(t, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
                item.addView(sub, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
                item.setOutlineProvider(host.roundedOutline(new float[]{dp(8)}));
                item.setTag(new DiscoverTitle(r.title, r.art != null && r.art.startsWith("http") ? r.art : null));
                focusable(item);
                item.setOnClickListener(v -> {
                    try {
                        Intent it = Intent.parseUri(r.intentUri, Intent.URI_INTENT_SCHEME);
                        if (it.getPackage() == null && it.getComponent() == null) it.setPackage(NuvioNext.PKG);
                        if (Suggestions.start(host, it)) return;
                    } catch (Exception ignored) { }
                    Intent l = host.getPackageManager().getLeanbackLaunchIntentForPackage(NuvioNext.PKG);
                    if (l != null) Suggestions.start(host, l);
                });
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.rightMargin = dp(10);
                row.addView(item, ilp);
                if (first == null) first = item;
                if (r.art != null && r.art.startsWith("http")) {
                    final String art = r.art;
                    host.io.execute(() -> {
                        final Bitmap b = Suggestions.image(host, art, "w300", 300);
                        if (b != null) host.handler.post(() -> img.setImageBitmap(b));
                    });
                }
            }
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hl.topMargin = mTop;
            hl.bottomMargin = dp(14);
            col.addView(shelfScroller(row), hl);
        }

        List<StreamingActivity.Svc> svcs = StreamingActivity.loadServices(host);
        for (final StreamingActivity.Svc sv : svcs) {
            if (sv.provider < 0) continue; // Jellyfin has its own library shortcut, not TMDB rankings.
            TextView title = shelfTitle("Top 10 on " + sv.name);
            col.addView(title);
            final LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hl.topMargin = mTop;
            hl.bottomMargin = dp(14);
            HorizontalScrollView shelf = shelfScroller(row);
            col.addView(shelf, hl);
            TextView loading = shelfTitle("Loading titles…");
            row.addView(loading);
            final boolean wantFirst = first == null;
            host.io.execute(() -> {
                final List<StreamShelf.Poster> ps = StreamShelf.top10(host, sv);
                final List<Bitmap> bm = new ArrayList<>();
                for (StreamShelf.Poster p : ps) bm.add(Suggestions.image(host, "https://image.tmdb.org/t/p/w342" + p.path, "w342", 240));
                host.handler.post(() -> {
                    if (cardsDrawer == null || !isInside(row, cardsDrawer)) return;
                    row.removeView(loading);
                    if (ps.isEmpty()) {
                        title.setVisibility(View.GONE);
                        shelf.setVisibility(View.GONE);
                    }
                    for (int i = 0; i < ps.size(); i++) {
                        final StreamShelf.Poster p = ps.get(i);
                        ImageView iv = new ImageView(host);
                        iv.setContentDescription(p.title);
                        iv.setTag(new DiscoverTitle(p.title, p.backdropUrl));
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setBackgroundColor(0x33FFFFFF);
                        if (bm.get(i) != null) iv.setImageBitmap(bm.get(i));
                        iv.setOutlineProvider(host.roundedOutline(new float[]{dp(8)}));
                        iv.setClipToOutline(true);
                        focusable(iv);
                        iv.setOnClickListener(v -> StreamShelf.openInNuvio(host, p));
                        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(84), dp(126));
                        plp.rightMargin = dp(10);
                        row.addView(iv, plp);
                        if (wantFirst && i == 0 && drawerFromDown && isInside(row, cardsDrawer)
                                && host.getCurrentFocus() == drawerFirstApp && iv.requestFocus()) {
                            showDiscoverHeader(scroller, iv);
                        }
                    }
                });
            });
        }
        return first;
    }

    /** Called when Home resumes so a transient drawer never survives a trip into an app. */
    void closeTransientUi() {
        hideCardsDrawer();
    }

    boolean restoreReturningService() {
        Integer provider = returningService;
        returningService = null;
        if (provider == null) return false;
        for (View service : cardServices) {
            if (provider.equals(service.getTag())) return service.requestFocus();
        }
        return false;
    }

    private void hideCardsDrawer() {
        if (cardsDrawer == null) return;
        final View gone = cardsDrawer;
        cardsDrawer = null;
        if (cardsRow != null) cardsRow.animate().translationY(0).alpha(1f).setDuration(220).start();
        View back = drawerReturnFocus;
        drawerReturnFocus = null;
        if (back == null || !back.isAttachedToWindow() || !back.requestFocus()) focusCardsPrimary();
        gone.animate().translationY(host.screenH).setDuration(220)
                .withEndAction(() -> overlay.removeView(gone)).start();
    }

    /** Long-press on the now-playing card: open the source app, or skip. */
    private void showNowMenu(View anchor) {
        MediaWatchService.Now n = MediaWatchService.nowPlaying();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (n != null && n.pkg != null && !n.pkg.isEmpty()) {
            final String pkg = n.pkg;
            labels.add(I18n.s(host, "Open app", "Uygulamayı aç"));
            actions.add(() -> {
                Intent i = host.getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) host.startSafe(i);
            });
        }
        labels.add(I18n.s(host, "Next", "Sonraki"));
        actions.add(() -> MediaWatchService.transport("next"));
        labels.add(I18n.s(host, "Previous", "Önceki"));
        actions.add(() -> MediaWatchService.transport("prev"));
        for (int i = 0; i < actions.size(); i++) {
            final Runnable inner = actions.get(i);
            actions.set(i, () -> {
                inner.run();
                host.handler.postDelayed(() -> {
                    lastCardsSig = "";
                    reloadCards();
                }, 400);
            });
        }
        host.showMenu(anchor, n != null && n.title != null && !n.title.isEmpty()
                        ? n.title
                        : I18n.s(host, "Now playing", "Şimdi çalıyor"),
                labels, actions, -1);
    }

    private MainActivity.AppEntry dockJellyfin() {
        for (MainActivity.AppEntry e : host.apps) {
            if ("org.jellyfin.androidtv".equals(e.pkg)) return e;
        }
        return null;
    }

    private List<MainActivity.AppEntry> cardAppEntries() {
        List<MainActivity.AppEntry> out = new ArrayList<>();
        MainActivity.AppEntry jellyfin = dockJellyfin();
        // Respect the pinned order. Inputs and the full grid bookend the dock.
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.INPUTS_KEY.equals(e.key)) { out.add(e); break; }
        }
        int pinned = 0;
        for (MainActivity.AppEntry e : host.apps) {
            if (e.key == null || GEAR_KEY.equals(e.key) || MORE_KEY.equals(e.key)
                    || MainActivity.INPUTS_KEY.equals(e.key) || e == jellyfin) continue;
            out.add(e);
            if (++pinned == 7) break;
        }
        // Keep the existing seven slots, even when Jellyfin falls beyond the cap.
        if (jellyfin != null) out.add(jellyfin);
        MainActivity.AppEntry more = new MainActivity.AppEntry();
        more.key = MORE_KEY;
        more.label = I18n.s(host, "All Apps", "Uygulamalar");
        out.add(more);
        return out;
    }

    private void openAppByPackage(String pkg, View from) {
        for (MainActivity.AppEntry e : host.all.values()) {
            if (pkg.equals(e.pkg) && e.launch != null) {
                host.launchAnimated(from, e);
                return;
            }
        }
        Intent launch = host.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) {
            host.prepareForAppLaunch();
            if (Suggestions.start(host, launch)) {
                host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
            }
        }
    }

    private final List<Runnable> pendingBars = new ArrayList<>();

    private void flushPendingBars() {
        if (pendingBars.isEmpty()) return;
        List<Runnable> copy = new ArrayList<>(pendingBars);
        pendingBars.clear();
        for (Runnable r : copy) host.handler.post(r);
    }

    private View nearestCard(View from, List<View> candidates) {
        if (from == null) return null;
        int[] location = new int[2];
        from.getLocationOnScreen(location);
        int center = location[0] + from.getWidth() / 2;
        int best = Integer.MAX_VALUE;
        View target = null;
        for (View candidate : candidates) {
            if (candidate == null || !candidate.isShown() || !candidate.isFocusable()) continue;
            candidate.getLocationOnScreen(location);
            int d = Math.abs(location[0] + candidate.getWidth() / 2 - center);
            if (d < best) {
                best = d;
                target = candidate;
            }
        }
        return target;
    }

    /** Last-resort DOWN target: nearest focusable candidate whose centre is genuinely below `from`. */
    private View nearestBelow(View from, List<View> candidates) {
        if (from == null || candidates == null) return null;
        int[] a = new int[2];
        from.getLocationOnScreen(a);
        float ax = a[0] + from.getWidth() / 2f, ay = a[1] + from.getHeight() / 2f;
        View target = null;
        float best = Float.MAX_VALUE;
        for (View candidate : candidates) {
            if (candidate == null || !candidate.isFocusable()) continue;
            int[] b = new int[2];
            candidate.getLocationOnScreen(b);
            float dy = (b[1] + candidate.getHeight() / 2f) - ay;
            if (dy <= 4) continue;
            float score = dy + Math.abs((b[0] + candidate.getWidth() / 2f) - ax) * 1.8f;
            if (score < best) { best = score; target = candidate; }
        }
        return target;
    }

    private List<View> moduleFocusTargets() {
        List<View> targets = new ArrayList<>(5);
        targets.add(cardWatch);
        targets.addAll(picks);
        targets.add(cardMid);
        if (cardNow != null) {
            LinearLayout music = (LinearLayout) cardNow;
            for (int i = 0; i < music.getChildCount(); i++) targets.add(music.getChildAt(i));
        }
        return targets;
    }

    void focusCardsPrimary() {
        if (host.pickerLayer != null || host.menuLayer != null) return;
        View target = cinemaGlass ? cardWatch : (cardsLastFocus != null ? cardsLastFocus : cardWatch);
        if (target != null) target.requestFocus();
    }

    private void buildKeepWatchingShelf() {
        shelfBox = new LinearLayout(host);
        shelfBox.setOrientation(LinearLayout.VERTICAL);
        shelfBox.setClipChildren(false);
        shelfBox.setClipToPadding(false);
        shelfBox.setVisibility(View.GONE);

        shelfHeader = new TextView(host);
        Ui.textSize(shelfHeader, editorial ? 12.5f : 11.5f);
        shelfHeader.setTypeface(Ui.font(host, "semibold"));
        shelfHeader.setTextColor(0xC7F4F4F6);
        shelfHeader.setShadowLayer(dp(6), 0, dp(1), 0x80000000);
        shelfHeader.setText(I18n.s(host, "Keep watching", "İzlemeye devam et"));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(7);
        hlp.leftMargin = dp(2);
        shelfBox.addView(shelfHeader, hlp);

        shelfRow = new LinearLayout(host);
        shelfRow.setOrientation(LinearLayout.HORIZONTAL);
        shelfRow.setClipChildren(false);
        shelfRow.setClipToPadding(false);
        shelfBox.addView(shelfRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        slp.leftMargin = dp(40);
        slp.rightMargin = dp(40);
        slp.topMargin = dp(editorial ? HomeComposition.SHELF_HEADER_TOP_U : 312);
        shelfLp = slp;
        overlay.addView(shelfBox, slp);
    }

    /** Re-reads home_editorial so the Settings toggle applies on return to Home. */
    void applyEditorialLayout() {
        boolean now = Scenes.isHomeEditorial(host);
        if (now == editorial || shelfLp == null || dockLp == null) return;
        editorial = now;
        shelfLp.topMargin = dp(editorial ? HomeComposition.SHELF_HEADER_TOP_U : 312);
        dockLp.bottomMargin = dp(editorial ? HomeComposition.DOCK_CLEARANCE_U : 14);
        shelfBox.setLayoutParams(shelfLp);
        dockContainer.setLayoutParams(dockLp);
        lastWatchSig = "";
        sceneView.invalidate();
    }

    void refreshKeepWatching() {
        if (cards) {
            reloadCards();
            return;
        }
        if (shelfRow == null) return;
        applyEditorialLayout();
        shelfHeader.setText(I18n.s(host, "Keep watching", "İzlemeye devam et"));
        if (!host.cwEnabled() || moreExpanded) {
            shelfBox.setVisibility(View.GONE);
            return;
        }
        if (shelfCards.isEmpty()) {
            shelfBox.setVisibility(View.GONE);
        }

        host.io.execute(() -> {
            List<WatchCardData> cards = loadWatchCards();
            host.handler.post(() -> populateWatchRow(cards));
        });
    }

    private List<WatchCardData> loadWatchCards() {
        List<WatchCardData> out = new ArrayList<>();
        // The compact row has room for one resume target. Prefer the publisher's
        // episode-specific intent over a generic app launch for the same title.
        if (cinemaGlass) appendNuvio(out, 1);
        if (!out.isEmpty()) return out;
        List<Suggestions.Item> cw = MediaWatchService.Store.list(host);
        for (Suggestions.Item it : cw) {
            if (out.size() >= 3) break;
            WatchCardData c = new WatchCardData();
            c.key = it.key;
            c.pkg = it.pkg;
            c.appName = host.appLabel(it.pkg);
            c.title = it.title;
            if (it.remainingMin > 0) {
                c.subtitle = it.remainingMin + I18n.s(host, " min left", " dk kaldı") + doneBy(it.remainingMin);
            } else if (it.overview != null && !it.overview.isEmpty()) {
                c.subtitle = it.overview;
            } else {
                c.subtitle = I18n.s(host, "Resume playback", "Oynatmaya devam et");
            }
            c.progress = it.progress;
            c.backdropUrl = it.backdrop;
            c.sourceItem = it;
            c.removable = true;
            if (it.backdrop != null && !it.backdrop.isEmpty()) {
                c.thumb = Suggestions.image(host, it.backdrop, "w300", 240);
            }
            out.add(c);
        }
        if (!cinemaGlass) appendNuvio(out, 3);
        return out;
    }

    private void appendNuvio(List<WatchCardData> out, int limit) {
        for (NuvioNext.Row r : NuvioNext.load(host)) {
            if (out.size() >= limit) break;
            boolean dup = false;
            for (WatchCardData o : out) if (r.title.equalsIgnoreCase(o.title)) dup = true;
            if (dup) continue;
            WatchCardData c = new WatchCardData();
            c.key = "nuvio|" + r.title + "|" + r.episode;
            c.pkg = NuvioNext.PKG;
            c.appName = "Nuvio";
            c.title = r.title;
            int left = r.remainingMin();
            String sub = left > 0 ? left + I18n.s(host, " min left", " dk kaldı") + doneBy(left) : "Resume in Nuvio";
            c.subtitle = r.episode != null ? r.episode + "  \u00b7  " + sub : sub;
            c.progress = r.progress();
            c.intentUri = r.intentUri;
            if (r.art != null && !r.art.isEmpty() && r.art.startsWith("http")) {
                c.backdropUrl = r.art;
                c.thumb = Suggestions.image(host, r.art, "w300", 240);
            }
            out.add(c);
        }
    }

    /** "  ·  done by 10:32 PM" for a title with this many minutes left. */
    private String doneBy(int minLeft) {
        java.text.DateFormat f = android.text.format.DateFormat.getTimeFormat(host);
        return "  \u00b7  " + I18n.s(host, "done by ", "bitiş ") + f.format(new java.util.Date(System.currentTimeMillis() + minLeft * 60000L));
    }

    private String lastWatchSig = "";

    private void populateWatchRow(List<WatchCardData> cards) {
        if (cards == null || cards.isEmpty() || !host.cwEnabled() || moreExpanded) {
            lastWatchSig = "";
            shelfRow.removeAllViews();
            shelfCards.clear();
            shelfBox.setVisibility(View.GONE);
            return;
        }
        shelfBox.setVisibility(View.VISIBLE);
        StringBuilder sb = new StringBuilder();
        int shown = HomeComposition.shelfCount(cards.size());
        for (int i = 0; i < shown; i++) {
            WatchCardData c = cards.get(i);
            sb.append(editorial).append(c.key).append('|').append(c.title).append('|').append(c.subtitle).append('|').append(c.progress).append(';');
        }
        String sig = sb.toString();
        if (sig.equals(lastWatchSig) && !shelfCards.isEmpty()) {
            return;
        }
        lastWatchSig = sig;
        shelfRow.removeAllViews();
        shelfCards.clear();
        int cardW = dp(HomeComposition.CARD_W_U);
        int cardH = dp(editorial ? HomeComposition.CARD_H_U : 64);
        int gap = dp(HomeComposition.CARD_GAP_U);
        for (int i = 0; i < shown; i++) {
            final int idx = i;
            WatchCardData data = cards.get(i);
            View card = buildWatchCard(data, idx, cardW, cardH);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i > 0) lp.leftMargin = gap;
            shelfRow.addView(card, lp);
            shelfCards.add(card);
        }
    }

    private View buildWatchCard(WatchCardData d, int index, int cardW, int cardH) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(editorial ? 10 : 8);
        card.setPadding(pad, pad, dp(editorial ? 14 : 12), pad);
        card.setFocusable(true);
        card.setClickable(true);
        card.setLongClickable(true);
        card.setElevation(dp(5));

        float r = dp(15);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                r, editorial ? 0x7A12141A : 0x5C1E141C, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(6);
        glass.rimStrength = 0.42f;
        card.setBackground(glass);

        GradientDrawable focusRing = new GradientDrawable();
        focusRing.setCornerRadius(r);
        focusRing.setColor(Color.TRANSPARENT);
        focusRing.setStroke(dp(2), Color.WHITE);

        // Left thumbnail (16:9)
        int tw = dp(editorial ? 114 : 84), th = dp(editorial ? 64 : 48);
        ImageView thumb = new ImageView(host);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setCornerRadius(dp(8.5f));
        tbg.setColor(0xFF1A1C22);
        thumb.setBackground(tbg);
        thumb.setOutlineProvider(host.roundedOutline(new float[]{dp(8.5f)}));
        thumb.setClipToOutline(true);
        if (d.thumb != null) thumb.setImageBitmap(d.thumb);
        card.addView(thumb, new LinearLayout.LayoutParams(tw, th));

        // Right text column + progress bar
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.leftMargin = dp(editorial ? 12 : 10);
        card.addView(body, blp);

        // App icon + uppercase app name
        LinearLayout metaRow = new LinearLayout(host);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        Bitmap appLogo = getSquareAppLogo(d.pkg);
        if (appLogo != null) {
            ImageView aiv = new ImageView(host);
            aiv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            aiv.setImageBitmap(appLogo);
            aiv.setOutlineProvider(host.roundedOutline(new float[]{dp(2.5f)}));
            aiv.setClipToOutline(true);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(10), dp(10));
            alp.rightMargin = dp(4.5f);
            metaRow.addView(aiv, alp);
        }
        TextView appTxt = new TextView(host);
        Ui.textSize(appTxt, editorial ? 9f : 8f);
        appTxt.setTypeface(Ui.font(host, "semibold"));
        appTxt.setTextColor(0xB8F4F4F6);
        appTxt.setLetterSpacing(0.06f);
        appTxt.setSingleLine(true);
        appTxt.setEllipsize(TextUtils.TruncateAt.END);
        appTxt.setText(d.appName != null ? d.appName.toUpperCase(I18n.locale(host)) : "");
        metaRow.addView(appTxt);
        body.addView(metaRow);

        // Title
        TextView titleTxt = new TextView(host);
        Ui.textSize(titleTxt, editorial ? 13.5f : 11.5f);
        titleTxt.setTypeface(Ui.font(host, "semibold"));
        titleTxt.setTextColor(0xFFF4F4F6);
        titleTxt.setSingleLine(true);
        titleTxt.setEllipsize(TextUtils.TruncateAt.END);
        titleTxt.setText(d.title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(1);
        body.addView(titleTxt, tlp);

        // Subtitle
        TextView subTxt = new TextView(host);
        Ui.textSize(subTxt, editorial ? 10.5f : 9.2f);
        subTxt.setTypeface(Ui.font(host, "regular"));
        subTxt.setTextColor(0xB8F4F4F6);
        subTxt.setSingleLine(true);
        subTxt.setEllipsize(TextUtils.TruncateAt.END);
        subTxt.setText(d.subtitle);
        body.addView(subTxt);

        // Progress bar
        FrameLayout barTrack = new FrameLayout(host);
        GradientDrawable trBg = new GradientDrawable();
        trBg.setCornerRadius(dp(1.5f));
        trBg.setColor(0x2EFFFFFF);
        barTrack.setBackground(trBg);
        View barFill = new View(host);
        GradientDrawable flBg = new GradientDrawable();
        flBg.setCornerRadius(dp(1.5f));
        flBg.setColor(0xEBFFFFFF);
        barFill.setBackground(flBg);
        int maxBarW = cardW - tw - dp(editorial ? 36 : 30);
        int fillW = HomeComposition.progressFillPx(maxBarW, d.progress);
        barTrack.addView(barFill, new FrameLayout.LayoutParams(fillW, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f));
        prlp.topMargin = dp(4.5f);
        body.addView(barTrack, prlp);
        if (!HomeComposition.progressVisible(d.progress)) barTrack.setVisibility(View.GONE);

        card.setOnFocusChangeListener((v, has) -> {
            if (has) focusedShelfIdx = index;
            v.setForeground(has ? focusRing : null);
            v.animate().withLayer().scaleX(has ? HomeComposition.FOCUS_SCALE : 1f).scaleY(has ? HomeComposition.FOCUS_SCALE : 1f)
                    .translationY(has ? -dp(HomeComposition.FOCUS_LIFT_U) : 0)
                    .translationZ(has ? dp(14) : 0)
                    .setDuration(115).setInterpolator(MainActivity.LIFT).start();
        });
        card.setOnClickListener(v -> openWatchCard(d));
        card.setOnLongClickListener(v -> {
            showWatchCardMenu(v, d);
            return true;
        });

        return card;
    }

    private void openWatchCard(WatchCardData d) {
        if (d.intentUri != null && !d.intentUri.isEmpty()) {
            try {
                Intent it = Intent.parseUri(d.intentUri, Intent.URI_INTENT_SCHEME);
                if (it.getPackage() == null && it.getComponent() == null) it.setPackage(NuvioNext.PKG);
                if (Suggestions.start(host, it)) return;
            } catch (Exception ignored) { }
        }
        if (d.sourceItem != null) {
            host.openHeroItem(d.sourceItem);
            return;
        }
        if (d.pkg != null && !d.pkg.isEmpty()) {
            for (MainActivity.AppEntry e : host.all.values()) {
                if (d.pkg.equals(e.pkg) && e.launch != null) {
                    host.launchAnimated(null, e);
                    return;
                }
            }
            Intent launch = host.getPackageManager().getLeanbackLaunchIntentForPackage(d.pkg);
            if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(d.pkg);
            if (launch != null) {
                host.prepareForAppLaunch();
                if (Suggestions.start(host, launch)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                    final String pkg = d.pkg;
                    host.io.execute(() -> host.noteLaunched(pkg));
                }
                return;
            }
        }
        // Fallback: open first streaming app or show toast
        if (!host.apps.isEmpty()) {
            host.launchAnimated(shelfCards.get(Math.min(focusedShelfIdx, shelfCards.size() - 1)), host.apps.get(0));
        }
    }

    private void showWatchCardMenu(View anchor, WatchCardData d) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.s(host, "Resume", "Devam Et"));
        actions.add(() -> openWatchCard(d));
        labels.add("Details — source and last played");
        actions.add(() -> new android.app.AlertDialog.Builder(host).setTitle(d.title)
                .setMessage(MediaWatchService.Store.details(host, d.key)).setPositiveButton("Back", null).show());
        labels.add("Hide this source for this launcher profile");
        actions.add(() -> { MediaWatchService.Store.hideSource(host, d.pkg); refreshKeepWatching(); });
        int destructive = -1;
        if (d.removable && d.key != null) {
            destructive = labels.size();
            labels.add(I18n.s(host, "Remove from Keep Watching", "İzlemeye Devam Et'ten Kaldır"));
            actions.add(() -> {
                MediaWatchService.Store.remove(host, d.key);
                refreshKeepWatching();
            });
        }
        host.showMenu(anchor, d.title, labels, actions, destructive);
    }

    // ---------------------------------------------------------------- Bottom Frosted Glass Dock

    private void buildBottomDock() {
        dockContainer = new LinearLayout(host);
        dockContainer.setOrientation(LinearLayout.VERTICAL);
        dockContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        dockContainer.setClipChildren(false);
        dockContainer.setClipToPadding(false);

        int ptrH = dp(5f);
        dockLabel = new TextView(host);
        Ui.textSize(dockLabel, 11.5f);
        dockLabel.setTypeface(Ui.font(host, "medium"));
        dockLabel.setTextColor(0xF5F5F5F7);
        dockLabel.setGravity(Gravity.CENTER);
        dockLabel.setSingleLine(true);
        dockLabel.setPadding(dp(12), dp(5), dp(12), dp(5) + ptrH);
        dockLabel.setBackground(createMacTooltipDrawable());
        dockLabel.setElevation(dp(12));
        dockLabel.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.bottomMargin = dp(5);
        dockContainer.addView(dockLabel, llp);

        dockBox = new LinearLayout(host);
        dockBox.setOrientation(LinearLayout.VERTICAL);
        dockBox.setGravity(Gravity.CENTER_HORIZONTAL);
        dockBox.setClipChildren(false);
        dockBox.setClipToPadding(false);
        int padH = dp(13), padV = dp(10);
        dockBox.setPadding(padH, padV, padH, padV);

        MainActivity.LiquidGlass dockGlass = new MainActivity.LiquidGlass(
                dp(23), editorial ? 0x7A12141A : 0x541E141C, host.glassSource, host.screenW, host.screenH, host.unit);
        dockGlass.lens = dp(10);
        dockGlass.rimStrength = 0.38f;
        dockBox.setBackground(dockGlass);
        dockBox.setElevation(dp(8));

        dockContainer.addView(dockBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dlp.bottomMargin = dp(editorial ? HomeComposition.DOCK_CLEARANCE_U : 14);
        dockLp = dlp;
        overlay.addView(dockContainer, dlp);
    }

    private Drawable createMacTooltipDrawable() {
        final float rad = dp(6.5f);
        final float ptrW = dp(9.5f);
        final float ptrH = dp(5f);
        final float strokeW = Math.max(1f, dp(0.8f));
        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xEB1C1E24);
        final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(strokeW);
        borderPaint.setColor(0x2EFFFFFF);

        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float w = b.width();
                float h = b.height() - ptrH;
                if (w <= 0 || h <= 0) return;

                float halfStroke = strokeW / 2f;
                float cx = w / 2f;
                android.graphics.Path path = buildTooltipPath(
                        halfStroke, halfStroke, w - halfStroke, h, rad, cx, ptrW, ptrH);
                canvas.drawPath(path, fillPaint);
                canvas.drawPath(path, borderPaint);
            }

            private android.graphics.Path buildTooltipPath(
                    float l, float t, float r, float b, float radius, float cx, float pw, float ph) {
                android.graphics.Path p = new android.graphics.Path();
                float cr = Math.min(radius, Math.min((r - l) / 2f, (b - t) / 2f));
                float pLeft = Math.max(l + cr, cx - pw / 2f);
                float pRight = Math.min(r - cr, cx + pw / 2f);

                p.moveTo(l + cr, t);
                p.lineTo(r - cr, t);
                p.quadTo(r, t, r, t + cr);
                p.lineTo(r, b - cr);
                p.quadTo(r, b, r - cr, b);
                p.lineTo(pRight, b);
                p.lineTo(cx, b + ph);
                p.lineTo(pLeft, b);
                p.lineTo(l + cr, b);
                p.quadTo(l, b, l, b - cr);
                p.lineTo(l, t + cr);
                p.quadTo(l, t, l + cr, t);
                p.close();
                return p;
            }

            @Override
            public void setAlpha(int alpha) {
                fillPaint.setAlpha(alpha);
                borderPaint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter colorFilter) {
                fillPaint.setColorFilter(colorFilter);
                borderPaint.setColorFilter(colorFilter);
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    private void updateDockTooltip(View tile, String text) {
        if (dockLabel == null) return;
        if (text == null || text.isEmpty() || tile == null) {
            dockLabel.setVisibility(View.INVISIBLE);
            return;
        }
        dockLabel.setText(text);
        dockLabel.setVisibility(View.VISIBLE);
        Runnable align = () -> {
            if (dockBox == null || dockBox.getWidth() <= 0 || tile.getWidth() <= 0) return;
            View parent = (View) tile.getParent();
            int rowLeft = parent != null ? parent.getLeft() : 0;
            int rowTop = parent != null ? parent.getTop() : 0;
            float tileCenterInDock = rowLeft + tile.getLeft() + tile.getWidth() / 2f;
            float dockCenter = dockBox.getWidth() / 2f;
            dockLabel.setTranslationX(tileCenterInDock - dockCenter);
            dockLabel.setTranslationY(rowTop - dockBox.getPaddingTop());
        };
        if (dockBox != null && dockBox.getWidth() > 0 && tile.getWidth() > 0
                && !dockBox.isLayoutRequested() && !tile.isLayoutRequested()) {
            align.run();
        } else if (dockBox != null) {
            dockBox.post(align);
        } else {
            tile.post(align);
        }
    }

    void rebuildDock() {
        if (dockBox == null) return;
        int savedFocusIdx = focusedDockIdx;
        stopDockWiggle();
        dockBox.removeAllViews();
        dockTiles.clear();
        dockEntries.clear();

        float scale = Scenes.getDockScaleFactor(host);
        int tileSize = Math.max(dp(26), Math.round(dp(54) * scale));
        int tileGap = Math.max(dp(4), Math.round(dp(10) * scale));
        int padH = Math.max(dp(8), Math.round(dp(13) * scale));
        int padV = Math.max(dp(6), Math.round(dp(10) * scale));
        dockBox.setPadding(padH, padV, padH, padV);

        int maxDockInnerW = Math.max(tileSize * 4, host.screenW - dp(72) - 2 * padH);
        int maxColsFit = Math.max(4, (maxDockInnerW + tileGap) / (tileSize + tileGap));
        int cols = Math.min(12, maxColsFit);
        currentDockCols = cols;

        // Collect installed apps for Home and Other Apps
        List<MainActivity.AppEntry> homePool = new ArrayList<>();
        Set<String> seenPkgs = new HashSet<>();
        for (MainActivity.AppEntry e : host.apps) {
            if (MainActivity.SETTINGS_KEY.equals(e.key) || MainActivity.TV_SETTINGS.equals(e.pkg)) {
                continue; // Settings has its own dedicated Gear tile in the dock
            }
            homePool.add(e);
            if (e.pkg != null) seenPkgs.add(e.pkg);
        }

        List<MainActivity.AppEntry> otherPool = new ArrayList<>();
        for (MainActivity.AppEntry o : host.otherApps) {
            if (MainActivity.SETTINGS_KEY.equals(o.key) || MainActivity.TV_SETTINGS.equals(o.pkg)) {
                continue;
            }
            if (o.pkg == null || !seenPkgs.contains(o.pkg)) {
                otherPool.add(o);
                if (o.pkg != null) seenPkgs.add(o.pkg);
            }
        }

        // Determine if Other Apps (...) button is needed:
        // Hidden when otherPool is empty AND all homePool apps + Gear fit in a single row (cols).
        boolean hasAnyOtherOrOverflow = !otherPool.isEmpty() || (homePool.size() + 1 > cols);
        if (!hasAnyOtherOrOverflow && moreExpanded) {
            moreExpanded = false;
            if (shelfBox != null) {
                shelfBox.setVisibility((!host.cwEnabled() || shelfCards.isEmpty()) ? View.GONE : View.VISIBLE);
            }
        }

        int maxFirstRowApps = Math.max(1, cols - 1);
        currentMaxSingleRowApps = maxFirstRowApps;

        List<MainActivity.AppEntry> visibleApps;
        if (moreExpanded) {
            visibleApps = new ArrayList<>(homePool.size() + otherPool.size());
            visibleApps.addAll(homePool);
            visibleApps.addAll(otherPool);
        } else {
            visibleApps = homePool.subList(0, Math.min(maxFirstRowApps, homePool.size()));
        }

        dockEntries.addAll(visibleApps);

        StringBuilder dockLog = new StringBuilder();
        for (MainActivity.AppEntry e : dockEntries) dockLog.append(e.label).append("|");
        android.util.Log.d("TVOSDOCK", "dock=" + dockLog + " apps=" + host.apps.size());
        // Add Gear tile
        MainActivity.AppEntry gearEntry = new MainActivity.AppEntry();
        gearEntry.key = GEAR_KEY;
        gearEntry.label = I18n.s(host, "Settings", "Ayarlar");
        dockEntries.add(gearEntry);

        // Other apps are reached via Down from the dock's last row (Golden Summit
        // redesign) rather than a persistent "..." gateway tile.
        dockHasOverflow = hasAnyOtherOrOverflow;

        LinearLayout row = null;
        for (int i = 0; i < dockEntries.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(host);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = tileGap;
                dockBox.addView(row, rlp);
            }
            View tile = buildDockTile(dockEntries.get(i), i, tileSize, scale);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(tileSize, tileSize);
            if (i % cols != 0) tlp.leftMargin = tileGap;
            row.addView(tile, tlp);
            dockTiles.add(tile);
        }
        focusedDockIdx = Math.max(0, Math.min(savedFocusIdx, dockTiles.size() - 1));
        dockBox.requestLayout();
        dockBox.invalidate();
        if (dockContainer != null) {
            dockContainer.requestLayout();
            dockContainer.invalidate();
        }
    }

    private View buildDockTile(MainActivity.AppEntry a, int index, int size, float scale) {
        FrameLayout tile = new FrameLayout(host);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setLongClickable(true);
        tile.setPivotX(size / 2f);
        tile.setPivotY(size / 2f);
        float rad = Math.max(dp(6), Math.round(dp(13) * scale));

        boolean isGear = GEAR_KEY.equals(a.key);
        boolean isMore = MORE_KEY.equals(a.key);
        boolean isInputs = MainActivity.INPUTS_KEY.equals(a.key);

        // Golden Summit: every dock tile (not just Gear/More/Inputs) sits on the
        // same frosted-glass chip — linear-gradient(160deg,#fff16,#fff05) + 1px
        // #fff26 border — matching prototype/v9/golden-launcher.html .art rule.
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x16FFFFFF, 0x05FFFFFF});
        // Veil design: circular chips instead of rounded squares.
        bg.setShape(GradientDrawable.OVAL);
        bg.setStroke(Math.max(1, dp(0.8f)), 0x26FFFFFF);
        tile.setBackground(bg);
        int inset = Math.max(dp(2), Math.round(size * 0.03f));
        tile.setPadding(inset, inset, inset, inset);
        tile.setOutlineProvider(host.roundedOutline(new float[]{size / 2f}));
        tile.setClipToOutline(true);
        // Zero elevation on dock tiles avoids Android's dark inner/outer shadow artifact bleeding through translucent Gear/More tiles
        tile.setElevation(0f);

        int glyphSize = Math.max(dp(14), Math.round(dp(26) * scale));
        ImageView iv = new ImageView(host);
        if (isGear) {
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageBitmap(Glyphs.get("gear", glyphSize, 0xEBF4F4F6));
            tile.addView(iv, host.match());
        } else if (isMore) {
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageBitmap(Glyphs.get("more", glyphSize, 0xEBF4F4F6));
            tile.addView(iv, host.match());
        } else if (isInputs) {
            iv.setScaleType(ImageView.ScaleType.CENTER);
            int inputGlyphSize = Math.max(dp(12), Math.round(dp(22) * scale));
            iv.setImageBitmap(Glyphs.get("input_dock", inputGlyphSize, 0xEBF4F4F6));
            tile.addView(iv, host.match());
        } else {
            Bitmap sq = getCircleAppIcon(a);
            if (sq != null) {
                // Golden Summit: icons sit inset on the glass chip (object-fit:contain),
                // not cropped edge-to-edge over a solid backdrop.
                iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                iv.setImageBitmap(sq);
                tile.addView(iv, host.match());
            } else if (a.icon != null) {
                iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                iv.setImageDrawable(a.icon);
                tile.addView(iv, host.match());
            }
        }

        GradientDrawable focusRing = new GradientDrawable();
        focusRing.setShape(GradientDrawable.OVAL);
        focusRing.setColor(Color.TRANSPARENT);
        focusRing.setStroke(dp(2.2f), Color.WHITE);

        tile.setOnFocusChangeListener((v, has) -> {
            v.setPivotX(v.getWidth() > 0 ? v.getWidth() / 2f : size / 2f);
            v.setPivotY(v.getHeight() > 0 ? v.getHeight() / 2f : size / 2f);
            v.setForeground(has ? focusRing : null);
            if (has) {
                focusedDockIdx = index;
                host.tintEdge((isGear || isMore || isInputs) ? 0 : a.color, true);
                host.prefs.edit().putInt("last_dock_idx", index).apply();
                if (moveDockIdx >= 0) {
                    updateDockTooltip(v, I18n.s(host,
                            "Move " + a.label + "  ·  Left/Right, OK when done",
                            a.label + " taşınıyor  ·  Sol/Sağ, bitince OK"));
                } else {
                    updateDockTooltip(v, a.label);
                }
                v.animate().withLayer().scaleX(1.20f).scaleY(1.20f)
                        .translationY(-dp(2))
                        .translationZ(isGear || isMore || isInputs ? 0f : dp(12))
                        .setDuration(115).setInterpolator(MainActivity.LIFT).start();
            } else {
                v.animate().withLayer().scaleX(1f).scaleY(1f)
                        .translationY(0f)
                        .translationZ(0f)
                        .setDuration(95).setInterpolator(MainActivity.EASE).start();
                overlay.post(() -> {
                    if (!isAnyDockTileFocused()) updateDockTooltip(null, "");
                });
            }
        });

        tile.setOnClickListener(v -> {
            if (moveDockIdx >= 0) {
                endDockMove();
                return;
            }
            if (isGear) {
                showGearSheet(v);
            } else if (isMore) {
                toggleMoreApps();
            } else {
                openDockApp(v, a);
            }
        });

        tile.setOnLongClickListener(v -> {
            if (!isGear && !isMore && moveDockIdx < 0) {
                showDockAppMenu(index, a, v);
                return true;
            }
            return false;
        });

        return tile;
    }

    private boolean isAnyDockTileFocused() {
        View f = host.getCurrentFocus();
        return f != null && dockTiles.contains(f);
    }

    private void openDockApp(View tile, MainActivity.AppEntry a) {
        if (a.key != null && a.key.startsWith("demo_app:")) {
            for (MainActivity.AppEntry e : host.all.values()) {
                if (a.pkg != null && a.pkg.equals(e.pkg) && e.launch != null) {
                    host.launchAnimated(tile, e);
                    return;
                }
            }
            Intent launch = host.getPackageManager().getLeanbackLaunchIntentForPackage(a.pkg);
            if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(a.pkg);
            if (launch != null) {
                host.prepareForAppLaunch();
                if (Suggestions.start(host, launch)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
                    final String pkg = a.pkg;
                    host.io.execute(() -> host.noteLaunched(pkg));
                }
                return;
            }
            // Try opening Play Store or Settings if not installed on this device
            if (!Suggestions.start(host, a.launch)) {
                host.toast(I18n.s(host, a.label + " is not installed on this TV", a.label + " bu TV'de yüklü değil"));
            }
            return;
        }
        host.launchAnimated(tile, a);
    }

    private void toggleMoreApps() {
        moreExpanded = !moreExpanded;
        if (shelfBox != null) {
            shelfBox.setVisibility((moreExpanded || !host.cwEnabled() || shelfCards.isEmpty()) ? View.GONE : View.VISIBLE);
        }
        rebuildDock();
        focusDock(Math.min(focusedDockIdx, dockTiles.size() - 1));
    }

    private void showDockAppMenu(int index, MainActivity.AppEntry a, View tile) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.s(host, "Open", "Aç"));
        actions.add(() -> openDockApp(tile, a));

        int realIdx = host.apps.indexOf(a);
        if (realIdx >= 0) {
            labels.add(I18n.s(host, "Move", "Taşı"));
            actions.add(() -> startDockMove(index));
        }

        labels.add(I18n.s(host, "Rename", "Yeniden Adlandır"));
        actions.add(() -> host.promptRenameApp(a, () -> {
            rebuildDock();
            int targetIdx = Math.min(index, Math.max(0, dockTiles.size() - 1));
            focusDock(targetIdx);
            if (targetIdx >= 0 && targetIdx < dockTiles.size() && targetIdx < dockEntries.size()) {
                updateDockTooltip(dockTiles.get(targetIdx), dockEntries.get(targetIdx).label);
            }
        }));

        labels.add(I18n.s(host, "Change app icon", "Uygulama simgesini değiştir"));
        actions.add(() -> host.promptChangeAppIcon(a, () -> {
            invalidateAppLogoCache(a);
            host.loadApps();
            host.buildGrid();
            rebuildDock();
            int targetIdx = Math.min(index, Math.max(0, dockTiles.size() - 1));
            focusDock(targetIdx);
        }));

        boolean inOtherApps = host.otherApps.contains(a) || (moreExpanded && index >= currentMaxSingleRowApps);
        if (!host.isSettings(a)) {
            if (inOtherApps) {
                labels.add(I18n.s(host, "Show on Home Screen", "Ana Ekranda Göster"));
                actions.add(() -> {
                    host.setOtherApp(a, false);
                    rebuildDock();
                    focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
                });
            } else {
                labels.add(I18n.s(host, "Move to Other Apps", "Diğer Uygulamalara Taşı"));
                actions.add(() -> {
                    host.setOtherApp(a, true);
                    rebuildDock();
                    focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
                });
            }
            labels.add(I18n.s(host, "Hide", "Gizle"));
            actions.add(() -> {
                host.setHidden(a, true);
                rebuildDock();
                focusDock(Math.min(index, Math.max(0, dockTiles.size() - 1)));
            });
        }

        if (a.pkg != null && !a.key.startsWith("demo_app:") && !MainActivity.INPUTS_KEY.equals(a.key)) {
            labels.add(I18n.s(host, "App Info", "Uygulama Bilgileri"));
            actions.add(() -> host.startSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.pkg))));
            if (!a.system) {
                labels.add(I18n.s(host, "Uninstall", "Kaldır"));
                actions.add(() -> host.startSafe(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))));
            }
        }

        labels.add(I18n.s(host, "Reset Layout", "Düzeni Sıfırla"));
        actions.add(() -> {
            host.prefs.edit().remove(MainActivity.PREF_ORDER).remove(MainActivity.PREF_OTHER)
                    .remove(MainActivity.PREF_PINNED_OVERRIDES)
                    .remove("placement_defaults_v2").apply();
            host.loadApps();
            rebuildDock();
            focusDock(0);
        });

        int uninstIdx = labels.indexOf(I18n.s(host, "Uninstall", "Kaldır"));
        for (int i = 0; i < actions.size(); i++) {
            final Runnable inner = actions.get(i);
            actions.set(i, () -> {
                inner.run();
                if (cards) {
                    host.handler.postDelayed(() -> {
                        lastCardsSig = "";
                        reloadCards();
                    }, 400);
                }
            });
        }
        host.showMenu(tile, a.label, labels, actions, uninstIdx);
    }

    private void startDockMove(int index) {
        moveDockIdx = index;
        focusDock(index);
        if (index >= 0 && index < dockTiles.size()) {
            startDockWiggle(dockTiles.get(index));
        }
    }

    private void moveDockBy(int delta) {
        if (moveDockIdx < 0 || moveDockIdx >= dockEntries.size()) return;
        MainActivity.AppEntry cur = dockEntries.get(moveDockIdx);
        int fromReal = host.apps.indexOf(cur);
        int toReal = fromReal + delta;
        if (fromReal < 0 || toReal < 0 || toReal >= host.apps.size()) return;
        host.apps.remove(fromReal);
        host.apps.add(toReal, cur);
        host.saveOrder();
        moveDockIdx += delta;
        rebuildDock();
        focusDock(moveDockIdx);
        if (moveDockIdx >= 0 && moveDockIdx < dockTiles.size()) {
            startDockWiggle(dockTiles.get(moveDockIdx));
        }
    }

    private void endDockMove() {
        stopDockWiggle();
        int idx = moveDockIdx;
        moveDockIdx = -1;
        if (idx >= 0 && idx < dockEntries.size() && idx < dockTiles.size()) {
            updateDockTooltip(dockTiles.get(idx), dockEntries.get(idx).label);
        }
    }

    private void startDockWiggle(View v) {
        stopDockWiggle();
        moveWiggle = ObjectAnimator.ofFloat(v, View.ROTATION, -2f, 2f);
        moveWiggle.setDuration(120);
        moveWiggle.setRepeatCount(ValueAnimator.INFINITE);
        moveWiggle.setRepeatMode(ValueAnimator.REVERSE);
        moveWiggle.start();
    }

    private void stopDockWiggle() {
        if (moveWiggle != null) {
            moveWiggle.cancel();
            Object t = moveWiggle.getTarget();
            if (t instanceof View) ((View) t).setRotation(0f);
            moveWiggle = null;
        }
    }

    void focusDock(int idx) {
        if (cards) {
            focusCardsPrimary();
            return;
        }
        if (dockTiles.isEmpty()) return;
        int clamped = Math.max(0, Math.min(idx, dockTiles.size() - 1));
        focusedDockIdx = clamped;
        host.prefs.edit().putInt("last_dock_idx", clamped).apply();
        dockTiles.get(clamped).requestFocus();
    }

    void invalidateAppLogoCache(MainActivity.AppEntry a) {
        if (a == null) {
            logoCache.clear();
            return;
        }
        if (a.key != null) logoCache.remove(a.key);
        if (a.pkg != null) logoCache.remove(a.pkg);
    }

    Bitmap getSquareAppIcon(MainActivity.AppEntry a) {
        if (a == null) return null;
        if (CustomMedia.hasCustomAppIcon(host, a.key, a.pkg)) {
            Bitmap custom = CustomMedia.getCustomAppIcon(host, a.key, a.pkg);
            if (custom != null && !custom.isRecycled()) {
                if ((custom.getPixel(0, 0) >>> 24) == 255) {
                    return Bitmap.createScaledBitmap(custom, 256, 256, true);
                }
                return CustomMedia.prepareFullBleedAppIcon(custom, 256, 256);
            }
        }
        String cacheKey = a.key != null ? a.key : a.pkg;
        if (cacheKey != null && logoCache.containsKey(cacheKey)) {
            return logoCache.get(cacheKey);
        }
        Bitmap bmp = getSquareAppLogo(a.pkg);
        if (bmp == null) {
            bmp = buildFullSquareIcon(a);
        }
        if (cacheKey != null) {
            logoCache.put(cacheKey, bmp);
        }
        return bmp;
    }

    /** Veil-style circular app icon: the tile's square artwork, masked to a clean circle. */
    Bitmap getCircleAppIcon(MainActivity.AppEntry a) {
        if (a == null) return null;
        String ck = "circle:" + (a.key != null ? a.key : a.pkg);
        if (logoCache.containsKey(ck)) return logoCache.get(ck);
        Bitmap sq = getSquareAppIcon(a);
        if (sq == null) return null;
        int s = 256;
        Bitmap circle = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(circle);
        android.graphics.Path clip = new android.graphics.Path();
        clip.addCircle(s / 2f, s / 2f, s / 2f, android.graphics.Path.Direction.CW);
        cc.clipPath(clip);
        Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        cc.drawBitmap(sq, new Rect(0, 0, sq.getWidth(), sq.getHeight()), new Rect(0, 0, s, s), cp);
        logoCache.put(ck, circle);
        return circle;
    }

    private Bitmap buildFullSquareIcon(MainActivity.AppEntry a) {
        int s = 256;
        Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

        if (MainActivity.INPUTS_KEY.equals(a.key)) {
            p.setShader(new LinearGradient(0, 0, 0, s, 0xFF6E6E73, 0xFF2C2C2E, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            Bitmap g = Glyphs.get("input", Math.round(s * 0.52f), Color.WHITE);
            c.drawBitmap(g, (s - g.getWidth()) / 2f, (s - g.getHeight()) / 2f, null);
            return out;
        }
        if (MainActivity.PRESENT_KEY.equals(a.key)) {
            p.setShader(new LinearGradient(0, 0, 0, s, 0xFF5682FF, 0xFF2B50CC, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            Bitmap g = Glyphs.get("present", Math.round(s * 0.52f), Color.WHITE);
            c.drawBitmap(g, (s - g.getWidth()) / 2f, (s - g.getHeight()) / 2f, null);
            return out;
        }
        boolean isPlayStore = "com.android.vending".equals(a.pkg);
        if (isPlayStore) {
            c.drawColor(0xFFFFFFFF);
        } else {
            int baseCol = a.color != 0 ? a.color : 0xFF24262E;
            float[] hsv = new float[3];
            Color.colorToHSV(baseCol, hsv);
            int topCol = Color.HSVToColor(new float[]{hsv[0], Math.min(1f, hsv[1] * 0.9f), Math.max(0.28f, Math.min(0.85f, hsv[2] * 1.35f))});
            int botCol = Color.HSVToColor(new float[]{hsv[0], Math.min(1f, hsv[1]), Math.max(0.14f, Math.min(0.55f, hsv[2] * 0.85f))});
            p.setShader(new LinearGradient(0, 0, 0, s, topCol, botCol, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, s, s, p);
            p.setShader(null);
        }

        if (a.icon instanceof android.graphics.drawable.AdaptiveIconDrawable) {
            android.graphics.drawable.AdaptiveIconDrawable aid = (android.graphics.drawable.AdaptiveIconDrawable) a.icon;
            Drawable bgD = aid.getBackground();
            Drawable fgD = aid.getForeground();
            // Expand adaptive 108dp layers by 24% around the 72dp safe zone so they bleed edge-to-edge in a square
            int inset = -Math.round(s * 0.24f);
            if (bgD != null && !isPlayStore) {
                Rect old = bgD.copyBounds();
                bgD.setBounds(inset, inset, s - inset, s - inset);
                bgD.draw(c);
                bgD.setBounds(old);
            }
            if (fgD != null) {
                Rect old = fgD.copyBounds();
                fgD.setBounds(inset, inset, s - inset, s - inset);
                fgD.draw(c);
                fgD.setBounds(old);
            }
            return out;
        }

        if (a.icon != null) {
            int rawW = Math.max(128, a.icon.getIntrinsicWidth());
            int rawH = Math.max(128, a.icon.getIntrinsicHeight());
            // Avoid wide 16:9 banner icons being squished; if it's a wide banner, center-crop or extract icon
            if (rawW > rawH * 1.35f) {
                Bitmap tmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888);
                Canvas tc = new Canvas(tmp);
                Rect old = a.icon.copyBounds();
                a.icon.setBounds(0, 0, rawW, rawH);
                a.icon.draw(tc);
                a.icon.setBounds(old);
                int cropSz = rawH;
                int sx = (rawW - cropSz) / 2;
                int zoom = 10;
                c.drawBitmap(tmp, new Rect(sx, 0, sx + cropSz, cropSz), new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                tmp.recycle();
                return out;
            }
            Bitmap tmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas tc = new Canvas(tmp);
            Rect old = a.icon.copyBounds();
            a.icon.setBounds(0, 0, s, s);
            a.icon.draw(tc);
            a.icon.setBounds(old);

            // Trim transparent padding around legacy icons so they fill the square nicely
            int[] px = new int[s * s];
            tmp.getPixels(px, 0, s, 0, 0, s, s);
            int minX = s, minY = s, maxX = 0, maxY = 0;
            for (int y = 0; y < s; y++) {
                for (int x = 0; x < s; x++) {
                    if (Color.alpha(px[y * s + x]) > 32) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX > minX && maxY > minY) {
                int bw = maxX - minX + 1;
                int bh = maxY - minY + 1;
                boolean nearlySquare = Math.abs(bw - bh) <= Math.max(bw, bh) * 0.18f;
                // Sample an inner inset (14% in from trimmed bounds) so rounded-square legacy icons (like Kodi, Stremio, Projectivy)
                // are detected as full-bleed icons and zoomed past their rounded corners!
                int insetX = Math.max(6, Math.round(bw * 0.14f));
                int insetY = Math.max(6, Math.round(bh * 0.14f));
                int cx0 = minX + insetX, cy0 = minY + insetY, cx1 = maxX - insetX, cy1 = maxY - insetY;
                boolean filledBody = nearlySquare && cx1 > cx0 && cy1 > cy0
                        && Color.alpha(px[cy0 * s + cx0]) > 200
                        && Color.alpha(px[cy0 * s + cx1]) > 200
                        && Color.alpha(px[cy1 * s + cx0]) > 200
                        && Color.alpha(px[cy1 * s + cx1]) > 200;
                Rect src = new Rect(minX, minY, maxX + 1, maxY + 1);
                if (filledBody) {
                    // Paint background with the icon's own top/bottom edge colors and zoom out any rounded corner border
                    int topEdge = px[(minY + insetY) * s + (minX + bw / 2)];
                    int botEdge = px[(maxY - insetY) * s + (minX + bw / 2)];
                    if (Color.alpha(topEdge) > 180 && Color.alpha(botEdge) > 180) {
                        p.setShader(new LinearGradient(0, 0, 0, s, topEdge | 0xFF000000, botEdge | 0xFF000000, Shader.TileMode.CLAMP));
                        c.drawRect(0, 0, s, s, p);
                        p.setShader(null);
                    }
                    int zoom = Math.round(s * 0.06f); // +15px zoom on 256x256 to eliminate rounded corner gaps
                    c.drawBitmap(tmp, src, new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                } else {
                    int pad = Math.round(s * 0.10f);
                    c.drawBitmap(tmp, src, new Rect(pad, pad, s - pad, s - pad), p);
                }
            } else {
                c.drawBitmap(tmp, 0, 0, p);
            }
            tmp.recycle();
        }
        return out;
    }

    Bitmap getSquareAppLogo(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (logoCache.containsKey(pkg)) return logoCache.get(pkg);
        String assetName = mapPkgToLogoAsset(pkg);
        Bitmap bmp = null;
        if (assetName != null) {
            Bitmap raw = Scenes.loadAssetBitmap(host, "app-logos/" + assetName, 256, 256);
            if (raw != null) {
                int s = 256;
                Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                if ("com.google.android.youtube.tv.png".equals(assetName)) {
                    // Official YouTube squircle look: crisp white tile with centered red YouTube badge
                    cv.drawColor(0xFFFFFFFF);
                    int padX = Math.round(s * 0.16f);
                    int badgeW = s - padX * 2;
                    int badgeH = Math.round(badgeW * ((float) raw.getHeight() / Math.max(1, raw.getWidth())));
                    int topY = (s - badgeH) / 2;
                    cv.drawBitmap(raw, null, new Rect(padX, topY, padX + badgeW, topY + badgeH), p);
                } else {
                    int zoom = 6;
                    cv.drawBitmap(raw, null, new Rect(-zoom, -zoom, s + zoom, s + zoom), p);
                }
                if (raw != out) raw.recycle();
                bmp = out;
            }
        }
        logoCache.put(pkg, bmp);
        return bmp;
    }

    private static String mapPkgToLogoAsset(String pkg) {
        switch (pkg) {
            case "com.google.android.youtube.tv":
            case "com.google.android.youtube.tvkids":
            case "org.smarttube.stable":
            case "com.liskovsoft.smarttubetv.beta":
                return "com.google.android.youtube.tv.png";
            case "com.netflix.ninja":
                return "com.netflix.ninja.png";
            case "io.gh.reisxd.tizentube.cobalt":
                return "com.google.android.youtube.tv.png";
            case "com.disney.disneyplus":
            case "in.startv.hotstar":
                return "com.disney.disneyplus.png";
            case "com.amazon.amazonvideo.livingroom":
            case "com.amazon.avod.thirdpartyclient":
                return "com.amazon.amazonvideo.livingroom.png";
            case "com.apple.atve.androidtv.appletv":
                return "com.apple.atve.androidtv.appletv.png";
            case "com.spotify.tv.android":
            case "com.spotify.music":
                return "com.spotify.tv.android.png";
            case "tv.twitch.android.app":
                return "tv.twitch.android.app.png";
            case "com.wbd.stream":
            case "com.hbo.hbonow":
                return "com.wbd.stream.png";
            case "com.cbs.ca":
            case "com.cbs.ott":
                return "com.cbs.ca.png";
            case "au.net.abc.iview":
                return "au.net.abc.iview.png";
            case "com.sbs.ondemand.tv":
                return "com.sbs.ondemand.tv.png";
            case "au.com.ninenow.ctv":
                return "au.com.ninenow.ctv.png";
            case "com.swm.live":
                return "com.swm.live.png";
            case "au.com.tenplay":
                return "au.com.tenplay.png";
            case "au.com.stan.and":
                return "au.com.stan.and.png";
            case "au.com.kayosports.tv":
                return "au.com.kayosports.tv.png";
            case "au.com.streamotion.ares.tv":
                return "au.com.streamotion.ares.tv.png";
            case "au.com.foxtel.atv":
                return "au.com.foxtel.atv.png";
            default:
                return null;
        }
    }

    // ---------------------------------------------------------------- Gear Popup & Sleep Sheet

    void showGearSheet(View returnTo) {
        closeSheet();
        sheetReturnFocus = returnTo;
        sheetLayer = new FrameLayout(host);
        sheetLayer.setClickable(true);
        sheetLayer.setClipChildren(false);
        sheetLayer.setClipToPadding(false);
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().alpha(0f).setDuration(150).start();
        }

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(true);
        card.setClipToPadding(true);
        int pad = dp(8);
        card.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(18), 0xBD1C181E, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(7);
        card.setBackground(glass);
        card.setOutlineProvider(host.roundedOutline(new float[]{dp(18)}));
        card.setClipToOutline(true);
        card.setElevation(dp(24));

        View btnHomeSettings = makeGearOptionRow(
                "sliders",
                I18n.s(host, "Home settings", "Ana ekran ayarları"),
                I18n.s(host, "Language, weather, scenes, apps and people",
                        "Dil, hava durumu, sahneler, uygulamalar ve kişiler"),
                () -> {
                    closeSheet();
                    host.returningFromSettings = true;
                    host.startActivity(new Intent(host, SettingsActivity.class));
                });
        card.addView(btnHomeSettings);

        View btnTvSettings = makeGearOptionRow(
                "gear",
                I18n.s(host, "TV settings", "TV ayarları"),
                I18n.s(host, "Wi-Fi, picture, sound and the rest of the TV",
                        "Wi-Fi, görüntü, ses ve diğer TV ayarları"),
                () -> {
                    closeSheet();
                    host.startSafe(new Intent(Settings.ACTION_SETTINGS));
                });
        LinearLayout.LayoutParams tvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvlp.topMargin = dp(2);
        card.addView(btnTvSettings, tvlp);

        btnHomeSettings.setId(View.generateViewId());
        btnTvSettings.setId(View.generateViewId());
        btnHomeSettings.setNextFocusDownId(btnTvSettings.getId());
        btnHomeSettings.setNextFocusUpId(btnTvSettings.getId());
        btnTvSettings.setNextFocusUpId(btnHomeSettings.getId());
        btnTvSettings.setNextFocusDownId(btnHomeSettings.getId());

        int popW = dp(330);
        card.measure(View.MeasureSpec.makeMeasureSpec(popW, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        int popH = card.getMeasuredHeight();

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(popW, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (returnTo != null) {
            int[] loc = new int[2];
            returnTo.getLocationInWindow(loc);
            int left = loc[0] + returnTo.getWidth() / 2 - popW / 2;
            left = Math.max(dp(40), Math.min(host.screenW - popW - dp(40), left));
            int top = Math.max(dp(30), loc[1] - popH - dp(18));
            clp.leftMargin = left;
            clp.topMargin = top;
        } else {
            clp.gravity = Gravity.CENTER;
        }
        sheetLayer.addView(card, clp);
        host.root.addView(sheetLayer, host.match());
        sheetLayer.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        sheetLayer.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(MainActivity.LIFT).start();
        btnHomeSettings.requestFocus();
    }

    private View makeGearOptionRow(String glyphName, String title, String sub, Runnable onClick) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(7), dp(7), dp(14), dp(7));
        row.setFocusable(true);
        row.setClickable(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(Color.TRANSPARENT);
        row.setBackground(bg);

        FrameLayout iconBox = new FrameLayout(host);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setCornerRadius(dp(8));
        ibg.setColor(0x1FFFFFFF);
        iconBox.setBackground(ibg);
        ImageView iconIv = new ImageView(host);
        iconIv.setScaleType(ImageView.ScaleType.CENTER);
        iconIv.setImageBitmap(Glyphs.get(glyphName, dp(16), 0xEBF4F4F6));
        iconBox.addView(iconIv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(dp(28), dp(28));
        iblp.rightMargin = dp(10);
        row.addView(iconBox, iblp);

        LinearLayout texts = new LinearLayout(host);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(host);
        Ui.textSize(t, 13.5f);
        t.setTypeface(Ui.font(host, "semibold"));
        t.setTextColor(0xEBF4F4F6);
        t.setText(title);
        texts.addView(t);

        TextView s = new TextView(host);
        Ui.textSize(s, 9.5f);
        s.setTypeface(Ui.font(host, "regular"));
        s.setTextColor(0x9EF4F4F6);
        s.setText(sub);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(1);
        texts.addView(s, slp);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? Color.WHITE : Color.TRANSPARENT);
            ibg.setColor(has ? 0x12000000 : 0x1FFFFFFF);
            iconIv.setImageBitmap(Glyphs.get(glyphName, dp(16), has ? 0xFF111114 : 0xEBF4F4F6));
            t.setTextColor(has ? 0xFF111114 : 0xEBF4F4F6);
            s.setTextColor(has ? 0x99000000 : 0x9EF4F4F6);
            v.setElevation(0f);
            v.animate().scaleX(1f).scaleY(1f)
                    .setDuration(150).setInterpolator(MainActivity.EASE).start();
        });
        row.setOnClickListener(v -> onClick.run());
        return row;
    }

    void showSleepSheet() {
        closeSheet();
        sheetReturnFocus = moonBtn;
        sheetLayer = new FrameLayout(host);
        sheetLayer.setClickable(true);
        host.addBlurredBackdrop(sheetLayer, 0x88000000);

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        card.setPadding(pad, pad, pad, pad);
        MainActivity.LiquidGlass glass = new MainActivity.LiquidGlass(
                dp(22), 0xB8181820, host.glassSource, host.screenW, host.screenH, host.unit);
        glass.lens = dp(8);
        card.setBackground(glass);
        card.setElevation(dp(24));

        TextView hTitle = new TextView(host);
        Ui.textSize(hTitle, 17f);
        hTitle.setTypeface(Ui.font(host, "semibold"));
        hTitle.setTextColor(0xFFF4F4F6);
        hTitle.setText(I18n.s(host, "Sleep timer", "Uyku zamanlayıcısı"));
        card.addView(hTitle);

        TextView hSub = new TextView(host);
        Ui.textSize(hSub, 11f);
        hSub.setTypeface(Ui.font(host, "regular"));
        hSub.setTextColor(0xB3F4F4F6);
        int curLeft = SleepReceiver.timerLeft(host);
        hSub.setText(curLeft > 0
                ? I18n.s(host, "Off in " + curLeft + " min", curLeft + " dk içinde kapanacak")
                : I18n.s(host, "Turn the TV off after", "TV'yi şu süreden sonra kapat:"));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2);
        slp.bottomMargin = dp(12);
        card.addView(hSub, slp);

        LinearLayout pillsRow = new LinearLayout(host);
        pillsRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] mins = {0, 15, 30, 45, 60, 90, 120};
        View firstFocus = null;
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            TextView pill = new TextView(host);
            Ui.textSize(pill, 11.5f);
            pill.setTypeface(Ui.font(host, "semibold"));
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(12), dp(9), dp(12), dp(9));
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setText(m == 0
                    ? I18n.s(host, "Off", "Kapalı")
                    : m + I18n.s(host, " min", " dk"));
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(dp(11));
            pbg.setColor(0x18FFFFFF);
            pill.setBackground(pbg);
            pill.setTextColor(0xFFF4F4F6);
            pill.setOnFocusChangeListener((v, has) -> {
                pbg.setColor(has ? 0xF2FFFFFF : 0x18FFFFFF);
                pill.setTextColor(has ? 0xFF111114 : 0xFFF4F4F6);
                v.animate().scaleX(has ? 1.09f : 1f).scaleY(has ? 1.09f : 1f)
                        .setDuration(95).setInterpolator(MainActivity.LIFT).start();
            });
            pill.setOnClickListener(v -> {
                SleepReceiver.setTimer(host, m);
                refreshMoonBtn();
                closeSheet();
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) plp.leftMargin = dp(6);
            pillsRow.addView(pill, plp);
            if ((curLeft == 0 && m == 0) || (curLeft > 0 && m >= curLeft && firstFocus == null)) {
                firstFocus = pill;
            }
        }
        card.addView(pillsRow);

        // Quick shortcuts row below Sleep Timer pills: Control Center, Search, Weather
        LinearLayout quickRow = new LinearLayout(host);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrlp.topMargin = dp(12);
        card.addView(quickRow, qrlp);

        View ccShortcut = makeQuickChip(I18n.s(host, "Control Center", "Denetim Merkezi"), () -> {
            closeSheet();
            host.showControlCenter();
        });
        View searchShortcut = makeQuickChip(I18n.s(host, "Search", "Ara"), () -> {
            closeSheet();
            host.showSearch(null);
        });
        View weatherShortcut = makeQuickChip(I18n.s(host, "Weather Forecast", "Hava Durumu"), () -> {
            closeSheet();
            host.showWeather();
        });
        quickRow.addView(ccShortcut, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams s2lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2lp.leftMargin = dp(8);
        quickRow.addView(searchShortcut, s2lp);
        LinearLayout.LayoutParams s3lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s3lp.leftMargin = dp(8);
        quickRow.addView(weatherShortcut, s3lp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sheetLayer.addView(card, clp);
        host.root.addView(sheetLayer, host.match());
        sheetLayer.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        sheetLayer.animate().alpha(1f).setDuration(180).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(MainActivity.LIFT).start();
        if (firstFocus != null) firstFocus.requestFocus();
        else if (pillsRow.getChildCount() > 0) pillsRow.getChildAt(0).requestFocus();
    }

    private View makeQuickChip(String label, Runnable onClick) {
        TextView chip = new TextView(host);
        Ui.textSize(chip, 11f);
        chip.setTypeface(Ui.font(host, "medium"));
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(10), dp(8), dp(10), dp(8));
        chip.setFocusable(true);
        chip.setClickable(true);
        chip.setText(label);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0x14FFFFFF);
        chip.setBackground(bg);
        chip.setTextColor(0xD9F4F4F6);
        chip.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xF2FFFFFF : 0x14FFFFFF);
            chip.setTextColor(has ? 0xFF111114 : 0xD9F4F4F6);
            v.animate().scaleX(has ? 1.07f : 1f).scaleY(has ? 1.07f : 1f).setDuration(95).start();
        });
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    boolean isSheetOpen() {
        return sheetLayer != null;
    }

    void closeSheet() {
        if (sheetLayer == null) return;
        FrameLayout l = sheetLayer;
        sheetLayer = null;
        if (shelfBox != null && shelfBox.getVisibility() == View.VISIBLE) {
            shelfBox.animate().alpha(1f).setDuration(150).start();
        }
        l.animate().alpha(0f).setDuration(150).withEndAction(() -> host.root.removeView(l)).start();
        if (sheetReturnFocus != null && sheetReturnFocus.isAttachedToWindow()) {
            sheetReturnFocus.requestFocus();
        } else {
            focusDock(focusedDockIdx);
        }
        sheetReturnFocus = null;
    }

    // ---------------------------------------------------------------- D-pad Key Handling in Scenes Mode

    boolean dispatchKey(KeyEvent ev) {
        int k = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;

        if (sheetLayer != null) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                if (!down) closeSheet();
                return true;
            }
            return false;
        }

        if (cards) {
            if (cardsDrawer != null && cardsDrawer.getParent() != null) {
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                    if (!down) hideCardsDrawer();
                    return true;
                }
                int direction;
                switch (k) {
                    case KeyEvent.KEYCODE_DPAD_UP: direction = View.FOCUS_UP; break;
                    case KeyEvent.KEYCODE_DPAD_DOWN: direction = View.FOCUS_DOWN; break;
                    case KeyEvent.KEYCODE_DPAD_LEFT: direction = View.FOCUS_LEFT; break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT: direction = View.FOCUS_RIGHT; break;
                    default: direction = 0;
                }
                if (direction != 0) {
                    if (down) {
                        View current = host.getCurrentFocus();
                        if (!isInside(current, cardsDrawer)) current = null;
                        // The fading home still exists under this layer. A window-wide search
                        // can select those hidden views or leave the visible grid with no focus.
                        View next = FocusFinder.getInstance().findNextFocus(
                                (ViewGroup) cardsDrawer, current, direction);
                        if (next != null) next.requestFocus(direction);
                        else if (direction == View.FOCUS_UP && current != null) hideCardsDrawer();
                    }
                    return true;
                }
                return false;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN && cardsRow != null) {
                View cf = host.getCurrentFocus();
                if (cf != null && cardAppTiles.contains(cf)) {
                    if (down) showCardsDrawer(true);
                    return true;
                }
            }
            if (k == KeyEvent.KEYCODE_BACK) {
                if (down) {
                    backDownInHome = true;
                } else if (backDownInHome) {
                    backDownInHome = false;
                    focusCardsPrimary();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU) {
                if (!down) host.showControlCenter();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                View focus = host.getCurrentFocus();
                View target = null;
                boolean up = k == KeyEvent.KEYCODE_DPAD_UP;
                if (cardServices.contains(focus)) {
                    target = up ? nearestCard(focus, moduleFocusTargets())
                            : nearestCard(focus, cardAppTiles);
                } else if (up && cardAppTiles.contains(focus)) {
                    target = nearestCard(focus, cardServices);
                } else if (!up && (picks.contains(focus) || isInside(focus, cardWatch) || isInside(focus, cardMid) || isInside(focus, cardNow))) {
                    target = nearestCard(focus, cardServices);
                    // If the geometric pick misses (a card rebuilt under the focus, or focus sitting on
                    // a card child), go to the nearest service tile instead of letting the system
                    // default jump up to the profile chip in the header.
                    if (target == null) target = nearestBelow(focus, cardServices);
                }
                if (target != null) {
                    if (down) target.requestFocus();
                    return true;
                }
            }
            // Geometry-based focus search handles the remaining shortcuts; the system default does the
            // rest (volume, media transport, home).
            return false;
        }

        if (moveDockIdx >= 0) {
            int cols = Math.max(1, currentDockCols);
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) moveDockBy(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) moveDockBy(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (down) moveDockBy(-cols);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) moveDockBy(cols);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_ESCAPE:
                    if (down) endDockMove();
                    return true;
                default:
                    return true;
            }
        }

        View f = host.getCurrentFocus();

        if (k == KeyEvent.KEYCODE_MENU && !down) {
            int dIdx = dockTiles.indexOf(f);
            if (dIdx >= 0 && dIdx < dockEntries.size()) {
                MainActivity.AppEntry a = dockEntries.get(dIdx);
                if (!GEAR_KEY.equals(a.key) && !MORE_KEY.equals(a.key)) {
                    showDockAppMenu(dIdx, a, f);
                    return true;
                }
            }
            host.showControlCenter();
            return true;
        }

        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) {
                backDownInHome = true;
            } else if (backDownInHome) {
                backDownInHome = false;
                if (moreExpanded) {
                    toggleMoreApps();
                } else if (!isAnyDockTileFocused()) {
                    focusDock(focusedDockIdx);
                }
            }
            return true;
        }

        // Top Bar navigation
        boolean whoVisible = whoBar != null && whoBar.getVisibility() == View.VISIBLE;
        boolean wxVisible = weatherBtn != null && weatherBtn.getVisibility() == View.VISIBLE;
        if (f == whoBar || f == weatherBtn || f == moonBtn) {
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    if (f == whoBar) {
                        if (wxVisible) weatherBtn.requestFocus();
                        else moonBtn.requestFocus();
                    } else if (f == weatherBtn) {
                        moonBtn.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    if (f == moonBtn) {
                        if (wxVisible) weatherBtn.requestFocus();
                        else if (whoVisible) whoBar.requestFocus();
                    } else if (f == weatherBtn && whoVisible) {
                        whoBar.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    if (shelfBox.getVisibility() == View.VISIBLE && !shelfCards.isEmpty()) {
                        shelfCards.get(shelfCards.size() - 1).requestFocus();
                    } else {
                        focusDock(focusedDockIdx);
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) return true;
        }

        // Keep Watching Shelf navigation
        int sIdx = shelfCards.indexOf(f);
        if (sIdx >= 0) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && sIdx > 0) shelfCards.get(sIdx - 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && sIdx + 1 < shelfCards.size()) shelfCards.get(sIdx + 1).requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) moonBtn.requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) focusDock(focusedDockIdx);
                return true;
            }
        }

        // Bottom Dock navigation
        int dIdx = dockTiles.indexOf(f);
        if (dIdx >= 0) {
            int cols = Math.max(1, currentDockCols);
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && dIdx > 0) focusDock(dIdx - 1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && dIdx + 1 < dockTiles.size()) focusDock(dIdx + 1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    if (dIdx >= cols) {
                        focusDock(dIdx - cols);
                    } else if (shelfBox.getVisibility() == View.VISIBLE && !shelfCards.isEmpty()) {
                        int target = Math.min(shelfCards.size() - 1, dIdx * shelfCards.size() / cols);
                        shelfCards.get(target).requestFocus();
                    } else {
                        moonBtn.requestFocus();
                    }
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    int curRow = dIdx / cols;
                    int totalRows = (dockTiles.size() + cols - 1) / cols;
                    if (curRow + 1 < totalRows) {
                        focusDock(Math.min(dIdx + cols, dockTiles.size() - 1));
                    } else if (!moreExpanded && dockHasOverflow) {
                        // Golden Summit redesign: scrolling Down past the favorites
                        // row reveals the full app library in place, no gateway tile.
                        int priorCount = dockTiles.size();
                        toggleMoreApps();
                        focusDock(Math.min(priorCount, dockTiles.size() - 1));
                    }
                }
                return true;
            }
        }

        return false;
    }
}
