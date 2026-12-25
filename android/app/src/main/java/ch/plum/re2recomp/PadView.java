package ch.plum.re2recomp;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * RE Engine (2019) touch gamepad overlay driving XInput pad 0 (Left Stick + Right Stick + D-Pad +
 * A/B/X/Y/LB/RB/LT/RT/LS/RS/Map/Start) + empty-screen drag look + Android Pointer Capture for
 * hardware mice + drag-to-customize touch layout + live non-focus-stealing Quick Settings Drawer.
 */
public class PadView extends View {
    static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8;
    static final int START = 0x10, BACK = 0x20, LS = 0x40, RS = 0x80, LB = 0x100, RB = 0x200;
    static final int A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    static final int LT = 1 << 16, RT = 1 << 17;

    private static final String PREF_LAYOUT = Launcher.PREF_TOUCH_LAYOUT;
    private boolean xbox, hudBackground = true;
    private final boolean[] hudItems = new boolean[Launcher.HUD_ITEMS.length];
    private float hudScale = 1f;
    private static final float[] OPACITIES = { 0.30f, 0.55f, 0.75f, 1.0f };
    private static final float[] SCALES = { 0.80f, 1.00f, 1.15f, 1.30f };
    private static final float[] SENS_STEPS = { 0.50f, 0.75f, 1.00f, 1.50f, 2.00f };

    private static final class Btn {
        final String id;
        final String label;
        final int bits;
        final RectF r = new RectF();
        final boolean round;
        float offX, offY; /* normalized (-0.8..+0.8) layout offset */

        Btn(String id, String label, int bits, boolean round) {
            this.id = id;
            this.label = label;
            this.bits = bits;
            this.round = round;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint leftText = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Btn[] btns = {
        new Btn("a", "A", A, true), new Btn("b", "B", B, true),
        new Btn("x", "X", X, true), new Btn("y", "Y", Y, true),
        new Btn("lb", "L1", LB, false), new Btn("rb", "R1", RB, false),
        new Btn("lt", "L2", LT, false), new Btn("rt", "R2", RT, false),
        new Btn("map", "SHARE", BACK, false), new Btn("start", "OPTIONS", START, false),
        new Btn("ls", "L3", LS, true), new Btn("rs", "R3", RS, true),
        new Btn("du", "↑", DPAD_UP, false), new Btn("dd", "↓", DPAD_DOWN, false),
        new Btn("dl", "←", DPAD_LEFT, false), new Btn("dr", "→", DPAD_RIGHT, false),
    };

    private final RectF toggle = new RectF();
    private final RectF gearBtn = new RectF();
    private final RectF editDoneBtn = new RectF();
    private final RectF drawerRect = new RectF();
    private final RectF drawerClose = new RectF();
    private final RectF[] drawerRows = new RectF[9];

    private final SharedPreferences prefs;
    private boolean shown;
    private boolean drawerOpen;
    private boolean editMode;
    private boolean showFpsOverlay;
    private float touchOpacity = 0.75f;
    private float touchScale = 1.0f;
    private float mouseSens = 1.0f;
    private int rumbleMode = 3;

    private View gameSurface;
    private float lookX, lookY;
    private int lastMouseBtns;

    private final SparseArray<Integer> owner = new SparseArray<>();
    private float stickCx, stickCy, stickR, lStickOffX, lStickOffY;
    private float rStickCx, rStickCy, rStickR, rStickOffX, rStickOffY;
    private float lx, ly, rx, ry, rsX0, rsY0;
    private long rsT0;
    private boolean rsMoved;
    private int held;

    /* Layout edit drag state */
    private int dragTarget = -99; /* -1=LStick, -4=RStick, 0..btns.length-1=Btn */
    private float dragLastX, dragLastY;
    private int viewW, viewH;

    private final Runnable fpsTicker = new Runnable() {
        @Override public void run() {
            if (!showFpsOverlay) return;
            sampleStats();
            invalidate();
            postDelayed(this, 1000);
        }
    };

    private final Paint symbol = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private long lastCpu, lastSample;
    private int cpuPercent, batteryPercent;
    private float ramUsedGb, batteryTemp;

    void setGameSurface(View v) { this.gameSurface = v; }
    static final float LOOK_GAIN = 1.0f;

    private static boolean hasHardwareGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            int src = d.getSources();
            if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasHardwareMouse() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            int src = d.getSources();
            if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
                continue;
            if ((src & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
                    || (src & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE) {
                return true;
            }
        }
        return false;
    }

    public void hideForGamepad() {
        if (shown && !editMode) {
            shown = false;
            release();
            invalidate();
        }
    }

    public void ensureMouseCapture() {
        if (Build.VERSION.SDK_INT >= 26 && gameSurface != null) {
            if (!gameSurface.hasFocus()) gameSurface.requestFocus();
            if (!gameSurface.hasPointerCapture()) gameSurface.requestPointerCapture();
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void drawStick(Canvas cv, float cx, float cy, float r, float x, float y) {
        fill.setColor(Color.argb(alpha(70), 0, 0, 0));
        cv.drawCircle(cx, cy, r, fill);
        cv.drawCircle(cx, cy, r, stroke);
        float kx = cx + x * r * 0.6f, ky = cy - y * r * 0.6f;
        fill.setColor(Color.argb(alpha(215), 12, 12, 15));
        cv.drawCircle(kx, ky, r * 0.46f, fill);
        cv.drawCircle(kx, ky, r * 0.46f, stroke);
        fill.setColor(Color.argb(alpha(120), 80, 80, 90));
        cv.drawCircle(kx, ky, r * 0.30f, fill);
    }

    /** 0 cross, 1 circle, 2 square, 3 triangle (XInput A, B, X, Y). */
    private void drawFaceSymbol(Canvas cv, int i, RectF r) {
        float cx = r.centerX(), cy = r.centerY(), s = r.width() * 0.22f;
        symbol.setStrokeWidth(r.width() * 0.055f);
        int a = alpha(255);
        if (xbox) {
            /* Same order as the XInput buttons: A, B, X, Y. */
            float size = text.getTextSize();
            int color = text.getColor();
            text.setTextSize(r.width() * 0.45f);
            text.setColor(i == 0 ? Color.argb(a, 90, 200, 90) : i == 1 ? Color.argb(a, 240, 95, 95)
                    : i == 2 ? Color.argb(a, 90, 160, 245) : Color.argb(a, 240, 200, 60));
            cv.drawText(i == 0 ? "A" : i == 1 ? "B" : i == 2 ? "X" : "Y", cx, cy + text.getTextSize() / 3f, text);
            text.setTextSize(size);
            text.setColor(color);
            return;
        }
        symbol.setColor(i == 0 ? Color.argb(a, 130, 170, 240) : i == 1 ? Color.argb(a, 240, 95, 105)
                : i == 2 ? Color.argb(a, 230, 145, 210) : Color.argb(a, 70, 205, 170));
        if (i == 0) {
            cv.drawLine(cx - s, cy - s, cx + s, cy + s, symbol);
            cv.drawLine(cx - s, cy + s, cx + s, cy - s, symbol);
        } else if (i == 1) {
            cv.drawCircle(cx, cy, s * 1.15f, symbol);
        } else if (i == 2) {
            cv.drawRect(cx - s, cy - s, cx + s, cy + s, symbol);
        } else {
            float t = s * 1.25f;
            cv.drawLine(cx, cy - t, cx + t, cy + t * 0.7f, symbol);
            cv.drawLine(cx + t, cy + t * 0.7f, cx - t, cy + t * 0.7f, symbol);
            cv.drawLine(cx - t, cy + t * 0.7f, cx, cy - t, symbol);
        }
    }

    private static String xboxLabel(String ps) {
        switch (ps) {
            case "L1": return "LB";
            case "R1": return "RB";
            case "L2": return "LT";
            case "R2": return "RT";
            case "SHARE": return "VIEW";
            case "OPTIONS": return "MENU";
            case "L3": return "LS";
            case "R3": return "RS";
            default: return ps;
        }
    }

    /** 0 up, 1 down, 2 left, 3 right. */
    private void drawArrow(Canvas cv, int dir, RectF r) {
        float cx = r.centerX(), cy = r.centerY(), s = r.width() * 0.18f;
        float dx = dir == 2 ? -1f : dir == 3 ? 1f : 0f, dy = dir == 0 ? -1f : dir == 1 ? 1f : 0f;
        arrow.reset();
        arrow.moveTo(cx + dx * s, cy + dy * s);
        arrow.lineTo(cx - dx * s - dy * s, cy - dy * s - dx * s);
        arrow.lineTo(cx - dx * s + dy * s, cy - dy * s + dx * s);
        arrow.close();
        cv.drawPath(arrow, text);
    }

    /** Samples the numbers shown by the performance monitor; called once a second. */
    private void sampleStats() {
        Context c = getContext();
        long cpu = android.os.Process.getElapsedCpuTime(), now = SystemClock.elapsedRealtime();
        if (lastSample > 0 && now > lastSample) {
            int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
            cpuPercent = Math.round(100f * (cpu - lastCpu) / ((now - lastSample) * cores));
        }
        lastCpu = cpu;
        lastSample = now;

        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
        ramUsedGb = (mi.totalMem - mi.availMem) / 1073741824f;

        Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) {
            int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            batteryPercent = level < 0 || scale <= 0 ? -1 : level * 100 / scale;
            batteryTemp = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
        }
    }

    private void drawHud(Canvas cv) {
        int fps10 = 0;
        try { fps10 = Re2Activity.nativeGetFpsTenths(); } catch (Throwable ignored) { }
        String[] parts = {
                String.format(Locale.US, "FPS %.0f", fps10 / 10.0f),
                String.format(Locale.US, "CPU %d%%", cpuPercent),
                String.format(Locale.US, "RAM %.1f GB", ramUsedGb),
                String.format(Locale.US, "BATT %d%%", batteryPercent),
                String.format(Locale.US, "%.1f\u00b0C", batteryTemp)};
        StringBuilder shownParts = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (!hudItems[i]) continue;
            if (shownParts.length() > 0) shownParts.append("  |  ");
            shownParts.append(parts[i]);
        }
        if (shownParts.length() == 0) return;
        String label = shownParts.toString();
        float u = Math.min(viewW, viewH) / 12f;
        smallText.setTextSize(u * 0.27f * hudScale);
        float half = smallText.measureText(label) / 2f + u * 0.3f;
        if (hudBackground) {
            fill.setColor(Color.argb(150, 0, 0, 0));
            cv.drawRect(viewW / 2f - half, 0, viewW / 2f + half, u * 0.4f * hudScale, fill);
        }
        smallText.setColor(Color.argb(240, 245, 242, 238));
        cv.drawText(label, viewW / 2f, u * 0.29f * hudScale, smallText);
        smallText.setTextSize(u * 0.35f);
    }

    private void restartTicker() {
        removeCallbacks(fpsTicker);
        lastSample = 0;
        if (showFpsOverlay) post(fpsTicker);
    }

    /** Leaving ends the game process, so ask first: unsaved progress is lost. */
    private void confirmExit(final boolean openMods) {
        new AlertDialog.Builder(getContext())
                .setMessage(R.string.pad_exit_confirm)
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton(openMods ? R.string.pad_mods : R.string.pad_exit, (d, w) ->
                        ((Re2Activity) getContext()).exitToLauncher(openMods))
                .show();
    }

    public PadView(Context c, String touchMode) {
        super(c);
        /* Keep PadView non-focusable so SDLSurface always retains Android focus for external gamepads & keyboards. */
        setFocusable(false);
        setFocusableInTouchMode(false);
        prefs = c.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        for (int i = 0; i < drawerRows.length; i++) drawerRows[i] = new RectF();

        if ("on".equals(touchMode)) shown = true;
        else if ("off".equals(touchMode)) shown = false;
        else shown = !hasHardwareGamepad();

        touchOpacity = prefs.getFloat(Launcher.PREF_TOUCH_OPACITY, 0.75f);
        touchScale = prefs.getFloat(Launcher.PREF_TOUCH_SCALE, 1.0f);
        mouseSens = prefs.getFloat(Launcher.PREF_MOUSE_SENS, 1.0f);
        rumbleMode = prefs.getInt(Launcher.PREF_RUMBLE, 3);
        showFpsOverlay = prefs.getBoolean(Launcher.PREF_FPS_HUD, false);
        xbox = "xbox".equals(prefs.getString(Launcher.PREF_PAD_STYLE, "ps"));
        hudBackground = prefs.getBoolean(Launcher.PREF_HUD_BG, true);
        for (int i = 0; i < hudItems.length; i++) hudItems[i] = prefs.getBoolean(Launcher.HUD_ITEMS[i], true);
        String hudSize = prefs.getString(Launcher.PREF_HUD_SIZE, "m");
        hudScale = "s".equals(hudSize) ? 0.8f : "l".equals(hudSize) ? 1.35f : 1f;
        loadLayout();

        symbol.setStyle(Paint.Style.STROKE);
        symbol.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3f);
        stroke.setColor(Color.argb(170, 255, 255, 255));
        text.setColor(Color.argb(225, 255, 255, 255));
        text.setTextAlign(Paint.Align.CENTER);
        smallText.setColor(Color.argb(235, 240, 236, 232));
        smallText.setTextAlign(Paint.Align.CENTER);
        leftText.setColor(Color.argb(240, 244, 240, 236));
        leftText.setTextAlign(Paint.Align.LEFT);

        restartTicker();
    }

    private void loadLayout() {
        String raw = prefs.getString(PREF_LAYOUT, "");
        lStickOffX = lStickOffY = rStickOffX = rStickOffY = 0f;
        for (Btn b : btns) { b.offX = 0f; b.offY = 0f; }
        if (raw == null || raw.isEmpty()) return;
        for (String tok : raw.split(";")) {
            String[] kv = tok.split("=");
            if (kv.length != 2) continue;
            String[] xy = kv[1].split(",");
            if (xy.length != 2) continue;
            try {
                float ox = Float.parseFloat(xy[0]);
                float oy = Float.parseFloat(xy[1]);
                if ("ls_stick".equals(kv[0])) { lStickOffX = ox; lStickOffY = oy; }
                else if ("rs_stick".equals(kv[0])) { rStickOffX = ox; rStickOffY = oy; }
                else {
                    for (Btn b : btns) {
                        if (b.id.equals(kv[0])) { b.offX = ox; b.offY = oy; break; }
                    }
                }
            } catch (NumberFormatException ignored) { }
        }
    }

    private void saveLayout() {
        StringBuilder sb = new StringBuilder();
        if (lStickOffX != 0f || lStickOffY != 0f)
            sb.append(String.format(Locale.US, "ls_stick=%.4f,%.4f;", lStickOffX, lStickOffY));
        if (rStickOffX != 0f || rStickOffY != 0f)
            sb.append(String.format(Locale.US, "rs_stick=%.4f,%.4f;", rStickOffX, rStickOffY));
        for (Btn b : btns) {
            if (b.offX != 0f || b.offY != 0f)
                sb.append(String.format(Locale.US, "%s=%.4f,%.4f;", b.id, b.offX, b.offY));
        }
        prefs.edit().putString(PREF_LAYOUT, sb.toString()).apply();
    }

    private void resetLayout() {
        lStickOffX = lStickOffY = rStickOffX = rStickOffY = 0f;
        for (Btn b : btns) { b.offX = 0f; b.offY = 0f; }
        touchScale = 1.0f;
        touchOpacity = 0.75f;
        prefs.edit()
            .remove(PREF_LAYOUT)
            .putFloat(Launcher.PREF_TOUCH_SCALE, touchScale)
            .putFloat(Launcher.PREF_TOUCH_OPACITY, touchOpacity)
            .apply();
        recomputeLayout();
        invalidate();
    }

    private static void shiftRect(RectF r, float dx, float dy, int w, int h) {
        float hw = r.width() * 0.5f, hh = r.height() * 0.5f;
        float cx = Math.max(hw + 4f, Math.min(w - hw - 4f, r.centerX() + dx));
        float cy = Math.max(hh + 4f, Math.min(h - hh - 4f, r.centerY() + dy));
        r.set(cx - hw, cy - hh, cx + hw, cy + hh);
    }

    private void recomputeLayout() {
        int w = viewW, h = viewH;
        if (w <= 0 || h <= 0) return;
        float u = Math.min(w, h) / 12f;
        float sc = touchScale;

        /* PlayStation-style default placement, mirrored around the screen edges. */
        stickR = u * 1.24f * sc;
        stickCx = clamp(u * 4.5f + lStickOffX * w, stickR + 8f, w - stickR - 8f);
        stickCy = clamp(h - u * 5.2f + lStickOffY * h, stickR + 8f, h - stickR - 8f);
        rStickR = u * 1.24f * sc;
        rStickCx = clamp(w - u * 7.65f + rStickOffX * w, rStickR + 8f, w - rStickR - 8f);
        rStickCy = clamp(h - u * 3.0f + rStickOffY * h, rStickR + 8f, h - rStickR - 8f);

        /* Face buttons: cross, circle, square, triangle */
        float cx = w - u * 4.5f, cy = h - u * 5.2f, b = u * 0.74f * sc, d = u * 1.35f * sc;
        btns[0].r.set(cx - b, cy + d - b, cx + b, cy + d + b);
        btns[1].r.set(cx + d - b, cy - b, cx + d + b, cy + b);
        btns[2].r.set(cx - d - b, cy - b, cx - d + b, cy + b);
        btns[3].r.set(cx - b, cy - d - b, cx + b, cy - d + b);

        float sw = u * 1.76f * Math.min(sc, 1.15f), sh = u * 0.92f * Math.min(sc, 1.15f), ty = u * 0.9f;
        btns[6].r.set(u * 2.5f, ty, u * 2.5f + sw, ty + sh);             // L2
        btns[4].r.set(u * 4.75f, ty, u * 4.75f + sw, ty + sh);           // L1
        btns[5].r.set(w - u * 4.75f - sw, ty, w - u * 4.75f, ty + sh);   // R1
        btns[7].r.set(w - u * 2.5f - sw, ty, w - u * 2.5f, ty + sh);     // R2

        float mw = u * 0.85f, mh = u * 0.42f, my = u * 1.35f;
        btns[8].r.set(u * 8.1f - mw, my - mh, u * 8.1f + mw, my + mh);         // Share
        btns[9].r.set(w - u * 8.1f - mw, my - mh, w - u * 8.1f + mw, my + mh); // Options

        float sb = u * 0.50f * sc;
        btns[10].r.set(u * 2f - sb, h - u * 2f - sb, u * 2f + sb, h - u * 2f + sb);         // L3
        btns[11].r.set(w - u * 2f - sb, h - u * 2f - sb, w - u * 2f + sb, h - u * 2f + sb); // R3

        /* D-Pad */
        float dcx = u * 7.65f, dcy = h - u * 3.0f, db = u * 0.55f * sc, dd = u * 1.2f * sc;
        btns[12].r.set(dcx - db, dcy - dd - db, dcx + db, dcy - dd + db); // Up
        btns[13].r.set(dcx - db, dcy + dd - db, dcx + db, dcy + dd + db); // Down
        btns[14].r.set(dcx - dd - db, dcy - db, dcx - dd + db, dcy + db); // Left
        btns[15].r.set(dcx + dd - db, dcy - db, dcx + dd + db, dcy + db); // Right

        for (Btn btn : btns) {
            if (btn.offX != 0f || btn.offY != 0f) {
                shiftRect(btn.r, btn.offX * w, btn.offY * h, w, h);
            }
        }

        /* Bottom-center controls: [⚙] [Pad] */
        gearBtn.set(w / 2f - u * 1.3f, h - u * 1.5f, w / 2f - u * 0.3f, h - u * 0.6f);
        toggle.set(w / 2f + u * 0.3f, h - u * 1.5f, w / 2f + u * 1.9f, h - u * 0.6f);
        editDoneBtn.set(w / 2f - u, u * 2.3f, w / 2f + u, u * 3.2f);

        /* Quick Settings Drawer panel (right side, translucent dark card) */
        float dw = Math.min(w * 0.44f, u * 8.2f);
        float dh = h - u * 1.6f;
        float dl = w - dw - u * 0.4f;
        float dt = u * 0.8f;
        drawerRect.set(dl, dt, dl + dw, dt + dh);
        drawerClose.set(drawerRect.right - u * 1.1f, drawerRect.top + u * 0.2f,
                        drawerRect.right - u * 0.25f, drawerRect.top + u * 0.95f);
        float headerH = u * 1.15f;
        float pad = u * 0.16f;
        float rowH = (dh - headerH - pad * (drawerRows.length + 1)) / drawerRows.length;
        for (int i = 0; i < drawerRows.length; i++) {
            float ry0 = dt + headerH + pad + i * (rowH + pad);
            drawerRows[i].set(dl + u * 0.35f, ry0, dl + dw - u * 0.35f, ry0 + rowH);
        }

        text.setTextSize(u * 0.38f * Math.min(sc, 1.15f));
        smallText.setTextSize(u * 0.35f);
        leftText.setTextSize(u * 0.35f);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        viewW = w;
        viewH = h;
        recomputeLayout();
    }

    private int alpha(int base) {
        return Math.max(12, Math.min(255, Math.round(base * touchOpacity)));
    }

    private String rumbleLabel() {
        if (rumbleMode == 1) return "Gamepad";
        if (rumbleMode == 2) return "Phone";
        if (rumbleMode == 0) return "Off";
        return "Pad + Phone";
    }

    @Override protected void onDraw(Canvas cv) {
        if (showFpsOverlay) drawHud(cv);

        /* [⚙] [Pad] */
        fill.setColor(drawerOpen ? Color.argb(190, 218, 56, 58) : Color.argb(105, 0, 0, 0));
        stroke.setColor(Color.argb(180, 255, 255, 255));
        cv.drawRoundRect(gearBtn, 12, 12, fill);
        cv.drawRoundRect(gearBtn, 12, 12, stroke);
        smallText.setColor(Color.argb(235, 255, 255, 255));
        cv.drawText("⚙", gearBtn.centerX(), gearBtn.centerY() + smallText.getTextSize() / 3f, smallText);

        fill.setColor(Color.argb(105, 0, 0, 0));
        cv.drawRoundRect(toggle, 12, 12, fill);
        cv.drawRoundRect(toggle, 12, 12, stroke);
        cv.drawText(shown ? "Pad ✕" : "Pad", toggle.centerX(), toggle.centerY() + smallText.getTextSize() / 3f, smallText);

        if (shown || editMode) {
            stroke.setColor(editMode ? Color.argb(230, 255, 196, 64) : Color.argb(alpha(150), 255, 255, 255));
            text.setColor(Color.argb(alpha(245), 255, 255, 255));
            drawStick(cv, stickCx, stickCy, stickR, lx, ly);
            drawStick(cv, rStickCx, rStickCy, rStickR, rx, ry);
            for (int i = 0; i < btns.length; i++) {
                Btn b = btns[i];
                boolean down = !editMode && (held & b.bits) != 0;
                boolean dragging = editMode && dragTarget == i;
                fill.setColor(dragging ? Color.argb(190, 255, 165, 32)
                        : down ? Color.argb(alpha(200), 120, 120, 132)
                        : Color.argb(alpha(165), 16, 16, 20));
                if (b.round) { cv.drawOval(b.r, fill); cv.drawOval(b.r, stroke); }
                else {
                    float corner = b.r.height() * 0.22f;
                    cv.drawRoundRect(b.r, corner, corner, fill);
                    cv.drawRoundRect(b.r, corner, corner, stroke);
                }
                if (i < 4) drawFaceSymbol(cv, i, b.r);
                else if (i >= 12) drawArrow(cv, i - 12, b.r);
                else {
                    /* SHARE and OPTIONS are long words on small pills. */
                    float size = text.getTextSize();
                    if (i == 8 || i == 9) text.setTextSize(size * 0.75f);
                    cv.drawText(xbox ? xboxLabel(b.label) : b.label, b.r.centerX(), b.r.centerY() + text.getTextSize() / 3f, text);
                    text.setTextSize(size);
                }
            }
        }

        if (editMode) {
            float u = Math.min(viewW, viewH) / 12f;
            RectF banner = new RectF(viewW / 2f - u * 4.5f, u * 3.4f, viewW / 2f + u * 4.5f, u * 4.1f);
            fill.setColor(Color.argb(200, 28, 22, 14));
            stroke.setColor(Color.argb(235, 255, 196, 64));
            cv.drawRoundRect(banner, 14, 14, fill);
            cv.drawRoundRect(banner, 14, 14, stroke);
            smallText.setColor(Color.argb(245, 255, 214, 102));
            cv.drawText("EDIT LAYOUT — Drag any stick or button", banner.centerX(), banner.centerY() + smallText.getTextSize() / 3f, smallText);

            fill.setColor(Color.argb(220, 48, 168, 84));
            stroke.setColor(Color.argb(240, 255, 255, 255));
            cv.drawRoundRect(editDoneBtn, 12, 12, fill);
            cv.drawRoundRect(editDoneBtn, 12, 12, stroke);
            smallText.setColor(Color.WHITE);
            cv.drawText("Done", editDoneBtn.centerX(), editDoneBtn.centerY() + smallText.getTextSize() / 3f, smallText);
        }

        if (drawerOpen) {
            drawQuickDrawer(cv);
        }
    }

    private void drawQuickDrawer(Canvas cv) {
        fill.setColor(Color.argb(225, 18, 16, 20));
        stroke.setColor(Color.argb(210, 218, 56, 58));
        cv.drawRoundRect(drawerRect, 20, 20, fill);
        cv.drawRoundRect(drawerRect, 20, 20, stroke);

        String dxvk = "";
        try { dxvk = Re2Activity.nativeGetDxvkName(); } catch (Throwable ignored) { }
        float u = Math.min(viewW, viewH) / 12f;
        leftText.setColor(Color.rgb(236, 92, 94));
        cv.drawText("Quick Settings  ·  DXVK " + dxvk, drawerRect.left + u * 0.4f, drawerRect.top + u * 0.72f, leftText);

        fill.setColor(Color.argb(150, 60, 54, 58));
        stroke.setColor(Color.argb(170, 255, 255, 255));
        cv.drawRoundRect(drawerClose, 10, 10, fill);
        cv.drawRoundRect(drawerClose, 10, 10, stroke);
        smallText.setColor(Color.WHITE);
        cv.drawText("✕", drawerClose.centerX(), drawerClose.centerY() + smallText.getTextSize() / 3f, smallText);

        Context c = getContext();
        String[] labels = {
            c.getString(editMode ? R.string.pad_editing : R.string.pad_edit_layout),
            c.getString(R.string.pad_reset_layout),
            c.getString(R.string.pad_opacity, Math.round(touchOpacity * 100f)),
            c.getString(R.string.pad_scale, String.format(Locale.US, "%.2f×", touchScale)),
            c.getString(R.string.pad_sens, String.format(Locale.US, "%.2f×", mouseSens)),
            c.getString(R.string.pad_rumble, rumbleLabel()),
            c.getString(showFpsOverlay ? R.string.pad_monitor_on : R.string.pad_monitor_off),
            c.getString(R.string.pad_mods),
            c.getString(R.string.pad_exit),
        };
        for (int i = 0; i < drawerRows.length; i++) {
            RectF rr = drawerRows[i];
            fill.setColor(i == 0 && editMode ? Color.argb(190, 196, 132, 24) : Color.argb(155, 42, 38, 44));
            stroke.setColor(Color.argb(110, 255, 255, 255));
            cv.drawRoundRect(rr, 12, 12, fill);
            cv.drawRoundRect(rr, 12, 12, stroke);
            leftText.setColor(Color.rgb(242, 238, 234));
            cv.drawText(labels[i], rr.left + u * 0.35f, rr.centerY() + leftText.getTextSize() / 3f, leftText);
        }
    }

    private float nextStep(float cur, float[] steps) {
        int best = 0;
        float bestD = 999f;
        for (int i = 0; i < steps.length; i++) {
            float d = Math.abs(cur - steps[i]);
            if (d < bestD) { bestD = d; best = i; }
        }
        return steps[(best + 1) % steps.length];
    }

    private void handleDrawerTap(float x, float y) {
        if (!drawerRect.contains(x, y) || drawerClose.contains(x, y)) {
            drawerOpen = false;
            if (gameSurface != null) gameSurface.requestFocus();
            invalidate();
            return;
        }
        for (int i = 0; i < drawerRows.length; i++) {
            if (!drawerRows[i].contains(x, y)) continue;
            switch (i) {
            case 0: /* Edit Layout */
                editMode = !editMode;
                if (editMode) { shown = true; drawerOpen = false; release(); }
                break;
            case 1: /* Reset Layout */
                resetLayout();
                break;
            case 2: /* Opacity */
                touchOpacity = nextStep(touchOpacity, OPACITIES);
                prefs.edit().putFloat(Launcher.PREF_TOUCH_OPACITY, touchOpacity).apply();
                break;
            case 3: /* Scale */
                touchScale = nextStep(touchScale, SCALES);
                prefs.edit().putFloat(Launcher.PREF_TOUCH_SCALE, touchScale).apply();
                recomputeLayout();
                break;
            case 4: /* Mouse / Look Sensitivity */
                mouseSens = nextStep(mouseSens, SENS_STEPS);
                prefs.edit().putFloat(Launcher.PREF_MOUSE_SENS, mouseSens).apply();
                try { Re2Activity.nativeSetMouseSens(mouseSens); } catch (Throwable ignored) { }
                break;
            case 5: /* Rumble Mode */
                rumbleMode = (rumbleMode == 3) ? 1 : (rumbleMode == 1) ? 2 : (rumbleMode == 2) ? 0 : 3;
                prefs.edit().putInt(Launcher.PREF_RUMBLE, rumbleMode).apply();
                try { Re2Activity.nativeSetRumbleMode(rumbleMode); } catch (Throwable ignored) { }
                break;
            case 6: /* FPS Overlay */
                showFpsOverlay = !showFpsOverlay;
                prefs.edit().putBoolean(Launcher.PREF_FPS_HUD, showFpsOverlay).apply();
                restartTicker();
                break;
            case 7: /* Mods */
                drawerOpen = false;
                confirmExit(true);
                break;
            case 8: /* Back to the launcher */
                drawerOpen = false;
                confirmExit(false);
                break;
            }
            invalidate();
            return;
        }
    }

    private int hit(float x, float y) {
        if (gearBtn.contains(x, y)) return -5;
        if (toggle.contains(x, y)) return -3;
        if (!shown && !editMode) return -2;
        float dx = x - stickCx, dy = y - stickCy;
        if (dx * dx + dy * dy < stickR * stickR * (editMode ? 1.25f : 1.9f)) return -1;
        float rdx = x - rStickCx, rdy = y - rStickCy;
        if (rdx * rdx + rdy * rdy < rStickR * rStickR * (editMode ? 1.25f : 1.9f)) return -4;
        for (int i = 0; i < btns.length; i++) {
            RectF r = new RectF(btns[i].r);
            r.inset(-r.width() * 0.14f, -r.height() * 0.14f);
            if (r.contains(x, y)) return i;
        }
        return -2;
    }

    private static boolean isMouseEvent(MotionEvent e) {
        int src = e.getSource();
        if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
            return false;
        if ((src & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
                || (src & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE)
            return true;
        return e.getPointerCount() > 0 && e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE;
    }

    private void syncMouseButtons(int cur) {
        int diff = cur ^ lastMouseBtns;
        if (diff == 0) return;
        lastMouseBtns = cur;
        if ((diff & MotionEvent.BUTTON_PRIMARY) != 0)
            Re2Activity.nativeMouseButton(1, (cur & MotionEvent.BUTTON_PRIMARY) != 0);
        if ((diff & MotionEvent.BUTTON_SECONDARY) != 0)
            Re2Activity.nativeMouseButton(2, (cur & MotionEvent.BUTTON_SECONDARY) != 0);
        if ((diff & MotionEvent.BUTTON_TERTIARY) != 0)
            Re2Activity.nativeMouseButton(3, (cur & MotionEvent.BUTTON_TERTIARY) != 0);
        if ((diff & MotionEvent.BUTTON_BACK) != 0)
            Re2Activity.nativeMouseButton(4, (cur & MotionEvent.BUTTON_BACK) != 0);
        if ((diff & MotionEvent.BUTTON_FORWARD) != 0)
            Re2Activity.nativeMouseButton(5, (cur & MotionEvent.BUTTON_FORWARD) != 0);
    }

    public boolean handleCapturedPointerEvent(MotionEvent e) {
        int a = e.getActionMasked();
        switch (a) {
        case MotionEvent.ACTION_MOVE:
        case MotionEvent.ACTION_HOVER_MOVE: {
            float dx = e.getX(), dy = e.getY();
            if (dx != 0f || dy != 0f) Re2Activity.nativeMouseMove(dx, dy, true);
            syncMouseButtons(e.getButtonState());
            return true;
        }
        case MotionEvent.ACTION_BUTTON_PRESS:
        case MotionEvent.ACTION_BUTTON_RELEASE:
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_UP: {
            syncMouseButtons(e.getButtonState());
            return true;
        }
        case MotionEvent.ACTION_SCROLL: {
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (v != 0f) Re2Activity.nativeMouseWheel(Math.round(v * 120f));
            return true;
        }
        default:
            syncMouseButtons(e.getButtonState());
            return true;
        }
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (isMouseEvent(e)) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_HOVER_MOVE) {
                float nx, ny;
                if (gameSurface != null && gameSurface.getWidth() > 0 && gameSurface.getHeight() > 0) {
                    nx = Math.max(0f, Math.min(1f, (e.getX() - gameSurface.getX()) / gameSurface.getWidth()));
                    ny = Math.max(0f, Math.min(1f, (e.getY() - gameSurface.getY()) / gameSurface.getHeight()));
                } else {
                    nx = e.getX() / Math.max(1, getWidth());
                    ny = e.getY() / Math.max(1, getHeight());
                }
                Re2Activity.nativeMouseMove(nx, ny, false);
                return true;
            }
            if (a == MotionEvent.ACTION_SCROLL) {
                float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (v != 0f) Re2Activity.nativeMouseWheel(Math.round(v * 120f));
                return true;
            }
            if (a == MotionEvent.ACTION_BUTTON_PRESS || a == MotionEvent.ACTION_BUTTON_RELEASE) {
                if (a == MotionEvent.ACTION_BUTTON_PRESS) ensureMouseCapture();
                syncMouseButtons(e.getButtonState());
                return true;
            }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (isMouseEvent(e)) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (gearBtn.contains(e.getX(), e.getY())) {
                    drawerOpen = !drawerOpen;
                                        invalidate();
                    return true;
                }
                if (drawerOpen) { handleDrawerTap(e.getX(), e.getY()); return true; }
                if (toggle.contains(e.getX(), e.getY())) {
                    shown = !shown; release(); invalidate(); return true;
                }
                ensureMouseCapture();
            }
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_BUTTON_PRESS || a == MotionEvent.ACTION_BUTTON_RELEASE) {
                int bs = e.getButtonState();
                if (a == MotionEvent.ACTION_DOWN && bs == 0) bs = MotionEvent.BUTTON_PRIMARY;
                syncMouseButtons(bs);
            } else if (a == MotionEvent.ACTION_MOVE) {
                float nx = e.getX() / Math.max(1, getWidth());
                float ny = e.getY() / Math.max(1, getHeight());
                Re2Activity.nativeMouseMove(nx, ny, false);
                syncMouseButtons(e.getButtonState());
            } else if (a == MotionEvent.ACTION_CANCEL) {
                syncMouseButtons(0);
            }
            return true;
        }

        int a = e.getActionMasked(), idx = e.getActionIndex(), id = e.getPointerId(idx);

        /* Quick Settings Drawer intercepts touches cleanly */
        if (drawerOpen) {
            if (a == MotionEvent.ACTION_DOWN) {
                if (gearBtn.contains(e.getX(idx), e.getY(idx))) {
                    drawerOpen = false;
                    if (gameSurface != null) gameSurface.requestFocus();
                    invalidate();
                } else {
                    handleDrawerTap(e.getX(idx), e.getY(idx));
                }
            }
            return true;
        }

        /* Drag-to-reposition Layout Edit Mode */
        if (editMode) {
            float tx = e.getX(idx), ty = e.getY(idx);
            if (a == MotionEvent.ACTION_DOWN) {
                if (editDoneBtn.contains(tx, ty) || toggle.contains(tx, ty)) {
                    editMode = false;
                    dragTarget = -99;
                    saveLayout();
                    if (gameSurface != null) gameSurface.requestFocus();
                    invalidate();
                    return true;
                }
                if (gearBtn.contains(tx, ty)) {
                    drawerOpen = true;
                    dragTarget = -99;
                    saveLayout();
                    invalidate();
                    return true;
                }
                int h = hit(tx, ty);
                if (h == -1 || h == -4 || h >= 0) {
                    dragTarget = h;
                    dragLastX = tx;
                    dragLastY = ty;
                    invalidate();
                }
            } else if (a == MotionEvent.ACTION_MOVE && dragTarget != -99 && viewW > 0 && viewH > 0) {
                float dx = (e.getX() - dragLastX) / viewW;
                float dy = (e.getY() - dragLastY) / viewH;
                dragLastX = e.getX();
                dragLastY = e.getY();
                if (dragTarget == -1) {
                    lStickOffX = Math.max(-0.85f, Math.min(0.85f, lStickOffX + dx));
                    lStickOffY = Math.max(-0.85f, Math.min(0.85f, lStickOffY + dy));
                } else if (dragTarget == -4) {
                    rStickOffX = Math.max(-0.85f, Math.min(0.85f, rStickOffX + dx));
                    rStickOffY = Math.max(-0.85f, Math.min(0.85f, rStickOffY + dy));
                } else if (dragTarget >= 0 && dragTarget < btns.length) {
                    btns[dragTarget].offX = Math.max(-0.85f, Math.min(0.85f, btns[dragTarget].offX + dx));
                    btns[dragTarget].offY = Math.max(-0.85f, Math.min(0.85f, btns[dragTarget].offY + dy));
                }
                recomputeLayout();
                invalidate();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                if (dragTarget != -99) {
                    dragTarget = -99;
                    saveLayout();
                    invalidate();
                }
            }
            return true;
        }

        switch (a) {
        case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN: {
            int h = hit(e.getX(idx), e.getY(idx));
            if (h == -5) {
                drawerOpen = true;
                release();
                invalidate();
                return true;
            }
            if (h == -3) { shown = !shown; release(); invalidate(); return true; }
            owner.put(id, h);
            if (h == -2) { rsX0 = lookX = e.getX(idx); rsY0 = lookY = e.getY(idx); rsT0 = e.getEventTime(); rsMoved = false; }
            if (h >= 0) { held |= btns[h].bits; send(); }
            move(e);
            return true;
        }
        case MotionEvent.ACTION_MOVE:
            move(e);
            return true;
        case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP: case MotionEvent.ACTION_CANCEL: {
            Integer h = owner.get(id);
            owner.remove(id);
            if (a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_UP) owner.clear();
            if (h != null) {
                if (h == -1) { lx = 0; ly = 0; }
                if (h == -4) { rx = 0; ry = 0; }
                if (h == -2) {
                    if (!rsMoved && e.getEventTime() - rsT0 < 300) {
                        float tx = e.getX(idx), ty = e.getY(idx);
                        float nx, ny;
                        if (gameSurface != null && gameSurface.getWidth() > 0 && gameSurface.getHeight() > 0) {
                            nx = Math.max(0f, Math.min(1f, (tx - gameSurface.getX()) / gameSurface.getWidth()));
                            ny = Math.max(0f, Math.min(1f, (ty - gameSurface.getY()) / gameSurface.getHeight()));
                        } else {
                            nx = tx / Math.max(1, getWidth());
                            ny = ty / Math.max(1, getHeight());
                        }
                        Re2Activity.nativeTap(nx, ny);
                    }
                }
                if (h >= 0) held &= ~btns[h].bits;
            }
            if (owner.size() == 0) { held = 0; lx = ly = rx = ry = 0; }
            send();
            return true;
        }
        }
        return true;
    }

    private void move(MotionEvent e) {
        boolean padChanged = false;
        for (int i = 0; i < e.getPointerCount(); i++) {
            Integer h = owner.get(e.getPointerId(i));
            if (h == null) continue;
            float x = e.getX(i), y = e.getY(i);
            if (h == -1) {
                float dx = (x - stickCx) / stickR, dy = (y - stickCy) / stickR, m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != lx || -dy != ly) { lx = dx; ly = -dy; padChanged = true; }
            } else if (h == -4) {
                float dx = (x - rStickCx) / rStickR, dy = (y - rStickCy) / rStickR, m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != rx || -dy != ry) { rx = dx; ry = -dy; padChanged = true; }
            } else if (h == -2) {
                if (Math.hypot(x - rsX0, y - rsY0) > Math.max(stickR * 0.15f, 12f)) rsMoved = true;
                if (rsMoved) Re2Activity.nativeLook((x - lookX) * LOOK_GAIN / getWidth(), (y - lookY) * LOOK_GAIN / getHeight());
                lookX = x; lookY = y;
            }
        }
        if (padChanged) send();
    }

    private void release() { owner.clear(); held = 0; lx = ly = rx = ry = 0; send(); }

    private void send() {
        Re2Activity.nativeSetPad(held & 0xFFFF, (held & LT) != 0 ? 255 : 0, (held & RT) != 0 ? 255 : 0,
                (int) (lx * 32767), (int) (ly * 32767), (int) (rx * 32767), (int) (ry * 32767));
        invalidate();
    }
}
