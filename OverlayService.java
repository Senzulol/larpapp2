package com.larp.app;

import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.FileReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

public class OverlayService extends Service {
    public static final String[] ALL = {"menu", "stats", "cross", "edge", "dim", "clock", "timer", "batline", "corners", "ambient"};
    public static final Set<String> on = Collections.synchronizedSet(new HashSet<String>());
    public static volatile String statCfg = "hz,temp,bat,ram,net";
    public static volatile int crossStyle = 1, edgeColor = 0, dimLevel = 40, dimTint = 0, ambient = 0, corners = 24,
            timerMin = 25, hudPos = 0, hudSize = 10, hudOp = 90, bubble = 1, glowLvl = 1;
    public static volatile boolean clock24 = true;
    public static volatile int accent = 0xFFD6D8E0;

    static final int[][] PAL = {
            {0xFFFFFFFF, 0xFF3A3A40, 0xFFFFFFFF, 0xFF3A3A40, 0xFFFFFFFF},
            {0xFF4FC3FF, 0xFF1B3BFF, 0xFF4FC3FF},
            {0xFFC77DFF, 0xFF5A12FF, 0xFFFF4FD8, 0xFFC77DFF},
            {0xFF5CFF9D, 0xFF0E8F4A, 0xFF5CFF9D}};

    private static final int F_PASS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    private static final int F_TOUCH = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

    private WindowManager wm;
    private final Handler h = new Handler(Looper.getMainLooper());
    private int PAD, BUB, PW, PH, curBub = -1;

    // menu
    private GlowCard card;
    private WindowManager.LayoutParams lp;
    private LinearLayout panel;
    private TextView close, head;
    private final TextView[] tiles = new TextView[9];
    private ValueAnimator anim, pulse;
    private boolean expanded, awake, torch;
    private float progress;
    private int savedX, savedY;

    // stats
    private TextView statsView;
    private GradientDrawable statsBg;
    private WindowManager.LayoutParams statsLp;
    private long lastRx = -1, lastTx = -1, lastT;
    private int frames, lastHudPos;
    private float hz;
    private volatile int pingMs = -1;
    private volatile boolean pinging;
    private String thermalPath;
    private boolean thermalScanned;

    // clock, timer
    private TextView clockView, timerView;
    private WindowManager.LayoutParams clockLp, timerLp;
    private int timerLeft;
    private boolean timerRun, timerDone;

    // passive overlays
    private CrossView crossView;
    private EdgeView edgeView;
    private View dimView;
    private BatView batView;
    private CornerView cornerView;
    private AmbView ambView;

    // ---------------------------------------------------------------- helpers

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    private int ac(int a) { return (accent & 0x00FFFFFF) | (clamp(a, 0, 255) << 24); }
    private int type() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }
    private void rm(View v) {
        if (v != null && wm != null) { try { wm.removeView(v); } catch (Exception e) { } }
    }
    private WindowManager.LayoutParams full(int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, type(), flags, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        return p;
    }
    private void addFade(View v, WindowManager.LayoutParams p) {
        v.setAlpha(0f);
        wm.addView(v, p);
        v.animate().alpha(1f).setDuration(450).start();
    }
    private void fadeRm(final View v) {
        if (v == null) return;
        v.animate().alpha(0f).setDuration(300).withEndAction(() -> rm(v)).start();
    }
    private TextView tv(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private Intent battery() {
        return registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    private View.OnTouchListener drag(final WindowManager.LayoutParams p) {
        return new View.OnTouchListener() {
            float dx, dy; int sx, sy;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        if (p.gravity != (Gravity.TOP | Gravity.START)) {
                            int[] loc = new int[2];
                            v.getLocationOnScreen(loc);
                            p.gravity = Gravity.TOP | Gravity.START;
                            p.x = loc[0]; p.y = loc[1];
                        }
                        sx = p.x; sy = p.y; dx = e.getRawX(); dy = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        p.x = (int) (sx + e.getRawX() - dx);
                        p.y = (int) (sy + e.getRawY() - dy);
                        try { wm.updateViewLayout(v, p); } catch (Exception x) { }
                        return true;
                }
                return false;
            }
        };
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (!Settings.canDrawOverlays(this)) {
            on.clear();
            stopSelf();
            return START_NOT_STICKY;
        }
        String feat = intent != null ? intent.getStringExtra("feat") : null;
        if (feat != null) {
            if (feat.equals("cfg")) applyCfg();
            else if (feat.equals("all")) { for (String f : ALL) sync(f); }
            else sync(feat);
        }
        if (on.isEmpty()) stopSelf();
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        Notification n;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("larp", "Larp overlays", NotificationManager.IMPORTANCE_MIN));
            n = new Notification.Builder(this, "larp").setContentTitle("Larp overlays")
                    .setContentText("Running").setSmallIcon(getApplicationInfo().icon).setOngoing(true).build();
        } else {
            n = new Notification.Builder(this).setContentTitle("Larp overlays")
                    .setContentText("Running").setSmallIcon(getApplicationInfo().icon).setOngoing(true).build();
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private void sync(String f) {
        boolean w = on.contains(f);
        switch (f) {
            case "menu": if (w) showMenu(); else hideMenu(); break;
            case "stats": if (w) showStats(); else hideStats(); break;
            case "cross": if (w) showCross(); else hideCross(); break;
            case "edge": if (w) showEdge(); else hideEdge(); break;
            case "dim": if (w) showDim(); else hideDim(); break;
            case "clock": if (w) showClock(); else hideClock(); break;
            case "timer": if (w) showTimer(); else hideTimer(); break;
            case "batline": if (w) showBat(); else hideBat(); break;
            case "corners": if (w) showCorners(); else hideCorners(); break;
            case "ambient": if (w) showAmb(); else hideAmb(); break;
        }
        refreshTiles();
    }

    private void setFeat(String f, boolean v) {
        if (v) on.add(f); else on.remove(f);
        sync(f);
        if (on.isEmpty()) stopSelf();
    }

    private void applyCfg() {
        if (crossView != null) crossView.invalidate();
        if (edgeView != null) edgeView.reset();
        if (dimView != null) dimView.setBackgroundColor(dimColor());
        if (cornerView != null) cornerView.invalidate();
        if (clockView != null) { clockView.setShadowLayer(dp(12), 0, 0, ac(255)); clockView.setText(clockText()); }
        if (statsView != null) {
            statsView.setTextSize(hudSize);
            statsBg.setColor(Color.argb(hudOp * 255 / 100, 0, 0, 0));
            if (hudPos != lastHudPos) {
                lastHudPos = hudPos;
                placeHud();
                try { wm.updateViewLayout(statsView, statsLp); } catch (Exception e) { }
            }
        }
        if (timerView != null) {
            if (!timerRun && !timerDone) timerLeft = timerMin * 60;
            updTimer();
        }
        if (card != null) {
            if (!expanded && curBub != bubble) { hideMenu(); showMenu(); }
            else card.invalidate();
            refreshTiles();
        }
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        hideStats(); hideCross(); hideEdge(); hideDim(); hideClock(); hideTimer();
        hideBat(); hideCorners(); hideAmb(); hideMenu();
        on.clear();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    // ---------------------------------------------------------------- menu

    class GlowCard extends FrameLayout {
        float glow = 0.7f, p = 0f;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);

        GlowCard(Context c) {
            super(c);
            setWillNotDraw(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(1.5f));
            line.setColor(0xFF3A3A3C);
            txt.setColor(Color.WHITE);
            txt.setTextSize(dp(22));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            txt.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas c) {
            float gm = glowLvl == 0 ? 0.55f : glowLvl == 2 ? 1.45f : 1f;
            RectF r = new RectF(PAD, PAD, getWidth() - PAD, getHeight() - PAD);
            float rad = dp(28);
            fill.setShader(null);
            fill.setColor(0xFF0E0E0E);
            fill.setShadowLayer(Math.max(1f, dp(20) * (0.6f + glow * 0.6f) * gm), 0, 0,
                    ac((int) (190 * glow * gm)));
            c.drawRoundRect(r, rad, rad, fill);
            fill.clearShadowLayer();
            fill.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0xFF1E1E20, 0xFF0A0A0A, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, fill);
            c.drawRoundRect(r, rad, rad, line);
            float a = 1f - Math.min(1f, p * 2.2f);
            if (a > 0f) {
                txt.setAlpha((int) (255 * a));
                c.drawText("L", r.centerX(), r.centerY() + dp(8), txt);
            }
        }
    }

    private TextView tile(String icon, String label) {
        TextView t = new TextView(this);
        SpannableString s = new SpannableString(icon + "\n" + label);
        s.setSpan(new RelativeSizeSpan(1.9f), 0, icon.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(s);
        t.setTextSize(11);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void styleTile(TextView t, boolean active) {
        if (t == null) return;
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(18));
        g.setColor(active ? 0xFF2E2E32 : 0xFF161618);
        g.setStroke(dp(1), active ? ac(255) : 0xFF2A2A2C);
        t.setBackground(g);
        t.setTextColor(active ? Color.WHITE : 0xFFAAAAAF);
    }

    private void refreshTiles() {
        if (card == null) return;
        styleTile(tiles[0], on.contains("stats"));
        styleTile(tiles[1], torch);
        styleTile(tiles[2], awake);
        styleTile(tiles[3], false);
        styleTile(tiles[4], false);
        styleTile(tiles[5], false);
        styleTile(tiles[6], on.contains("cross"));
        styleTile(tiles[7], on.contains("edge"));
        styleTile(tiles[8], on.contains("dim"));
    }

    private void showMenu() {
        if (card != null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        curBub = bubble;
        PAD = dp(28);
        BUB = dp(bubble == 0 ? 48 : bubble == 2 ? 68 : 56);
        PW = dp(288);
        PH = dp(318);
        card = new GlowCard(this);

        head = tv("LARP  \u00b7  MENU", 11, 0xFF8E8E93, true);
        head.setLetterSpacing(0.2f);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        hl.setMargins(PAD + dp(20), PAD + dp(20), 0, 0);
        card.addView(head, hl);

        close = tv("\u2715", 16, 0xFF8E8E93, false);
        close.setPadding(dp(12), dp(8), dp(12), dp(8));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        cl.setMargins(0, PAD + dp(8), PAD + dp(8), 0);
        card.addView(close, cl);
        close.setOnClickListener(v -> animateTo(false));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        String[][] T = {{"\uD83D\uDCCA", "Stats"}, {"\uD83D\uDD26", "Torch"}, {"\u2615", "Awake"},
                {"\uD83D\uDD0A", "Vol +"}, {"\uD83D\uDD09", "Vol -"}, {"\uD83D\uDE80", "Open"},
                {"\uD83C\uDFAF", "Aim"}, {"\u2728", "Glow"}, {"\uD83C\uDF19", "Dim"}};
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final int idx = r * 3 + c;
                TextView t = tile(T[idx][0], T[idx][1]);
                tiles[idx] = t;
                t.setOnClickListener(v -> tileClick(idx));
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(80), dp(72));
                tl.setMargins(dp(4), dp(4), dp(4), dp(4));
                row.addView(t, tl);
            }
            panel.addView(row);
        }
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -1);
        pl.setMargins(PAD, PAD + dp(46), PAD, PAD);
        card.addView(panel, pl);
        for (View v : new View[]{panel, close, head}) { v.setAlpha(0f); v.setVisibility(View.GONE); }

        lp = new WindowManager.LayoutParams(BUB + 2 * PAD, BUB + 2 * PAD, type(), F_TOUCH, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dm.widthPixels - BUB - 2 * PAD;
        lp.y = dm.heightPixels / 3;
        expanded = false; progress = 0f; awake = false;

        card.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; int sx, sy; boolean moved;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = lp.x; sy = lp.y; dx = e.getRawX(); dy = e.getRawY(); moved = false;
                        if (!expanded) v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(120).start();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                        if (!moved && Math.hypot(mx, my) > dp(6)) moved = true;
                        if (moved) {
                            lp.x = (int) (sx + mx); lp.y = (int) (sy + my);
                            if (expanded) { savedX = lp.x; savedY = lp.y; }
                            try { wm.updateViewLayout(v, lp); } catch (Exception ex) { }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.animate().scaleX(1f).scaleY(1f).setDuration(260)
                                .setInterpolator(new OvershootInterpolator(2f)).start();
                        if (!moved && !expanded && e.getAction() == MotionEvent.ACTION_UP) animateTo(true);
                        return true;
                }
                return false;
            }
        });

        card.setScaleX(0f); card.setScaleY(0f);
        wm.addView(card, lp);
        card.animate().scaleX(1f).scaleY(1f).setDuration(520)
                .setInterpolator(new OvershootInterpolator(1.8f)).start();

        pulse = ValueAnimator.ofFloat(0.45f, 1f);
        pulse.setDuration(1800);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> {
            if (card != null) { card.glow = (float) a.getAnimatedValue(); card.invalidate(); }
        });
        pulse.start();
        refreshTiles();
    }

    private void hideMenu() {
        if (card == null) return;
        if (pulse != null) pulse.cancel();
        if (anim != null) anim.cancel();
        if (torch) toggleTorch();
        final View c = card;
        card = null;
        expanded = false; progress = 0f; awake = false;
        c.animate().scaleX(0f).scaleY(0f).setDuration(260).withEndAction(() -> rm(c)).start();
    }

    private void tileClick(int i) {
        switch (i) {
            case 0: setFeat("stats", !on.contains("stats")); break;
            case 1: toggleTorch(); refreshTiles(); break;
            case 2:
                awake = !awake;
                if (awake) lp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
                else lp.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
                try { wm.updateViewLayout(card, lp); } catch (Exception e) { }
                refreshTiles();
                break;
            case 3:
            case 4:
                ((AudioManager) getSystemService(AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        i == 3 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                break;
            case 5:
                Intent li = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (li != null) { li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(li); }
                animateTo(false);
                break;
            case 6: setFeat("cross", !on.contains("cross")); break;
            case 7: setFeat("edge", !on.contains("edge")); break;
            case 8: setFeat("dim", !on.contains("dim")); break;
        }
    }

    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Boolean fl = cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (fl != null && fl) { torch = !torch; cm.setTorchMode(id, torch); break; }
            }
        } catch (Exception e) { }
    }

    private void animateTo(boolean ex) {
        if (card == null) return;
        if (anim != null) anim.cancel();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (ex) { savedX = lp.x; savedY = lp.y; }
        expanded = ex;
        final int fx = lp.x, fy = lp.y;
        final int tx = ex ? clamp(lp.x, 0, dm.widthPixels - (PW + 2 * PAD)) : savedX;
        final int ty = ex ? clamp(lp.y, 0, dm.heightPixels - (PH + 2 * PAD)) : savedY;
        final float from = progress, to = ex ? 1f : 0f;
        anim = ValueAnimator.ofFloat(from, to);
        anim.setDuration(440);
        anim.setInterpolator(ex ? new OvershootInterpolator(0.7f) : new PathInterpolator(0.3f, 0f, 0.1f, 1f));
        anim.addUpdateListener(a -> {
            float p = (float) a.getAnimatedValue();
            float f = (to == from) ? 1f : (p - from) / (to - from);
            apply(p, fx + (tx - fx) * f, fy + (ty - fy) * f);
        });
        anim.start();
    }

    private void apply(float p, float x, float y) {
        if (card == null) return;
        progress = Math.max(0f, p);
        lp.width = (int) (BUB + (PW - BUB) * progress) + 2 * PAD;
        lp.height = (int) (BUB + (PH - BUB) * progress) + 2 * PAD;
        lp.x = (int) x; lp.y = (int) y;
        float a = Math.max(0f, Math.min(1f, (progress - 0.45f) / 0.55f));
        for (View v : new View[]{panel, close, head}) {
            v.setAlpha(a);
            v.setVisibility(a > 0f ? View.VISIBLE : View.GONE);
        }
        card.p = progress;
        card.invalidate();
        try { wm.updateViewLayout(card, lp); } catch (Exception e) { }
    }

    // ---------------------------------------------------------------- stats HUD

    private final Choreographer.FrameCallback fcb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long t) {
            frames++;
            if (statsView != null) Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private final Runnable statsTick = new Runnable() {
        @Override
        public void run() {
            if (statsView == null) return;
            long now = SystemClock.elapsedRealtime();
            float dt = Math.max(0.2f, (now - lastT) / 1000f);
            hz = frames / dt;
            frames = 0;
            lastT = now;
            statsView.setText(buildStats(dt));
            h.postDelayed(this, 1000);
        }
    };

    private void placeHud() {
        statsLp.gravity = Gravity.TOP | (hudPos == 1 ? Gravity.CENTER_HORIZONTAL : hudPos == 2 ? Gravity.END : Gravity.START);
        statsLp.x = hudPos == 1 ? 0 : dp(10);
        statsLp.y = dp(30);
    }

    private void showStats() {
        if (statsView != null) return;
        statsView = new TextView(this);
        statsView.setTextColor(0xFFEDEDED);
        statsView.setTextSize(hudSize);
        statsView.setTypeface(Typeface.MONOSPACE);
        statsView.setPadding(dp(9), dp(4), dp(9), dp(4));
        statsBg = new GradientDrawable();
        statsBg.setColor(Color.argb(hudOp * 255 / 100, 0, 0, 0));
        statsBg.setCornerRadius(dp(10));
        statsBg.setStroke(dp(1), 0x33FFFFFF);
        statsView.setBackground(statsBg);
        statsLp = new WindowManager.LayoutParams(-2, -2, type(), F_TOUCH, PixelFormat.TRANSLUCENT);
        lastHudPos = hudPos;
        placeHud();
        statsView.setOnTouchListener(drag(statsLp));
        statsView.setText("...");
        addFade(statsView, statsLp);
        lastT = SystemClock.elapsedRealtime();
        lastRx = TrafficStats.getTotalRxBytes();
        lastTx = TrafficStats.getTotalTxBytes();
        frames = 0;
        Choreographer.getInstance().postFrameCallback(fcb);
        h.postDelayed(statsTick, 1000);
        startPing();
    }

    private void hideStats() {
        pinging = false;
        h.removeCallbacks(statsTick);
        if (statsView == null) return;
        final View v = statsView;
        statsView = null;
        fadeRm(v);
    }

    private void startPing() {
        if (pinging) return;
        pinging = true;
        new Thread(() -> {
            while (pinging) {
                long t = SystemClock.elapsedRealtime();
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("1.1.1.1", 443), 1500);
                    pingMs = (int) (SystemClock.elapsedRealtime() - t);
                } catch (Exception e) {
                    pingMs = -1;
                }
                try { Thread.sleep(3000); } catch (Exception e) { break; }
            }
        }).start();
    }

    private String fmt(long bps) {
        if (bps >= 1000000) return String.format(Locale.US, "%.1fM", bps / 1e6);
        if (bps >= 1000) return (bps / 1000) + "K";
        return bps + "B";
    }

    private String read(String p) {
        try (BufferedReader r = new BufferedReader(new FileReader(p))) {
            return r.readLine();
        } catch (Exception e) {
            return null;
        }
    }

    private float parse(String s) {
        if (s == null) return -1;
        try {
            float v = Float.parseFloat(s.trim());
            if (v > 1000) v /= 1000f; else if (v > 200) v /= 10f;
            return v;
        } catch (Exception e) {
            return -1;
        }
    }

    private float cpuTemp() {
        if (!thermalScanned) {
            thermalScanned = true;
            for (int i = 0; i < 40; i++) {
                String base = "/sys/class/thermal/thermal_zone" + i;
                String ty = read(base + "/type");
                if (ty == null) continue;
                String t = ty.toLowerCase(Locale.US);
                if (t.contains("cpu") || t.contains("soc") || t.contains("tsens") || t.contains("mtk") || t.contains("cluster")) {
                    float v = parse(read(base + "/temp"));
                    if (v > 10 && v < 130) { thermalPath = base + "/temp"; break; }
                }
            }
        }
        if (thermalPath == null) return -1;
        return parse(read(thermalPath));
    }

    private String buildStats(float dt) {
        StringBuilder sb = new StringBuilder();
        long rx = TrafficStats.getTotalRxBytes(), tx = TrafficStats.getTotalTxBytes();
        long dr = (rx >= 0 && lastRx >= 0) ? (long) ((rx - lastRx) / dt) : 0;
        long dtx = (tx >= 0 && lastTx >= 0) ? (long) ((tx - lastTx) / dt) : 0;
        lastRx = rx; lastTx = tx;
        Intent b = battery();
        for (String k : statCfg.split(",")) {
            String s = null;
            switch (k) {
                case "hz": {
                    s = Math.round(hz) + "Hz";
                    break;
                }
                case "temp": {
                    float t = cpuTemp();
                    if (t > 0) s = "CPU " + Math.round(t) + "\u00b0";
                    else if (b != null) s = "TMP " + Math.round(b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f) + "\u00b0";
                    break;
                }
                case "bat": {
                    if (b != null) {
                        int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                        boolean ch = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                        s = "BAT " + (lv * 100 / sc) + "%" + (ch ? "+" : "");
                    }
                    break;
                }
                case "ram": {
                    ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    s = "RAM " + (100 - mi.availMem * 100 / mi.totalMem) + "%";
                    break;
                }
                case "net": {
                    s = "\u2193" + fmt(dr) + " \u2191" + fmt(dtx);
                    break;
                }
                case "ping": {
                    s = (pingMs < 0 ? "--" : String.valueOf(pingMs)) + "ms";
                    break;
                }
                case "clock": {
                    s = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
                    break;
                }
            }
            if (s != null) {
                if (sb.length() > 0) sb.append("  \u00b7  ");
                sb.append(s);
            }
        }
        if (sb.length() == 0) sb.append("no stats selected");
        return sb.toString();
    }

    // ---------------------------------------------------------------- crosshair

    class CrossView extends View {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        CrossView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            p.setColor(0xFFFF3B3B);
            p.setStrokeWidth(dp(2));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setShadowLayer(dp(5), 0, 0, 0xFFFF3B3B);
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = getWidth() / 2f, y = getHeight() / 2f;
            switch (crossStyle) {
                case 0:
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(x, y, dp(3), p);
                    break;
                case 1:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(x - dp(12), y, x - dp(4), y, p);
                    c.drawLine(x + dp(4), y, x + dp(12), y, p);
                    c.drawLine(x, y - dp(12), x, y - dp(4), p);
                    c.drawLine(x, y + dp(4), x, y + dp(12), p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(x, y, dp(1.5f), p);
                    break;
                default:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawCircle(x, y, dp(11), p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(x, y, dp(2), p);
            }
        }
    }

    private void showCross() {
        if (crossView != null) return;
        crossView = new CrossView(this);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(dp(56), dp(56), type(), F_PASS, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.CENTER;
        crossView.setScaleX(0f); crossView.setScaleY(0f);
        wm.addView(crossView, p);
        crossView.animate().scaleX(1f).scaleY(1f).setDuration(400).setInterpolator(new OvershootInterpolator(2f)).start();
    }

    private void hideCross() {
        if (crossView == null) return;
        final View v = crossView;
        crossView = null;
        v.animate().scaleX(0f).scaleY(0f).setDuration(220).withEndAction(() -> rm(v)).start();
    }

    // ---------------------------------------------------------------- edge glow

    class EdgeView extends View {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Matrix m = new Matrix();
        SweepGradient sg;
        ValueAnimator va;
        float rot;
        RectF r = new RectF();

        EdgeView(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            va = ValueAnimator.ofFloat(0f, 360f);
            va.setDuration(4500);
            va.setRepeatCount(ValueAnimator.INFINITE);
            va.setInterpolator(new LinearInterpolator());
            va.addUpdateListener(a -> { rot = (float) a.getAnimatedValue(); invalidate(); });
            va.start();
        }

        void reset() { sg = null; invalidate(); }

        void stop() { va.cancel(); }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), hh = getHeight();
            if (sg == null) {
                int[] cols;
                if (edgeColor == 4) {
                    int dark = Color.rgb(Color.red(accent) / 3, Color.green(accent) / 3, Color.blue(accent) / 3);
                    cols = new int[]{accent, dark, accent};
                } else {
                    cols = PAL[Math.abs(edgeColor) % PAL.length];
                }
                sg = new SweepGradient(w / 2f, hh / 2f, cols, null);
                p.setShader(sg);
            }
            m.setRotate(rot, w / 2f, hh / 2f);
            sg.setLocalMatrix(m);
            r.set(0, 0, w, hh);
            for (int i = 5; i >= 0; i--) {
                p.setStrokeWidth(dp(2 + i * 3));
                p.setAlpha(Math.max(12, (int) (255 / (i * 1.3f + 1.2f))));
                c.drawRoundRect(r, dp(40), dp(40), p);
            }
        }
    }

    private void showEdge() {
        if (edgeView != null) return;
        edgeView = new EdgeView(this);
        addFade(edgeView, full(F_PASS));
    }

    private void hideEdge() {
        if (edgeView == null) return;
        final EdgeView v = edgeView;
        edgeView = null;
        v.animate().alpha(0f).setDuration(350).withEndAction(() -> { v.stop(); rm(v); }).start();
    }

    // ---------------------------------------------------------------- dimmer

    private int dimColor() {
        int a = Math.min(230, dimLevel * 255 / 100);
        if (dimTint == 1) return Color.argb(a * 85 / 100, 255, 140, 40);
        if (dimTint == 2) return Color.argb(a * 85 / 100, 255, 25, 25);
        return Color.argb(a, 0, 0, 0);
    }

    private void showDim() {
        if (dimView != null) return;
        dimView = new View(this);
        dimView.setBackgroundColor(dimColor());
        addFade(dimView, full(F_PASS));
    }

    private void hideDim() {
        if (dimView == null) return;
        final View v = dimView;
        dimView = null;
        fadeRm(v);
    }

    // ---------------------------------------------------------------- clock

    private CharSequence clockText() {
        Date now = new Date();
        String t = new SimpleDateFormat(clock24 ? "HH:mm" : "h:mm", Locale.getDefault()).format(now);
        String d = new SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(now);
        SpannableString s = new SpannableString(t + "\n" + d);
        s.setSpan(new RelativeSizeSpan(0.32f), t.length(), s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            if (clockView == null) return;
            clockView.setText(clockText());
            h.postDelayed(this, 1000);
        }
    };

    private void showClock() {
        if (clockView != null) return;
        clockView = new TextView(this);
        clockView.setTextSize(44);
        clockView.setTextColor(Color.WHITE);
        clockView.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        clockView.setGravity(Gravity.CENTER);
        clockView.setShadowLayer(dp(12), 0, 0, ac(255));
        clockView.setText(clockText());
        clockLp = new WindowManager.LayoutParams(-2, -2, type(), F_TOUCH, PixelFormat.TRANSLUCENT);
        clockLp.gravity = Gravity.TOP | Gravity.START;
        clockLp.x = dp(30);
        clockLp.y = dp(150);
        clockView.setOnTouchListener(drag(clockLp));
        addFade(clockView, clockLp);
        h.postDelayed(clockTick, 1000);
    }

    private void hideClock() {
        h.removeCallbacks(clockTick);
        if (clockView == null) return;
        final View v = clockView;
        clockView = null;
        fadeRm(v);
    }

    // ---------------------------------------------------------------- focus timer

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (timerView == null || !timerRun) return;
            timerLeft--;
            if (timerLeft <= 0) {
                timerLeft = 0; timerRun = false; timerDone = true;
                buzz();
            }
            updTimer();
            if (timerRun) h.postDelayed(this, 1000);
        }
    };

    private void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(new long[]{0, 300, 150, 300, 150, 500}, -1);
        } catch (Exception e) { }
        if (timerView != null) {
            final View t = timerView;
            t.animate().scaleX(1.25f).scaleY(1.25f).setDuration(250)
                    .withEndAction(() -> t.animate().scaleX(1f).scaleY(1f).setDuration(300)
                            .setInterpolator(new OvershootInterpolator(2f)).start()).start();
        }
    }

    private void updTimer() {
        if (timerView == null) return;
        String s;
        if (timerDone) s = "\u2713  DONE";
        else s = (timerRun ? "\u25CF  " : "\u25B6  ") + String.format(Locale.US, "%02d:%02d", timerLeft / 60, timerLeft % 60);
        timerView.setText(s);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xE6000000);
        g.setCornerRadius(dp(22));
        g.setStroke(dp(timerRun ? 2 : 1), timerDone ? 0xFFFF4D4D : timerRun ? ac(255) : 0xFF3A3A3C);
        timerView.setBackground(g);
    }

    private void timerToggle() {
        if (timerDone) { timerReset(); return; }
        if (timerRun) {
            timerRun = false;
            h.removeCallbacks(timerTick);
        } else {
            if (timerLeft <= 0) timerLeft = timerMin * 60;
            timerRun = true;
            h.postDelayed(timerTick, 1000);
        }
        updTimer();
    }

    private void timerReset() {
        h.removeCallbacks(timerTick);
        timerRun = false; timerDone = false;
        timerLeft = timerMin * 60;
        updTimer();
    }

    private void showTimer() {
        if (timerView != null) return;
        timerView = new TextView(this);
        timerView.setTextSize(16);
        timerView.setTextColor(Color.WHITE);
        timerView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timerView.setPadding(dp(16), dp(10), dp(16), dp(10));
        timerLp = new WindowManager.LayoutParams(-2, -2, type(), F_TOUCH, PixelFormat.TRANSLUCENT);
        timerLp.gravity = Gravity.TOP | Gravity.START;
        timerLp.x = dp(30);
        timerLp.y = dp(90);
        timerRun = false; timerDone = false;
        timerLeft = timerMin * 60;
        updTimer();
        timerView.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; int sx, sy; boolean moved; long t0;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = timerLp.x; sy = timerLp.y; dx = e.getRawX(); dy = e.getRawY();
                        moved = false; t0 = SystemClock.elapsedRealtime();
                        v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(100).start();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                        if (!moved && Math.hypot(mx, my) > dp(6)) moved = true;
                        if (moved) {
                            timerLp.x = (int) (sx + mx); timerLp.y = (int) (sy + my);
                            try { wm.updateViewLayout(v, timerLp); } catch (Exception ex) { }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.animate().scaleX(1f).scaleY(1f).setDuration(200)
                                .setInterpolator(new OvershootInterpolator(2f)).start();
                        if (!moved && e.getAction() == MotionEvent.ACTION_UP) {
                            if (SystemClock.elapsedRealtime() - t0 > 600) timerReset(); else timerToggle();
                        }
                        return true;
                }
                return false;
            }
        });
        addFade(timerView, timerLp);
    }

    private void hideTimer() {
        h.removeCallbacks(timerTick);
        timerRun = false; timerDone = false;
        if (timerView == null) return;
        final View v = timerView;
        timerView = null;
        fadeRm(v);
    }

    // ---------------------------------------------------------------- battery line

    class BatView extends View {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float level = 1f, ph;
        boolean chg;
        ValueAnimator va;

        BatView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            va = ValueAnimator.ofFloat(0f, 1f);
            va.setDuration(1600);
            va.setRepeatCount(ValueAnimator.INFINITE);
            va.setInterpolator(new LinearInterpolator());
            va.addUpdateListener(a -> { ph = (float) a.getAnimatedValue(); if (chg) invalidate(); });
            va.start();
        }

        void set(float l, boolean c) { level = l; chg = c; invalidate(); }

        void stop() { va.cancel(); }

        @Override
        protected void onDraw(Canvas c) {
            int col = level < 0.2f ? 0xFFFF4D4D : level < 0.5f ? 0xFFFFC94D : 0xFF5CFF9D;
            p.setColor(col);
            p.setShadowLayer(dp(5), 0, 0, col);
            float a = chg ? 0.6f + 0.4f * (float) Math.sin(ph * Math.PI * 2) : 1f;
            p.setAlpha((int) (255 * a));
            c.drawRoundRect(0, dp(1), getWidth() * level, dp(4), dp(2), dp(2), p);
        }
    }

    private final Runnable batTick = new Runnable() {
        @Override
        public void run() {
            if (batView == null) return;
            Intent b = battery();
            if (b != null) {
                int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 100);
                int sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                boolean ch = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                batView.set(Math.max(0.02f, lv / (float) sc), ch);
            }
            h.postDelayed(this, 5000);
        }
    };

    private void showBat() {
        if (batView != null) return;
        batView = new BatView(this);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, dp(8), type(), F_PASS, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        addFade(batView, p);
        h.post(batTick);
    }

    private void hideBat() {
        h.removeCallbacks(batTick);
        if (batView == null) return;
        final BatView v = batView;
        batView = null;
        v.animate().alpha(0f).setDuration(300).withEndAction(() -> { v.stop(); rm(v); }).start();
    }

    // ---------------------------------------------------------------- round corners

    class CornerView extends View {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = new Path();
        RectF r = new RectF();

        CornerView(Context c) {
            super(c);
            p.setColor(Color.BLACK);
            path.setFillType(Path.FillType.EVEN_ODD);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), hh = getHeight(), rad = dp(Math.max(4, corners));
            path.reset();
            path.addRect(0, 0, w, hh, Path.Direction.CW);
            r.set(0, 0, w, hh);
            path.addRoundRect(r, rad, rad, Path.Direction.CCW);
            c.drawPath(path, p);
        }
    }

    private void showCorners() {
        if (cornerView != null) return;
        cornerView = new CornerView(this);
        addFade(cornerView, full(F_PASS));
    }

    private void hideCorners() {
        if (cornerView == null) return;
        final View v = cornerView;
        cornerView = null;
        fadeRm(v);
    }

    // ---------------------------------------------------------------- ambient particles

    class AmbView extends View {
        int mode = -1, n;
        float[] x, y, vx, vy, r, ph;
        long last = System.nanoTime();
        ValueAnimator va;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Random rd = new Random();

        AmbView(Context c) {
            super(c);
            va = ValueAnimator.ofFloat(0f, 1f);
            va.setDuration(1000);
            va.setRepeatCount(ValueAnimator.INFINITE);
            va.addUpdateListener(a -> invalidate());
            va.start();
        }

        void stop() { va.cancel(); }

        float rr(float lo, float hi) { return lo + rd.nextFloat() * (hi - lo); }

        void init() {
            mode = ambient;
            n = mode == 0 ? 50 : mode == 1 ? 30 : 80;
            x = new float[n]; y = new float[n]; vx = new float[n]; vy = new float[n]; r = new float[n]; ph = new float[n];
            int w = getWidth(), hh = getHeight();
            for (int i = 0; i < n; i++) {
                x[i] = rr(0, w); y[i] = rr(0, hh); ph[i] = rr(0, 6.28f);
                if (mode == 0) { r[i] = dp(rr(1.2f, 3.5f)); vy[i] = dp(rr(25, 70)); vx[i] = dp(rr(-10, 10)); }
                else if (mode == 1) { r[i] = dp(rr(1.5f, 3f)); vy[i] = dp(rr(-12, 12)); vx[i] = dp(rr(-12, 12)); }
                else { r[i] = dp(rr(8, 18)); vy[i] = dp(rr(500, 800)); vx[i] = -dp(rr(60, 100)); }
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            if (w == 0) return;
            if (mode != ambient || x == null) init();
            long now = System.nanoTime();
            float dt = Math.min(0.05f, (now - last) / 1e9f);
            last = now;
            for (int i = 0; i < n; i++) {
                ph[i] += dt;
                if (mode == 0) {
                    x[i] += vx[i] * dt + (float) Math.sin(ph[i]) * dp(8) * dt;
                    y[i] += vy[i] * dt;
                    if (y[i] > hh + 10) { y[i] = -10; x[i] = rr(0, w); }
                    p.setColor(Color.WHITE); p.setAlpha(190);
                    c.drawCircle(x[i], y[i], r[i], p);
                } else if (mode == 1) {
                    x[i] += vx[i] * dt + (float) Math.sin(ph[i] * 1.3f) * dp(10) * dt;
                    y[i] += vy[i] * dt + (float) Math.cos(ph[i]) * dp(10) * dt;
                    if (x[i] < 0) x[i] = w; if (x[i] > w) x[i] = 0;
                    if (y[i] < 0) y[i] = hh; if (y[i] > hh) y[i] = 0;
                    float a = 0.3f + 0.7f * (0.5f + 0.5f * (float) Math.sin(ph[i] * 2f));
                    p.setColor(0xFFFFE08A);
                    p.setAlpha((int) (60 * a));
                    c.drawCircle(x[i], y[i], r[i] * 4f, p);
                    p.setAlpha((int) (255 * a));
                    c.drawCircle(x[i], y[i], r[i], p);
                } else {
                    x[i] += vx[i] * dt;
                    y[i] += vy[i] * dt;
                    if (y[i] > hh + 20 || x[i] < -20) { y[i] = -20; x[i] = rr(0, w + 200); }
                    p.setColor(0xFFAEC8FF); p.setAlpha(120); p.setStrokeWidth(dp(1));
                    c.drawLine(x[i], y[i], x[i] - vx[i] * 0.03f, y[i] - vy[i] * 0.03f, p);
                }
            }
        }
    }

    private void showAmb() {
        if (ambView != null) return;
        ambView = new AmbView(this);
        addFade(ambView, full(F_PASS));
    }

    private void hideAmb() {
        if (ambView == null) return;
        final AmbView v = ambView;
        ambView = null;
        v.animate().alpha(0f).setDuration(400).withEndAction(() -> { v.stop(); rm(v); }).start();
    }
}
