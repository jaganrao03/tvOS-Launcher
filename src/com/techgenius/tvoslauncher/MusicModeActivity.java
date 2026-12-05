package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.MediaMetadata;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Music mode: a black, low-light screen that plays the Jellyfin library and keeps the device awake.
 *
 * This exists because the panel power key on this set is real standby (mWakefulness=Asleep), which
 * kills audio -- there is no firmware "screen off, audio on" mode. So Music mode stays awake and
 * paints black: the room stays dark, the audio keeps playing, and the home screen's middle panel
 * picks the track up from the media session.
 *
 * Controls auto-hide after a few seconds; any key brings them back.
 */
public class MusicModeActivity extends Activity {

    private static final long HIDE_AFTER_MS = 6000L;

    private final Handler h = new Handler(Looper.getMainLooper());
    private JellyfinClient jf;

    private FrameLayout root;
    private LinearLayout signView;
    private LinearLayout listWrap;
    private LinearLayout playerView;

    private TextView codeView;
    private TextView signStatus;
    private TextView titleView;
    private TextView subView;
    private TextView timeView;
    private TextView stateView;
    private TextView transport;
    private View transportRow;
    private ProgressBar bar;
    private ListView list;

    private final List<JellyfinClient.Track> tracks = new ArrayList<>();
    private MediaPlayer mp;
    private boolean playerPrepared;
    private MediaSession session;
    private int idx = -1;
    private boolean paused;
    private boolean uiVisible = true;
    private String secret;

    private final Runnable hideUi = () -> {
        if (playerView == null || playerView.getVisibility() != View.VISIBLE) return;
        uiVisible = false;
        fade(titleView, 0f);
        fade(subView, 0f);
        fade(timeView, 0f);
        fade(transport, 0f);
        fade(transportRow, 0f);
        fade(stateView, 0f);
        if (bar != null) bar.animate().alpha(0f).setDuration(400).start();
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            h.postDelayed(this, 500L);
        }
    };

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawableResource(android.R.color.black);

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        setContentView(root);

        jf = new JellyfinClient(this);
        buildSignView();
        buildList();
        buildPlayer();
        makeSession();

        if (jf.signedIn()) showList();
        else showSignIn();
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        releasePlayer();
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ views

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void fade(View v, float alpha) {
        if (v == null) return;
        v.animate().alpha(alpha).setDuration(350).start();
    }

    private TextView label(String text, float sizeSp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setTypeface(Ui.font(this, "medium"));
        t.setIncludeFontPadding(false);
        return t;
    }

    private void clearRoot() {
        if (root != null) root.removeAllViews();
    }

    private void buildSignView() {
        signView = new LinearLayout(this);
        signView.setOrientation(LinearLayout.VERTICAL);
        signView.setGravity(Gravity.CENTER_HORIZONTAL);
        signView.setPadding(dp(40), dp(60), dp(40), dp(40));

        TextView kicker = label("MUSIC MODE", 13f, 0x66FFFFFF);
        kicker.setLetterSpacing(0.22f);
        signView.addView(kicker);

        codeView = label("------", 92f, 0xFFF4F6FA);
        codeView.setTypeface(Ui.font(this, "display"));
        codeView.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        signView.addView(codeView, clp);

        signStatus = label("Connecting to Jellyfin…", 16f, 0xB3FFFFFF);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        signView.addView(signStatus, slp);

        TextView how = label(
                "Open Jellyfin in a browser or on your phone, sign in, then approve this code\n"
                        + "under Settings → Quick Connect. No password is typed on the TV.",
                14f, 0x80FFFFFF);
        how.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(22);
        signView.addView(how, hlp);
    }

    private void buildList() {
        listWrap = new LinearLayout(this);
        listWrap.setOrientation(LinearLayout.VERTICAL);
        listWrap.setPadding(dp(60), dp(40), dp(60), dp(20));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = label("MUSIC", 15f, 0xB3FFFFFF);
        t.setLetterSpacing(0.2f);
        head.addView(t);
        head.addView(label("   " + (jf.userName() == null ? "" : jf.userName()), 13f, 0x66FFFFFF));
        listWrap.addView(head);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new GradientDrawable());
        list.setBackgroundColor(0x00000000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(12);
        listWrap.addView(list, lp);

        list.setOnItemClickListener((AdapterView<?> parent, View v, int pos, long id) -> play(pos));
    }

    private void buildPlayer() {
        playerView = new LinearLayout(this);
        playerView.setOrientation(LinearLayout.VERTICAL);
        playerView.setGravity(Gravity.CENTER_HORIZONTAL);
        playerView.setPadding(dp(80), dp(70), dp(80), dp(60));

        stateView = label("MUSIC MODE", 12f, 0x59FFFFFF);
        stateView.setLetterSpacing(0.24f);
        playerView.addView(stateView);

        titleView = label("", 34f, 0xE6F6F7FA);
        titleView.setTypeface(Ui.font(this, "semibold"));
        titleView.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        playerView.addView(titleView, tlp);

        subView = label("", 16f, 0x99F2F4F8);
        subView.setSingleLine(true);
        playerView.addView(subView);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Math.round(getResources().getDisplayMetrics().widthPixels * 0.62f), dp(3));
        blp.topMargin = dp(26);
        playerView.addView(bar, blp);

        timeView = label("0:00 / 0:00", 13f, 0x80FFFFFF);
        LinearLayout.LayoutParams tmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tmlp.topMargin = dp(8);
        playerView.addView(timeView, tmlp);

        LinearLayout row = new LinearLayout(this);
        transportRow = row;
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(18);
        row.addView(transportButton(0, () -> step(-1)), new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout.LayoutParams mid = new LinearLayout.LayoutParams(dp(72), dp(72));
        mid.leftMargin = dp(20);
        mid.rightMargin = dp(20);
        row.addView(transportButton(1, this::toggle), mid);
        row.addView(transportButton(2, () -> step(1)), new LinearLayout.LayoutParams(dp(64), dp(64)));
        playerView.addView(row, rlp);

        transport = label("◀  prev     play / pause     next  ▶", 12f, 0x59FFFFFF);
        transport.setVisibility(View.GONE);
        playerView.addView(transport);
    }

    private View transportButton(int kind, Runnable action) {
        FrameLayout f = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x1AFFFFFF);
        f.setBackground(bg);
        f.addView(new TpIcon(this, kind), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        f.setFocusable(true);
        f.setClickable(true);
        f.setOnClickListener(v -> action.run());
        f.setOnFocusChangeListener((v, has) -> v.animate().scaleX(has ? 1.1f : 1f)
                .scaleY(has ? 1.1f : 1f).setDuration(120).start());
        return f;
    }

    // ------------------------------------------------------------------ sign in

    private void showSignIn() {
        clearRoot();
        root.addView(signView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        startQuickConnect();
    }

    private void startQuickConnect() {
        signStatus.setText("Connecting to Jellyfin…");
        jf.quickConnectInitiate(new JellyfinClient.Cb<String[]>() {
            @Override
            public void ok(String[] v) {
                secret = v[1];
                runOnUiThread(() -> {
                    codeView.setText(v[0]);
                    signStatus.setText("Waiting for approval…");
                });
                pollQuickConnect();
            }

            @Override
            public void fail(String err) {
                runOnUiThread(() -> signStatus.setText("Jellyfin unreachable — " + err));
                h.postDelayed(MusicModeActivity.this::startQuickConnect, 6000L);
            }
        });
    }

    private void pollQuickConnect() {
        if (secret == null) return;
        jf.quickConnectPoll(secret, new JellyfinClient.Cb<Boolean>() {
            @Override
            public void ok(Boolean done) {
                if (done) {
                    runOnUiThread(() -> signStatus.setText("Approved — signing in…"));
                    finishQuickConnect();
                } else {
                    h.postDelayed(MusicModeActivity.this::pollQuickConnect, 1800L);
                }
            }

            @Override
            public void fail(String err) {
                h.postDelayed(MusicModeActivity.this::pollQuickConnect, 3000L);
            }
        });
    }

    private void finishQuickConnect() {
        jf.quickConnectAuthenticate(secret, new JellyfinClient.Cb<Void>() {
            @Override
            public void ok(Void v) {
                runOnUiThread(MusicModeActivity.this::showList);
            }

            @Override
            public void fail(String err) {
                runOnUiThread(() -> {
                    signStatus.setText("Sign-in failed — " + err);
                    startQuickConnect();
                });
            }
        });
    }

    // ------------------------------------------------------------------ library

    private void showList() {
        clearRoot();
        root.addView(listWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (!tracks.isEmpty()) {
            bindTracks();
            return;
        }
        jf.tracks(new JellyfinClient.Cb<List<JellyfinClient.Track>>() {
            @Override
            public void ok(List<JellyfinClient.Track> v) {
                runOnUiThread(() -> {
                    tracks.clear();
                    tracks.addAll(v);
                    bindTracks();
                });
            }

            @Override
            public void fail(String err) {
                runOnUiThread(() -> {
                    // A rejected token is a sign-in problem, not a library problem: drop back to
                    // the Quick Connect screen so a fresh code can be approved.
                    if (JellyfinClient.SIGNED_OUT.equals(err)) {
                        showSignIn();
                        return;
                    }
                    if (list != null) {
                        list.setAdapter(new ArrayAdapter<>(MusicModeActivity.this,
                                android.R.layout.simple_list_item_1, new String[]{"Library error — " + err}));
                    }
                });
            }
        });
    }

    private void bindTracks() {
        String[] rows = new String[tracks.size()];
        for (int i = 0; i < tracks.size(); i++) rows[i] = tracks.get(i).toString();
        ArrayAdapter<String> a = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, rows) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                t.setTextColor(pos == idx ? 0xFFF7F8FA : 0xCCE8EAEF);
                t.setTextSize(pos == idx ? 19f : 17f);
                t.setTypeface(Ui.font(MusicModeActivity.this, pos == idx ? "semibold" : "medium"));
                t.setPadding(dp(6), dp(10), dp(6), dp(10));
                t.setSingleLine(true);
                return t;
            }
        };
        list.setAdapter(a);
        list.requestFocus();
        if (idx >= 0) list.setSelection(idx);
    }

    // ------------------------------------------------------------------ playback

    private void play(int i) {
        if (i < 0 || i >= tracks.size()) return;
        idx = i;
        releasePlayer();
        mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        try {
            mp.setDataSource(jf.streamUrl(tracks.get(i).id));
        } catch (Exception e) {
            return;
        }
        mp.setOnPreparedListener(p -> {
            if (p != mp) return;
            playerPrepared = true;
            p.start();
            paused = false;
            showPlayer();
            h.removeCallbacks(tick);
            h.post(tick);
        });
        mp.setOnErrorListener((p, what, extra) -> {
            if (p == mp) {
                playerPrepared = false;
                paused = true;
                h.removeCallbacks(tick);
                stateView.setText("MUSIC MODE  ·  PLAYBACK ERROR");
                showControls();
            }
            return true;
        });
        mp.setOnCompletionListener(p -> step(1));
        mp.prepareAsync();
        showPlayer();
    }

    private void step(int dir) {
        if (tracks.isEmpty()) return;
        int n = idx + dir;
        if (n < 0) n = 0;
        if (n >= tracks.size()) n = 0;
        play(n);
    }

    private void toggle() {
        if (mp == null) {
            if (!tracks.isEmpty()) play(idx < 0 ? 0 : idx);
            return;
        }
        if (!playerPrepared) return;
        if (mp.isPlaying()) {
            mp.pause();
            paused = true;
        } else {
            mp.start();
            paused = false;
        }
        updateProgress();
        showControls();
    }

    private void releasePlayer() {
        boolean wasPrepared = playerPrepared;
        playerPrepared = false;
        if (mp != null) {
            try {
                if (wasPrepared) mp.stop();
            } catch (Exception ignored) {
            }
            mp.release();
            mp = null;
        }
    }

    private void showPlayer() {
        clearRoot();
        root.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        JellyfinClient.Track t = idx >= 0 && idx < tracks.size() ? tracks.get(idx) : null;
        if (t != null) {
            titleView.setText(t.name);
            subView.setText((t.artist == null || t.artist.isEmpty() ? "" : t.artist)
                    + (t.album == null || t.album.isEmpty() ? "" : "  ·  " + t.album));
        }
        updateProgress();
        showControls();
        playerView.requestFocus();
    }

    private void showControls() {
        if (playerView == null || playerView.getVisibility() != View.VISIBLE) return;
        uiVisible = true;
        titleView.setAlpha(1f);
        subView.setAlpha(1f);
        timeView.setAlpha(1f);
        stateView.setAlpha(1f);
        transport.setAlpha(1f);
        transportRow.setAlpha(1f);
        if (bar != null) bar.setAlpha(1f);
        h.removeCallbacks(hideUi);
        h.postDelayed(hideUi, HIDE_AFTER_MS);
    }

    private void updateProgress() {
        if (mp == null || !playerPrepared) return;
        int dur = 0;
        int pos = 0;
        try {
            dur = mp.getDuration();
            pos = mp.getCurrentPosition();
        } catch (Exception ignored) {
        }
        if (bar != null && dur > 0) {
            bar.setProgress(Math.round(1000f * pos / dur));
            timeView.setText(clock(pos) + " / " + clock(dur));
        }
        boolean playing = !paused && mp.isPlaying();
        stateView.setText(playing ? "MUSIC MODE  ·  PLAYING" : "MUSIC MODE  ·  PAUSED");
        updateSession(playing, pos, dur);
    }

    private static String clock(int ms) {
        if (ms <= 0) return "0:00";
        int s = ms / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    // ------------------------------------------------------------------ media session

    private void makeSession() {
        session = new MediaSession(this, "MusicMode");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setPlaybackToLocal(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                runOnUiThread(MusicModeActivity.this::toggle);
            }

            @Override
            public void onPause() {
                runOnUiThread(MusicModeActivity.this::toggle);
            }

            @Override
            public void onSkipToNext() {
                runOnUiThread(() -> step(1));
            }

            @Override
            public void onSkipToPrevious() {
                runOnUiThread(() -> step(-1));
            }
        });
        session.setActive(true);
    }

    private void updateSession(boolean playing, int pos, int dur) {
        if (session == null) return;
        JellyfinClient.Track t = idx >= 0 && idx < tracks.size() ? tracks.get(idx) : null;
        if (t != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.name)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,
                            t.artist == null ? "" : t.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album == null ? "" : t.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, dur > 0 ? dur : t.durationMs())
                    .build());
        }
        int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(state, pos, playing ? 1f : 0f)
                .build());
    }

    // ------------------------------------------------------------------ keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (down && code == KeyEvent.KEYCODE_BACK) {
            // Step back to the list only when there is a library behind the player. With an
            // empty library (sign-in or error screen) BACK has to leave Music mode, otherwise
            // the screen re-renders itself and traps the remote.
            if (playerView != null && playerView.getVisibility() == View.VISIBLE && !tracks.isEmpty()) {
                showList();
                return true;
            }
            finish();
            return true;
        }
        if (down && playerView != null && playerView.getVisibility() == View.VISIBLE) {
            if (!uiVisible) {
                showControls();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                step(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                step(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                toggle();
                return true;
            }
        }
        if (down) showControls();
        return super.dispatchKeyEvent(e);
    }

    /** Transport triangle / bars, drawn in code so no icon font is needed. */
    private static final class TpIcon extends View {
        private final int kind;

        TpIcon(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h) * 0.26f;
            float cx = w / 2f, cy = h / 2f, th = s * 1.05f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFFDDE3EC);
            Path path = new Path();
            if (kind == 1) {
                path.moveTo(cx - s * 0.45f, cy - th);
                path.lineTo(cx - s * 0.45f, cy + th);
                path.lineTo(cx + s * 0.85f, cy);
                path.close();
                cv.drawPath(path, p);
            } else if (kind == 2) {
                path.moveTo(cx + s * 0.45f, cy - th);
                path.lineTo(cx + s * 0.45f, cy + th);
                path.lineTo(cx - s * 0.85f, cy);
                path.close();
                cv.drawPath(path, p);
            } else {
                float barW = Math.max(2f, s * 0.28f);
                cv.drawRect(cx - s * 0.62f - barW, cy - th, cx - s * 0.62f + barW, cy + th, p);
                path.moveTo(cx + s * 0.62f, cy - th);
                path.lineTo(cx + s * 0.62f, cy + th);
                path.lineTo(cx - s * 0.34f, cy);
                path.close();
                cv.drawPath(path, p);
            }
        }
    }
}
