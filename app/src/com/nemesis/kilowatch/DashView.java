package com.nemesis.kilowatch;

import com.nemesis.kilowatch.core.Level;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.widget.EditText;

import com.nemesis.kilowatch.core.ChargePlan;
import com.nemesis.kilowatch.core.FullCharge;
import com.nemesis.kilowatch.core.TimeOfUse;
import com.nemesis.kilowatch.core.CarPower;
import com.nemesis.kilowatch.core.Changes;
import com.nemesis.kilowatch.core.Qr;
import com.nemesis.kilowatch.core.Decoder;
import com.nemesis.kilowatch.core.Sessions;
import com.nemesis.kilowatch.core.PackSize;
import com.nemesis.kilowatch.core.Drives;
import com.nemesis.kilowatch.core.Style;
import com.nemesis.kilowatch.core.Power;
import com.nemesis.kilowatch.core.Precondition;
import com.nemesis.kilowatch.core.Racer;
import com.nemesis.kilowatch.core.Trips;
import com.nemesis.kilowatch.core.Snapshot;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

/**
 * The whole app is drawn here at 1920x720 (the head unit's screen) and scaled to the
 * view: a rail on the left (Charging, Plan, History, Remote, Signals) and the page.
 * Only the Plan page's "전송" (after the owner allowed changes) sends anything to the car,
 * through CarWriter.
 */
final class DashView extends View {
    static final int W = 1920, H = 720;
    static final int CYAN = 0xFF5CD3F2, AMBER = 0xFFF5B550, BLUE = 0xFF8FC0DA, GREY = 0xFFB4C0CA, GREEN = 0xFF5FD69C;
    static final int TEXT = 0xFFF4F8FB, DIM = 0xFFD0D9E1, LINE = 0xFF334656;

    volatile String exportMsg;

    /** every colour goes through the theme (core/Skin); gradients take theirs through sk() */
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG) {   // dithered: dark gradients show bands otherwise
        @Override public void setColor(int color) { super.setColor(plain ? color : inked ? com.nemesis.kilowatch.core.Skin.map(color) : sk(color)); }
        @Override public void setTextSize(float size) { super.setTextSize(grown(size)); }
        @Override public void setShadowLayer(float radius, float dx, float dy, int color) { super.setShadowLayer(radius, dx, dy, sk(color)); }
    };
    /** between ccNC's bars the plain pages come out smaller: their small text is drawn larger, so it's 24 px on the screen there too */
    private float least;            // the smallest size on this page, as drawn (0: any)
    private float grown(float size) { return size >= least + 8 ? size : Math.max(size, least + (size - 24) * (size > 26 ? 0.65f : 0.2f)); }
    private static int sk(int color) { return com.nemesis.kilowatch.core.Skin.fill(color); }
    private boolean inked, plain;   // the colour being set is text's, or has text on it; or isn't the theme's at all (a QR code)

    /** the ccNC look: its font in the owner's choice, and the bars it comes with */
    private final CcncBar bar = new CcncBar(this);
    CcncBar.Nav nav;                // what the bars can do outside Kilowatch; null in the preview
    private boolean framed;         // this frame is drawn between ccNC's bars, on its background
    private boolean roomy;          // and this page has a layout of its own there , in the screen's own pixels
    private float dimNow = -1;      // how much the wallpaper is dimmed: less behind the roomy pages, eased from one to the other
    private Shader wash, glowA, glowB, shade;
    private int washW, washH;
    /** what the bar's back does here: the open sheet's or page's own way back (null: to the Charging page, then out) */
    private Runnable wayBack;
    Runnable lookChanged;           // MainActivity: full screen or not
    private boolean inSheet;

    Typeface plain() { return regular; }
    Typeface strong() { return medium; }
    float squeeze() { return squeeze; }
    boolean clock24() { return android.text.format.DateFormat.is24HourFormat(getContext()); }
    boolean bluetooth() {
        try { return android.provider.Settings.Global.getInt(getContext().getContentResolver(), "bluetooth_on", 0) != 0; } catch (Throwable t) { return false; }
    }

    /** a tap target of the bars, in the view's own pixels */
    void barHit(float l, float t, float rr, float b, Runnable run) {
        hits.add(new Hit(new RectF((l - ox) / scale, (t - oy) / scale, (rr - ox) / scale, (b - oy) / scale), run));
    }

    /** a tab's icon in the bottom row */
    void tab(Canvas to, int which, float x, float y, float k, boolean on) {
        Canvas was = c;
        c = to;
        c.save(); c.translate(x, y); c.scale(k, k);
        solid(which, on ? TEXT : com.nemesis.kilowatch.core.Skin.light() ? tint(TEXT, 0x99) : tint(TEXT, 0x80));
        c.restore();
        c = was;
    }

    /** the way back from here, as the bar's back (and the car's own Back) does; false: nothing left to close */
    boolean back() {
        Runnable r = wayBack;
        if (race != null) race = null;
        else if (r != null) r.run();
        else if (page != 0) go(0);
        else return false;
        invalidate();
        return true;
    }

    /** another look (CcncLook): the kept gradients are made again in its colours */
    void look() { CcncLook.show(getContext()); restyle(); }

    void restyle() {
        CcncLook.Theme t = CcncLook.now;
        boolean own = t == null || t.regular == null;
        light = own ? LIGHT : t.numeric; regular = own ? REGULAR : t.regular; medium = own ? MEDIUM : t.semibold;
        squeeze = 1;
        if (!own) {
            Paint m = new Paint(Paint.ANTI_ALIAS_FLAG);
            String[] say = { "Charging status 6.6 kW, Last 10 minutes, Usual departure 7:40 AM 0123456789", "charges at plug-in" };
            Typeface[] a = { REGULAR, MEDIUM, LIGHT }, b = { regular, medium, light };
            m.setTextSize(100);
            for (int i = 0; i < 3; i++) for (String s : say) {
                m.setTypeface(a[i]); float was = m.measureText(s);
                m.setTypeface(b[i]); squeeze = Math.min(squeeze, was / m.measureText(s));
            }
            squeeze = Math.max(0.75f, squeeze * 0.98f);
        }
        p.setTextScaleX(squeeze);
        wash = null;
        bg = glow = platform = railShader = chargeShade = null;
        cardShaders.clear(); sheetShaders.clear();
        shownKey = Integer.MIN_VALUE; transAt = 0;   // no slide between two looks
        invalidate();
    }

    private static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL), REGULAR = Typeface.create("sans-serif", Typeface.NORMAL),
        MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private Typeface light = LIGHT, regular = REGULAR, medium = MEDIUM;
    /** ccNC's font is wider than the one the pages are laid out for: drawn this much narrower, so nothing runs out of its place */
    private float squeeze = 1;
    private final RectF r = new RectF();
    private final Path path = new Path();
    private float scale = 1, ox, oy;
    // The view is wider than 1920x720 once the car's top bar takes its share of the height: the
    // drawing is scaled to the height and lw is the view's width at that scale. The pages use
    // the extra width E (their right-hand cards reach further, right-aligned items move with
    // them); the rail keeps its size. hx: how far the tap targets being added are shifted (shift).
    private float lw = W, E, hx;

    /** draws what follows x further right (undone with c.restore() and unshift) */
    private void shift(float x) { c.save(); c.translate(x, 0); hx += x; }
    private void unshift(float x) { c.restore(); hx -= x; }

    /**
     * Charging, Energy, Plan and Settings are laid out once, for the space between ccNC's bars (44 to 1876 + E across, 62 to 622 down). In
     * Kilowatch's own look they lie beside its rail, dy lower, with DEEP more room below.
     */
    private void lay(float dy) {
        layY = roomy ? 0 : dy; layX = roomy ? 0 : 104;
        if (roomy) return;
        c.save(); c.translate(layX, layY); hx += layX; hy += layY; E -= 112;
    }

    private void unlay() {
        if (roomy) return;
        c.restore(); hx -= layX; hy -= layY; E += 112;
    }

    private static final float DEEP = 86;
    private float layX, layY, hy;

    /** a height laid out for the space between ccNC's bars, spread over the taller page beside the rail */
    private float at(float y) { return roomy ? y : 62 + (y - 62) * 1.13f; }

    /** the same for what hangs on the page's lower edge */
    private float low(float y) { return roomy ? y : y + DEEP - 22; }

    DashView(Context c) {
        super(c);
        useHardware(c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("hwDraw", true));
        pixelMode = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("pixelMode", false);
        restyle();
    }

    /**
     * Hardware drawing (the GPU) by default, for smooth transitions and animations; software
     * drawing as a fallback (Settings > Diagnostics) if a unit draws something wrong. 4.4's
     * hardware renderer ignores shadow layers on shapes (text keeps them), so shape glows are
     * drawn as soft halos there instead (glowRect, glowArc).
     */
    void useHardware(boolean on) {
        setLayerType(on ? LAYER_TYPE_NONE : LAYER_TYPE_SOFTWARE, null);
    }

    /** a soft halo around a rounded rectangle, drawn before it: rings fading outwards */
    private void glowRect(RectF box, float radius, float spread, int color) {
        if (!c.isHardwareAccelerated()) { p.setShadowLayer(spread, 0, 0, color); return; }
        int a0 = color >>> 24;
        RectF g = new RectF();
        for (int i = 3; i >= 1; i--) {
            float d = spread * i / 3f;
            g.set(box.left - d, box.top - d, box.right + d, box.bottom + d);
            p.setColor(tint(color, a0 * (4 - i) / 10));
            c.drawRoundRect(g, radius + d, radius + d, p);
        }
    }

    // ---------------------------------------------------------------- drawing helpers

    /*
     * Gradients are made once and kept. Android 4.4's hardware renderer turns a gradient into a
     * texture per shader object, so a new one on every frame made a new texture every frame; on a
     * car (2026-12-21) a frame now and then came out with the background's round glow far too
     * bright, a light patch over the page for a frame or two.
     */
    private Shader bg, glow, platform, railShader;
    private int bgAccent, platformColor;
    private float bgE = -1;
    private final java.util.HashMap<String, Shader> cardShaders = new java.util.HashMap<String, Shader>();

    private void card(float l, float t, float rr, float b) {
        r.set(l, t, rr, b);
        p.setStyle(Paint.Style.FILL);
        if (!inSheet) { flat(l, t, b); return; }   // on a page nothing has a box but what's tapped
        if (framed) { glassy(r); return; }
        String key = (int) l + "," + (int) t + "," + (int) rr + "," + (int) b;
        Shader g = cardShaders.get(key);
        if (g == null) {
            if (cardShaders.size() > 160) cardShaders.clear();
            cardShaders.put(key, g = new LinearGradient(l, t, rr, b, sk(0xEB1C2A37), sk(0xEB0F171F), Shader.TileMode.CLAMP));
        }
        p.setShader(g);
        c.drawRoundRect(r, 18, 18, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(LINE);
        c.drawRoundRect(r, 18, 18, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** a page's panel in ccNC's look: none, as in its own lists, only a thin line between two side by side */
    private void flat(float l, float t, float b) {
        if (l <= 128) return;
        plain = true; p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setColor(com.nemesis.kilowatch.core.Skin.light() ? 0x33203040 : 0x33FFFFFF); plain = false;
        thin(l - 13, t + 12, l - 11, b - 12);
    }

    /** ccNC's card: the wallpaper shows through, darkened enough for the text on it, with a thin light edge */
    private void glassy(RectF o) {
        boolean day = com.nemesis.kilowatch.core.Skin.light();
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setColor(day ? 0xE6172029 : roomy && !inSheet ? 0x8C2A343D : 0xB8172029);
        c.drawRoundRect(o, 24, 24, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f);
        p.setColor(day ? 0x26203040 : 0x24FFFFFF);
        c.drawRoundRect(o, 24, 24, p);
        p.setStyle(Paint.Style.FILL);
    }

    private float text(String s, float x, float y, float size, int color, Typeface tf, Paint.Align a) {
        if (words != null) return word(s, x, y, size, color, tf, a);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(size);
        inked = true; p.setColor(color); inked = false;
        p.setTypeface(tf);
        p.setTextAlign(a);
        c.drawText(s, x, y, p);
        return p.measureText(s);
    }

    private void label(String s, float x, float y) {
        text(s, x, y, 26, DIM, medium, Paint.Align.LEFT);
    }

    private Canvas c;

    // ---------------------------------------------------------------- touch targets, rebuilt every frame

    private static final class Hit {
        final RectF r;
        final Runnable run;
        boolean repeat;   // held down, it goes on (a stepper's - and +)
        Hit(RectF r, Runnable run) { this.r = r; this.run = run; }
    }

    private final List<Hit> hits = new ArrayList<Hit>();

    private void hit(float l, float t, float rr, float b, Runnable run) {
        hits.add(new Hit(new RectF(l + hx, t + hy, rr + hx, b + hy), run));
        if (rr - l > 1500) cover(l, t, rr, b);   // a sheet's shade
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (race != null && !(pixelMode && parkedNow())) race = null;   // out of Park: over, and the plain screen
        if (pixels()) drawPixels(canvas); else drawAll(canvas);
    }

    // ---------------------------------------------------------------- something for whoever keeps tapping the bolt

    /** the size of a block, in the view's own pixels */
    private static final int BLOCK = 5;
    boolean pixelMode;              // package-visible for the preview
    private int boltTaps;
    private long boltAt;
    private Bitmap small;
    private Typeface pixelFont;
    private final Paint blocks = new Paint();
    private final Matrix at = new Matrix();
    private final float[] pt = new float[4];
    private List<Word> words;       // while the small picture is drawn: the text for on top of it

    private static final class Word {
        String s; float x, y, size, width; int color; Paint.Align a;
    }

    /** in Park, or with the car off: while driving the screen is the plain one */
    private static boolean still() {
        Snapshot s = Monitor.latest;
        return s == null || s.park || !s.carOn;
    }

    private boolean pixels() { return pixelMode && still(); }

    void boltTapped() {
        long t = SystemClock.uptimeMillis();
        boltTaps = t - boltAt < 1200 ? boltTaps + 1 : 1;
        boltAt = t;
        if (boltTaps < 7 || !still()) return;
        boltTaps = 0;
        pixelMode = !pixelMode;
        prefs().edit().putBoolean("pixelMode", pixelMode).apply();
        if (pixelMode) {
            List<String> l = new ArrayList<String>();
            l.add("자동차를 눌러 경주하세요. 일곱 번 더 누르면 돌아갑니다.");
            show("Insert coin", l, 5000);
        }
    }

    /** everything but the text drawn small and blown up into blocks, then the text over it in a pixel font */
    private void drawPixels(Canvas canvas) {
        int w = (getWidth() + BLOCK - 1) / BLOCK, h = (getHeight() + BLOCK - 1) / BLOCK;
        if (small == null || small.getWidth() != w || small.getHeight() != h) {
            small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            small.setDensity(Bitmap.DENSITY_NONE);   // never resized to the screen's density
        }
        List<Word> l = words = new ArrayList<Word>();
        qrAt = null;
        p.setAntiAlias(false);
        try {
            Canvas tiny = new Canvas(small);
            tiny.scale(1f / BLOCK, 1f / BLOCK);
            drawAll(tiny);
        } finally { words = null; p.setAntiAlias(true); }
        canvas.save();
        canvas.scale(BLOCK, BLOCK);   // scaled this way 4.4's GPU keeps the edges hard; a scaled destination it smooths
        blocks.setFilterBitmap(false);
        canvas.drawBitmap(small, 0, 0, blocks);
        canvas.restore();
        if (pixelFont == null) {
            try { pixelFont = Typeface.createFromAsset(getContext().getAssets(), "vt323.ttf"); } catch (RuntimeException e) { pixelFont = medium; }
        }
        p.setShader(null); p.setStyle(Paint.Style.FILL); p.setTypeface(pixelFont);
        for (Word o : l) {
            float z = o.size * 1.3f;   // a small font for its size: this makes its capitals as tall as the plain one's
            p.setTextSize(z);
            // never wider than the layout was made for; in steps, as each letter's width is rounded to whole pixels
            for (int i = 0; i < 20 && p.measureText(o.s) > o.width * 1.02f; i++) p.setTextSize(z *= 0.97f);
            p.setColor(o.color); p.setTextAlign(o.a);
            canvas.drawText(o.s, o.x, o.y, p);
        }
        if (qrAt != null) qrCode(canvas, qrAt[0], qrAt[1], qrAt[2]);
    }

    /** icons drawn by hand, a character a block: the bolt, the five of the rail (by page number), the Energy page's four, up and down */
    private static final String[][] SPRITE = {
        { "....##", "...##.", "..##..", ".#####", "...##.", "..##..", ".##...", "##...." },
        { "###.###", "#.#.#.#", "###.###", ".......", "###.###", "#.#.#.#", "###.###" },
        { "..###..", ".#...#.", "#..#..#", "#..##.#", "#.....#", ".#...#.", "..###.." },
        { ".....##", ".....##", "..##.##", "..##.##", "....###", "##.####", "##.####", "#######" },
        { "..#.#..", ".#####.", "###.###", ".#...#.", "###.###", ".#####.", "..#.#.." },
        { "....###", "...#...", "..#....", "#######", "..#....", "...#...", "....###" },
        { "..####..", ".#.##.#.", "#..##..#", "########", "########", "#..##..#", ".#.##.#.", "..####.." },
        { "..#..#..", "#..##..#", ".#.##.#.", "..####..", "..####..", ".#.##.#.", "#..##..#", "..#..#.." },
        { ".#.#.#.", "#######", ".#...#.", "##.#.##", ".#...#.", "#######", ".#.#.#." },
        { ".######.", "##....##", "#.#.#..#", "#.#.#..#", "#.#.#..#", "##....##", ".######." },
        { "..#..", ".###.", "#####" },
        { "#####", ".###.", "..#.." },
    };

    /** one of them centred at x, y, on the blocks' own grid */
    private void sprite(int i, float x, float y, int color) {
        String[] q = SPRITE[i];
        float b = BLOCK / scale;
        c.getMatrix(at);
        pt[0] = x; pt[1] = y; pt[2] = pt[3] = 0;
        at.mapPoints(pt);
        float l = x + (Math.round(pt[0] - q[0].length() / 2f) - pt[0]) * b, t = y + (Math.round(pt[1] - q.length / 2f) - pt[1]) * b;
        p.setStyle(Paint.Style.FILL); p.setColor(color);
        for (int a = 0; a < q.length; a++) for (int k = 0; k < q[a].length(); k++)
            if (q[a].charAt(k) == '#') c.drawRect(l + k * b, t + a * b, l + (k + 1) * b, t + (a + 1) * b, p);
    }

    // ---------------------------------------------------------------- the pixel car, tapped: a race (core/Racer)

    Racer race;                     // null: none (package-visible for the preview)
    private long raceAt, raceOver;
    private boolean raceBest;
    private static final float ROAD = 190, LANE_H = 112;   // four lanes, 190 to 638

    /** as still(), and only on a reading of the last seconds: nothing here while the car may be moving */
    private static boolean parkedNow() {
        Snapshot s = Monitor.latest;
        return s != null && still() && Math.abs(System.currentTimeMillis() - s.time) < 10000;
    }

    private void newRace() {
        if (!parkedNow()) return;
        Sessions.Session cur = Monitor.sessions == null ? null : Monitor.sessions.current();
        race = new Racer(cur == null ? 0 : cur.kwh, lw, SystemClock.uptimeMillis());
        raceAt = 0;
        raceBest = false;
        popupTitle = null;
    }

    private String raced(float metres) {
        Snapshot s = Monitor.latest;
        boolean mi = s != null && s.miles;
        return String.format(java.util.Locale.US, mi ? "%.2f mi" : "%.2f km", metres / (mi ? 1609.344f : 1000));
    }

    private static int laneAt(float y) { return (int) Math.floor((y - ROAD) / LANE_H); }

    // the car from above, front to the right: its upper half, mirrored for the lower one. 0 body, 1 glass, 2 roof, 3 lamps, 4 tail lamps, 5 its shade
    private static final String[] RACER = {
        "..........................00............",
        "....55555555555555555555555055555.......",
        "..500000000000000000000000000000000055..",
        ".4000000000000000000000000000000000003..",
        ".40001111111111111111111110000000000003.",
        "500011022222222222222201111100000000003.",
        "5001110222222222222222011111000000000000",
        "5001110222222222222222011111000000000000",
        "5001110222222222222222011111000000000000",
    };
    private static final String[] ELECTRON = { "....00", "...00.", "..00..", ".00000", "...00.", "..00..", ".00...", "00...." };
    private static final String[] CONE = { "....00....", "....00....", "...0000...", "...1111...", "..111111..", "..000000..", ".00000000.", ".11111111.", "0000000000", "0000000000" };
    private static final String[] SHOP = {   // a charger beside the road
        ".000000.", "0000000011..", "0222222001.1", "0222222001.1", "0000000001.1", "0003300001.1", "0033000001.1", "0003300001.1", "0030000001.1", "00000000011.", "00000000....", "00000000....",
    };

    /** a picture in blocks with its middle at x, y; a digit is one of the colours; mirrored: its rows again below, last first */
    private void art(String[] q, float x, float y, boolean mirrored, int... colors) {
        float b = BLOCK / scale;
        int rows = mirrored ? q.length * 2 - 1 : q.length;
        float l = Math.round(x / b - q[q.length - 1].length() / 2f) * b, t = Math.round(y / b - rows / 2f) * b;
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        for (int a = 0; a < rows; a++) {
            String o = q[a < q.length ? a : rows - 1 - a];
            for (int k = 0; k < o.length();) {
                char ch = o.charAt(k);
                int from = k;
                while (k < o.length() && o.charAt(k) == ch) k++;
                if (ch == '.') continue;
                p.setColor(colors[ch - '0']);
                c.drawRect(l + from * b, t + a * b, l + k * b, t + (a + 1) * b, p);
            }
        }
    }

    private void block(float l, float t, float rr, float b, int color) {
        p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(color);
        c.drawRect(l, t, rr, b, p);
    }

    private void race() {
        final Racer g = race;
        long now = SystemClock.uptimeMillis();
        if (g.phase == Racer.RUN) g.step(raceAt == 0 ? 0 : (now - raceAt) / 1000f);
        raceAt = now;
        if (g.phase == Racer.OVER && raceOver == 0) {
            raceOver = now;
            raceBest = g.metres > prefs().getFloat("racerBest", 0);
            if (raceBest) prefs().edit().putFloat("racerBest", g.metres).apply();
        }
        if (g.phase != Racer.OVER) raceOver = 0;
        float gone = g.metres * 20, end = ROAD + Racer.LANES * LANE_H;

        // the sky, two rows of houses going by at their own speed, the verge
        block(0, 0, lw, ROAD, 0xFF0B1430);
        for (int i = 0; i < 40; i++) block((i * 1231 % 1990) * lw / 1990, 10 + i * i * 37 % 90, (i * 1231 % 1990) * lw / 1990 + 5, 15 + i * i * 37 % 90, i % 3 == 0 ? 0xFFB4C0CA : 0xFF4A5A78);
        for (int deep = 1; deep >= 0; deep--) {
            float off = gone * (deep == 1 ? 0.05f : 0.12f), wide = deep == 1 ? 130 : 170;
            for (int i = (int) (off / wide); i * wide - off < lw; i++) {
                int z = (i * 7919 + deep * 31) & 0x7fff;
                float x = i * wide - off, tall = (deep == 1 ? 70 : 35) + z % 5 * 10;
                block(x, ROAD - 20 - tall, x + wide - 25, ROAD - 20, deep == 1 ? 0xFF16224A : 0xFF1F2E5E);
                if (deep == 0) for (int w = 0; w < 6; w++) if ((z >> w & 1) == 1) block(x + 20 + w % 3 * 40, ROAD - 45 - w / 3 * 20, x + 35 + w % 3 * 40, ROAD - 35 - w / 3 * 20, 0xFFF5B550);
            }
        }
        block(0, ROAD - 20, lw, ROAD, 0xFF1B5E4A);
        block(0, end, lw, H, 0xFF1B5E4A);
        for (int i = (int) (gone / 90); i * 90 - gone < lw; i++) {
            block(i * 90 - gone, ROAD - 5, i * 90 - gone + 45, ROAD, 0xFFF4F8FB);
            block(i * 90 - gone, end, i * 90 - gone + 45, end + 5, 0xFFF4F8FB);
            block(i * 90 - gone + i * 37 % 60, end + 25 + i * 29 % 40, i * 90 - gone + i * 37 % 60 + 15, end + 30 + i * 29 % 40, 0xFF2F8A6A);
        }
        block(0, ROAD, lw, end, 0xFF242B38);
        for (int l = 1; l < Racer.LANES; l++)
            for (int i = (int) (gone / 160); i * 160 - gone < lw; i++)
                block(i * 160 - gone, ROAD + l * LANE_H - 5, i * 160 - gone + 80, ROAD + l * LANE_H, 0xFF6B7788);
        for (int i = (int) (gone / 2600); i * 2600 - gone < lw + 100; i++)
            if (i > 0) art(SHOP, i * 2600 - gone, end + 45, false, 0xFFD0D9E1, 0xFF5CD3F2, 0xFF123040, 0xFF5FD69C);

        for (Racer.Thing t : g.things) {
            float y = ROAD + (t.lane + 0.5f) * LANE_H;
            if (t.kind == Racer.CONE) { if (!t.hit) art(CONE, t.x, y, false, 0xFFFF7A2F, 0xFFF4F8FB); else art(CONE, t.x, y + 25, false, 0x80FF7A2F, 0x80F4F8FB); }
            else {
                float up = (now / 200 + t.lane) % 2 * 5;
                block(t.x - 25, y - 30 - up, t.x + 25, y + 20 - up, 0x335CD3F2);
                block(t.x - 20, y - 35 - up, t.x + 20, y + 25 - up, 0x335CD3F2);
                art(ELECTRON, t.x, y - 5 - up, false, 0xFF9BF0FF);
            }
        }
        float y = ROAD + (g.lane + 0.5f) * LANE_H, mid = (Racer.BACK + Racer.FRONT) / 2;
        if (g.hurt == 0 || (int) (g.hurt * 10) % 2 == 0) {
            if (g.phase == Racer.RUN) { block(Racer.FRONT + 5, y - 30, Racer.FRONT + 90, y - 20, 0x40F4F8FB); block(Racer.FRONT + 5, y + 20, Racer.FRONT + 90, y + 30, 0x40F4F8FB); }
            art(RACER, mid, y, true, 0xFFB8C4CE, 0xFF101820, 0xFF93A1AD, 0xFFFFFFFF, 0xFFFF4A5A, 0xFF7C8996);
        }

        // battery (its size: what was charged), distance, electrons
        int n = Math.round(g.size / 5), full = (int) Math.ceil(g.battery / 5);
        int color = g.battery < 15 ? 0xFFFF4A5A : g.battery < 30 ? AMBER : CYAN;
        block(35, 25, 35 + n * 20 + 15, 80, 0xFFD0D9E1); block(40, 30, 35 + n * 20 + 10, 75, 0xFF0B1218);
        block(35 + n * 20 + 15, 40, 35 + n * 20 + 25, 65, 0xFFD0D9E1);
        for (int i = 0; i < full && i < n; i++) block(45 + i * 20, 35, 60 + i * 20, 70, color);
        block(560, 15, 1210, 90, 0xC00B1218);
        text(raced(g.metres), 740, 66, 44, TEXT, light, Paint.Align.CENTER);
        art(ELECTRON, 920, 52, false, 0xFF9BF0FF);
        text(String.valueOf(g.electrons), 945, 63, 34, TEXT, light, Paint.Align.LEFT);
        if (prefs().getFloat("racerBest", 0) > 0) text("Best " + raced(prefs().getFloat("racerBest", 0)), 1190, 62, 28, DIM, regular, Paint.Align.RIGHT);
        button("나가기", lw - 220, 18, lw - 36, 88, false, true, new Runnable() { public void run() { race = null; } });

        if (g.phase == Racer.RUN) return;
        boolean over = g.phase == Racer.OVER;
        shift(E / 2);
        r.set(580, 230, 1340, 600);
        cover(580, 230, 1340, 600);
        p.setColor(0xF20F171F); p.setStyle(Paint.Style.FILL); c.drawRoundRect(r, 18, 18, p);
        p.setColor(CYAN); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(5); c.drawRoundRect(r, 18, 18, p); p.setStyle(Paint.Style.FILL);
        text(over ? raceBest ? "최고 기록!" : "전력 부족" : "픽셀 레이싱", 960, 300, 48, TEXT, light, Paint.Align.CENTER);
        String a, b;
        if (over) {
            a = raced(g.metres) + " · " + g.electrons + (g.electrons == 1 ? " electron" : " electrons") + " · " + g.cones + (g.cones == 1 ? " cone" : " cones");
            b = g.size < 100 ? "Charge longer for a bigger battery." : "That was on the biggest battery.";
        } else {
            a = "Tap a lane to steer. Miss the cones, grab the electrons.";
            b = g.size > 50 ? "This charge gives you a " + Math.round(g.size) + "% battery." : "Plug in for a bigger battery.";
        }
        text(a, 960, 366, 28, TEXT, regular, Paint.Align.CENTER);
        text(b, 960, 412, 28, CYAN, regular, Paint.Align.CENTER);
        boolean ready = !over || now - raceOver > 700;   // not on a last tap meant for the road
        button(over ? "다시 경주" : "시작", 760, 470, 1160, 566, true, ready, new Runnable() { public void run() {
            if (g.phase == Racer.OVER) newRace();
            if (race != null) race.start();
        } });
        unshift(E / 2);
    }

    /** a finger on the road steers at once, held or not; true: it was for the car */
    private boolean steer(int act, float x, float y) {
        if (race == null || race.phase != Racer.RUN || act == MotionEvent.ACTION_CANCEL || y < 110) return false;
        if (act != MotionEvent.ACTION_UP) race.steer(laneAt(y));
        return true;
    }

    /** keeps a text for later, where it lands on the screen; its width is the plain font's, so nothing moves */
    private float word(String s, float x, float y, float size, int color, Typeface tf, Paint.Align a) {
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setTextSize(size); p.setColor(color); p.setTypeface(tf); p.setTextAlign(a);
        float w = p.measureText(s);
        c.getMatrix(at);
        pt[0] = x; pt[1] = y; pt[2] = x + 1; pt[3] = y;
        at.mapPoints(pt);
        Word o = new Word();
        float k = (pt[2] - pt[0]) * BLOCK;
        o.s = s; o.x = pt[0] * BLOCK; o.y = pt[1] * BLOCK; o.size = size * k; o.width = w * k; o.color = color; o.a = a;
        words.add(o);
        return w;
    }

    /** something is drawn over the page here: the text under it goes (all of it under a sheet) */
    private void cover(float l, float t, float rr, float b) {
        if (words == null) return;
        r.set(l, t, rr, b);
        c.getMatrix(at);
        pt[0] = l; pt[1] = t; pt[2] = rr; pt[3] = b;
        at.mapPoints(pt);
        for (java.util.Iterator<Word> i = words.iterator(); i.hasNext();) {
            Word o = i.next();
            float left = o.a == Paint.Align.LEFT ? o.x : o.a == Paint.Align.RIGHT ? o.x - o.width : o.x - o.width / 2;
            if (left < pt[2] * BLOCK && left + o.width > pt[0] * BLOCK && o.y > pt[1] * BLOCK && o.y - o.size * 0.7f < pt[3] * BLOCK) i.remove();
        }
    }

    /** from here on drawn in the screen's own pixels (1920x720); the tap targets so far move along */
    private void native720(float k) {
        for (Hit h : hits) h.r.set((h.r.left * scale + ox) / k, (h.r.top * scale + oy) / k, (h.r.right * scale + ox) / k, (h.r.bottom * scale + oy) / k);
        scale = k; ox = oy = 0;
        lw = getWidth() / k; E = Math.max(0, lw - W);
    }

    private void drawAll(Canvas canvas) {
        c = canvas;
        hits.clear();
        // fit the height; a view narrower than 1920x720 (not seen on these units) fits the width
        scale = getHeight() / (float) H;
        if (W * scale > getWidth()) scale = getWidth() / (float) W;
        lw = getWidth() / scale;
        E = Math.max(0, lw - W);
        ox = 0;
        oy = (getHeight() - H * scale) / 2;
        framed = CcncLook.now != null && words == null && race == null;
        pinX = -1;
        roomy = false;
        wayBack = null; inSheet = false;
        if (framed) {   // between ccNC's bars: the pages (128 to 1896 + E, 24 to 696 as drawn) without the rail
            float k = getHeight() / 720f, room = getWidth() - 2 * CcncBar.SIDE * k, high = getHeight() - (CcncBar.TOP + CcncBar.BOTTOM) * k;
            scale = Math.min(high / 672f, room / 1768f);
            E = Math.max(0, room / scale - 1768);
            lw = W + E;
            ox = CcncBar.SIDE * k - 128 * scale;
            oy = CcncBar.TOP * k + (high - 672 * scale) / 2 - 24 * scale;
            // on a narrower screen the plain pages, which shrink to fit
            roomy = getWidth() / k > 1900 && (page == 3 || Monitor.latest != null && (page == 0 || page == 4 || page == 1 && !editing));
            if (roomy) native720(k);
            float want = roomy ? page == 3 ? 0x78 : 0x38 : 0xA8;   // text without a panel under it: more
            dimNow = dimNow < 0 || !animations ? want : Math.abs(want - dimNow) < 2 ? want : dimNow + (want - dimNow) * 0.25f;
            if (dimNow != want) postInvalidateDelayed(16);
            backdrop(canvas, 1);
        } else canvas.drawColor(sk(0xFF080D12));
        canvas.save();
        canvas.translate(ox, oy);
        canvas.scale(scale, scale);

        if (race != null) {
            hx = hy = 0;
            race();
            pressed(SystemClock.uptimeMillis());
            canvas.restore();
            postInvalidateDelayed(race != null && race.phase == Racer.RUN || pressedHit != null ? 16 : 250);
            return;
        }

        Snapshot s = Monitor.latest;
        int accent = roomy ? unthemed(accent(s)) : accent(s);
        // the accent glow only behind the car on the Charging page, over the same dark vignette on every
        // page, so it doesn't show through the other pages' cards
        if (bg == null || bgAccent != accent || bgE != E) {
            bg = new RadialGradient(992 + E / 2, 450, 760 + E / 2, new int[] { sk(0xFF0B1218), sk(0xFF0B1218), sk(0xFF080D12) },
                new float[] { 0, .55f, 1 }, Shader.TileMode.CLAMP);
            glow = new RadialGradient(992 + E / 2, 450, (760 + E / 2) * .55f, sk(tint(accent, 0x30)), sk(tint(accent, 0)), Shader.TileMode.CLAMP);
            bgAccent = accent; bgE = E;
        }
        // a short slide and fade into a new screen (a rail tab, a session, the places editor),
        // and a fade of the right side for another settings section
        long t = SystemClock.uptimeMillis();
        int key = screenKey();
        if (key != shownKey) {
            pressedHit = null;   // the shade belongs to the old screen
            if (shownKey != Integer.MIN_VALUE && animations) {
                boolean sectionOnly = key / 1000 == 3 && shownKey / 1000 == 3;
                transAt = t;
                transLeft = sectionOnly ? 600 : 104;
                transDx = sectionOnly ? 0 : key > shownKey ? 56 : -56;
                glowFrom = shownKey == 0 ? 1 : 0;
            }
            shownKey = key;
        }
        float k = transAt == 0 ? 1 : Math.min(1, (t - transAt) / (float) TRANS_MS);
        float ease = 1 - (1 - k) * (1 - k) * (1 - k);
        boolean moving = k < 1;
        if (!moving) transAt = 0;
        // the glow comes and goes with the screens: gone or there at once, it flashed at every switch
        float glowing = page == 0 ? 1 : 0;
        if (moving) glowing = glowFrom + (glowing - glowFrom) * ease;
        if (!framed) background(0, glowing, 1);
        else if (glowing > 0 && !(roomy && page == 1)) { p.setStyle(Paint.Style.FILL); p.setShader(glow); p.setAlpha(Math.round(255 * glowing)); c.drawRect(0, -200, lw, H + 200, p); p.setShader(null); p.setAlpha(255); }
        hx = hy = 0;
        if (!framed) rail();
        int base = c.save();
        if (moving) {
            if (framed) c.saveLayerAlpha(0, 0, lw, H, Math.round(255 * ease), Canvas.ALL_SAVE_FLAG);   // over a wallpaper the page itself fades in
            else c.clipRect(104, 0, lw, H);   // sliding in from the left, it went over the rail
            c.translate(transDx * (1 - ease), 0);
        }
        least = framed && !roomy ? 24.1f * getHeight() / 720f / scale : 0;
        if (roomy) p.setTextScaleX(1);
        if (page == 3) { lay(-22); settings(s); unlay(); }
        else if (page == 2 && session != null) session(session);
        else if (page == 2 && drive != null) drive(drive);
        else if (page == 2 && trip != null && tripRoute() != null) trip(tripRoute());
        else if (page == 2) history();
        else if (s == null) waiting();
        else if (page == 0) { lay(-22); charging(s, accent); unlay(); }
        else if (page == 4) { lay(-22); energy(s); unlay(); }
        else if (page == 1 && editing) places(s);
        else { lay(-22); plan(s); unlay(); }
        if (roomy) p.setTextScaleX(squeeze);
        if (pinX < 0) ask(NONE);   // another page, or the charge is over: nothing left to answer
        least = 0;
        c.restoreToCount(base);   // also anything a page shifted and returned early from
        hx = hy = 0;
        if (moving && !framed) {   // the page's own background, fading out over the new screen: the content fades
            // in while the background (and the Charging page's glow) stays as it is, not dimmed and lit again
            background(transLeft, glowing, 0.92f * (1 - ease));
        }
        if (framed) {   // ccNC's bars: in the screen's own pixels, under a sheet and its shade
            canvas.restore();
            bar.draw(canvas, getWidth(), getHeight(), CcncLook.now, page, nav);
            native720(getHeight() / 720f);   // sheets lie over the bars, so they have the whole screen: at full size
            canvas.save(); canvas.translate(ox, oy); canvas.scale(scale, scale);
        }
        // sheets and the popup: centred over the pages
        inSheet = true;
        shift(E / 2);
        if (popupTitle != null) { popup(); wayBack = new Runnable() { public void run() { popupTitle = null; } }; }
        if (costEdit && edit != null && page == 1 && editing) costSheet();
        if (placeSheet > 0 && edit != null && page == 1 && editing && s != null) placeSheet(ChargePlan.fromCar(s), s.fahrenheit);
        if (presetIdx >= 0 && presetEdit != null && page == 1 && !editing && s != null) presetSheet();
        if (tonightOpen) tonightSheet(s);
        if (powerOpen) powerSheet(s);
        if (supportOpen) supportSheet();
        if (Backups.found != null) restoreSheet(Backups.found);
        Sessions.Session a = Monitor.awaySession;
        if (a != null) { away(a, s); wayBack = new Runnable() { public void run() { Monitor.awaySession = null; } }; }
        else if (page == 0 && popupTitle == null && newsWanted()) news();
        unshift(E / 2);
        pressed(t);   // tap targets are kept in the view's own coordinates
        canvas.restore();

        boolean animate = (page == 0 || page == 4) && s != null && (s.state == Snapshot.State.AC || s.state == Snapshot.State.DC
            || s.state == Snapshot.State.V2L || heating(s));
        postInvalidateDelayed(moving || pressedHit != null ? 16 : page == 4 && flowing ? 30 : animate ? 50 : 1000);
    }

    // ---------------------------------------------------------------- feel: transitions, press, sound

    /** off in the off-car preview, which draws each screen once */
    static boolean animations = true;
    private static final long TRANS_MS = 220, PRESS_MS = 140;
    private int shownKey = Integer.MIN_VALUE;
    private long transAt;
    private float transLeft, transDx, glowFrom;

    /** the vignette and, over it, as much of the glow as asked; both at an alpha when laid over a screen fading in */
    private void background(float from, float glowing, float alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(bg); p.setAlpha(Math.round(255 * alpha));
        c.drawRect(from, 0, lw, H, p);
        int a = Math.round(255 * alpha * glowing);
        if (a > 0) { p.setShader(glow); p.setAlpha(a); c.drawRect(from, 0, lw, H, p); }
        p.setShader(null); p.setAlpha(255);
    }

    /** ccNC's background: the theme's wallpaper filling the screen, or its gradient and glows; a shade at the bottom, and one over all of it for the text */
    private void backdrop(Canvas to, float alpha) {
        CcncLook.Theme t = CcncLook.now;
        int w = getWidth(), h = getHeight();
        if (wash == null || washW != w || washH != h) {
            washW = w; washH = h;
            wash = new LinearGradient(0, 0, w, h, t.bg, new float[] { 0, .35f, .6f, 1 }, Shader.TileMode.CLAMP);
            glowA = new RadialGradient(w * .4f, -h * .1f, Math.max(w, h) * .5f, t.glow1, t.glow1 & 0xFFFFFF, Shader.TileMode.CLAMP);
            glowB = new RadialGradient(w * .8f, h * .3f, Math.max(w, h) * .32f, t.glow2, t.glow2 & 0xFFFFFF, Shader.TileMode.CLAMP);
            shade = new LinearGradient(0, h * .55f, 0, h, t.shade & 0xFFFFFF, t.shade, Shader.TileMode.CLAMP);
        }
        Paint q = back;
        q.setStyle(Paint.Style.FILL);
        if (t.picture != null) {
            float z = Math.max(w / (float) t.picture.getWidth(), h / (float) t.picture.getHeight()), bw = t.picture.getWidth() * z, bh = t.picture.getHeight() * z;
            r.set((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
            q.setShader(null); q.setAlpha(255);
            to.drawBitmap(t.picture, null, r, q);
            q.setColor(t.light ? Math.round(dimNow * 0.75f) << 24 | 0xFFFFFF : Math.round(dimNow) << 24); to.drawRect(0, 0, w, h, q);
        } else for (Shader x : new Shader[] { wash, glowA, glowB }) { q.setColor(0xFF000000); q.setShader(x); to.drawRect(0, 0, w, h, q); q.setShader(null); }
        if (t.picture == null && !t.light) { q.setColor(0x47000000); to.drawRect(0, 0, w, h, q); }
        q.setColor(0xFF000000); q.setShader(shade); to.drawRect(0, 0, w, h, q);
        q.setShader(null);
    }
    private final Paint back = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

    /** which screen is showing: the rail tab, then the screen within it */
    private int screenKey() {
        if (page == 4) return 500;   // between Charging and Plan, as on the rail
        int k = page * 1000;
        if (page == 1 && editing) k += 1;
        if (page == 2 && (session != null || drive != null)) k += 1;
        if (page == 2 && trip != null) k += 3;
        if (page == 3) k += section * 10 + remotePage + menuSub;
        return k;
    }

    private Hit pressedHit;
    private long pressedUntil;

    /** a light shade over what's under the finger, held a moment after it lifts */
    private void pressed(long t) {
        Hit h = pressedHit;
        if (h == null) return;
        if (pressedUntil != 0 && t > pressedUntil) { pressedHit = null; return; }
        // only while something tappable is still there: a tap that changed the screen (a new
        // page, a sheet or popup closed, a button gone) would leave a ghost of the old button
        // over the new screen until the shade times out
        boolean still = false;
        for (Hit o : hits) if (o.r.left == h.r.left && o.r.top == h.r.top && o.r.right == h.r.right && o.r.bottom == h.r.bottom) { still = true; break; }
        if (!still) { pressedHit = null; return; }
        p.setColor(0x22FFFFFF);
        c.drawRoundRect(h.r, 14, 14, p);
    }

    // ---------------------------------------------------------------- widgets

    private void button(String s, float l, float t, float rr, float b, boolean primary, boolean enabled, Runnable run) {
        if (s.equals("뒤로") || inSheet && (s.equals("완료") || s.equals("취소"))) {
            wayBack = run;
            if (framed && s.equals("뒤로")) return;   // ccNC's own back is on screen
        }
        r.set(l, t, rr, b);
        p.setStyle(Paint.Style.FILL);
        inked = true; p.setColor(primary ? (enabled ? CYAN : 0xFF1F4552) : (enabled ? 0xFF2E3A47 : 0xFF1A232C)); inked = false;
        c.drawRoundRect(r, (b - t) / 2, (b - t) / 2, p);
        text(s, (l + rr) / 2, (t + b) / 2 + 9, b - t >= 90 ? 32 : 26, primary ? (enabled ? 0xFF06161C : 0xFF5E7A85) : (enabled ? TEXT : GREY), medium, Paint.Align.CENTER);
        if (enabled && run != null) hit(l, t, rr, b, run);
    }

    /** an on/off switch, 80 x 44, its right end at x + 56, its middle at y + 16 */
    private void toggle(float x, float y, boolean on, Runnable run) {
        toggle(x, y, on, CYAN, run);
    }

    private void toggle(float x, float y, boolean on, int color, Runnable run) {
        r.set(x - 24, y - 6, x + 56, y + 38);
        if (framed) {   // ccNC's switch: a dim track, the thumb in the accent
            boolean day = com.nemesis.kilowatch.core.Skin.light();
            plain = !on;
            p.setColor(on ? tint(color, 0x66) : day ? 0x66404B55 : 0x668A97A3); c.drawRoundRect(r, 22, 22, p);
            p.setColor(on ? color : day ? 0xFFFFFFFF : 0xFFDDE3E8);
            plain = false;
        } else {
            p.setColor(on ? color : 0xFF33404D); c.drawRoundRect(r, 22, 22, p);
            p.setColor(on ? 0xFF06161C : GREY);
        }
        c.drawCircle(on ? x + 34 : x - 2, y + 16, 16, p);
        if (run != null) hit(x - 30, y - 20, x + 62, y + 52, run);
    }

    /** − value + ; the value centred at x */
    private void stepper(float x, float y, String value, float width, Runnable minus, Runnable plus) {
        float l = x - width / 2 - 36, rr = x + width / 2 + 36;
        for (int k = 0; k < 2; k++) {
            float cx = k == 0 ? l : rr;
            p.setColor(0xFF2E3A47); c.drawCircle(cx, y, 30, p);
            p.setColor(TEXT); p.setStrokeWidth(3.5f); p.setStyle(Paint.Style.STROKE);
            c.drawLine(cx - 12, y, cx + 12, y, p);
            if (k == 1) c.drawLine(cx, y - 12, cx, y + 12, p);
            p.setStyle(Paint.Style.FILL);
            hit(cx - 32, y - 32, cx + 32, y + 32, k == 0 ? minus : plus);
            hits.get(hits.size() - 1).repeat = true;
        }
        text(value, x, y + 9, 32, TEXT, regular, Paint.Align.CENTER);
    }

    /** ccNC's faint light wash on the wallpaper: what can be pressed, or is picked */
    private void wash(RectF o, float round) {
        plain = true; p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setColor(com.nemesis.kilowatch.core.Skin.light() ? 0x16203040 : 0x1AFFFFFF); plain = false;
        c.drawRoundRect(o, round, round, p);
    }

    private void chip(String s, float l, float t, float rr, float b, boolean on, Runnable run) {
        r.set(l, t, rr, b);
        // as ccNC's sliding switch: the one that's on filled
        if (on) { p.setStyle(Paint.Style.FILL); inked = true; p.setColor(CYAN); inked = false; c.drawRoundRect(r, 10, 10, p); } else wash(r, 10);
        text(s, (l + rr) / 2, (t + b) / 2 + 9, 24, on ? 0xFF06161C : TEXT, on ? medium : regular, Paint.Align.CENTER);
        hit(l, t, rr, b, run);
    }

    /** from one line of wrapped text to the next */
    private float lineOf(float size) { float g = grown(size); return g > size ? g * 1.16f : size * 1.3f; }

    /** text wrapped to a width; returns the y after the last line */
    private float wrap(String s, float x, float y, float width, float size, int color) {
        p.setTextSize(size); p.setTypeface(regular);
        StringBuilder line = new StringBuilder();
        for (String w : s.split(" ")) {
            String next = line.length() == 0 ? w : line + " " + w;
            if (p.measureText(next) > width && line.length() > 0) {
                text(line.toString(), x, y, size, color, regular, Paint.Align.LEFT);
                y += lineOf(size);
                line = new StringBuilder(w);
            } else {
                line = new StringBuilder(next);
            }
        }
        if (line.length() > 0) { text(line.toString(), x, y, size, color, regular, Paint.Align.LEFT); y += lineOf(size); }
        return y;
    }

    /** how tall wrap() draws it */
    private float wrapHeight(String s, float width, float size) {
        p.setTextSize(size); p.setTypeface(regular);
        int n = 0;
        String line = "";
        for (String w : s.split(" ")) {
            String next = line.isEmpty() ? w : line + " " + w;
            if (p.measureText(next) > width && !line.isEmpty()) { n++; line = w; } else line = next;
        }
        return (line.isEmpty() ? n : n + 1) * lineOf(size);
    }

    interface Answer { void got(String v); }

    private void ask(String title, String value, int type, final Answer a) {
        final EditText e = new EditText(getContext());
        e.setText(value);
        e.setSingleLine();
        e.setInputType(type);
        e.setSelection(e.getText().length());
        new AlertDialog.Builder(getContext()).setTitle(title).setView(e)
            .setPositiveButton("확인", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { a.got(e.getText().toString().trim()); invalidate(); }
            })
            .setNegativeButton("취소", null).show();
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int accent(Snapshot s) {
        if (s == null) return CYAN;
        if (heating(s) && !s.charging && s.state != Snapshot.State.V2L) return AMBER;   // warming the battery
        switch (s.state) {
            case DC: case STOPPED: case V2L: return AMBER;
            case WAITING: return BLUE;
            case UNPLUGGED: case UNKNOWN: return GREY;
            default: return CYAN;
        }
    }

    /**
     * The car's colours on the Charging page say what it's doing, so there they're Kilowatch's own in every ccNC theme
     * (Nick, 2026-12-26): grey unplugged, pale blue waiting, cyan charging, amber fast charging, V2L or warming. In an orange
     * theme, charging looked like fast charging. Shades the theme doesn't know as the accent or as text.
     */
    static int unthemed(int A) {
        return A == CYAN ? 0xFF5CD4F2 : A == BLUE && com.nemesis.kilowatch.core.Skin.light() ? 0xFF7FB4DC : A;
    }

    static int tint(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    // ---------------------------------------------------------------- rail

    /** the rail from the top, as page numbers: Charging, Energy, Plan, History, Settings */
    static final int[] RAIL = { 0, 4, 1, 2, 3 };

    private void rail() {
        if (railShader == null) railShader = new LinearGradient(0, 0, 0, H, sk(0xFF111A23), sk(0xFF0B1117), Shader.TileMode.CLAMP);
        p.setShader(railShader);
        c.drawRect(0, 0, 104, H, p);
        p.setShader(null);
        p.setColor(0xFF1E2A36);
        c.drawRect(103, 0, 104, H, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(CYAN);
        r.set(26, 28, 78, 80); c.drawRoundRect(r, 16, 16, p);
        p.setStyle(Paint.Style.FILL);
        bolt(52, 54, 1.1f, CYAN);
        hit(8, 14, 96, 94, new Runnable() { public void run() { go(0); boltTapped(); } });   // home
        for (int i = 0; i < RAIL.length; i++) {
            final int k = RAIL[i];
            float y = 124 + i * 84;
            boolean on = k == page;
            if (on) {
                r.set(18, y, 86, y + 68);
                p.setColor(0xFF15303B); c.drawRoundRect(r, 18, 18, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(0xFF2A5867); c.drawRoundRect(r, 18, 18, p);
                p.setStyle(Paint.Style.FILL);
            }
            icon(k, 52, y + 34, on ? CYAN : GREY);
            hit(0, y - 6, 104, y + 74, new Runnable() { public void run() { go(k); } });
        }
    }

    /** a tab from its start, with nothing open on it */
    void go(int tab) {
        page = tab;
        editing = false; placeSheet = 0; costEdit = false; remotePage = menuSub = 0; session = null; drive = null; trip = null; drivesFrom = chargesFrom = 0; presetIdx = -1; tonightOpen = false; powerOpen = false; planEdit = false; sessionFromCharging = false;
    }

    private void icon(int i, float x, float y, int color) {
        if (words != null) { sprite(new int[] { 1, 2, 3, 4, 5 }[i], x, y, color); return; }
        p.setColor(color); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.4f); p.setStrokeCap(Paint.Cap.ROUND);
        if (i == 0) { for (int k = 0; k < 4; k++) { float dx = (k % 2) * 16 - 15, dy = (k / 2) * 16 - 15; r.set(x + dx, y + dy, x + dx + 13, y + dy + 13); c.drawRoundRect(r, 3, 3, p); } }
        else if (i == 1) { c.drawCircle(x, y, 14, p); c.drawLine(x, y, x, y - 8, p); c.drawLine(x, y, x + 6, y + 4, p); }
        else if (i == 2) { c.drawLine(x - 14, y + 12, x + 14, y + 12, p); for (int k = 0; k < 3; k++) c.drawLine(x - 9 + k * 9, y + 12, x - 9 + k * 9, y - 4 - k * 5, p); }
        else if (i == 4) {   // energy: one flow parting into three
            c.drawCircle(x - 13, y, 3, p);
            for (int k = -1; k <= 1; k++) {
                path.reset(); path.moveTo(x - 9, y); path.cubicTo(x, y, x - 1, y + k * 12, x + 14, y + k * 12);
                c.drawPath(path, p);
            }
        }
        else {   // settings: a gear
            c.drawCircle(x, y, 6, p);
            for (int k = 0; k < 8; k++) {
                double a = Math.PI / 4 * k;
                c.drawLine(x + (float) Math.cos(a) * 11, y + (float) Math.sin(a) * 11, x + (float) Math.cos(a) * 15, y + (float) Math.sin(a) * 15, p);
            }
            c.drawCircle(x, y, 11, p);
        }
        p.setStyle(Paint.Style.FILL);
    }


    /** a tab's icon filled in, as ccNC's are, around 0,0; what's cut out shows the screen's darkness (or lightness) */
    private void solid(int i, int color) {
        int hole = com.nemesis.kilowatch.core.Skin.light() ? 0xFFF0F2F4 : 0xFF0A0E13;
        p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.ROUND); inked = true; p.setColor(color); inked = false;
        if (i == 0) for (int k = 0; k < 4; k++) { float dx = (k % 2) * 16 - 15, dy = (k / 2) * 16 - 15; r.set(dx, dy, dx + 14, dy + 14); c.drawRoundRect(r, 3.5f, 3.5f, p); }
        else if (i == 1) {
            c.drawCircle(0, 0, 15.5f, p);
            plain = true; p.setColor(hole); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3);
            c.drawLine(0, 0, 0, -8.5f, p); c.drawLine(0, 0, 6, 4, p); plain = false;
        } else if (i == 2) for (int k = 0; k < 4; k++) { float h = 9 + k * 6.5f; r.set(-15 + k * 8, 14 - h, -9 + k * 8, 14); c.drawRoundRect(r, 1.5f, 1.5f, p); }
        else if (i == 4) {
            c.drawCircle(-12, 0, 5, p);
            for (int k = -1; k <= 1; k++) c.drawCircle(13, k * 11.5f, 3.6f, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3);
            path.reset();
            for (int k = -1; k <= 1; k++) { path.moveTo(-9, 0); path.cubicTo(0, 0, -1, k * 11.5f, 12, k * 11.5f); }
            c.drawPath(path, p);
        } else {
            c.drawCircle(0, 0, 11, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(6); p.setStrokeCap(Paint.Cap.BUTT);
            for (int k = 0; k < 8; k++) { double a = Math.PI / 4 * k; float x = (float) Math.cos(a), y = (float) Math.sin(a); c.drawLine(x * 9, y * 9, x * 15.5f, y * 15.5f, p); }
            p.setStyle(Paint.Style.FILL); plain = true; p.setColor(hole); c.drawCircle(0, 0, 5, p); plain = false;
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void bolt(float x, float y, float k, int color) {
        if (words != null) { sprite(0, x, y, color); return; }
        path.reset();
        path.moveTo(x + 1 * k * 10 / 10, y - 10 * k);
        path.lineTo(x - 8 * k, y + 2 * k);
        path.lineTo(x - 1 * k, y + 2 * k);
        path.lineTo(x - 2 * k, y + 10 * k);
        path.lineTo(x + 7 * k, y - 2 * k);
        path.lineTo(x, y - 2 * k);
        path.close();
        p.setColor(color); p.setStyle(Paint.Style.FILL);
        c.drawPath(path, p);
    }

    // ---------------------------------------------------------------- pages

    private void waiting() {
        text("차량 정보 기다리는 중", 1010, 340, 46, TEXT, light, Paint.Align.CENTER);
        text(Monitor.status == null ? "" : Monitor.status, 1010, 390, 26, DIM, regular, Paint.Align.CENTER);
    }

    // ---------------------------------------------------------------- the Charging and Plan pages between ccNC's bars
    //
    // Laid out for the space there (24-1896 by 62-618, the screen's own pixels) in ccNC's way: 28 px text, the numbers and
    // lists straight on the wallpaper with thin lines, cards only for what's tapped, the accent only for what's lit.

    /** a line of a list: what it is, how it stands, a line under it; "›" when it opens something */
    private void item(String a, String b, float l, float rr, float y, Runnable run) { item(a, b, l, rr, y, 21, run); }

    /** under: how far below the text its line is; half the rows' step less 10 puts the text in the middle between two lines */
    private void item(String a, String b, float l, float rr, float y, float under, Runnable run) {
        float w = text(a, l, y, 28, DIM, regular, Paint.Align.LEFT), end = run == null ? rr : rr - 26;
        text(fitW(b, end - l - w - 24, 28), end, y, 28, TEXT, medium, Paint.Align.RIGHT);
        if (run != null) { text("›", rr, y, 32, DIM, regular, Paint.Align.RIGHT); hit(l - 8, y - 38, rr + 8, y + 22, run); }
        hair(l, rr, y + under);
    }

    private void hair(float l, float rr, float y) {
        plain = true; p.setStyle(Paint.Style.FILL); p.setColor(com.nemesis.kilowatch.core.Skin.light() ? 0x33203040 : 0x33FFFFFF); plain = false;
        thin(l, y, rr, y + 1.5f);
    }

    /** the white mark at your usual: a whole block wide in pixel mode */
    private void usualAt(float x, float t, float b) {
        if (words != null) { float z = BLOCK / scale; x = (float) Math.floor(x / z) * z; c.drawRect(x + 0.1f, t, x + z - 0.1f, b, p); return; }
        r.set(x - 1.5f, t, x + 1.5f, b); c.drawRoundRect(r, 1.5f, 1.5f, p);
    }

    /** a thin line; in pixel mode exactly one block thick and on the blocks' grid, or some would show and others not */
    private void thin(float l, float t, float rr, float b) {
        if (words != null) {
            float z = BLOCK / scale;
            c.getMatrix(at);
            pt[0] = l; pt[1] = t; pt[2] = pt[3] = 0;
            at.mapPoints(pt);
            p.setColor(0xFF1E2A34);   // a block is much thicker: fainter
            if (rr - l > b - t) { t += (float) (Math.floor(pt[1]) - pt[1]) * z; b = t + z; } else { l += (float) (Math.floor(pt[0]) - pt[0]) * z; rr = l + z; }
        }
        c.drawRect(l, t, rr, b, p);
    }

    private void charging(final Snapshot s, int A) {
        final Context ctx = getContext();
        long now = SystemClock.uptimeMillis();
        final boolean live = s.state == Snapshot.State.AC || s.state == Snapshot.State.DC, v2l = s.state == Snapshot.State.V2L, ok = CarWriter.allowed(ctx), heat = heating(s);
        float target = live ? limitNow(s) : s.targetForState();

        // in pixel mode the car is there to be raced; the buttons on and around it are drawn later, so they go first
        if (words != null && parkedNow()) hit(572 + E / 2, 272, 1282 + E / 2, 582, new Runnable() { public void run() { newRace(); } });
        // a charge: one large bar across the screen, everything else above it, in both looks (Nick, 2026-12-26; there was a dial)
        final boolean wide = live;
        // the car, in the middle; between ccNC's bars there's less height: smaller while charging
        c.save(); c.translate(E / 2 - 52, roomy || live ? -34 : 8);
        if (roomy && wide) { c.translate(992, 0); c.scale(0.84f, 0.84f); c.translate(-992, 0); }
        car(s, A, now, live, v2l);
        c.restore();

        // left: what it's doing, and the battery
        float l = 44, rr = 480;
        String[] t = titles(s);
        text(t[0], l, 112, 42, TEXT, medium, Paint.Align.LEFT);
        // only what the title and the numbers don't say (Nick, 2026-12-26: less text here)
        int to = Math.round(target);
        String sub = live ? (to > 0 ? to + "% at " : "Done at ") + Format.doneAt(s) : heat && !v2l || t[1].equals("Not plugged in") ? "" : t[1];
        if (!roomy && (!heat || v2l)) sub = live ? (s.fast ? "DC · " : "AC · ") + sub : t[1];   // there's room for a little more in Kilowatch's own look (Nick, 2026-12-26)
        text(fitW(sub, 640, 28), l, 154, 28, s.state == Snapshot.State.STOPPED ? AMBER : DIM, regular, Paint.Align.LEFT);
        float w = text(Format.pct(s.soc), l - 6, 298, 148, TEXT, light, Paint.Align.LEFT);
        text("%", l + w + 4, 298, 56, DIM, light, Paint.Align.LEFT);
        if (!wide) {
            r.set(l, 326, rr, 348);
            boolean day = com.nemesis.kilowatch.core.Skin.light();
            plain = day; p.setColor(day ? 0xFFC9D0D6 : 0xFF1E2C38); plain = false; c.drawRoundRect(r, 11, 11, p);
            if (!Float.isNaN(s.soc) && s.soc > 0) { r.set(l, 326, l + Math.max(22, (rr - l) * s.soc / 100f), 348); p.setColor(A); c.drawRoundRect(r, 11, 11, p); }
            if (target > 0 && target < 100) { float x = l + (rr - l) * target / 100f; r.set(x - 2.5f, 318, x + 2.5f, 356); p.setColor(TEXT); c.drawRoundRect(r, 2.5f, 2.5f, p); }
        } else chargeBar(s, A, target, l, 1876 + E, roomy ? 520 : 598, roomy ? 584 : 676, now);
        String[] bc = conditioningLine(s);
        if (heat && s.battTempC != Integer.MIN_VALUE) {
            c.save(); c.translate(l - 154, wide ? roomy ? -118 : -92 : -62); warmBar(s, PrecondControl.state, bc[0], now); c.restore();
        } else {
            String b = s.battTempC == Integer.MIN_VALUE ? "" : "Battery " + Format.temp(s, s.battTempC);
            if (bc[1] != null) b += (b.isEmpty() ? "" : " · ") + (b.isEmpty() ? bc[0] : bc[0].toLowerCase(java.util.Locale.US));
            if (wide && !roomy && !Float.isNaN(s.soc)) b += (b.isEmpty() ? "" : " \u00b7 ") + "\u2248 " + Format.num(com.nemesis.kilowatch.core.Energy.kwh(s.soc, capKwh()), 1) + " kWh";
            text(fitW(b, 520, 28), l, wide ? roomy ? 344 : 356 : 396, 28, heat ? AMBER : DIM, regular, Paint.Align.LEFT);
            if (!roomy && !wide && target > 0 && bc[1] == null) text((v2l ? "stops at " : "limit ") + to + "%", rr, 396, 28, DIM, regular, Paint.Align.RIGHT);
        }

        // the one button that matters now, and its line
        final float bt = !wide ? low(494) : !roomy ? 440 : heat ? 398 : 376, bb = bt + (wide && roomy ? 78 : 92);
        String line; int lc = DIM;
        final Precondition pc = PrecondControl.state;
        final int doing = CarWriter.doing;
        if (doing != 0 && s.plugged) {   // a tap now would do nothing: it's back once the car has answered (Nick, 2026-12-26)
            button(doing(ctx, doing), l, bt, rr, bb, false, false, null);
            line = "";
        } else if (held(s)) {
            button("충전 재개", l, bt, rr, bb, true, ok && !popupBusy, new Runnable() { public void run() { resumeNow(); } });
            line = "";
        } else if (SmartCharge.holding(ctx) && s.plugged && !s.charging) {
            button("오늘 밤 건너뛰기", l, bt, rr, bb, false, ok, new Runnable() { public void run() { SmartCharge.skip(ctx); } });
            line = roomy ? "" : "Uses the car's own schedule";
        } else if (pc.offered(s) && !(s.charging && !pc.shownOn(s))) {
            boolean shown = pc.shownOn(s), cold = !shown && pc.suggest(s);
            precondButton(l, bt, rr, bb, shown, new Runnable() { public void run() { PrecondControl.toggle(ctx, s); } });
            line = !roomy || shown || cold || !pc.note.isEmpty() ? pc.status(s, System.currentTimeMillis()) : "";   // not what the button is for
            if (shown || cold) lc = AMBER;
        } else if (s.charging) {
            String why = com.nemesis.kilowatch.core.Stop.why(s);
            button("충전 중지", l, bt, rr, bb, false, why == null && ok && !popupBusy, new Runnable() { public void run() { stopNow(); } });
            line = why != null ? (why.startsWith("the battery is below") ? "Can't stop below 50%" : "Can't stop: " + why) : !ok ? "Changes are off in Settings" : "";   // what happens to the limit is said when it's tapped
        } else if (CarWriter.limited(ctx)) {
            button("기존 한도 복원", l, bt, rr, bb, true, ok && !popupBusy, new Runnable() { public void run() { resumeNow(); } });
            line = "Limits return when you unplug"; lc = AMBER;
        } else line = "";
        if (!roomy || wide && !heat) text(fitW(line, rr - l, 26), (l + rr) / 2, bb + (roomy ? 30 : 34), 26, lc, regular, Paint.Align.CENTER);
        else if (!wide && (!heat || s.battTempC == Integer.MIN_VALUE)) text(fitW(line, 520, 26), l, 460, 26, lc, regular, Paint.Align.LEFT);

        // under the car: the charge port, and the last thing worth telling
        float mid = 940 + E / 2, up = roomy ? 0 : 12;
        final boolean open = s.portDoor == ChargePort.DOOR_OPEN;
        if (s.park && !s.plugged) {
            button("", mid - 140, low(540) - up, mid + 140, low(598) - up, false, ok, new Runnable() { public void run() { portDoor(open); } });
            String label = open ? "Close port" : "Charge port";
            p.setTextSize(28); p.setTypeface(medium);
            float tw = p.measureText(label), x = mid - (tw + 34) / 2;
            socket(x + 12, low(569) - up, ok ? (open ? AMBER : TEXT) : GREY);
            text(label, x + 34, low(579) - up, 28, ok ? TEXT : GREY, medium, Paint.Align.LEFT);
        }
        String said = Monitor.notice;
        if (said != null && System.currentTimeMillis() - Monitor.noticeTime < 15 * 60000) text(fitW(said, 860, 28), mid, wide ? roomy ? 502 : 573 : low(622), 28, TEXT, regular, Paint.Align.CENTER);
        else if (open && !s.plugged) text("충전구 열림", mid, low(622), 28, AMBER, medium, Paint.Align.CENTER);
        else if (!roomy && !Monitor.place.isEmpty()) text(fitW("At " + Monitor.place, 860, 28), mid, wide ? roomy ? 502 : 573 : low(622), 28, DIM, regular, Paint.Align.CENTER);

        // right: the number of the moment over a short list
        float L = 1420 + E, R = 1876 + E, y = 300;
        String[] st = status(s);
        boolean idle = "최근 충전".equals(st[0]);
        String range = Format.dist(s, s.rangeKm) + " " + Format.unit(s);
        text(idle ? "" : s.powerEstimated && live && !(wide && s.derated) ? "예상" : wide && s.derated ? st[4] : live ? "" : st[0], R, 112, 28, wide && s.derated ? AMBER : DIM, regular, Paint.Align.RIGHT);
        String unit = idle ? Format.unit(s) : st[2];
        float uw = text(unit, R, 226, 42, DIM, regular, Paint.Align.RIGHT);
        text(idle ? Format.dist(s, s.rangeKm) : st[1], R - uw - 12, 226, 120, TEXT, light, Paint.Align.RIGHT);
        String more = idle ? "" : st[4].isEmpty() ? st[3] : st[3].isEmpty() ? st[4] : st[3] + " " + st[4];
        if (!more.isEmpty() && !wide) text(fitW(more, R - L, 26), R, 262, 26, s.derated ? AMBER : DIM, regular, Paint.Align.RIGHT);
        final Sessions.Session now1 = live && Monitor.sessions != null ? Monitor.sessions.current() : null;
        final float step = now1 != null ? roomy ? 49 : 56 : roomy ? 62 : 70, under = step / 2 - 10;
        // Kilowatch's own look says a little more: the range at the limit, what's in the battery, when the last session was
        String at = roomy || Float.isNaN(s.rangeAtTargetKm) || v2l || target <= 0 ? "" : Format.dist(s, s.rangeAtTargetKm) + " " + Format.unit(s) + " at " + to + "%";
        float in = roomy || wide ? Float.NaN : com.nemesis.kilowatch.core.Energy.kwh(s.soc, capKwh());
        String held = Float.isNaN(in) ? "" : "\u2248 " + Format.num(in, 1) + " kWh";
        if (idle && !at.isEmpty()) text(at, R, 262, 28, DIM, regular, Paint.Align.RIGHT);
        if (!roomy) y += 22;
        final boolean may = wide && ok && target > 0;
        final float per = may ? perPct(s) : Float.NaN;
        final int speed = may && !s.fast ? speedNow(s) : -1;
        if (ask != NONE && limitDrag < 0 && SystemClock.uptimeMillis() - askAt > ASK_MS) ask(NONE);   // not answered: as it was
        if (ask == SPEED && speed < 0 || ask == TIME && Float.isNaN(per)) ask(NONE);
        if (ask == TIME && limitDrag < 0) limitAsk = com.nemesis.kilowatch.core.ReadyBy.limit(s.time, s.soc, per, readyAt);   // the charge goes on meanwhile
        final boolean asking = may && (ask != NONE || limitDrag >= 0);
        if (speed >= 0 && !s.derated) text(ChargePlan.CURRENT[speed] + " current \u203a", R, 112, 28, DIM, regular, Paint.Align.RIGHT);
        if (speed >= 0) hit(R - 320, 84, R + 8, 236, new Runnable() { public void run() { ask(ask == SPEED ? NONE : SPEED); } });
        if (now1 != null && !asking) {   // the charge's power so far (Nick, 2026-12-26)
            powerSoFar(s, now1, A, L, R, roomy ? 250 : 262, roomy ? 308 : 340);
            y = roomy ? 388 : 428;
        }
        if (asking) livePanel(s, L, R);
        else if (idle) {
            item("충전 한도", "AC " + st[6] + " · DC " + st[8], L, R, y, under, null); y += step;
            final Sessions.Session last = lastSession();
            Runnable see = last == null ? null : new Runnable() { public void run() { page = 2; session = last; drive = null; trip = null; sessionFromCharging = true; } };
            if (roomy || last == null) item("최근 충전", last == null ? Format.DASH : st[1] + " " + st[2], L, R, y, under, see);
            else {   // and when, and from what to what
                text("최근 충전", L, y, 28, DIM, regular, Paint.Align.LEFT);
                text(st[1] + " " + st[2], R - 26, y, 28, TEXT, medium, Paint.Align.RIGHT);
                text(fitW(st[3] + " \u00b7 " + st[4], R - L - 26, 26), R - 26, y + 36, 26, DIM, regular, Paint.Align.RIGHT);
                text("\u203a", R, y + 18, 32, DIM, regular, Paint.Align.RIGHT);
                hair(L, R, y + 36 + under); hit(L - 8, y - 38, R + 8, y + 36 + under, see);
                y += 36;
            }
            y += step;
        } else {
            item(live ? "남은 시간" : st[5], st[6], L, R, y, under, Float.isNaN(per) || s.soc >= 99 ? null : new Runnable() { public void run() { askReady(); } }); y += step;
            item(live ? "충전량" : st[7], st[8], L, R, y, under, null); y += step;
            item("주행 가능 거리", range + (now1 != null && !at.isEmpty() ? " \u00b7 " + at.replace(" " + Format.unit(s) + " at ", " at ") : ""), L, R, y, under, null); y += step;
            if (!at.isEmpty() && now1 == null) { item("충전 후 예상 거리 " + to + "%", at.substring(0, at.indexOf(" at ")), L, R, y, under, null); y += step; }
        }
        if (!held.isEmpty()) { item("배터리에 저장", held, L, R, y, under, null); y += step; }
        if (!wide && !asking && SmartCharge.tonight(ctx) != null && s.plugged) {   // while it charges the bar is there: the plan is in Settings
            item("스마트 충전", "오늘 밤 충전 계획", L, R, y, under, new Runnable() { public void run() { tonightOpen = true; } }); y += step;
        }
        Trips.Next nx = live || v2l ? null : nextTrip(s);
        if (nx != null) {   // the usual outing from here, and what would be left
            int left = nx.back(s.soc);
            item(nx.to + " and back", left < 5 ? "Charge first" : left + "% left", L, R, y, under, null);
            if (left < 15) { r.set(L - 20, y - 26, L - 14, y + 6); p.setColor(AMBER); c.drawRoundRect(r, 3, 3, p); }   // tight
        }
    }

    private Shader barLight;

    /**
     * The charge as one large flat bar, 0 to 100 % of the battery (Nick, 2026-12-26: flat and simple; not cells, no gloss): dim for what was there
     * when it started, the state's colour for what has been added since, faint up to the limit. One soft light runs through what's added.
     */
    private void chargeBar(Snapshot s, int A, float target, float l, float rr, float t, float b, long now) {
        if (Float.isNaN(s.soc)) return;
        final float rad = 16, z = (rr - l) / 100, LIGHT = 300;
        final int moved = limitDrag >= 0 ? limitDrag : limitAsk;
        Sessions.Session x = Monitor.sessions == null ? null : Monitor.sessions.current();
        float from = x == null || Float.isNaN(x.soc0) ? s.soc : Math.max(0, Math.min(s.soc, x.soc0)), to = moved >= 0 ? moved : target > 0 ? Math.max(s.soc, Math.min(100, target)) : 100;
        float xf = l + z * from, xs = l + z * s.soc, xt = l + z * to;
        p.setStyle(Paint.Style.FILL);
        boolean day = com.nemesis.kilowatch.core.Skin.light();
        plain = day; slab(day ? 0xFFD3D9DE : 0xFF121C26, l, rr, l, rr, t, b, rad); plain = false;
        slab(tint(A, 0x2C), xs, xt, l, rr, t, b, rad);
        slab(tint(A, 0x70), l, xf, l, rr, t, b, rad);
        plain = day; slab(A, xf, xs, l, rr, t, b, rad); plain = false;   // the car's own cells are this bright in a light theme too
        if (xs - xf > 4) {
            if (barLight == null) barLight = new LinearGradient(0, 0, LIGHT, 0, new int[] { 0x00FFFFFF, 0x4CFFFFFF, 0x00FFFFFF }, null, Shader.TileMode.CLAMP);
            float at = xf - LIGHT + (xs - xf + LIGHT) * (now % 2800) / 2800f;
            c.save(); c.clipRect(xf, t, Math.min(xs, rr - rad / 2), b); c.translate(at, 0);
            p.setColor(0xFF000000); p.setShader(barLight); c.drawRect(0, t, LIGHT, b, p); p.setShader(null);
            c.restore();
        }
        if (s.soc < 99.5f) { p.setColor(0xFFF2FBFE); r.set(xs - 2, t, xs + 2, b); c.drawRect(r, p); }   // the end that moves
        // 80 % is always marked, whatever the limit (Nick, 2026-12-26): at both edges, so nothing in the bar is crossed out
        float x80 = l + z * 80;
        boolean onIt = x80 > xf && x80 < xs;
        plain = onIt; p.setColor(onIt ? 0xFF06161C : TEXT); usualAt(x80, t, t + 14); usualAt(x80, b - 14, b); plain = false;
        // the limit: a handle with an arrow each way when it can be moved (else a line), its name under it. Moving, the steps show, and where it was
        boolean held = limitDrag >= 0, free = target > 0 && CarWriter.allowed(getContext());
        float px = free ? Math.min(xt, rr - 26) : xt, my = (t + b) / 2;
        if (free) { pinX = px; pinL = l; pinZ = z; pinT = t; pinB = b; }
        if (target > 0) {
            if (held && ask != TIME) for (int k = (limitLow(s) + 4) / 5 * 5; k <= 95; k += 5) { p.setColor(k <= to ? tint(A, 0xB0) : 0x66FFFFFF); r.set(l + z * k - 1.5f, b - 18, l + z * k + 1.5f, b); c.drawRect(r, p); }
            if (moved >= 0 && target < 99.5f && moved != Math.round(target)) { p.setColor(DIM); r.set(l + z * target - 1.5f, t, l + z * target + 1.5f, b); c.drawRect(r, p); }
            p.setColor(TEXT);
            if (!free) { if (to < 99.5f) { r.set(xt - 1.5f, t, xt + 1.5f, b); c.drawRect(r, p); } }
            else {
                // a slim handle, and a small arrow each way beside it
                float w = held ? 7 : 5, h = (b - t) / 2 - (held ? 6 : 14);
                r.set(px - w, my - h, px + w, my + h); c.drawRoundRect(r, w, w, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setStrokeCap(Paint.Cap.ROUND); for (int d = -1; d <= 1; d += 2) { float at = px + d * (w + 9); boolean over = at + d * 6 < xs + 3; plain = over; p.setColor(over ? 0xFF06161C : held ? TEXT : DIM); plain = false; c.drawLine(at, my - 7, at + d * 6, my, p); c.drawLine(at + d * 6, my, at, my + 7, p); }
                p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.BUTT);
            }
        }
        String goal = "limit " + Math.round(to) + "%";
        p.setTextSize(26); p.setTypeface(moved >= 0 ? medium : regular);
        float gw = p.measureText(goal), gx = Math.min(rr - gw, Math.max(l, xt - gw / 2));
        if (target > 0) text(goal, gx, b + 36, 26, moved >= 0 ? TEXT : DIM, moved >= 0 ? medium : regular, Paint.Align.LEFT); else gx = rr;
        // how much came in, in it; where it began under it
        String plus = "+" + Level.gain(from, s.soc) + "%";
        float room = Math.min(xs, free ? px - 30 : xs);
        p.setTextSize(36); p.setTypeface(medium);
// the range that came in takes turns with it, every 4 s (Nick, 2026-12-26), when it's known (not after a restart) and there's room
        String far = x == null || Float.isNaN(x.range0) || Float.isNaN(x.range1) || x.range1 - x.range0 < 1 ? "" : "+" + Format.dist(s, x.range1 - x.range0) + " " + Format.unit(s);
        long turn = now % 8000;
        boolean other = turn >= 4000 && !far.isEmpty() && room - xf > p.measureText(far) + 36;
        if (Level.gain(from, s.soc) >= 1 && room - xf > p.measureText(plus) + 36) {
            boolean both = !far.isEmpty() && room - xf > p.measureText(far) + 36;
            float fade = both && animations ? Math.min(1, Math.min(turn % 4000, 4000 - turn % 4000) / 250f) : 1;
            plain = day; text(other ? far : plus, (xf + room) / 2, my + 13, 36, tint(0xFF06161C, Math.round(255 * fade)), medium, Paint.Align.CENTER); plain = false;
        }
        float n = 0, e80 = 0;   // its name, where the other two leave room
        if (x != null) { p.setTextSize(26); p.setTypeface(regular); n = p.measureText(Format.pct(from) + "% at " + Format.clock(x.start)); e80 = Math.max(l, Math.min(xf, gx - n - 28)); }
        p.setTextSize(26); p.setTypeface(regular);
        float w80 = p.measureText("80%") / 2 + 20;
        if ((x80 + w80 < gx || target > 0 && x80 - w80 > gx + gw) && (x == null || x80 - w80 > e80 + n || x80 + w80 < e80)) text("80%", x80, b + 36, 26, DIM, regular, Paint.Align.CENTER);
        if (x == null) return;
        String start = Format.pct(from) + "% at " + Format.clock(x.start);
        p.setTextSize(26); p.setTypeface(regular);
        text(start, Math.max(l, Math.min(xf, gx - p.measureText(start) - 28)), b + 36, 26, DIM, regular, Paint.Align.LEFT);
    }

    /** the part from a to e of a flat bar with round ends (l to rr) */
    private void slab(int color, float a, float e, float l, float rr, float t, float b, float rad) {
        if (e <= a) return;
        c.save(); c.clipRect(a, t, e, b);
        r.set(l, t, rr, b); p.setColor(color); c.drawRoundRect(r, rad, rad, p);
        c.restore();
    }

    private List<float[]> chargeSoFar = new ArrayList<float[]>();   // this charge's samples as last read, thinned out
    private long chargeStart = -1, chargeRead;
    private final Path chargeLine = new Path(), chargeUnder = new Path();
    private Snapshot chargeOf;
    private float chargeKey, chargeX, chargeY, chargeTop;
    private Shader chargeShade;
    private int chargeColor;

    /** this charge's power from its start to now: the log's samples (one every 30 s, read again as often) and the reading on screen */
    private void powerSoFar(Snapshot s, Sessions.Session x, int A, float l, float rr, float t, float b) {
        long now = SystemClock.uptimeMillis();
        if (x.start != chargeStart || now - chargeRead > 30000 || now < chargeRead) {
            chargeStart = x.start; chargeRead = now; chargeOf = null;
            List<float[]> all = new ArrayList<float[]>();
            for (float[] v : Monitor.sessions.samples(x)) if (!Float.isNaN(v[2])) all.add(new float[] { v[0], v[2], v[2] });
            int each = (all.size() + 119) / 120;   // a night has a thousand: the average of each few, and their highest
            chargeSoFar = new ArrayList<float[]>();
            for (int i = 0; i < all.size(); i += each) {
                float at = 0, kw = 0, high = 0; int n = Math.min(each, all.size() - i);
                for (int k = i; k < i + n; k++) { at += all.get(k)[0]; kw += all.get(k)[1]; high = Math.max(high, all.get(k)[2]); }
                chargeSoFar.add(new float[] { at / n, kw / n, high });
            }
        }
        float key = t * 10000 + b + rr;
        if (chargeOf != s || chargeKey != key) {   // drawn many times a second, made once a reading
            chargeOf = s; chargeKey = key;
            List<float[]> q = new ArrayList<float[]>(chargeSoFar);
            float here = Math.max(0, (s.time - x.start) / 60000f);
            if (!Float.isNaN(s.powerKw) && (q.isEmpty() || here > q.get(q.size() - 1)[0])) q.add(new float[] { here, s.powerKw, s.powerKw });
            chargeTop = 0;
            for (float[] v : q) chargeTop = Math.max(chargeTop, v[2]);
            float span = Math.max(10, q.isEmpty() ? 0 : q.get(q.size() - 1)[0]), max = Math.max(1, chargeTop) * 1.12f;   // the first ten minutes fill up from the left
            chargeLine.reset(); chargeUnder.reset();
            for (int i = 0; i < q.size(); i++) {
                chargeX = l + (rr - 8 - l) * Math.max(0, q.get(i)[0]) / span; chargeY = b - (b - t) * Math.max(0, q.get(i)[1]) / max;
                if (i == 0) { chargeLine.moveTo(chargeX, chargeY); chargeUnder.moveTo(chargeX, b); }
                else chargeLine.lineTo(chargeX, chargeY);
                chargeUnder.lineTo(chargeX, chargeY);
            }
            if (!q.isEmpty()) { chargeUnder.lineTo(chargeX, b); chargeUnder.close(); }
        }
        hair(l, rr, b);
        if (chargeTop <= 0) return;
        text("최대 " + Format.num(chargeTop, chargeTop >= 100 ? 0 : 1) + " kW", rr, b + 32, 26, DIM, regular, Paint.Align.RIGHT);
        if (chargeShade == null || chargeColor != A + (int) key) {
            chargeColor = A + (int) key;
            chargeShade = new LinearGradient(0, t, 0, b, sk(tint(A, 0x58)), sk(tint(A, 0x06)), Shader.TileMode.CLAMP);
        }
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF000000); p.setShader(chargeShade); c.drawPath(chargeUnder, p); p.setShader(null);
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(3.4f); p.setColor(A); c.drawPath(chargeLine, p);
        p.setStyle(Paint.Style.FILL);
        end(chargeX, chargeY, 6, A);
    }

    /** the car's charge settings as a list on the left, the presets and places as tiles on the right */
    private void plan(final Snapshot s) {
        final Context ctx = getContext();
        final ChargePlan car = ChargePlan.fromCar(s);
        final boolean ok = CarWriter.allowed(ctx);
        float l = 44, rr = 760;
        item("충전 한도", "AC " + pct(car.acLimit) + "  ·  DC " + pct(car.dcLimit), l, rr, at(100), null);
        item("AC 충전 전류", cur(car.current), l, rr, at(158), null);
        boolean same = car.weekday != null && java.util.Arrays.equals(car.weekday, car.weekend);
        text("경부하 시간", l, at(216), 28, DIM, regular, Paint.Align.LEFT);
        text(Changes.window(car.weekday) + (car.weekday == null ? "" : same ? " every day" : " weekdays"), rr, at(216), 28, TEXT, medium, Paint.Align.RIGHT);
        if (car.offPeakMode >= 0) text(ChargePlan.modeName(car.offPeakMode), l, at(250), 26, DIM, regular, Paint.Align.LEFT);
        if (!same && car.weekend != null) text(Changes.window(car.weekend) + " weekends", rr, at(250), 28, TEXT, medium, Paint.Align.RIGHT);
        hair(l, rr, at(270));
        text("출발 시간", l, at(310), 28, DIM, regular, Paint.Align.LEFT);
        text(car.hasDepartures() ? fitW(Changes.dep(car.deps[0]), 520, 28) : Format.DASH, rr, at(310), 28, TEXT, medium, Paint.Align.RIGHT);
        if (car.hasDepartures()) text(car.deps[1].on ? fitW(Changes.dep(car.deps[1]), 520, 28) : "Second one off", rr, at(344), 28, car.deps[1].on ? TEXT : DIM, car.deps[1].on ? medium : regular, Paint.Align.RIGHT);
        hair(l, rr, at(364));
        text("배터리 컨디셔닝", l, at(412), 28, DIM, regular, Paint.Align.LEFT);
        if (car.conditioning < 0) text(Format.DASH, rr, at(412), 28, TEXT, medium, Paint.Align.RIGHT);
        else toggle(rr - 56, at(402) - 16, car.conditioning == 1, new Runnable() { public void run() {
                ChargePlan w = new ChargePlan();
                w.name = car.conditioning == 1 ? "Battery conditioning off" : "Battery conditioning on";
                w.conditioning = car.conditioning == 1 ? 0 : 1;
                open(car, w);
            } });
        hair(l, rr, at(440));

        final FullCharge fc = FullChargeControl.get(ctx);
        final boolean full = fc.active() || fc.once;
        String back = fc.active() ? FullCharge.limits(fc.back()) : "";
        text("이번만 100% 충전", l, at(482), 28, TEXT, medium, Paint.Align.LEFT);
        text(fitW(!full ? "충전 후 기존 한도로 복귀" : (fc.kind == FullCharge.MONTHLY ? "매월 완충" : "On")
            + (back.isEmpty() ? ": waiting for the car's limits" : ": back to " + back + " when full"), 540, 26), l, at(516), 26, DIM, regular, Paint.Align.LEFT);
        button(full ? "취소" : "시작", rr - 160, at(490) - 30, rr, at(490) + 30, false, full || ok, new Runnable() { public void run() {
            new Thread(new Runnable() { public void run() { if (full) FullChargeControl.cancel(ctx); else FullChargeControl.once(ctx); postInvalidate(); } }, "kilowatch-fullcharge").start();
        } });
        hair(l, rr, at(536));
        String ml = monthlyLine(fc, ok);
        text("매월 100% 충전", l, at(578), 28, TEXT, medium, Paint.Align.LEFT);
        text(fitW(ml, 600, 26), l, at(612), 26, fc.monthly && ml.startsWith("Needs") ? AMBER : DIM, regular, Paint.Align.LEFT);
        toggle(rr - 56, at(582) - 16, fc.monthly, new Runnable() { public void run() { FullChargeControl.setMonthly(ctx, !FullChargeControl.get(ctx).monthly); } });

        float d = roomy ? 0 : 24, L = 824, R = 1876 + E, pw = (R - L - 20) / 2;
        for (int i = 0; i < Plans.PRESETS; i++) {
            final ChargePlan pr = Plans.preset(ctx, i);
            final int k = i;
            float x = L + (i % 2) * (pw + 20), y = 64 + (i / 2) * (roomy ? 136 : 144);
            tile(x, y, x + pw, y + 120);
            text(fitW(pr.name, pw - 190, 34), x + 26, y + 52, 34, TEXT, medium, Paint.Align.LEFT);
            text(cur(pr.current) + " current", x + 26, y + 92, 28, DIM, regular, Paint.Align.LEFT);
            text(pr.acLimit + "%", x + pw - (planEdit ? 66 : 26), y + 78, 52, TEXT, light, Paint.Align.RIGHT);
            if (planEdit) { editable(x, y, x + pw, y + 120); pencil(x + pw - 30, y + 28, CYAN); }
            hit(x, y, x + pw, y + 120, new Runnable() { public void run() {
                if (planEdit) { presetIdx = k; presetEdit = Plans.preset(getContext(), k).copy(); } else open(car, pr);
            } });
        }
        text("충전 장소", L, 386 + d, 28, DIM, regular, Paint.Align.LEFT);
        button(planEdit ? "완료" : "편집", R - 150, 344 + d, R, 404 + d, planEdit, true, new Runnable() { public void run() { planEdit = !planEdit; } });
        if (planEdit) button("+ 장소 추가", R - 390, 344 + d, R - 166, 404 + d, false, Plans.own(ctx) < Plans.MAX_OWN, new Runnable() { public void run() {
            int k = Plans.add(ctx);
            if (k >= 0) { editPlace(k); editing = true; }
        } });
        else if (CarWriter.doing != 0) button(doing(ctx, CarWriter.doing), R - 440, 344 + d, R - 166, 404 + d, false, false, null);
        else if (CarWriter.stopped(ctx)) button(undo(ctx), R - 440, 344 + d, R - 166, 404 + d, true, ok && !popupBusy, new Runnable() { public void run() { resumeNow(); } });
        else button("V2L 및 유틸리티 모드", R - 476, 344 + d, R - 166, 404 + d, false, true, new Runnable() { public void run() { powerOpen = true; v2lTo = 0; utilityArmed = 0; } });
        final ChargePlan[] all = Plans.all(ctx);
        int n = all.length, cols = n <= 6 ? 3 : n <= 8 ? 4 : 5;
        float gap = 14, cw = (R - L - gap * (cols - 1)) / cols, ch = n <= 3 ? 112 : 80;
        for (int i = 0; i < n; i++) {
            final ChargePlan pl = all[i];
            final int k = i;
            boolean auto = i == n - 1 ? com.nemesis.kilowatch.core.Geofence.awayArmed(all) : com.nemesis.kilowatch.core.Geofence.hasSpot(pl);
            float x = L + (i % cols) * (cw + gap), y = 418 + d + (i / cols) * (ch + 10);
            tile(x, y, x + cw, y + ch);
            text(fitW(pl.name, cw - 44, 28), x + 20, y + (n <= 3 ? 48 : 35), 28, TEXT, medium, Paint.Align.LEFT);
            String rate = pl.tou.on ? touTag(pl) : Float.isNaN(pl.rate) ? "" : " · " + rateText(pl.rate);
            if (n > 3) rate = rate.replace("/kWh", "");   // no room, and the sum says it
            text(fitW("AC " + pct(pl.acLimit) + (rate.isEmpty() && n <= 3 ? " · " + cur(pl.current) + " current" : rate) + (auto ? " · auto" : ""), cw - 32, 26), x + 20, y + (n <= 3 ? 86 : 66), 26, DIM, regular, Paint.Align.LEFT);
            if (planEdit) { editable(x, y, x + cw, y + ch); pencil(x + cw - 26, y + 26, CYAN); }
            hit(x, y, x + cw, y + ch, new Runnable() { public void run() {
                if (planEdit) { editPlace(k); editing = true; } else open(car, pl);
            } });
        }
        String hint = planEdit ? "Tap a preset or place to change it" : CarWriter.stopped(ctx) ? CarWriter.limited(ctx) ? "Charge stopped: your limits are lowered until you unplug" : "Charge stopped"
            : ok ? "Tap a preset or place to send it to the car" : "Sending is off: switch it on in Settings";
        text(hint, L, low(614), 26, planEdit || ok && !CarWriter.stopped(ctx) ? DIM : AMBER, regular, Paint.Align.LEFT);
    }

    /** something to tap: ccNC's see-through card */
    private void tile(float l, float t, float rr, float b) {
        r.set(l, t, rr, b);
        glassy(r);
    }

    /**
     * The battery warming: an amber wave washes across the cells from the middle out, and
     * heat shimmers rise through the pack.
     */
    private void heatPack(float x0, float y0, float cw, float ch, float gap, int lit, long now) {
        float w = CELLS * cw + (CELLS - 1) * gap, h = 2 * ch + gap;
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < CELLS; col++) {
                boolean on = col < lit;
                double ph = now / 1600.0 * 2 * Math.PI - Math.abs(col - (CELLS - 1) / 2.0) * 0.7 - row * 0.4;
                float wave = 0.5f + 0.5f * (float) Math.sin(ph);
                r.set(x0 + col * (cw + gap), y0 + row * (ch + gap), x0 + col * (cw + gap) + cw, y0 + row * (ch + gap) + ch);
                p.setColor(0xFF120D08); c.drawRoundRect(r, 7, 7, p);   // cover the charge colours
                int a = ((int) ((on ? 150 : 45) + (on ? 90 : 45) * wave)) / 12 * 12;   // in steps, so the gradients can be kept
                if (on) glowRect(r, 7, 8 + 8 * wave, tint(0xFFFF8A2B, 0xAA));
                String key = "w" + (int) r.top + "," + (int) r.bottom + "," + a;
                Shader g = cardShaders.get(key);
                if (g == null) {
                    if (cardShaders.size() > 160) cardShaders.clear();
                    cardShaders.put(key, g = new LinearGradient(0, r.bottom, 0, r.top, tint(0xFFFF7A2A, a), tint(AMBER, a * 2 / 3), Shader.TileMode.CLAMP));
                }
                p.setShader(g);
                c.drawRoundRect(r, 7, 7, p);
                p.setShader(null); p.clearShadowLayer();
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(tint(AMBER, on ? 0xE6 : 0x66));
                c.drawRoundRect(r, 7, 7, p); p.setStyle(Paint.Style.FILL);
            }
        }
        c.save();
        c.clipRect(x0, y0, x0 + w, y0 + h);
        // shimmers: wavy strokes rising from the bottom of the pack, fading as they climb
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(3);
        for (int k = 0; k < 7; k++) {
            float t = (float) (((now / 2200.0) + k * 0.37) % 1.0);
            float x = x0 + 22 + k * (w - 44) / 6f;
            float yb = y0 + h - t * (h + 40), len = 46;
            path.reset();
            for (int i = 0; i <= 8; i++) {
                float yy = yb - len * i / 8f;
                float xx = x + 6 * (float) Math.sin(yy / 14.0 + k);
                if (i == 0) path.moveTo(xx, yy); else path.lineTo(xx, yy);
            }
            int a = (int) (200 * Math.sin(Math.PI * t));
            p.setColor(tint(0xFFFFE2B0, Math.max(0, a)));
            c.drawPath(path, p);
        }
        c.restore();
        p.setStyle(Paint.Style.FILL);
    }

    /** the battery in the car, on the Charging and Energy pages: five pairs of 20 % each, the last filled as far as the level goes; a slow wave and the next one coming up while charging */
    private void cells(Snapshot s, float x0, float y0, float w, float ch, float gap, int A, long now, boolean live, boolean v2l) {
        float cw = (w - (CELLS - 1) * gap) / CELLS, level = Float.isNaN(s.soc) ? 0 : Math.max(0, Math.min(100, s.soc)) / 100f * CELLS;
        int lit = (int) (level + 0.001f);
        float part = level - lit;   // of the pair after the full ones
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < CELLS; col++) {
                boolean on = col < lit;
                boolean filling = live && col == lit;
                boolean draining = v2l && col == lit - 1;
                float a = on ? 0.85f : filling ? 0.2f : 0.5f;
                if ((live || v2l) && on) {
                    int order = v2l ? (lit - 1 - col) : col;
                    double ph = ((now / (s.state == Snapshot.State.DC ? 2000.0 : 3200.0)) - order * 0.09) * 2 * Math.PI;
                    a = draining ? 0.73f + 0.12f * (float) Math.cos(ph) : 0.85f + 0.07f * (float) Math.sin(ph);
                } else if (filling) {
                    a = 0.25f + 0.09f * (float) Math.sin(now / 3200.0 * 2 * Math.PI);
                }
                r.set(x0 + col * (cw + gap), y0 + row * (ch + gap), x0 + col * (cw + gap) + cw, y0 + row * (ch + gap) + ch);
                if (on && (live || v2l)) glowRect(r, 7, 10, A);
                // the car is dark in a light theme too, so what's empty in it stays dark
                if (roomy && filling) a += 0.15f;
                plain = roomy || !(on || filling);
                p.setColor(on || filling ? tint(A, (int) (a * 255)) : 0x800E1A22);
                plain = false;
                c.drawRoundRect(r, 7, 7, p);
                p.clearShadowLayer();
                if (col == lit && part > 0.03f) {
                    c.save();
                    c.clipRect(r.left, r.top, r.left + cw * part, r.bottom);
                    plain = roomy; p.setColor(tint(A, 0xD8)); plain = false; c.drawRoundRect(r, 7, 7, p);
                    c.restore();
                }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); plain = roomy; p.setColor(tint(A, on ? 0xE6 : 0x55)); plain = false;
                c.drawRoundRect(r, 7, 7, p); p.setStyle(Paint.Style.FILL);
            }
        }
        if (heating(s)) { plain = true; heatPack(x0, y0, cw, ch, gap, Math.round(level), now); plain = false; }   // in the dark car, whatever the theme
    }

    private static final int CELLS = 5;   // 20 % each: easier to read at a glance than sixths (a tester, 2026-12-25)

    android.graphics.Bitmap carImg;
    boolean carTried;
    static final float CAR_L = 612, CAR_T = 222;
    private float portX = 1290, portY = 263;

    /**
     * The owner's own model, from the head unit's product: an EV6 (CVEV), an Ioniq 6 (CEEV), else the Ioniq 5. Every picture is
     * 760 x 391 with the body in the same place, so the cells fit each one; the charge port is where that car has it.
     */
    static String carFile() {
        String car = carShown != null ? carShown : PrecondControl.product();
        return car.startsWith("CVEV") ? "car_top_ev6.png" : car.startsWith("CEEV") ? "car_top_ioniq6.png" : "car_top.png";
    }

    static String carShown;   // the preview's choice

    private void carImage() {
        if (carImg == null && !carTried) {
            carTried = true;
            String file = carFile();
            boolean six = file.endsWith("ioniq6.png");   // its port sits further forward
            portX = six ? 1230 : 1290; portY = six ? 267 : 263;
            try {
                java.io.InputStream in = getContext().getAssets().open(file);
                try { carImg = android.graphics.BitmapFactory.decodeStream(in); } finally { in.close(); }
            } catch (Exception ignored) { }
        }
    }

    /** the top-down car (front to the left) with the battery lit inside the floor */
    private void car(Snapshot s, int A, long now, boolean live, boolean v2l) {
        // platform
        if (platform == null || platformColor != A) {
            platform = new RadialGradient(992, 560, 380, sk(tint(A, 0x50)), sk(tint(A, 0)), Shader.TileMode.CLAMP);
            platformColor = A;
        }
        p.setShader(platform);
        r.set(612, 500, 1372, 620); c.drawOval(r, p); p.setShader(null);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f);
        float[][] rings = { { 400, 66, 0x30 }, { 320, 52, 0x55 }, { 230, 36, 0x75 } };
        for (float[] g : rings) { p.setColor(tint(A, (int) g[2])); r.set(992 - g[0], 560 - g[1], 992 + g[0], 560 + g[1]); c.drawOval(r, p); }
        p.setStyle(Paint.Style.FILL);
        // the car: the maintainer's licensed renders (carFile, app/assets/NOTICE.md), front to the left, darkened
        carImage();
        if (carImg != null) {
            r.set(CAR_L, CAR_T, CAR_L + 760, CAR_T + 391);
            p.setShader(null); p.setColor(0xFFFFFFFF); p.setFilterBitmap(true);
            c.drawBitmap(carImg, null, r, p);
        }

        // centred on the car body: its outline in car_top.png spans rows 28-318 (centre 173 + CAR_T = 395)
        cells(s, 786, 306, 390, 86, 6, A, now, live, v2l);

        // cable to the charge port (rear right: top edge near the back), pulses while energy flows
        if (s.plugged || v2l) {
            path.reset(); path.moveTo(1432, 196); path.cubicTo(1400, 196, 1360, 226, portX, portY);
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(12); p.setColor(tint(A, live || v2l ? 0x44 : 0x18)); c.drawPath(path, p);
            p.setStrokeWidth(4); p.setColor(A); c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            if (live || v2l) {
                PathMeasure pm = new PathMeasure(path, false);
                float len = pm.getLength(), period = s.state == Snapshot.State.DC ? 600 : 1600;
                float ph = (now % (long) period) / period;
                float[] pos = new float[2];
                for (int k = 0; k < 3; k++) {
                    float f = (ph + k / 3f) % 1f;
                    pm.getPosTan((v2l ? 1 - f : f) * len, pos, null);
                    p.setColor(0xE6FFFFFF); c.drawCircle(pos[0], pos[1], 3, p);
                }
            }
            p.setColor(A); c.drawCircle(portX, portY, 6, p);
        }
    }

    private static String lim(int t) {
        return t > 0 ? "full to " + t + "% " : "";
    }

    /** title, line under it, status line */
    private String[] titles(Snapshot s) {
        if (held(s) && CarWriter.doing == CarWriter.STOPPING) return new String[] { "Stopping", "Checking that it stays stopped" };
        if (held(s) && CarWriter.doing == CarWriter.STARTING) return new String[] { "Starting", "차량 정보 기다리는 중" };
        if (held(s)) return new String[] { "Charging stopped", "Plugged in, until you resume" };
        String done = Format.doneAt(s);
        if (heating(s) && !s.charging && s.state != Snapshot.State.V2L) {
            return new String[] { "Warming the battery", (s.battTempC == Integer.MIN_VALUE ? "" : "Battery " + Format.temp(s, s.battTempC) + " · ")
                + "ready for fast charging when it's warm" };
        }
        switch (s.state) {
            case AC: return new String[] { "충전", "AC · " + lim(s.targetAc) + "at " + done };
            case DC: return new String[] { "Fast charging", "DC · " + lim(s.targetDc) + "at " + done };
            case WAITING: {
                com.nemesis.kilowatch.core.JustInTime.Plan sp = SmartCharge.active;
                if (sp != null) return new String[] { "스마트 충전", "Starts " + com.nemesis.kilowatch.core.Habits.clock(sp.startMin)
                    + " · ready by " + Format.clock(sp.ready) };
                return new String[] { "Scheduled", "Plugged in, waiting to start" };
            }
            case DONE: return new String[] { "Charge complete", "At your limit · unplug any time" };
            case STOPPED: return new String[] { "Charging stopped", "Stopped before your limit (code " + Math.max(s.stopCode, s.alarmCode) + ")" };
            case V2L: return new String[] { "V2L", "Powering devices" + (s.v2lStopSoc > 0 ? " · stops at " + s.v2lStopSoc + "%" : "") };
            case IDLE: if (s.utility) return new String[] { "유틸리티 모드", "Press the car's power button to end it" };
                return new String[] { "Parked", "Car on · climate running" };
            default: return s.utility ? new String[] { "유틸리티 모드", "Press the car's power button to end it" } : new String[] { "Ready to drive", "Not plugged in" };
        }
    }

    /** warming now: the car's indicator, or our request on its way */
    static boolean heating(Snapshot s) {
        Precondition.Phase ph = PrecondControl.state.phase;
        return Precondition.running(s) || ph == Precondition.Phase.STARTING || ph == Precondition.Phase.ON;
    }

    /**
     * While warming: the battery temperature on a bar from where it started to the
     * temperature the car stops heating at (Precondition.WARM_C), with the time left at the
     * rate seen so far, and a light running along the filled part.
     */
    private void warmBar(Snapshot s, Precondition pc, String what, long now) {
        float l = 154, rr = 502, y = 471, h = 4;
        text("Battery " + Format.temp(s, s.battTempC), l, 456, 24, TEXT, regular, Paint.Align.LEFT);
        text(Format.temp(s, Precondition.WARM_C), rr, 456, 24, GREY, regular, Paint.Align.RIGHT);
        r.set(l, y, rr, y + h);
        p.setColor(0xFF1C2833); c.drawRoundRect(r, h / 2, h / 2, p);
        float f = Math.max(0, pc.progress(s));
        r.set(l, y, l + Math.max(h, (rr - l) * f), y + h);
        p.setColor(tint(AMBER, 0xB0)); c.drawRoundRect(r, h / 2, h / 2, p);
        int m = pc.minutesLeft();
        String eta = f >= 1 ? " · warm" : m > 0 ? " · about " + Format.duration(m) : "";
        text(fitW((m > 0 && f < 1 ? what.replace("Conditioning · ", "").replace("heating", "Heating") : what) + eta, rr - l, 24), l, 504, 24, AMBER, regular, Paint.Align.LEFT);
    }

    /** the Precondition button: dark when off, amber when on, a heat icon before the word */
    private void precondButton(float l, float t, float rr, float b, boolean on, Runnable run) {
        r.set(l, t, rr, b);
        float rad = (b - t) / 2;
        if (on) {
            inked = true; p.setColor(AMBER); inked = false; c.drawRoundRect(r, rad, rad, p);
        } else {
            p.setColor(0xFF233040); c.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(tint(AMBER, 0x70));
            c.drawRoundRect(r, rad, rad, p); p.setStyle(Paint.Style.FILL);
        }
        String label = on ? "Preconditioning" : "Precondition";
        int fg = on ? 0xFF1A1206 : TEXT;
        p.setTextSize(32); p.setTypeface(medium);
        float tw = p.measureText(label), iw = 28, gap = 12;
        float x = (l + rr) / 2 - (tw + iw + gap) / 2, cy = (t + b) / 2;
        heatIcon(x, cy, iw, on ? fg : AMBER);
        text(label, x + iw + gap, cy + 11, 32, fg, medium, Paint.Align.LEFT);
        hit(l, t, rr, b, run);
    }

    /** three short wavy lines rising: heat */
    private void heatIcon(float x, float cy, float w, int color) {
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.4f); p.setStrokeCap(Paint.Cap.ROUND); p.setColor(color);
        for (int k = 0; k < 3; k++) {
            float xx = x + 3 + k * (w - 6) / 2f;
            path.reset();
            for (int i = 0; i <= 8; i++) {
                float yy = cy + 10 - 20 * i / 8f;
                float dx = 2.6f * (float) Math.sin(i / 8.0 * 2 * Math.PI);
                if (i == 0) path.moveTo(xx + dx, yy); else path.lineTo(xx + dx, yy);
            }
            c.drawPath(path, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    /** the conditioning line under the battery ring; [1] non-null when something is running */
    private static String[] conditioningLine(Snapshot s) {
        String heat = !Float.isNaN(s.heaterW) && s.heaterW >= 100 ? "heating " + Format.num(s.heaterW / 1000f, 1) + " kW" : null;
        String cool = !Float.isNaN(s.coolW) && s.coolW >= 100 ? "cooling " + Format.num(s.coolW / 1000f, 1) + " kW" : null;
        String run = heat != null ? heat : cool;
        if (s.condActive == 1) return new String[] { "Conditioning" + (run == null ? "" : " · " + run), "on" };
        if (run != null) return new String[] { "Battery " + run, "on" };
        if (s.condActive == 0) return new String[] { s.conditioning ? "Conditioning ready" : "Conditioning off", null };
        return new String[] { "", null };
    }

    /** label, big number, unit, two lines, two rows (label, value) */
    private String[] status(Snapshot s) {
        Sessions.Session cur = Monitor.sessions == null ? null : Monitor.sessions.current();
        String added = cur == null ? Format.DASH : Format.num(Math.max(cur.kwh, cur.shown), 1) + " kWh";
        if (cur != null && !Float.isNaN(cur.range0) && !Float.isNaN(cur.range1) && cur.range1 > cur.range0)
            added += " · +" + Format.dist(s, cur.range1 - cur.range0) + " " + Format.unit(s);   // range added
        switch (s.state) {
            case AC: case DC:
                return new String[] { s.powerEstimated ? "Charging · estimated" : "Charging status",
                    Format.num(s.powerKw, s.powerKw >= 100 ? 0 : 1), "kW",
                    "", s.derated ? "Power held back by the car" : "",   // the limit and the time are under the title
                    "Time remaining", Format.duration(s.minutesLeft), "Energy added", added };
            case V2L:
                return new String[] { "V2L output", Format.num(s.powerKw, 1), "kW", "", "",
                    "Stops at", s.v2lStopSoc > 0 ? s.v2lStopSoc + "%" : Format.DASH, "Time until then", Format.duration(s.v2lMinutesLeft) };
            case IDLE:
                return new String[] { "현재 사용", Format.num(s.climateW / 1000f, 1), "kW", "Climate", "while parked",
                    "Battery heating", Float.isNaN(s.heaterW) ? Format.DASH : Format.num(s.heaterW, 0) + " W",
                    "Electronics", Float.isNaN(s.electronicsW) ? Format.DASH : Format.num(s.electronicsW, 0) + " W" };
            default: {
                Sessions.Session last = lastSession();
                return new String[] { "최근 충전", last == null ? Format.DASH : Format.num(last.kwh, 1), "kWh",
                    last == null ? "No session yet" : Format.day(last.end) + ", " + Format.clock(last.end),
                    last == null ? "" : Format.pct(last.soc0) + " → " + Format.pct(last.soc1) + "%",
                    "AC limit", s.targetAc < 0 ? Format.DASH : s.targetAc + "%", "DC limit", s.targetDc < 0 ? Format.DASH : s.targetDc + "%" };
            }
        }
    }

    private static Sessions.Session lastSession() {
        if (Monitor.sessions == null) return null;
        List<Sessions.Session> h = Monitor.sessions.history();
        return h.isEmpty() ? null : h.get(h.size() - 1);
    }


    // ---------------------------------------------------------------- energy: where the power goes (core/Power)

    /** drivetrain, climate, electronics, battery care; told apart also with colour blindness, and always named beside */
    private static final int[] USE = { 0xFF2AA3C7, 0xFFC9851F, 0xFF8B7BEA, 0xFFD9597A, 0xFF8FA3AE };
    private static final float PACK_R = 520, PACK_T = 262, PACK_B = 384, FLOW_X = 852;
    private boolean flowing;                  // something moves on the page: draw at full rate
    private final Path[] ribbon = { new Path(), new Path(), new Path(), new Path() }, middle = { new Path(), new Path(), new Path(), new Path() };
    private final PathMeasure[] along = new PathMeasure[4];
    private final Shader[] ribbonShade = new Shader[4];
    private final boolean[] ribbonBack = new boolean[4];
    // the last ten minutes, made once per reading: the chart's line and fill
    private Path curve = new Path(), under = new Path();
    private Shader curveShade, underShade;
    private float curveAvg, curveX, curveY, peakX, peakY, peakKw;
    private final float[] dot = new float[2];
    private Snapshot flowOf, chartOf;         // the reading the paths were made for
    private float flowE = -1, chartE = -1;
    final float[] dotAt = new float[4], dotSpeed = new float[4];   // the lights on each ribbon: where, and how fast
    private long flowAt;
    private int[] chartScale = { 2, 0 };
    private boolean chartAny;

    /** one ribbon with its lights, or a thin line when nothing runs */
    private void stream(int i, boolean on, float[] w, float dt) {
        if (on) {
            p.setColor(0xFF000000); p.setShader(ribbonShade[i]); c.drawPath(ribbon[i], p); p.setShader(null);
            flowing = true;
            // lights along it: more power, faster; towards the battery on regen
            // they move on from where they are: taken from the clock at the speed of the moment, every
            // new reading made them jump. The speed itself eases, through standstill when it turns round
            float len = along[i].getLength(), kw = Math.abs(w[i]) / 1000f;
            float speed = Math.min(1.5f, 0.1f + 0.32f * (float) Math.sqrt(kw)) * (ribbonBack[i] ? -1 : 1);   // times along it a second
            dotSpeed[i] += (speed - dotSpeed[i]) * Math.min(1, dt * 4);
            dotAt[i] = ((dotAt[i] + dotSpeed[i] * dt) % 1 + 1) % 1;
            int color = ribbonBack[i] ? GREEN : USE[i];
            for (int k = 0; k < 5; k++) {
                float f = (dotAt[i] + k / 5f) % 1f;
                along[i].getPosTan(f * len, dot, null);
                int a = (int) (255 * Math.min(1, Math.min(f, 1 - f) * 7));
                p.setColor(tint(color, a / 3)); c.drawCircle(dot[0], dot[1], 7, p);
                p.setColor(tint(0xFFFFFFFF, a * 9 / 10)); c.drawCircle(dot[0], dot[1], 2.6f, p);
            }
        } else {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(LINE); c.drawPath(middle[i], p); p.setStyle(Paint.Style.FILL);
        }
    }

    /**
     * The Energy page in ccNC's look, in the screen's own pixels: the four once each, with what they use now and this drive beside each other
     * (the page of its own says it in two places), this drive on the right as on the Charging page, the last ten minutes on the wallpaper.
     */
    private void energy(Snapshot s) {
        float[] w = com.nemesis.kilowatch.core.Power.now(s), wh = s.driveWh;
        float key = E + 10000, l = 44, R = 1876 + E, L = 1420 + E, x1 = (roomy ? 748 : 690) + E / 2, top = low(520), bottom = low(616);
        flowing = false;
        if (chartOf != s || chartE != key) { history(s, l, R - 8, top, bottom); chartOf = s; chartE = key; }
        boolean back = w != null && s.usingW() < 0;

        // left: what it uses now, over the car
        text(w == null ? "에너지" : back ? "회생 제동" : "현재 사용", l, 112, 42, TEXT, medium, Paint.Align.LEFT);
        if (w != null) {
            float bw = text(Format.num(Math.abs(s.usingW()) / 1000f, 1), l - 6, 226, 120, back ? GREEN : TEXT, light, Paint.Align.LEFT);
            text("kW", l + bw + 8, 226, 42, back ? GREEN : DIM, regular, Paint.Align.LEFT);
        } else text("Shows while the car is on", l, 154, 28, DIM, regular, Paint.Align.LEFT);
        final float k = 0.84f, cx = l - 6, cy = roomy ? 238 : 258;   // the car as on the page of its own, moved and smaller
        carImage();
        long now = SystemClock.uptimeMillis();
        boolean charging = s.state == Snapshot.State.AC || s.state == Snapshot.State.DC, v2l = s.state == Snapshot.State.V2L;
        c.save(); c.translate(cx - 122 * k, cy - 205 * k); c.scale(k, k);
        if (carImg != null) { r.set(122, 205, 642, 472.5f); p.setColor(0xFFFFFFFF); p.setFilterBitmap(true); c.drawBitmap(carImg, null, r, p); }
        cells(s, 241, PACK_T, 266.5f, 58.8f, 4.1f, charging || v2l ? unthemed(accent(s)) : back ? GREEN : unthemed(CYAN), now, charging, v2l);
        c.restore();

        // the middle: the four, now and this drive
        if (flowOf != s || flowE != key) { ribbons(w, cx + (PACK_R - 4 - 122) * k, x1 + 28, 28, cy + ((PACK_T + PACK_B) / 2 - 205) * k); flowOf = s; flowE = key; }
        float dt = Math.min(100, now - flowAt) / 1000f, x = x1 + 28, a = x1 + (roomy ? 420 : 390), b = x1 + (roomy ? 600 : 560);
        flowAt = now;
        text("Now", a, 88, 28, DIM, regular, Paint.Align.RIGHT);
        text("이번 주행", b, 88, 28, DIM, regular, Paint.Align.RIGHT);
        for (int i = 0; i < 4; i++) {
            boolean on = w != null && Math.abs(w[i]) >= 10;
            float y = rowY(i);
            stream(i, on, w, dt);
            int color = !on ? GREY : ribbonBack[i] ? GREEN : USE[i];
            p.setColor(0xFF111B24); c.drawCircle(x, y, 28, p);
            p.setColor(tint(color, on ? 0x2C : 0x14)); c.drawCircle(x, y, 28, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(tint(color, on ? 0xFF : 0x66)); c.drawCircle(x, y, 28, p);
            useIcon(i, x, y, on ? TEXT : GREY);
            text(i == 0 && ribbonBack[0] && on ? "Regen" : com.nemesis.kilowatch.core.Power.NAMES[i], x + 56, y + 10, 28, TEXT, regular, Paint.Align.LEFT);
            // the motors come in whole kW, the rest finer
            text(w == null ? Format.DASH : Format.num(Math.abs(w[i]) / 1000f, i == 0 || !on ? 0 : 1) + " kW", a, y + 10, 28, on ? ribbonBack[i] ? GREEN : TEXT : GREY, medium, Paint.Align.RIGHT);
            text(wh == null ? Format.DASH : (wh[i] < 0 ? "\u2212" : "") + Format.num(Math.abs(wh[i]) / 1000f, 2) + " kWh", b, y + 10, 28, DIM, regular, Paint.Align.RIGHT);
            if (i < 3) hair(x + 56, b, y + (roomy ? 43 : 48));
        }
        if (wh != null) {   // so that the column adds up to the total
            float y = rowY(3) + (roomy ? 52 : 58);
            text(com.nemesis.kilowatch.core.Power.NAMES[4], x + 56, y + 8, 26, DIM, regular, Paint.Align.LEFT);
            text(Format.num(wh[4] / 1000f, 2) + " kWh", b, y + 8, 28, DIM, regular, Paint.Align.RIGHT);
        }

        // right: this drive, a number over a short list
        float total = wh == null ? Float.NaN : com.nemesis.kilowatch.core.Power.total(wh), km = Monitor.drives == null ? Float.NaN : Monitor.drives.km();
        boolean far = wh != null && !Float.isNaN(km);
        text("이번 주행" + (far ? " \u00b7 " + Format.num(s.miles ? km / 1.609344f : km, 1) + " " + Format.unit(s) : ""), R, 112, 28, DIM, regular, Paint.Align.RIGHT);
        float uw = wh == null ? 0 : text("kWh", R, 226, 42, DIM, regular, Paint.Align.RIGHT);
        text(wh == null ? "" : (total < -50 ? "\u2212" : "") + Format.num(Math.abs(total) / 1000f, 1), R - uw - 12, 226, 120, TEXT, light, Paint.Align.RIGHT);
        float y = 288, step = roomy ? 54 : 60;
        if (far && km >= 1.6f && total > 100) {   // under a mile says nothing yet
            float[] usual = usualKm();
            int pc = usual == null ? UNKNOWN : Math.round((total / 1000f / km / (usual[1] / usual[0]) - 1) * 100);
            String eff = Format.efficiency(s, km, total / 1000f);
            text("전비", L, y, 28, DIM, regular, Paint.Align.LEFT);
            float ew = text(eff, R, y, 28, tone(pc), medium, Paint.Align.RIGHT);
            if (pc != UNKNOWN && Math.abs(pc) >= 8) markEff(s, R - ew - 28, y - 10, pc);
            hair(L, R, y + 19); y += step;
        }
        float got = wh == null || Monitor.drives == null ? Float.NaN : Monitor.drives.regen();
        if (!Float.isNaN(got)) { line4("회생 에너지", "+" + Format.num(got / 1000f, 2) + " kWh", L, R, y); y += step; }
        String cost = climateCost(s);
        if (!cost.isEmpty()) { line4("Climate used", cost, L, R, y); y += step; }
        float left = com.nemesis.kilowatch.core.Energy.kwh(s.soc, capKwh());
        if (!Float.isNaN(left)) line4("배터리에 저장", "\u2248 " + Format.num(left, 1) + " kWh", L, R, y, false);

        // the last ten minutes, on the wallpaper
        text("최근 10분", l, low(500), 28, DIM, regular, Paint.Align.LEFT);
        float zero = top + (bottom - top) * chartScale[0] / (chartScale[0] - chartScale[1]);
        if (!chartAny) { text("Fills in while the car is on", (l + R) / 2, low(578), 28, DIM, regular, Paint.Align.CENTER); return; }
        hair(l, R - 8, zero);
        text("Average " + Format.num(curveAvg, curveAvg < 10 ? 1 : 0) + " kW" + (peakKw >= 5 ? " \u00b7 peak " + Format.num(peakKw, 0) : ""), R, low(500), 28, DIM, regular, Paint.Align.RIGHT);
        c.save(); c.clipRect(l, top - 10, R + 6, bottom + 10);
        p.setColor(0xFF000000); p.setShader(underShade); c.drawPath(under, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        p.setShader(curveShade); p.setStrokeWidth(12); p.setAlpha(0x26); c.drawPath(curve, p);
        p.setStrokeWidth(3.4f); p.setAlpha(0xFF); c.drawPath(curve, p);
        p.setShader(null); p.setStyle(Paint.Style.FILL); c.restore();
        end(curveX, curveY, 6, GLOW[2]);
        if (peakKw >= 5 && peakX < R - 68) end(peakX, peakY, 4, GLOW[1]);
    }

    /** a row of a short list, closer together than item's */
    private void line4(String a, String b, float l, float rr, float y) { line4(a, b, l, rr, y, true); }

    private void line4(String a, String b, float l, float rr, float y, boolean more) {
        text(a, l, y, 28, DIM, regular, Paint.Align.LEFT);
        text(b, rr, y, 28, TEXT, medium, Paint.Align.RIGHT);
        if (more) hair(l, rr, y + 19);
    }

    /** what climate has used on this drive, as range (core/Drives) */
    private String climateCost(Snapshot s) {
        if (!s.carOn || Monitor.drives == null) return "";
        float km = Drives.climateKm(s.driveWh, Monitor.drives.km(), usualKm()), v = s.miles ? km / 1.609344f : km;
        return v < 0.1f ? "" : "\u2248 " + Format.num(v, v < 9.95f ? 1 : 0) + " " + Format.unit(s) + " of range";
    }

    /** the end of a line: a ring in its colour round a light middle */
    private void end(float x, float y, float size, int color) {
        p.setColor(tint(color, 0x44)); c.drawCircle(x, y, size * 2.2f, p);
        p.setColor(color); c.drawCircle(x, y, size + 1.5f, p);
        p.setColor(0xFFF2FBFE); c.drawCircle(x, y, size - 1, p);
    }

    private float rowY(int i) { return 142 + i * (roomy ? 86 : 96); }

    private static String share(float part, float sum) {
        float v = sum <= 0 ? 0 : part / sum * 100;
        return v > 0 && v < 1 ? "<1%" : Math.round(v) + "%";
    }

    /**
     * from the battery (x0, around mid) to the icons (in a column at ix, ir in radius): each ribbon opens out into a collar around
     * its icon and closes behind it (Nick, 2026-12-26: it used to stop flat against it)
     */
    private void ribbons(float[] w, float x0, float ix, float ir, float mid) {
        float sum = 0;
        if (w != null) for (float x : w) sum += Math.abs(x);
        float[] th = new float[4];
        float used = 0;
        for (int i = 0; i < 4; i++) { th[i] = sum <= 0 ? 3 : Math.max(3, 62 * Math.abs(w[i]) / sum); used += th[i]; }
        float ro = ir + 6, x1 = ix - ro * 1.9f, gap = 9, y = mid - (used + 3 * gap) / 2, m = (x0 + x1) / 2 + 20;
        for (int i = 0; i < 4; i++) {
            float a = y, b = y + th[i], cy = rowY(i), half = th[i] / 2;
            y = b + gap;
            // where its edges touch the collar, and which way they run there: a thin one opens out, a thick one runs on over it
            double at = Math.toRadians(48 + 40 * Math.min(1, half / 31));
            float sn = (float) Math.sin(at), cs = (float) Math.cos(at), tx = ix - ro * cs, ty = ro * sn, d = (tx - x1) * 0.55f;
            ribbon[i] = new Path();
            ribbon[i].moveTo(x0, a); ribbon[i].cubicTo(m, a, m, cy - half, x1, cy - half);
            ribbon[i].cubicTo(x1 + d, cy - half, tx - sn * d * 0.6f, cy - ty + cs * d * 0.6f, tx, cy - ty);
            double from = Math.PI + at, step = (2 * Math.PI - 2 * at) / 4, q = 4 / 3.0 * Math.tan(step / 4) * ro;   // round behind the icon
            for (int n = 0; n < 4; n++) {
                double u = from + n * step, v = u + step;
                ribbon[i].cubicTo((float) (ix + ro * Math.cos(u) - q * Math.sin(u)), (float) (cy + ro * Math.sin(u) + q * Math.cos(u)),
                    (float) (ix + ro * Math.cos(v) + q * Math.sin(v)), (float) (cy + ro * Math.sin(v) - q * Math.cos(v)),
                    (float) (ix + ro * Math.cos(v)), (float) (cy + ro * Math.sin(v)));
            }
            ribbon[i].cubicTo(tx - sn * d * 0.6f, cy + ty - cs * d * 0.6f, x1 + d, cy + half, x1, cy + half);
            ribbon[i].cubicTo(m, cy + half, m, b, x0, b); ribbon[i].close();
            middle[i] = new Path();
            middle[i].moveTo(x0, (a + b) / 2); middle[i].cubicTo(m, (a + b) / 2, m, cy, x1, cy); middle[i].lineTo(ix - ir, cy);
            along[i] = new PathMeasure(middle[i], false);
            ribbonBack[i] = w != null && w[i] < 0;
            int color = ribbonBack[i] ? GREEN : USE[i];
            ribbonShade[i] = new LinearGradient(x0, 0, ix, 0, tint(color, 0x58), tint(color, 0xD0), Shader.TileMode.CLAMP);
        }
    }

    /** a wheel, a fan, a chip, a battery with a heart line; within 15 of the middle */
    private void useIcon(int i, float x, float y, int color) {
        if (i == 4) { heatIcon(x - 12, y, 24, color); return; }   // lost as heat
        if (words != null) { sprite(6 + i, x, y, color); return; }
        p.setColor(color); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f); p.setStrokeCap(Paint.Cap.ROUND);
        if (i == 0) {
            c.drawCircle(x, y, 14, p); c.drawCircle(x, y, 4, p);
            for (int k = 0; k < 5; k++) { double a = Math.PI * 2 / 5 * k - Math.PI / 2; float cs = (float) Math.cos(a), sn = (float) Math.sin(a); c.drawLine(x + cs * 4, y + sn * 4, x + cs * 14, y + sn * 14, p); }
        } else if (i == 1) {
            c.drawCircle(x, y, 2.5f, p);
            for (int k = 0; k < 4; k++) {
                double a = Math.PI / 2 * k; float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                path.reset(); path.moveTo(x + cs * 3, y + sn * 3);
                path.cubicTo(x + cs * 8 - sn * 10, y + sn * 8 + cs * 10, x + cs * 17 - sn * 6, y + sn * 17 + cs * 6, x + cs * 14 + sn * 2, y + sn * 14 - cs * 2);
                path.cubicTo(x + cs * 10 + sn * 2, y + sn * 10 - cs * 2, x + cs * 6, y + sn * 6, x + cs * 3, y + sn * 3);
                c.drawPath(path, p);
            }
        } else if (i == 2) {
            r.set(x - 9, y - 9, x + 9, y + 9); c.drawRoundRect(r, 3, 3, p);
            for (int k = -1; k <= 1; k++) {
                c.drawLine(x + k * 5, y - 14, x + k * 5, y - 9, p); c.drawLine(x + k * 5, y + 9, x + k * 5, y + 14, p);
                c.drawLine(x - 14, y + k * 5, x - 9, y + k * 5, p); c.drawLine(x + 9, y + k * 5, x + 14, y + k * 5, p);
            }
        } else {
            r.set(x - 15, y - 9, x + 11, y + 9); c.drawRoundRect(r, 4, 4, p);
            c.drawLine(x + 15, y - 3, x + 15, y + 3, p);
            c.drawLine(x - 10, y, x - 6, y, p); c.drawLine(x - 6, y, x - 3, y - 5, p); c.drawLine(x - 3, y - 5, x, y + 5, p); c.drawLine(x, y + 5, x + 2, y, p); c.drawLine(x + 2, y, x + 6, y, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    /** teal to lime, for the chart's line and the efficiency gauge */
    private static final int[] GLOW = { 0xFF2AA3C7, 0xFF3FC9A0, 0xFFC6E84E };

    // ---------------------------------------------------------------- good or bad, against the owner's own usual

    /** much worse than usual; amber is worse, green better, and always with an arrow and in words */
    static final int BAD = 0xFFFFA294;
    private static final int UNKNOWN = Integer.MIN_VALUE;

    /** more (+) or less (-) than usual, in %, of something better small: energy per mile, a price */
    private static int tone(int pc) { return pc == UNKNOWN ? TEXT : pc >= 25 ? BAD : pc >= 8 ? AMBER : pc <= -8 ? GREEN : TEXT; }

    /** up, down, or a dash for about usual; 16 wide from x, its middle at y */
    private void mark(float x, float y, int pc) { mark(x, y, pc, false); }

    /** beside an efficiency: the arrow goes the way that number went (more mi/kWh is less energy; kWh/100 km goes with it) */
    private void markEff(Snapshot s, float x, float y, int pc) { mark(x, y, pc, s.miles); }

    private void mark(float x, float y, int pc, boolean turned) {
        p.setColor(Math.abs(pc) < 8 ? CYAN : tone(pc)); p.setStyle(Paint.Style.FILL);
        if (Math.abs(pc) < 8) { r.set(x + 1, y - 2, x + 15, y + 2); c.drawRoundRect(r, 2, 2, p); return; }
        float d = pc > 0 != turned ? 1 : -1;
        if (words != null) { sprite(d > 0 ? 10 : 11, x + 8, y, tone(pc)); return; }
        path.reset(); path.moveTo(x, y + 6 * d); path.lineTo(x + 16, y + 6 * d); path.lineTo(x + 8, y - 7 * d); path.close();
        c.drawPath(path, p);
    }

    /** the verdict: an arrow and words in a pill of its colour */
    private void badge(float l, float t, int pc, String say) {
        p.setTextSize(26); p.setTypeface(medium);
        float w = p.measureText(say) + 60;
        int color = Math.abs(pc) < 8 ? CYAN : tone(pc);
        r.set(l, t, l + w, t + 44);
        p.setStyle(Paint.Style.FILL); p.setColor(tint(color, 0x1E)); c.drawRoundRect(r, 22, 22, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(tint(color, 0x77)); c.drawRoundRect(r, 22, 22, p);
        mark(l + 18, t + 22, pc);
        text(say, l + 44, t + 31, 26, color, medium, Paint.Align.LEFT);
    }

    private static String used(int pc) { return Math.abs(pc) < 8 ? "About your usual" : "Used " + Math.abs(pc) + "% " + (pc > 0 ? "more" : "less") + " than usual"; }

    /** what is usual for a drive: its regular trip's other drives, else all driving; null: too few */
    private float[] usualFor(Drives.Drive d) {
        float[] same = Trips.usual(Trips.of(routes(), d), d);
        return same != null ? same : Drives.usual(Monitor.drives.history(), d, 480);
    }

    private static int against(float[] usual, Drives.Drive d) { return usual == null || d.km() < 1.6f ? UNKNOWN : Trips.more(usual, d); }

    private Shader glowAcross(float l, float rr) {
        String key = "a" + (int) l + "," + (int) rr;
        Shader g = cardShaders.get(key);
        if (g == null) cardShaders.put(key, g = new LinearGradient(l, 0, rr, 0, GLOW, null, Shader.TileMode.CLAMP));
        return g;
    }

    /** efficiency from 1 to 6 mi/kWh, right is better in either unit; the usual marked under it (NaN: none) */
    private void effGauge(Snapshot s, float x, float end, float y, float kmPerKwh, float usual) {
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF0F1D24); r.set(x, y, end, y + 22); c.drawRoundRect(r, 5, 5, p);
        if (!Float.isNaN(kmPerKwh)) {
            float at = gauge(x, end, kmPerKwh);
            p.setShader(glowAcross(x, end)); r.set(x, y, Math.max(x + 6, at), y + 22); c.drawRoundRect(r, 5, 5, p); p.setShader(null);
            p.setColor(0x66070D11);
            for (int k = 1; k < 10; k++) { float g = x + (end - x) * k / 10; if (g < at - 3) c.drawRect(g, y, g + 1.5f, y + 22, p); }
            p.setColor(0xFFF2FBFE); if (words != null) usualAt(at, y - 5, y + 27); else { r.set(at - 2, y - 5, at + 2, y + 27); c.drawRoundRect(r, 2, 2, p); }
        }
        if (Float.isNaN(usual)) return;
        float at = gauge(x, end, usual);
        p.setColor(DIM); c.drawRect(at - 1, y + 22, at + 1, y + 30, p);
        String u = "usual " + Format.efficiency(s, usual, 1).split(" ")[0];
        p.setTextSize(24); p.setTypeface(regular);
        float half = p.measureText(u) / 2;
        text(u, Math.max(x + half, Math.min(end - half, at)), y + 50, 24, DIM, regular, Paint.Align.CENTER);
    }

    /** a big number and its unit; returns where it ends */
    private float hero(String v, String unit, float x, float y) {
        float w = text(v, x - 3, y, 88, TEXT, light, Paint.Align.LEFT);
        return x + w + 10 + text(unit, x + w + 10, y, 32, DIM, regular, Paint.Align.LEFT);
    }

    private static String[] halves(String v) { int i = v.indexOf(' '); return i < 0 ? new String[] { v, "" } : new String[] { v.substring(0, i), v.substring(i + 1) }; }

    /** a slimmer row for the glass cards */
    private void line(String a, String b, float y, int color) {
        text(a, 160, y, 26, DIM, regular, Paint.Align.LEFT);
        text(b, 608, y, 26, color, regular, Paint.Align.RIGHT);
        p.setColor(0xFF16292F); thin(160, y + 13, 608, y + 14);
    }

    /** a fine grid behind a chart */
    private void grid(float l, float t, float rr, float b, int across, int down) {
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF13262E);
        for (int k = 0; k <= across; k++) { float x = l + (rr - l) * k / across; c.drawRect(x, t, x + 1, b, p); }
        for (int k = 0; k <= down; k++) { float y = t + (b - t) * k / down; thin(l, y, rr, y + 1); }
    }

    private int usualN = -1;
    private float[] usualIs;

    /** {km, kWh} over about the last 300 miles: from the drive log, until it has enough from the charges */
    private float[] usualKm() {
        List<Sessions.Session> h = Monitor.sessions == null ? null : Monitor.sessions.history();
        int n = (h == null ? 0 : h.size()) + (Monitor.drives == null ? 0 : Monitor.drives.history().size());
        if (n != usualN) {
            usualN = n;
            float[] d = Monitor.drives == null ? null : com.nemesis.kilowatch.core.Drives.usual(Monitor.drives.history(), null, 480);
            usualIs = d != null ? new float[] { d[0], (d[1] + d[2] + d[3] + d[4] + d[5]) / 1000f } : h == null ? null : Sessions.recent(h, capKwh(), 480);
        }
        return usualIs;
    }

    private static float gauge(float l, float end, float kmPerKwh) {
        return l + (end - l) * Math.max(0, Math.min(1, (kmPerKwh / 1.609344f - 1) / 5));
    }

    /** the paths for the chart: past points only slide left, they never change */
    private void history(Snapshot s, float l, float end, float top, float bottom) {
        List<float[]> q = Monitor.power.points(s.time);
        int n = q.size();
        chartAny = n > 1;
        if (!chartAny) { chartScale = new int[] { 2, 0 }; return; }
        float up = 0, down = 0, all = 0, ms = com.nemesis.kilowatch.core.Power.WINDOW_MS; int peak = -1, in = 0;
        for (int i = 0; i < n; i++) {
            float[] a = q.get(i);
            if (a[0] > ms) continue;
            up = Math.max(up, a[5]); down = Math.max(down, -a[5]); all += a[5]; in++;
            if (i < n - 1 && (peak < 0 || a[5] > q.get(peak)[5])) peak = i;   // not the one still being averaged
        }
        chartScale = Monitor.power.steady(up, down, s.time);
        curveAvg = in == 0 ? 0 : all / in;
        float k = (bottom - top) / (chartScale[0] - chartScale[1]), zero = top + chartScale[0] * k;
        float[] xs = new float[n], ys = new float[n];
        for (int i = 0; i < n; i++) { xs[i] = end - (end - l) * q.get(i)[0] / ms; ys[i] = zero - q.get(i)[5] * k; }
        curve = smooth(new Path(), xs, ys);
        under = smooth(new Path(), xs, ys);
        under.lineTo(xs[n - 1], zero); under.lineTo(xs[0], zero); under.close();
        curveX = xs[n - 1]; curveY = ys[n - 1];
        peakKw = peak < 0 ? 0 : q.get(peak)[5];
        if (peak >= 0) { peakX = xs[peak]; peakY = ys[peak]; }
        curveShade = new LinearGradient(l, 0, end, 0, new int[] { sk(GLOW[0]), sk(GLOW[1]), sk(GLOW[2]) }, null, Shader.TileMode.CLAMP);
        float z = Math.max(0.02f, Math.min(0.98f, (zero - top) / (bottom - top)));   // fading towards the line from both sides
        underShade = new LinearGradient(0, top, 0, bottom, new int[] { 0x903FC9A0, 0x103FC9A0, 0x704CC38A }, new float[] { 0, z, 1 }, Shader.TileMode.CLAMP);
    }

    /** a line through every point that never swings past them (level at each turn), whatever their spacing */
    private static Path smooth(Path to, float[] x, float[] y) {
        int n = y.length;
        float[] d = new float[n], m = new float[n];   // slope to the next point, slope at each
        for (int i = 0; i < n - 1; i++) d[i] = x[i + 1] - x[i] < 0.01f ? 0 : (y[i + 1] - y[i]) / (x[i + 1] - x[i]);
        for (int i = 1; i < n - 1; i++) m[i] = d[i - 1] * d[i] <= 0 ? 0 : 2 * d[i - 1] * d[i] / (d[i - 1] + d[i]);
        to.moveTo(x[0], y[0]);
        for (int i = 1; i < n; i++) {
            float h = (x[i] - x[i - 1]) / 3;
            to.cubicTo(x[i - 1] + h, y[i - 1] + m[i - 1] * h, x[i] - h, y[i] - m[i] * h, x[i], y[i]);
        }
        return to;
    }

    // ---------------------------------------------------------------- plan: what the car has, presets, places

    int page;   // 0 charging, 1 plan, 2 history, 3 settings, 4 energy
    boolean editing;            // the places editor (page 1)
    Sessions.Session session;   // a history row opened (page 2)
    boolean sessionFromCharging; // opened from the Charging page's last session card: Back goes there
    // a change is sent straight away; a short popup says what the car took (read back)
    String popupTitle;                 // null: no popup (package-visible for the preview)
    private List<String> popupLines;
    private boolean popupBusy;
    private long popupUntil, popupAt;
    private int placeIdx;
    private int deleteArmed = -1;   // a place's Delete tapped once
    int placeSheet;                 // the place's off-peak (1) or departures (2) sheet is open (places editor)
    int touIdx;                     // the time window shown there
    boolean costEdit;               // the place's cost sheet is open (places editor)
    int presetIdx = -1;             // a quick preset's edit sheet is open (Plan page)
    ChargePlan presetEdit;
    boolean tonightOpen;            // tonight's Smart charging plan (Charging page, Settings)
    boolean planEdit;               // Plan page edit mode: a preset or place opens to change instead of sending
    ChargePlan edit;

    private static String pct(int v) { return v > 0 ? v + "%" : Format.DASH; }

    private static String cur(int v) { return v >= 0 && v < 3 ? ChargePlan.CURRENT[v] : Format.DASH; }

    /** a cost per kWh in words: "free" or "$0.17/kWh" */
    /** a rate for a text box, always with a decimal point ("0.14") */
    private static String num(float r) {
        return String.format(java.util.Locale.US, Math.round(r * 1000) % 10 == 0 ? "%.2f" : "%.3f", r);
    }

    static String rateText(float r) {
        return TimeOfUse.rateText(r);
    }

    /** a name cut to n characters with an ellipsis */
    private static String fit(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    /** the monthly full charge's line under its switch */
    private static String monthlyLine(FullCharge fc, boolean allowed) {
        if (!fc.monthly) return "The owner's manual recommends it, on AC.";
        if (fc.kind == FullCharge.MONTHLY) return "Now: AC limit 100% until full, then back to " + FullCharge.limits(fc.back()) + ".";
        if (!allowed) return "Needs “Let Kilowatch change charge settings” on.";
        long n = fc.nextDue();
        if (n <= System.currentTimeMillis())
            return fc.monthlyWindow(System.currentTimeMillis()) ? "Due: the AC limit goes to 100% until the battery is full."
                : "Due: waits for a place's free hours, then 100% on AC.";
        return "Next " + FullCharge.day(n) + ": AC limit to 100% until full, then back.";
    }

    private void resumeNow() {
        final Context ctx = getContext();
        run(CarWriter.limited(ctx) ? "Putting your limits back" : "Starting the charge", new Task() { public List<String> run() {
            return one(CarWriter.resume(ctx, "the car's screen"));
        } });
    }

    /** stopped by the car's own request, and still plugged in: Resume comes before anything else there */
    private boolean held(Snapshot s) { return s.plugged && !s.charging && CarWriter.cancelled(getContext()); }

    /** the button while a stop or a resume is under way */
    private static String doing(Context ctx, int what) { return what == CarWriter.STOPPING ? "Stopping\u2026" : CarWriter.limited(ctx) ? "Putting limits back\u2026" : "Starting\u2026"; }

    /** what undoes a stop: a start, or the limits it lowered back */
    private static String undo(Context ctx) { return CarWriter.limited(ctx) ? "기존 한도 복원" : "충전 재개"; }

    /** Stop charging, straight away (CarWriter.stop) */
    private void stopNow() {
        final Context ctx = getContext();
        run("Stopping the charge", new Task() { public List<String> run() {
            List<String> l = one(CarWriter.stop(ctx, "the car's screen", true));
            if (l.get(0).startsWith("Limit lowered")) l.add("Your limits go back when you unplug, or with “Put limits back”.");
            return l;
        } });
    }

    /** a charging inlet seen head-on: round with a flat top, two large pins above, a small one below */
    private void socket(float x, float y, int color) {
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f);
        // the inlet's outline: round, with the flat top a J1772/CCS inlet has
        r.set(x - 11, y - 11, x + 11, y + 11);
        path.reset();
        path.arcTo(r, -50, 280, true);
        path.close();
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(x - 4.2f, y - 2.6f, 2.4f, p);
        c.drawCircle(x + 4.2f, y - 2.6f, 2.4f, p);
        c.drawCircle(x, y + 4.6f, 1.9f, p);
    }

    private void portDoor(final boolean close) {
        final Context ctx = getContext();
        run("Charge port", new Task() { public List<String> run() { return one(close ? ChargePort.close(ctx) : ChargePort.open(ctx)); } });
    }

    /** sends a plan (preset, place, a setting) straight away; the popup shows what the car took */
    private void open(ChargePlan car, ChargePlan want) {
        final Changes ch = Changes.between(car, want);
        final String name = ch.result.name == null || ch.result.name.isEmpty() ? "설정" : ch.result.name;
        final Context ctx = getContext();
        if (!CarWriter.allowed(ctx)) {
            show(name, one("Not sent: switch on “Let Kilowatch change charge settings” in Settings."), 6000);
            return;
        }
        if (ch.none()) {
            List<String> l = one("The car already has these settings.");
            for (String sk : ch.skipped) l.add("Left out: " + sk + ".");
            show(name, l, 4000);
            return;
        }
        run(name, new Task() { public List<String> run() {
            List<String> res = CarWriter.send(ctx, new HevSource(), ch);
            for (String sk : ch.skipped) res.add("Left out: " + sk + ".");
            ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("lastPlan", ch.result.name).apply();
            if (Monitor.sessions != null) Monitor.sessions.place = ch.result.name;
            return res;
        } });
    }

    private interface Task { List<String> run(); }

    private static List<String> one(String line) {
        List<String> l = new ArrayList<String>();
        l.add(line);
        return l;
    }

    /** "Sending…" until the task is done, then its lines for a few seconds */
    private void run(final String title, final Task t) {
        if (popupBusy) return;   // one at a time: a second tap while sending does nothing
        if (popupTitle == null) popupAt = SystemClock.uptimeMillis();
        popupTitle = title;
        popupLines = null;
        popupBusy = true;
        new Thread(new Runnable() {
            public void run() {
                List<String> r;
                try { r = t.run(); } catch (Throwable e) { r = one("Couldn't send: " + HevSource.root(e)); }
                show(title, r, 5000 + 1500 * Math.max(0, r.size() - 1));
            }
        }, "kilowatch-send").start();
    }

    void show(String title, List<String> lines, long ms) {
        if (popupTitle == null) popupAt = SystemClock.uptimeMillis();
        popupTitle = title;
        popupLines = lines;
        popupBusy = false;
        popupUntil = System.currentTimeMillis() + ms;
        postInvalidate();
        postInvalidateDelayed(ms + 50);
    }

    /** the popup: top centre, over the page, gone after a few seconds or on a tap */
    private void popup() {
        if (!popupBusy && System.currentTimeMillis() > popupUntil) { popupTitle = null; return; }
        List<String> lines = popupLines == null ? new ArrayList<String>() : popupLines;
        float h = 76 + (popupBusy ? 34 : 0);
        p.setTextSize(26); p.setTypeface(regular);
        for (String l : lines) h += wrapHeight(l, 740, 26) + 4;
        float k = animations ? Math.min(1, (SystemClock.uptimeMillis() - popupAt) / 180f) : 1;
        if (k < 1) postInvalidateDelayed(16);
        c.save();
        c.translate(0, -18 * (1 - k) * (1 - k));
        cover(560, 24, 1360, 24 + h);
        r.set(560, 24, 1360, 24 + h);
        p.setColor(0x66000000); r.offset(0, 6); c.drawRoundRect(r, 18, 18, p); r.offset(0, -6);   // shadow
        p.setColor(0xFF131D27); c.drawRoundRect(r, 18, 18, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(popupBusy ? 0xFF2A4A57 : tint(CYAN, 0x90));
        c.drawRoundRect(r, 18, 18, p); p.setStyle(Paint.Style.FILL);
        text(popupBusy ? popupTitle + "…" : popupTitle, 592, 66, 30, TEXT, regular, Paint.Align.LEFT);
        float y = 104;
        if (popupBusy) text("Sending, then reading back what the car took", 592, y, 24, DIM, regular, Paint.Align.LEFT);
        for (String l : lines) y = wrap(l, 592, y, 740, 26, CYAN) + 4;
        c.restore();
        if (!popupBusy) hit(560, 24, 1360, 24 + h, new Runnable() { public void run() { popupTitle = null; } });
    }

    // ---------------------------------------------------------------- places editor

    private void editPlace(int i) {
        if (i != placeIdx) deleteArmed = -1;
        placeIdx = i;
        edit = Plans.place(getContext(), i);
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    /** one step of a departure's climate temperature; from the app's default when the car's isn't a coded one */
    static int stepTemp(int t, int d) {
        return ChargePlan.tempOk(t) ? clamp(t + d, ChargePlan.TEMP_MIN, ChargePlan.TEMP_MAX) : ChargePlan.TEMP_DEFAULT;
    }

    private static int addMin(int m, int d) { return ((m + d) % 1440 + 1440) % 1440; }

    private static final int PLACE_ROWS = 6;
    private int placesFrom, placeSeen = -1;

    private void places(Snapshot s) {
        final ChargePlan car = ChargePlan.fromCar(s);
        card(128, 24, 560, 696);
        text("충전 장소", 160, 84, 34, TEXT, light, Paint.Align.LEFT);
        final Context ctx = getContext();
        button("+ Add", 404, 42, 536, 102, false, Plans.own(ctx) < Plans.MAX_OWN, new Runnable() { public void run() {
            int k = Plans.add(ctx);
            if (k >= 0) editPlace(k);
        } });
        final int n = Plans.count(ctx);
        // six rows; with more places the last row turns to the next ones
        final boolean more = n > PLACE_ROWS;
        final int each = more ? PLACE_ROWS - 1 : PLACE_ROWS;
        if (placeIdx != placeSeen) { placeSeen = placeIdx; placesFrom = more ? placeIdx / each * each : 0; }   // the chosen one shows
        if (!more || placesFrom >= n) placesFrom = 0;
        if (more) button("More places", 152, 116 + each * 62, 536, 116 + each * 62 + 56, false, true, new Runnable() { public void run() {
            placesFrom = placesFrom + each < n ? placesFrom + each : 0;
        } });
        for (int i = placesFrom; i < Math.min(n, placesFrom + each); i++) {
            final int k = i;
            ChargePlan pl = i == placeIdx ? edit : Plans.place(ctx, i);
            float t = 116 + (i - placesFrom) * 62;
            r.set(152, t, 536, t + 56);
            boolean on = i == placeIdx;
            // as the settings' sections: a bar at the one that's open
            if (on) { wash(r, 0); r.set(152, t + 10, 158, t + 46); p.setColor(CYAN); c.drawRoundRect(r, 3, 3, p); }
            text(fit(pl.name, 20), 172, t + 37, 26, TEXT, regular, Paint.Align.LEFT);
            p.setTextSize(26); p.setTypeface(regular);
            float left = 324 - p.measureText(fit(pl.name, 20));   // no room for both: the limit alone
            String cost = (pl.tou.on ? (pl.tou.more.isEmpty() && pl.tou.rate <= 0 ? "free hrs · " : pl.tou.more.size() + 2 + " rates · ") : Float.isNaN(pl.rate) ? "" : rateText(pl.rate) + " · ") + pct(pl.acLimit);
            p.setTextSize(24);
            text(p.measureText(cost) > left ? pct(pl.acLimit) : cost, 516, t + 37, 24, DIM, regular, Paint.Align.RIGHT);
            hit(152, t, 536, t + 56, new Runnable() { public void run() { editPlace(k); } });
        }
        spot();

        final ChargePlan e = edit;
        card(584, 24, 1896 + E, 696);
        text(e.name, 616, 84, 34, TEXT, light, Paint.Align.LEFT);
        button("Rename", 1724 + E, 42, 1864 + E, 102, false, true, new Runnable() { public void run() {
            ask("Name", e.name, InputType.TYPE_CLASS_TEXT, new Answer() { public void got(String v) { if (!v.isEmpty()) e.name = v; } });
        } });
        final boolean other = Plans.isElse(ctx, placeIdx);
        if (!other) {
            final boolean armed = deleteArmed == placeIdx;
            button(armed ? "Tap to delete" : "삭제", armed ? 1488 + E : 1568 + E, 42, 1708 + E, 102, false, true, new Runnable() { public void run() {
                if (deleteArmed != placeIdx) { deleteArmed = placeIdx; return; }
                deleteArmed = -1;
                Plans.delete(ctx, placeIdx);
                editPlace(0);
            } });
        }

        label("충전 한도", 616, 142);
        text("AC", 616, 196, 28, DIM, regular, Paint.Align.LEFT);
        stepper(770, 188, e.acLimit + "%", 80, new Runnable() { public void run() { e.acLimit = clamp(e.acLimit - 1, 50, 100); } },
            new Runnable() { public void run() { e.acLimit = clamp(e.acLimit + 1, 50, 100); } });
        text("DC", 900, 196, 28, DIM, regular, Paint.Align.LEFT);
        stepper(1064, 188, e.dcLimit + "%", 80, new Runnable() { public void run() { e.dcLimit = clamp(e.dcLimit - 1, 50, 100); } },
            new Runnable() { public void run() { e.dcLimit = clamp(e.dcLimit + 1, 50, 100); } });
        label("AC 충전 전류", 1250 + E, 142);
        for (int i = 0; i < 3; i++) {
            final int k = i;
            chip(ChargePlan.CURRENT[i], 1250 + E + i * 208, 158, 1250 + E + i * 208 + 196, 220, e.current == i, new Runnable() { public void run() { e.current = k; } });
        }

        // the rest as one line each; a tap opens its sheet
        openRow(616, 1864 + E, 246, "경부하 시간", offPeakLine(e, car), "", e.weekday != null, new Runnable() { public void run() { placeSheet = 1; } });
        openRow(616, 1864 + E, 366, "출발 시간", departuresLine(e, car), "", e.deps[0].set, new Runnable() { public void run() { placeSheet = 2; } });
        // this place's charging cost (sessions logged while the car is at its spot)
        openRow(616, 1864 + E, 486, "Cost", other ? "Your AC and DC rates (Settings)" : costSummary(e), "", !other && (e.tou.on || !Float.isNaN(e.rate)),
            other ? null : new Runnable() { public void run() { costEdit = true; touIdx = 0; } });

        button("뒤로", 616, 622, 776, 686, false, true, new Runnable() { public void run() { editing = false; deleteArmed = -1; costEdit = false; placeSheet = 0; } });
        final boolean changed = !e.encode().equals(Plans.place(ctx, placeIdx).encode());
        if (changed) text("Not saved yet", 1416 + E, 663, 26, AMBER, regular, Paint.Align.RIGHT);
        button("저장", 1440 + E, 622, 1640 + E, 686, false, changed, new Runnable() { public void run() { Plans.savePlace(getContext(), placeIdx, e); } });
        button("차량에 적용", 1660 + E, 622, 1864 + E, 686, true, true, new Runnable() { public void run() { Plans.savePlace(getContext(), placeIdx, e); open(car, e); } });
    }

    /** a place's off-peak hours in a line: "11:00 PM – 7:00 AM every day · Off-peak only" */
    private static String offPeakLine(ChargePlan e, ChargePlan car) {
        if (e.weekday == null) return "Left as the car has them" + (car.weekday == null ? "" : ": " + windows(car).replace("Weekdays", "weekdays"));
        return windows(e) + (ChargePlan.modeOn(e.offPeakMode) ? " · " + ChargePlan.modeName(e.offPeakMode) : "");
    }

    private static String windows(ChargePlan x) {
        return java.util.Arrays.equals(x.weekday, x.weekend) ? Changes.window(x.weekday) + " every day"
            : "Weekdays " + Changes.window(x.weekday) + ", weekends " + Changes.window(x.weekend);
    }

    private static String departuresLine(ChargePlan e, ChargePlan car) {
        if (!e.deps[0].set) return "Left as the car has them" + (car.hasDepartures() ? ": " + departures(car) : "");
        return departures(e);
    }

    private static String departures(ChargePlan x) {
        ChargePlan.Departure a = x.deps[0], b = x.deps[1];
        return !a.on && !b.on ? "none on" : a.on && b.on ? Changes.dep(a) + ", and " + Changes.dep(b) : Changes.dep(a.on ? a : b);
    }

    /** a sheet over the page: the page dimmed and not tappable, the sheet's card on top */
    /** the shade over everything behind a sheet: past the page's edges too, between ccNC's bars */
    private void dim(int color) { p.setColor(color); c.drawRect(-E / 2 - 200, -200, lw - E / 2 + 200, H + 200, p); }

    private void sheet(float l, float t, float rr, float b) {
        dim(0xB8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(l, t, rr, b); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(l, t, rr, b);
    }

    /** a place's off-peak hours or departures: whether it sets them, and which; kept with Save, like the rest */
    private void placeSheet(final ChargePlan car, final boolean f) {
        final ChargePlan e = edit;
        Runnable done = new Runnable() { public void run() { placeSheet = 0; } };
        if (placeSheet == 1) {
            sheet(420, 90, 1500, 630);
            text("Off-peak hours at " + fit(e.name, 24), 460, 154, 32, TEXT, light, Paint.Align.LEFT);
            text("Set them here", 460, 222, 28, TEXT, regular, Paint.Align.LEFT);
            toggle(1404, 198, e.weekday != null, new Runnable() { public void run() {
                if (e.weekday != null) { e.weekday = null; e.weekend = null; e.offPeakMode = -1; }
                else {
                    e.weekday = car.weekday != null ? car.weekday.clone() : new int[] { 23 * 60, 7 * 60 };
                    e.weekend = car.weekend != null ? car.weekend.clone() : new int[] { 23 * 60, 7 * 60 };
                }
            } });
            p.setColor(0xFF1E2731); thin(460, 252, 1460, 253);
            if (e.weekday == null) {
                wrap("Off: " + offPeakLine(e, car).replace("Left as the car has them", "the car keeps its own hours") + ".", 460, 310, 960, 26, DIM);
            } else {
                for (int k = 0; k < 2; k++) {
                    final int[] w = k == 0 ? e.weekday : e.weekend;
                    float y = 308 + k * 72;
                    text(k == 0 ? "Weekdays" : "Weekends", 460, y + 8, 28, DIM, regular, Paint.Align.LEFT);
                    stepper(760, y, ChargePlan.clock(w[0]), 130, new Runnable() { public void run() { w[0] = addMin(w[0], -30); } },
                        new Runnable() { public void run() { w[0] = addMin(w[0], 30); } });
                    text("to", 930, y + 8, 26, DIM, regular, Paint.Align.CENTER);
                    stepper(1100, y, ChargePlan.clock(w[1]), 130, new Runnable() { public void run() { w[1] = addMin(w[1], -30); } },
                        new Runnable() { public void run() { w[1] = addMin(w[1], 30); } });
                }
                // the option, only between the two values the car's own app uses while off-peak is on
                if (ChargePlan.modeOn(car.offPeakMode)) {
                    final int now = ChargePlan.modeOn(e.offPeakMode) ? e.offPeakMode : car.offPeakMode;
                    text("Option", 460, 472, 28, DIM, regular, Paint.Align.LEFT);
                    chip("Prioritize off-peak", 675, 434, 915, 494, now == ChargePlan.MODE_PRIORITY, new Runnable() { public void run() { e.offPeakMode = ChargePlan.MODE_PRIORITY; } });
                    chip("Off-peak only", 930, 434, 1170, 494, now == ChargePlan.MODE_ONLY, new Runnable() { public void run() { e.offPeakMode = ChargePlan.MODE_ONLY; } });
                } else if (car.offPeakMode >= 0) {
                    text("Off-peak charging is off in the car, so it won't use these hours until you switch it on there.", 460, 472, 26, AMBER, regular, Paint.Align.LEFT);
                }
            }
            button("완료", 1300, 546, 1460, 610, true, true, done);
            return;
        }
        sheet(420, 50, 1500, 670);
        text("Departures at " + fit(e.name, 24), 460, 114, 32, TEXT, light, Paint.Align.LEFT);
        text("Set them here", 460, 180, 28, TEXT, regular, Paint.Align.LEFT);
        final boolean depSet = e.deps[0].set;
        toggle(1404, 156, depSet, new Runnable() { public void run() {
            for (int k = 0; k < 2; k++) {
                if (depSet) { e.deps[k] = new ChargePlan.Departure(); }
                else {
                    e.deps[k] = car.hasDepartures() ? copyDep(car.deps[k]) : new ChargePlan.Departure();
                    if (e.deps[k].minutes < 0) e.deps[k].minutes = 7 * 60 + 30;
                    e.deps[k].set = true;
                }
            }
        } });
        p.setColor(0xFF1E2731); thin(460, 210, 1460, 211);
        if (!depSet) {
            wrap("Off: " + departuresLine(e, car).replace("Left as the car has them", "the car keeps its own departures") + ".", 460, 268, 960, 26, DIM);
        } else {
            for (int k = 0; k < 2; k++) {
                final ChargePlan.Departure d = e.deps[k];
                float y = 262 + k * 180;
                toggle(484, y - 16, d.on, new Runnable() { public void run() { d.on = !d.on; } });
                if (!d.on) {   // its choices only while it's on
                    text("Departure " + (k + 1) + " off", 548, y + 7, 28, DIM, regular, Paint.Align.LEFT);
                    continue;
                }
                stepper(680, y, ChargePlan.clock(d.minutes), 120, new Runnable() { public void run() { d.minutes = addMin(d.minutes, -10); } },
                    new Runnable() { public void run() { d.minutes = addMin(d.minutes, 10); } });
                for (int i = 0; i < 7; i++) {
                    final int day = i;
                    chip(ChargePlan.DAYS[i].substring(0, 2), 860 + i * 86, y - 30, 860 + i * 86 + 78, y + 30, d.days[i], new Runnable() { public void run() { d.days[day] = !d.days[day]; } });
                }
                float y2 = y + 76;
                chip("Climate", 548, y2 - 30, 698, y2 + 30, d.climate, new Runnable() { public void run() { d.climate = !d.climate; } });
                chip("Defrost", 712, y2 - 30, 862, y2 + 30, d.defrost, new Runnable() { public void run() { d.defrost = !d.defrost; } });
                // the climate temperature, while climate is on (the car's own when never set)
                if (d.climate) stepper(1010, y2, ChargePlan.temp(d.temp, f), 90, new Runnable() { public void run() { d.temp = stepTemp(d.temp, -1); } },
                    new Runnable() { public void run() { d.temp = stepTemp(d.temp, 1); } });
                if (k == 0) { p.setColor(0xFF1E2731); thin(460, y + 124, 1460, y + 125); }
            }
        }
        button("완료", 1290, 588, 1460, 652, true, true, done);
    }

    /** the cost button's text: "Your AC/DC rates", "$0.14/kWh", "$0.14/kWh · free 9 AM–5 PM" */
    /** short time-of-use mark for a place's card */
    private static String touTag(ChargePlan pl) {
        return !pl.tou.on ? "" : !pl.tou.more.isEmpty() ? " · " + (pl.tou.more.size() + 2) + " rates" : pl.tou.rate <= 0 ? " · free hrs" : " · " + rateText(pl.tou.rate) + " hrs";
    }

    private static String costSummary(ChargePlan e) {
        String base = Float.isNaN(e.rate) ? "Your AC/DC rates" : e.rate <= 0 ? "Free" : rateText(e.rate);
        return e.tou.on ? (Float.isNaN(e.rate) ? "Usual rates" : base) + " · " + (e.tou.more.isEmpty() ? e.tou.text() : e.tou.more.size() + 1 + " times with other rates") : base;
    }

    /**
     * A place's cost: its rate, and optionally hours on chosen days with another rate (time of
     * use: free from solar during the day, a cheaper night rate). Saved with Save, like the rest.
     */
    private void costSheet() {
        final ChargePlan e = edit;
        final TimeOfUse all = e.tou;
        touIdx = Math.max(0, Math.min(touIdx, all.more.size()));
        final TimeOfUse t = all.windows().get(touIdx);
        dim(0xB8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(420, 24, 1500, 696); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(420, 24, 1500, 696);
        text("Cost at " + e.name, 460, 92, 32, TEXT, light, Paint.Align.LEFT);

        label("Rate", 460, 160);
        text("Per kWh, most of the time", 460, 200, 26, DIM, regular, Paint.Align.LEFT);
        String base = Float.isNaN(e.rate) ? "Your AC/DC rates" : e.rate <= 0 ? "Free" : rateText(e.rate);
        button(base, 1140, 166, 1460, 228, false, true, new Runnable() { public void run() {
            // never an empty box: the head unit's number keys only had a decimal point with one already there (#54)
            final String was = Float.isNaN(e.rate) ? num(prefs().getFloat("homeRate", 0.17f)) : num(e.rate);
            ask("Rate, $ per kWh (0.14, or 14 for 14 cents; 0 = free; empty = your AC/DC rates)", was,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, new Answer() { public void got(String v) {
                    v = v.trim();
                    if (v.isEmpty()) { e.rate = Float.NaN; return; }
                    if (Float.isNaN(e.rate) && v.equals(was)) return;   // OK without a change: still your AC/DC rates
                    float r2 = TimeOfUse.typedRate(v);
                    if (!Float.isNaN(r2)) e.rate = r2;
                } });
        } });

        p.setColor(0xFF1E2731); thin(460, 244, 1460, 245);
        label("Other rates at certain hours", 460, 288);
        if (!all.on) text("e.g. free while solar covers it, a cheaper night rate, or your plan's peak hours", 460, 322, 24, GREY, regular, Paint.Align.LEFT);
        toggle(1404, 262, all.on, new Runnable() { public void run() { all.on = !all.on; } });
        if (all.on) {
            // one chip per window, by its hours; the chosen one's settings below
            int n = all.more.size() + 1, cw = n > 3 ? 144 : 238;   // four or more: by their start
            for (int i = 0; i < n; i++) {
                final int k = i;
                TimeOfUse w = all.windows().get(i);
                chip(n > 3 ? ChargePlan.clock(w.start) : w.hours(), 460 + i * cw, 310, 460 + i * cw + cw - 8, 366, n > 1 && i == touIdx, new Runnable() { public void run() { touIdx = k; } });
            }
            if (n < TimeOfUse.MAX) chip("+ Add", 460 + n * cw, 310, 460 + n * cw + 96, 366, false, new Runnable() { public void run() {
                if (all.add() != null) touIdx = all.more.size();
            } });
            text("From", 460, 416, 26, DIM, regular, Paint.Align.LEFT);
            stepper(660, 408, ChargePlan.clock(t.start), 130, new Runnable() { public void run() { t.start = addMin(t.start, -30); } },
                new Runnable() { public void run() { t.start = addMin(t.start, 30); } });
            text("to", 830, 416, 26, DIM, regular, Paint.Align.CENTER);
            stepper(1000, 408, ChargePlan.clock(t.end), 130, new Runnable() { public void run() { t.end = addMin(t.end, -30); } },
                new Runnable() { public void run() { t.end = addMin(t.end, 30); } });
            for (int i = 0; i < 7; i++) {
                final int d = i;
                chip(ChargePlan.DAYS[i].substring(0, 2), 460 + i * 86, 450, 460 + i * 86 + 78, 508, t.days[i], new Runnable() { public void run() { t.days[d] = !t.days[d]; } });
            }
            text("Rate in these hours", 460, 558, 26, DIM, regular, Paint.Align.LEFT);
            chip("Free", 900, 520, 1020, 580, t.rate <= 0, new Runnable() { public void run() { t.rate = 0; } });
            button(t.rate <= 0 ? "Other rate…" : rateText(t.rate), 1036, 520, 1300, 580, false, true, new Runnable() { public void run() {
                ask("Rate in these hours, $ per kWh (0.14, or 14 for 14 cents; 0 = free)", t.rate <= 0 ? "0.00" : num(t.rate),
                    InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, new Answer() { public void got(String v) {
                        float r2 = TimeOfUse.typedRate(v);
                        if (!Float.isNaN(r2)) t.rate = r2;
                    } });
            } });
            if (n > 1) button("Remove", 1316, 520, 1460, 580, false, true, new Runnable() { public void run() { all.remove(touIdx); touIdx = Math.max(0, touIdx - 1); } });
            text("Same times: all day", 1460, 416, 24, GREY, regular, Paint.Align.RIGHT);
        }
        boolean spot = com.nemesis.kilowatch.core.Geofence.hasSpot(e);
        wrap(spot ? "Sessions here are priced by when the energy went in, so a charge that runs into other hours is split."
                + (all.on && !all.more.isEmpty() ? " Where two of these overlap, the first counts." : "")
                : "Used once this place has a spot: that's how Kilowatch knows the car is here.",
            460, 622, 800, 24, spot ? GREY : AMBER);
        button("완료", 1290, 598, 1460, 662, true, true, new Runnable() { public void run() { costEdit = false; } });
    }

    /** a quick preset's sheet: its name, limits and current; saved here, sent from the card */
    private void presetSheet() {
        final ChargePlan e = presetEdit;
        final int i = presetIdx;
        final Context ctx = getContext();
        dim(0xB8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(460, 90, 1460, 630); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(460, 90, 1460, 630);
        text(fit(e.name, 28), 500, 154, 32, TEXT, light, Paint.Align.LEFT);
        button("Rename", 1270, 112, 1420, 172, false, true, new Runnable() { public void run() {
            ask("Preset name", e.name, InputType.TYPE_CLASS_TEXT, new Answer() { public void got(String v) { if (!v.isEmpty()) e.name = v; } });
        } });

        label("충전 한도", 500, 222);
        text("AC", 500, 276, 28, DIM, regular, Paint.Align.LEFT);
        stepper(660, 268, e.acLimit + "%", 80, new Runnable() { public void run() { e.acLimit = clamp(e.acLimit - 1, 50, 100); } },
            new Runnable() { public void run() { e.acLimit = clamp(e.acLimit + 1, 50, 100); } });
        text("DC", 820, 276, 28, DIM, regular, Paint.Align.LEFT);
        stepper(980, 268, e.dcLimit + "%", 80, new Runnable() { public void run() { e.dcLimit = clamp(e.dcLimit - 1, 50, 100); } },
            new Runnable() { public void run() { e.dcLimit = clamp(e.dcLimit + 1, 50, 100); } });

        label("AC 충전 전류", 500, 352);
        for (int k = 0; k < 3; k++) {
            final int v = k;
            chip(ChargePlan.CURRENT[k], 500 + k * 208, 368, 500 + k * 208 + 196, 430, e.current == v, new Runnable() { public void run() { e.current = v; } });
        }
        text("Off-peak hours and departures stay as they are.", 500, 480, 24, GREY, regular, Paint.Align.LEFT);

        ChargePlan d = Plans.defaultPreset(i);
        final boolean asCame = d.name.equals(e.name) && d.acLimit == e.acLimit && d.dcLimit == e.dcLimit && d.current == e.current;
        button("Reset", 500, 542, 670, 606, false, !asCame, new Runnable() { public void run() {
            ChargePlan d2 = Plans.defaultPreset(i);
            e.name = d2.name; e.acLimit = d2.acLimit; e.dcLimit = d2.dcLimit; e.current = d2.current;
        } });
        button("취소", 1056, 542, 1232, 606, false, true, new Runnable() { public void run() { presetIdx = -1; } });
        button("저장", 1248, 542, 1420, 606, true, true, new Runnable() { public void run() {
            if (asCame) Plans.resetPreset(ctx, i); else Plans.savePreset(ctx, i, e);
            presetIdx = -1;
        } });
    }

    /**
     * Tonight's Smart charging plan: the battery level through the night as two charts on one
     * clock, what the car would do on its own (charge from plug-in or its own off-peak start, then
     * sit at your limit) above what Smart charging set (wait, charge to tomorrow's limit, ready
     * shortly before you leave, warm up), with the night shaded and the differences as figures.
     */
    private void tonightSheet(Snapshot snap) {
        final com.nemesis.kilowatch.core.Tonight t = SmartCharge.tonight(getContext());
        dim(0xC8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(300, 40, 1620, 680);
        glowRect(r, 18, 18, 0x40000000);
        p.clearShadowLayer();
        p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(300, 40, 1620, 680);
        button("완료", 1410, 598, 1580, 662, true, true, new Runnable() { public void run() { tonightOpen = false; } });
        if (t == null) {
            text("Tonight", 340, 100, 32, TEXT, light, Paint.Align.LEFT);
            wrap("Nothing planned: the car charges as usual. " + SmartCharge.status, 340, 160, 1200, 26, DIM);
            return;
        }
        final boolean f = snap != null && snap.fahrenheit;
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        long[] full = t.waitingFull();

        // heading, then the differences as figures on the right
        smartMark(370, 108, 64, true);
        text("Tonight" + (t.where.isEmpty() ? "" : " at " + t.where), 418, 100, 32, TEXT, light, Paint.Align.LEFT);
        text((t.departure > 0 ? "You usually leave at " + Format.clock(t.departure) : t.kwGuess ? "Charging speed not learned yet" : String.format(java.util.Locale.US, "Charges at about %.1f kW", t.kw)),
            418, 132, 24, DIM, regular, Paint.Align.LEFT);
        float tr = 1580;
        if (t.warm && t.departure > 0)
            tr = tile(tr, ChargePlan.tempOk(t.warmTemp) ? ChargePlan.temp(t.warmTemp, f) : "On", t.defrost ? "warm-up, defrost" : "warm-up", AMBER);
        tr = tile(tr, t.start < 0 ? "None" : t.target + "%", t.start < 0 ? "charge tonight" : t.target < t.limit ? "tonight's limit (" + t.limit + "%)" : "your limit", GREEN);
        if (t.departure > 0 && full[0] - full[1] >= 10 * 60000L)
            tile(tr, com.nemesis.kilowatch.core.Tonight.span(full[0] - full[1]), "less waiting", CYAN);

        // the clock: from plug-in (or the car's own start) to an hour after leaving
        long t0 = Math.min(t.at, t.usualStart > 0 ? t.usualStart : t.at);
        long last = Math.max(t.departure > 0 ? t.departure : 0, Math.max(t.usualEnd, t.end));
        long t1 = Math.max(t0 + 2 * 3600000L, last + 3600000L);
        final float L = 560, R = 1580, top1 = 186, top2 = 330, LH = 118;
        // lanes, the night shaded across both, the hours
        for (float tp : new float[] { top1, top2 }) {
            r.set(L, tp, R, tp + LH); p.setColor(0xFF131C25); c.drawRoundRect(r, 12, 12, p);
        }
        int save = c.save();
        c.clipRect(L, top1, R, top2 + LH);
        java.util.Calendar k = java.util.Calendar.getInstance(tz);
        k.setTimeInMillis(t0); k.set(java.util.Calendar.HOUR_OF_DAY, 21); k.set(java.util.Calendar.MINUTE, 0); k.set(java.util.Calendar.SECOND, 0);
        k.add(java.util.Calendar.DAY_OF_MONTH, -1);
        float[] nights = { -1, -1, -1 };
        for (int n = 0; n < 3; n++, k.add(java.util.Calendar.DAY_OF_MONTH, 1)) {
            long ns = k.getTimeInMillis(), ne = ns + 9 * 3600000L;   // 9 PM to 6 AM
            if (ne <= t0 || ns >= t1) continue;
            float a = tx(ns, t0, t1, L, R), b2 = tx(ne, t0, t1, L, R);
            p.setColor(0x5A050A10); c.drawRect(a, top1, b2, top2 + LH, p);
            nights[n] = b2 - a > 60 ? (a + b2) / 2 : -1;
        }
        c.restoreToCount(save);
        for (float mx : nights) if (mx > 0) { moon(mx, top1 - 16); text("night", mx + 14, top1 - 11, 24, GREY, regular, Paint.Align.LEFT); }
        int step = t1 - t0 > 12 * 3600000L ? 3 : t1 - t0 > 6 * 3600000L ? 2 : 1;
        float leaveX = t.departure > 0 ? tx(t.departure, t0, t1, L, R) : -999;
        for (long h = com.nemesis.kilowatch.core.Tonight.firstHour(t0, tz); h <= t1; h += 3600000L) {
            k.setTimeInMillis(h);
            int hr = k.get(java.util.Calendar.HOUR_OF_DAY);
            if (hr % step != 0) continue;
            float x = tx(h, t0, t1, L, R);
            p.setColor(0x14FFFFFF);
            c.drawRect(x, top1 + 4, x + 1, top1 + LH - 4, p);
            c.drawRect(x, top2 + 4, x + 1, top2 + LH - 4, p);
            if (Math.abs(x - leaveX) > 140) text((hr % 12 == 0 ? 12 : hr % 12) + (hr < 12 ? " AM" : " PM"), x, top2 + LH + 28, 24, GREY, regular, Paint.Align.CENTER);
        }

        // the two charts
        float lo = Math.max(0, (float) Math.floor((t.soc - 15) / 10f) * 10);
        text("On its own", 340, top1 + 50, 28, TEXT, regular, Paint.Align.LEFT);
        text(t.usualStart > t.at + 60000 ? "waits for off-peak" : "charges at plug-in", 340, top1 + 76, 24, GREY, regular, Paint.Align.LEFT);
        levelChart(t0, t1, L, R, top1, LH, lo, t.at, t.usualStart, t.usualEnd, t.departure, t.soc, t.limit, AMBER,
            "sits at " + t.limit + "%" + (full[0] > 0 ? " \u00b7 " + com.nemesis.kilowatch.core.Tonight.span(full[0]) : ""));
        text("스마트 충전", 340, top2 + 50, 28, CYAN, regular, Paint.Align.LEFT);
        text(t.start < 0 ? "no charge tonight" : t.jit ? "charges just in time" : "charges for tomorrow",
            340, top2 + 76, 24, GREY, regular, Paint.Align.LEFT);
        if (t.start < 0) {
            levelChart(t0, t1, L, R, top2, LH, lo, t.at, -1, -1, t.departure, t.soc, Level.whole(t.soc), BLUE,
                "no charge needed \u00b7 " + Level.whole(t.soc) + "% covers tomorrow");
        } else {
            levelChart(t0, t1, L, R, top2, LH, lo, t.at, t.start, t.end, t.departure, t.soc, t.target, GREEN,
                "ready at " + t.target + "%" + (full[1] > 0 ? " \u00b7 " + com.nemesis.kilowatch.core.Tonight.span(full[1]) : ""));
        }
        // warming before leaving: a warm glow over the last half hour, with its temperature
        if (t.warm && t.departure > 0) {
            float a = tx(t.departure - 30 * 60000L, t0, t1, L, R), b2 = tx(t.departure, t0, t1, L, R);
            p.setShader(cachedV(top2, top2 + LH, tint(AMBER, 0x70), tint(AMBER, 0x08)));
            r.set(a, top2, b2, top2 + LH); c.drawRect(r, p);
            p.setShader(null);
            heatIcon(a - 34, top2 + 24, 22, AMBER);
            if (ChargePlan.tempOk(t.warmTemp)) text(ChargePlan.temp(t.warmTemp, f), a - 40, top2 + 30, 24, AMBER, medium, Paint.Align.RIGHT);
        }
        // leaving, and now
        if (t.departure > 0) {
            p.setColor(0xCCE8EEF2); c.drawRect(leaveX - 1, top1 - 6, leaveX + 1, top2 + LH + 6, p);
            pill("Leave " + Format.clock(t.departure), leaveX, top2 + LH + 28, 0xFFE8EEF2, 0xFF0B1218);
        }
        long now = System.currentTimeMillis();
        if (now > t0 && now < t1) {
            float x = tx(now, t0, t1, L, R);
            p.setColor(tint(CYAN, 0xAA));
            for (float y = top1; y < top2 + LH; y += 10) c.drawRect(x - 1, y, x + 1, y + 5, p);
            p.setColor(CYAN); c.drawCircle(x, top1 - 6, 4, p);
            text("now", x, top1 - 16, 24, CYAN, medium, Paint.Align.CENTER);
        }

        // in words
        float y = 552;
        if (t.departure > 0) {
            text("On its own the battery waits " + com.nemesis.kilowatch.core.Tonight.span(full[0]) + " at " + t.limit + "% before you leave; "
                + (t.start < 0 ? "tonight it doesn't charge at all." : "with Smart charging, " + com.nemesis.kilowatch.core.Tonight.span(full[1]) + " at " + t.target + "%."),
                340, y, 24, TEXT, regular, Paint.Align.LEFT);
            y += 30;
        }
        StringBuilder b = new StringBuilder();
        if (t.jit && t.start > 0) b.append("Charging about ").append(Format.clock(t.start)).append("\u2013").append(Format.clock(t.end)).append(". ");
        b.append("Your own settings go back when you unplug.");
        if (t.kwGuess) b.append(String.format(java.util.Locale.US, " Times assume %.1f kW until %s's speed is learned.", t.kw, t.where));
        text(b.toString(), 340, y, 24, DIM, regular, Paint.Align.LEFT);
    }

    private final java.util.HashMap<String, Shader> sheetShaders = new java.util.HashMap<String, Shader>();

    /**
     * Smart charging's mark (docs/assets/smart-charging-icon.svg): a crescent moon holding the
     * bolt, a small sparkle for what it learns; on the app icon's dark tile when tile is set.
     * Drawn from the SVG's own geometry (512 units, centred at cx, cy, size wide).
     */
    void smartMark(float cx, float cy, float size, boolean tile) {
        float k = size / 512f, ox = cx - 256 * k, oy = cy - 256 * k;
        plain = com.nemesis.kilowatch.core.Skin.light();   // its light moon needs the dark tile
        if (tile || plain) {
            r.set(ox, oy, ox + 512 * k, oy + 512 * k);
            p.setShader(cachedDiag("tile" + (int) ox + "," + (int) oy + "," + (int) size, r.left, r.top, r.right, r.bottom, 0xFF1F2E3B, 0xFF0A1118));
            c.drawRoundRect(r, 112 * k, 112 * k, p);
            p.setShader(null);
            p.setColor(0x1A3DC4E6); c.drawCircle(cx, cy, 170 * k, p);
        }
        // the crescent: the long way round the moon's circle, back along the circle cut out of it
        path.reset();
        RectF o = new RectF(ox + (256 - 160) * k, oy + (270 - 160) * k, ox + (256 + 160) * k, oy + (270 + 160) * k);
        RectF in = new RectF(ox + (346 - 146) * k, oy + (190 - 146) * k, ox + (346 + 146) * k, oy + (190 + 146) * k);
        path.arcTo(o, -102.46f, -238.35f, true);
        path.arcTo(in, 65.26f, 146.22f, false);
        path.close();
        p.setStyle(Paint.Style.FILL);
        p.setShader(cachedDiag("moon" + (int) ox + "," + (int) oy + "," + (int) size, o.left, o.top, o.left + o.width() * 0.4f, o.bottom, 0xFF5FD6F2, 0xFF2A9FC4));
        c.drawPath(path, p);
        p.setShader(null);
        // the bolt
        float[] b = { 350, 122, 280, 216, 330, 216, 320, 286, 398, 191, 348, 191 };
        path.reset();
        for (int i = 0; i < b.length; i += 2) {
            float x = ox + b[i] * k, y = oy + b[i + 1] * k;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
        p.setColor(0xFFF2FBFE); c.drawPath(path, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(10 * k); p.setStrokeJoin(Paint.Join.ROUND); c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
        // the sparkle
        float[] st = { 140, 112, 148, 132, 168, 140, 148, 148, 140, 168, 132, 148, 112, 140, 132, 132 };
        path.reset();
        for (int i = 0; i < st.length; i += 2) {
            float x = ox + st[i] * k, y = oy + st[i + 1] * k;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
        p.setColor(GREEN); c.drawPath(path, p);
        plain = false;
    }

    /** a kept diagonal gradient, by name */
    private Shader cachedDiag(String key, float x0, float y0, float x1, float y1, int c0, int c1) {
        Shader g = sheetShaders.get(key);
        if (g == null) {
            if (sheetShaders.size() > 60) sheetShaders.clear();
            sheetShaders.put(key, g = new LinearGradient(x0, y0, x1, y1, c0, c1, Shader.TileMode.CLAMP));
        }
        return g;
    }

    /** a kept vertical gradient (Android 4.4's GPU renderer makes a texture per shader object) */
    private Shader cachedV(float y0, float y1, int c0, int c1) {
        String key = (int) y0 + "," + (int) y1 + "," + c0 + "," + c1;
        Shader g = sheetShaders.get(key);
        if (g == null) {
            if (sheetShaders.size() > 60) sheetShaders.clear();
            sheetShaders.put(key, g = new LinearGradient(0, y0, 0, y1, sk(c0), sk(c1), Shader.TileMode.CLAMP));
        }
        return g;
    }

    /** a figure tile right-aligned at rr: the value large, what it is small; returns where the next one ends */
    private float tile(float rr, String value, String what, int color) {
        p.setTextSize(24); p.setTypeface(regular);
        float w = Math.max(150, p.measureText(what) + 36);
        p.setTextSize(32); p.setTypeface(medium);
        w = Math.max(w, p.measureText(value) + 36);
        float l = rr - w;
        r.set(l, 60, rr, 144);
        p.setColor(tint(color, 0x14)); c.drawRoundRect(r, 14, 14, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(tint(color, 0x55)); c.drawRoundRect(r, 14, 14, p);
        p.setStyle(Paint.Style.FILL);
        text(value, l + 18, 102, 32, color, medium, Paint.Align.LEFT);
        text(what, l + 18, 128, 24, GREY, regular, Paint.Align.LEFT);
        return l - 12;
    }

    /** a card that opens to edit (Plan page edit mode): a cyan outline */
    private void editable(float l, float t, float rr, float b) {
        r.set(l, t, rr, b);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(tint(CYAN, 0xAA));
        c.drawRoundRect(r, 16, 16, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(tint(CYAN, 0x10)); c.drawRoundRect(r, 16, 16, p);
    }

    /** a pencil in a ring, centred at x, y */
    private void pencil(float x, float y, int color) {
        p.setColor(0xFF0F171F); c.drawCircle(x, y, 17, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(tint(color, 0x99)); c.drawCircle(x, y, 17, p);
        p.setStyle(Paint.Style.FILL);
        // the pencil, tip down-left at 45°
        path.reset();
        path.moveTo(x - 7, y + 7);
        path.lineTo(x - 5, y + 1);
        path.lineTo(x + 3, y - 7);
        path.lineTo(x + 7, y - 3);
        path.lineTo(x - 1, y + 5);
        path.close();
        p.setColor(color); c.drawPath(path, p);
    }

    /** a small pill with centred text */
    private void pill(String s, float cx, float cy, int bg, int fg) {
        p.setTextSize(24); p.setTypeface(medium);
        float w = p.measureText(s) + 22;
        r.set(cx - w / 2, cy - 20, cx + w / 2, cy + 14);
        inked = true; p.setColor(bg); inked = false; c.drawRoundRect(r, 17, 17, p);
        text(s, cx, cy + 6, 24, fg, medium, Paint.Align.CENTER);
    }

    /** a crescent moon over the night's band */
    private void moon(float x, float y) {
        p.setColor(0xFF8FA3B5); c.drawCircle(x, y, 7, p);
        p.setColor(0xFF0F171F); c.drawCircle(x + 4, y - 3, 6, p);
    }

    /**
     * One night as the battery level: flat at the plug-in level while waiting, rising while
     * charging (easing off near the end, as a charge does), then flat at the end level until
     * leaving; each part filled in its colour, the line on top lit, the levels marked.
     */
    private void levelChart(long t0, long t1, float l, float rr, float top, float h, float lo,
                            long at, long start, long end, long dep, float soc, int to, int endColor, String endText) {
        float yb = top + h - 6, yt = top + 30;
        float ys = yb - (soc - lo) / (100 - lo) * (yb - yt), ye = yb - (to - lo) / (100 - lo) * (yb - yt);
        float xa = tx(at, t0, t1, l, rr), xd = tx(dep > 0 ? Math.max(dep, Math.max(end, at)) : t1, t0, t1, l, rr);
        boolean charge = start >= 0;
        float xs = charge ? tx(start, t0, t1, l, rr) : xd, xe = charge ? Math.max(tx(end, t0, t1, l, rr), xs + 3) : xd;
        int save = c.save();
        r.set(l, top, rr, top + h);
        c.clipRect(l, top, rr, top + h);
        // waiting
        if (xs - xa > 1) area(xa, xs, ys, ys, yb, 0xFF6F8496, false);
        // charging: an eased rise
        if (charge) area(xs, xe, ys, ye, yb, CYAN, true);
        // at the end level until leaving
        if (xd - xe > 1) area(xe, xd, charge ? ye : ys, charge ? ye : ys, yb, endColor, false);
        c.restoreToCount(save);
        // marks: the plug-in level, the end level, a bolt where charging starts
        if (charge && xs - xa < 30) text(Level.whole(soc) + "%", xa - 16, ys + (squeeze < 1 ? 20 : 5), 24, DIM, regular, Paint.Align.RIGHT);   // charging from plug-in
        else text(Level.whole(soc) + "%", xa + 8, ys - 12, 24, DIM, regular, Paint.Align.LEFT);
        if (charge) {
            p.setColor(0xFF0F171F); c.drawCircle(xs, ys, 11, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(CYAN); c.drawCircle(xs, ys, 11, p); p.setStyle(Paint.Style.FILL);
            bolt(xs, ys, 0.75f, CYAN);
            pill(to + "%", Math.min(xe + 26, rr - 30), ye - 14, endColor, 0xFF0B1218);
        }
        // captions in each part, above its line where the line runs near the bottom
        float yw = ys > yb - 34 ? ys - 10 : yb - 12, yend = (charge ? ye : ys) > yb - 34 ? (charge ? ye : ys) - 10 : yb - 12;
        float mid = (Math.max(xe, xa) + xd) / 2;
        p.setTextSize(24);
        if (xd - xe > p.measureText(endText) + 20) text(endText, mid, yend, 24, TEXT, medium, Paint.Align.CENTER);
        else if (!charge) text(endText, (xa + xd) / 2, yend, 24, TEXT, medium, Paint.Align.CENTER);
        if (charge && xe - xs > 120) text("charging", (xs + xe) / 2 + 14, yb - 12, 24, TEXT, regular, Paint.Align.CENTER);
        if (charge && xs - xa > 110) text("waiting", (xa + xs) / 2, yw, 24, TEXT, regular, Paint.Align.CENTER);
    }

    /** a filled stretch under a level line, lit along the top; eased: a charge's curve */
    private void area(float x0, float x1, float y0, float y1, float yb, int color, boolean eased) {
        path.reset();
        path.moveTo(x0, yb);
        path.lineTo(x0, y0);
        if (eased) path.cubicTo(x0 + (x1 - x0) * 0.55f, y1 + (y0 - y1) * 0.05f, x1 - (x1 - x0) * 0.2f, y1, x1, y1);
        else path.lineTo(x1, y1);
        path.lineTo(x1, yb);
        path.close();
        p.setShader(cachedV(Math.min(y0, y1), yb, tint(color, 0x80), tint(color, 0x06)));
        c.drawPath(path, p);
        p.setShader(null);
        // the line on top, with a soft glow under it
        path.reset();
        path.moveTo(x0, y0);
        if (eased) path.cubicTo(x0 + (x1 - x0) * 0.55f, y1 + (y0 - y1) * 0.05f, x1 - (x1 - x0) * 0.2f, y1, x1, y1);
        else path.lineTo(x1, y1);
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(8); p.setColor(tint(color, 0x30)); c.drawPath(path, p);
        p.setStrokeWidth(2.5f); p.setColor(color); c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** a time on the sheet's clock */
    private static float tx(long t, long t0, long t1, float l, float rr) {
        return l + Math.max(0, Math.min(1, (t - t0) / (float) (t1 - t0))) * (rr - l);
    }

    /** the selected place's spot (geofence): saved from the car's position, with a radius */
    private void spot() {
        final ChargePlan e = edit;
        label("Spot", 160, 518);
        if (Plans.isElse(getContext(), placeIdx)) {
            wrap("Sent automatically when you plug in away from your other places.", 160, 552, 370, 24, GREY);
            return;
        }
        boolean has = com.nemesis.kilowatch.core.Geofence.hasSpot(e);
        // a spot is saved while parked: a position up to 10 min old is still where the car is
        long age = Monitor.fixAge();
        final boolean fix = age < 600000;
        String why = "ok".equals(Monitor.gps) || Monitor.gps.startsWith("waiting") ? "no GPS position yet" : Monitor.gps;
        String line = has ? "Saved: sent when you arrive"
            : fix ? age > 60000 ? "Not set · position " + age / 60000 + " min old" : "Not set: park here and save it"
            : "Not set (" + why + ")";
        text(fitW(line, 372, 24), 160, 548, 24, has ? CYAN : fix ? GREY : AMBER, regular, Paint.Align.LEFT);
        text("Radius", 160, 594, 24, DIM, regular, Paint.Align.LEFT);
        stepper(390, 586, e.radius + " m", 90, new Runnable() { public void run() { e.radius = clamp(e.radius - 50, 50, 1000); } },
            new Runnable() { public void run() { e.radius = clamp(e.radius + 50, 50, 1000); } });
        button("Save this spot", 152, 626, 400, 686, false, fix, new Runnable() { public void run() {
            e.lat = Monitor.lat; e.lon = Monitor.lon;
            Plans.savePlace(getContext(), placeIdx, e);
        } });
        button("Clear", 412, 626, 536, 686, false, has, new Runnable() { public void run() {
            e.lat = Double.NaN; e.lon = Double.NaN;
            Plans.savePlace(getContext(), placeIdx, e);
        } });
    }

    private static ChargePlan.Departure copyDep(ChargePlan.Departure d) {
        ChargePlan.Departure x = new ChargePlan.Departure();
        x.minutes = d.minutes; x.days = d.days.clone(); x.on = d.on; x.climate = d.climate; x.defrost = d.defrost; x.temp = d.temp;
        return x;
    }

    // ---------------------------------------------------------------- history and one session

    /** History's six-month chart: 0 energy charged, 1 driving efficiency, 2 battery care */
    static int chart;
    private float[][] careMonths;   // Care.monthly for the chart, refreshed every 30 s
    private long careAt;

    /** the pack size for the efficiency figures: the car's, else the default */
    private static float capKwh() {
        Snapshot s = Monitor.latest;
        return s == null || Float.isNaN(s.capacityKwh) ? Decoder.DEFAULT_CAPACITY_KWH : s.capacityKwh;
    }

    /** History's battery care: hours plugged in at 90 % or more per month, the average level under each */
    private void careChart(List<Sessions.Session> h, String[] names, int lastMonth) {
        long now = System.currentTimeMillis();
        final int high = prefs().getInt("careHigh", com.nemesis.kilowatch.core.Care.HIGH);
        // the level it counts from: a tap goes to the next one
        chip("> " + high + "%", 488, 630, 608, 688, true, new Runnable() { public void run() {
            prefs().edit().putInt("careHigh", com.nemesis.kilowatch.core.Care.next(high)).apply(); careMonths = null;
        } });
        if (careMonths == null || now - careAt > 30000) {
            careMonths = com.nemesis.kilowatch.core.Care.monthly(SmartCharge.events(getContext()), h, lastMonth - 5, 6, java.util.TimeZone.getDefault(), high);
            careAt = now;
        }
        float[][] m = careMonths;
        float max = 1;
        boolean any = false;
        for (float[] x : m) { max = Math.max(max, x[0]); any |= x[1] > 0; }
        for (int i = 0; i < 6; i++) {
            float x = 170 + i * 74, top = 566 - 84 * m[i][0] / max;
            if (m[i][1] > 0) {
                if (m[i][0] >= 0.5f) { r.set(x, top, x + 46, 566); p.setColor(i == 5 ? CYAN : 0xFF2A4A57); c.drawRoundRect(r, 6, 6, p); }
                text(Math.round(m[i][0]) + (least > 0 ? "" : " h"), x + 23, Math.min(top, 562) - (least > 0 ? 5 : 8), 24, TEXT, regular, Paint.Align.CENTER);
                text(Math.round(com.nemesis.kilowatch.core.Care.average(m[i])) + "%", x + 23, least > 0 ? 621 : 618, 24, DIM, regular, Paint.Align.CENTER);
            }
            text(names[i], x + 23, least > 0 ? 590 : 592, 24, DIM, regular, Paint.Align.CENTER);
        }
        if (!any) {
            wrap("Fills in from now on: Kilowatch notes each plug-in and unplug, and counts the hours the battery sits above " + high + "%.", 160, 470, 448, 24, GREY);
            return;
        }
        float[] t = m[5];
        text(Math.round(t[0]) + " of " + Math.round(t[1]) + " h above " + high + "%", 160, 652, 26, TEXT, regular, Paint.Align.LEFT);
        text("plugged in, this month", 160, 680, 24, GREY, regular, Paint.Align.LEFT);
    }

    private void history() {
        List<Sessions.Session> h = Monitor.sessions == null ? null : Monitor.sessions.history();
        card(128, 24, 640, 696);
        Calendar cal = Calendar.getInstance();
        int month = cal.get(Calendar.MONTH), year = cal.get(Calendar.YEAR);
        float kwh = 0, cost = 0, home = 0, free = 0;
        if (h != null) for (Sessions.Session x : h) {
            cal.setTimeInMillis(x.end);
            if (cal.get(Calendar.MONTH) == month && cal.get(Calendar.YEAR) == year) {
                kwh += x.kwh; cost += x.cost; if (!"dc".equals(x.kind)) home += x.kwh;
                free += x.freeKwh;
            }
        }
        Calendar today = Calendar.getInstance();   // the calendar month so far
        int dom = today.get(Calendar.DAY_OF_MONTH);
        label("This month \u00b7 " + new java.text.SimpleDateFormat("MMM", java.util.Locale.US).format(today.getTime()) + " 1" + (dom > 1 ? "\u2013" + dom : ""), 160, 70);
        float w = text(Format.num(kwh, 1), 160, 170, 72, TEXT, light, Paint.Align.LEFT);
        text("kWh", 160 + w + 8, 170, 32, DIM, regular, Paint.Align.LEFT);
        text(Format.money(cost), 160, 246, 56, TEXT, light, Paint.Align.LEFT);
        if (kwh > 0) {
            float f = home / kwh;
            r.set(160, 284, 608, 300); p.setColor(AMBER); c.drawRoundRect(r, 8, 8, p);
            r.set(160, 284, 160 + 448 * f, 300); p.setColor(CYAN); c.drawRoundRect(r, 8, 8, p);
            text("AC " + Math.round(f * 100) + "%", 160, 334, 24, CYAN, regular, Paint.Align.LEFT);
            text("DC " + Math.round((1 - f) * 100) + "%", 608, 334, 24, AMBER, regular, Paint.Align.RIGHT);
            if (free >= 0.05f) text(Format.num(free, 1) + " kWh in free hours", 160, 368, 24, DIM, regular, Paint.Align.LEFT);
        }
        // last six months: energy charged, or driving efficiency with the outside temperature
        if (h != null && !h.isEmpty()) {
            Snapshot ls = Monitor.latest;
            boolean eff = chart == 1 && ls != null, care = chart == 2;
            String[] names = new String[6];
            Calendar k = Calendar.getInstance();
            int lastMonth = k.get(Calendar.YEAR) * 12 + k.get(Calendar.MONTH);
            float[] m = new float[6];
            for (int i = 5; i >= 0; i--) {
                names[i] = new java.text.SimpleDateFormat("MMM", java.util.Locale.US).format(k.getTime());
                int mm = k.get(Calendar.MONTH), yy = k.get(Calendar.YEAR);
                for (Sessions.Session x : h) { cal.setTimeInMillis(x.end); if (cal.get(Calendar.MONTH) == mm && cal.get(Calendar.YEAR) == yy) m[i] += x.kwh; }
                k.add(Calendar.MONTH, -1);
            }
            float[][] e = eff ? Sessions.monthly(h, capKwh(), lastMonth - 5, 6, java.util.TimeZone.getDefault()) : null;
            chip("kWh", 160, 394, 304, 450, !eff && !care, new Runnable() { public void run() { chart = 0; } });
            if (ls != null) chip(ls.miles ? "mi/kWh" : "kWh/100", 312, 394, 456, 450, eff, new Runnable() { public void run() { chart = 1; } });
            chip("Care", 464, 394, 608, 450, care, new Runnable() { public void run() { chart = 2; } });
            if (care) careChart(h, names, lastMonth);
            else {
            float[] v = new float[6];
            float max = 0;
            for (int i = 0; i < 6; i++) {
                if (eff) v[i] = e[i][1] > 0 ? (ls.miles ? e[i][0] / 1.609344f / e[i][1] : e[i][1] / e[i][0] * 100) : 0;
                else v[i] = m[i];
                max = Math.max(max, v[i]);
            }
            if (max <= 0) max = 1;
            // efficiency bars start from 70 % of the lowest month, so a winter drop shows
            float lo = 0;
            if (eff) { lo = max; for (float q : v) if (q > 0) lo = Math.min(lo, q); lo *= 0.7f; }
            // efficiency: each month in the colour of how it compares with all six
            float ek = 0, ew = 0;
            if (eff) for (float[] q : e) { ek += q[0]; ew += q[1]; }
            float avg = ew <= 0 || ek <= 0 ? 0 : ls.miles ? ek / 1.609344f / ew : ew / ek * 100;
            boolean any = false;
            for (int i = 0; i < 6; i++) {
                float x = 170 + i * 74, top = 566 - (eff ? 16 + 68 * (v[i] - lo) / Math.max(0.01f, max - lo) : 100 * v[i] / max);
                if (v[i] > 0) {
                    any = true;
                    r.set(x, top, x + 46, 566); p.setColor(eff && avg > 0 ? tint(Math.abs(monthTone(ls, v[i], avg)) < 8 ? CYAN : tone(monthTone(ls, v[i], avg)), i == 5 ? 0xFF : 0x99) : i == 5 ? CYAN : 0xFF2A4A57); c.drawRoundRect(r, 6, 6, p);
                    if (eff) text(Format.num(v[i], 1), x + 23, top - 8, 24, TEXT, regular, Paint.Align.CENTER);
                }
                text(names[i], x + 23, least > 0 ? 590 : 592, 24, DIM, regular, Paint.Align.CENTER);
                if (eff && !Float.isNaN(e[i][2]))
                    text(Math.round(ls.fahrenheit ? e[i][2] * 1.8f + 32 : e[i][2]) + "°", x + 23, least > 0 ? 621 : 618, 24, GREY, regular, Paint.Align.CENTER);
            }
            if (eff && !any) wrap("Fills in from the next charges: it needs the odometer at each one.", 160, 490, 448, 24, GREY);
            // driving between charges, over about the last 300 miles (500 km)
            float[] d = eff ? Sessions.recent(h, capKwh(), 480) : null;
            if (d != null && ls != null)
                text(Format.efficiency(ls, d[0], d[1]) + " over the last " + Format.dist(ls, d[0]) + " " + Format.unit(ls),
                    160, least > 0 ? 668 : 652, 26, TEXT, regular, Paint.Align.LEFT);
            }
        }

        card(664, 24, 1896 + E, 696);
        chip("충전", 700, 40, 846, 102, !showDrives, new Runnable() { public void run() { showDrives = false; } });
        chip("주행", 858, 40, 994, 102, showDrives && !showTrips, new Runnable() { public void run() { showDrives = true; showTrips = false; drivesFrom = 0; } });
        chip("경로", 1006, 40, 1130, 102, showDrives && showTrips, new Runnable() { public void run() { showDrives = showTrips = true; } });
        if (showDrives) { if (showTrips) trips(); else drives(); return; }
        if (h == null || h.isEmpty()) {
            text("아직 기록이 없습니다. 차량 충전 후 충전 내역이 여기에 표시됩니다.", 700, 150, 26, DIM, regular, Paint.Align.LEFT);
            return;
        }
        final int all = h.size();
        if (all > LIST_ROWS) {
            button("이전", 1572 + E, 40, 1706 + E, 102, false, chargesFrom > 0, new Runnable() { public void run() { chargesFrom = Math.max(0, chargesFrom - LIST_ROWS); } });
            button("다음", 1722 + E, 40, 1856 + E, 102, false, chargesFrom + LIST_ROWS < all, new Runnable() { public void run() { if (chargesFrom + LIST_ROWS < all) chargesFrom += LIST_ROWS; } });
        }
        float y = 150;
        for (int i = h.size() - 1 - chargesFrom, n = 0; i >= 0 && n < LIST_ROWS; i--, n++, y += 68) {
            final Sessions.Session x = h.get(i);
            int A = "dc".equals(x.kind) ? AMBER : CYAN;
            text(Format.day(x.end), 700, y, 26, TEXT, regular, Paint.Align.LEFT);
            text(kind(x), 800, y, 26, A, regular, Paint.Align.LEFT);
            text(fitW(x.where.isEmpty() ? x.place : x.where, 190 + E / 4, 26), 926, y, 26, DIM, regular, Paint.Align.LEFT);
            // the part of the battery it filled
            float bl = 1140 + E / 3, bw = 130;
            p.setColor(0xFF12222A); r.set(bl, y - 16, bl + bw, y - 1); c.drawRoundRect(r, 4, 4, p);
            p.setColor(A); r.set(bl + bw * x.soc0 / 100, y - 16, bl + Math.max(bw * x.soc0 / 100 + 4, bw * x.soc1 / 100), y - 1); c.drawRoundRect(r, 4, 4, p);
            text(Format.pct(x.soc0) + " \u2192 " + Format.pct(x.soc1) + "%", 1290 + E / 3, y, 26, TEXT, regular, Paint.Align.LEFT);
            text(Format.num(x.kwh, 1) + " kWh", 1560 + E / 2, y, 26, TEXT, regular, Paint.Align.RIGHT);
            int pc = priced(x);
            String each = x.kwh > 0.05f ? perKwh(x) : "";
            float ew = text(each, 1730 + E * 3 / 4, y, 26, tone(pc), regular, Paint.Align.RIGHT);
            if (pc != UNKNOWN && Math.abs(pc) >= 8) mark(1730 + E * 3 / 4 - ew - 22, y - 9, pc);
            text(Format.money(x.cost), 1856 + E, y, 26, TEXT, regular, Paint.Align.RIGHT);
            p.setColor(0xFF1E2731); thin(700, y + 25, 1856 + E, y + 26);
            hit(700, y - 42, 1856 + E, y + 25, new Runnable() { public void run() { session = x; } });
        }
    }

    // ------------------------------------------------------------ the drive log (core/Drives)

    /** a month's efficiency against the average, as more or less energy used */
    private static int monthTone(Snapshot s, float v, float avg) { return Math.round((s.miles ? avg / v : v / avg) * 100 - 100); }

    boolean showDrives;                                  // History lists drives, not charges
    boolean showTrips;                                   // ... or the regular trips among them (core/Trips)
    String trip;                                         // one opened: "from\nto"
    private List<Trips.Route> routesAre;
    private int routesN = -1;
    private long routesAt;

    private List<Trips.Route> routes() {
        List<com.nemesis.kilowatch.core.Drives.Drive> l = Monitor.drives == null ? new ArrayList<com.nemesis.kilowatch.core.Drives.Drive>() : Monitor.drives.history();
        long now = System.currentTimeMillis();
        if (routesAre == null || routesN != l.size() || Math.abs(now - routesAt) > 3600000) {
            routesAre = Trips.routes(l, now);
            routesN = l.size(); routesAt = now;
        }
        return routesAre;
    }

    private Trips.Route tripRoute() {
        for (Trips.Route r : routes()) if ((r.from + "\n" + r.to).equals(trip)) return r;
        return null;
    }

    private static String over(int pc) { return Math.abs(pc) < 8 ? "about usual" : Math.abs(pc) + "% " + (pc > 0 ? "more" : "less"); }

    /** History > Trips: the regular ones, with what they usually take and how the last one went */
    private void trips() {
        Snapshot s = Monitor.latest;
        List<Trips.Route> l = routes();
        if (l.isEmpty() || s == null) {
            wrap(prefs().getBoolean("driveLog", true) ? "아직 기록이 없습니다. 같은 장소 사이를 " + Trips.MIN + " drives between the same two of your places, each with its spot saved."
                : "The drive log is off (Settings > Help and privacy).", 700, 150, 1100 + E, 26, DIM);
            return;
        }
        float y = 156;
        for (int i = 0; i < l.size() && i < 6; i++, y += 90) {
            final Trips.Route t = l.get(i);
            com.nemesis.kilowatch.core.Drives.Drive d = t.last();
            float[] u = Trips.usual(t, d);
            text(fitW(t.from + " \u2192 " + t.to, 420 + E / 3, 30), 700, y, 30, TEXT, regular, Paint.Align.LEFT);
            text(t.runs.size() + " drives \u00b7 " + Format.num(s.miles ? t.km / 1.609344f : t.km, 1) + " " + Format.unit(s), 700, y + 32, 24, DIM, regular, Paint.Align.LEFT);
            text(Format.num(t.kwh(), 1) + " kWh", 1290 + E / 3, y, 30, TEXT, regular, Paint.Align.RIGHT);
            text(Format.efficiency(s, t.usual[0], t.usual[0] * t.kwh() / t.km), 1290 + E / 3, y + 32, 24, DIM, regular, Paint.Align.RIGHT);
            splitBar(new float[] { t.usual[1], t.usual[2], t.usual[3], t.usual[4], t.usual[5] }, 1340 + E / 2, 1540 + E / 2, y - 12, y + 4);
            if (u != null) {
                int pc = Trips.more(u, d);
                float lw = text("Last: " + over(pc), 1856 + E, y, 26, tone(pc), regular, Paint.Align.RIGHT);
                if (Math.abs(pc) >= 8) mark(1856 + E - lw - 28, y - 9, pc);
                text(Format.day(d.start), 1856 + E, y + 32, 24, DIM, regular, Paint.Align.RIGHT);
            }
            p.setColor(0xFF1E2731); thin(700, y + 47, 1856 + E, y + 48);
            hit(700, y - 42, 1856 + E, y + 47, new Runnable() { public void run() { trip = t.from + "\n" + t.to; } });
        }
    }

    /** one regular trip: what it usually takes, and its last drives side by side */
    private void trip(Trips.Route t) {
        Snapshot s = Monitor.latest;
        if (s == null) { waiting(); return; }
        float u = s.miles ? 1.609344f : 1;
        final Drives.Drive last = t.last();
        float[] us = Trips.usual(t, last);
        int pc = us == null ? UNKNOWN : Trips.more(us, last);
        card(128, 24, 640, 696);
        label(t.runs.size() + " drives" + (t.detours > 0 ? ", " + t.detours + " more another way" : ""), 160, 66);
        text(fitW(t.from + " \u2192 " + t.to, 448, 30), 160, 104, 30, TEXT, regular, Paint.Align.LEFT);
        hero(Format.num(t.kwh(), 1), "kWh usually", 160, 200);
        if (pc != UNKNOWN) badge(160, 222, pc, Math.abs(pc) < 8 ? "Last time: about usual" : "Last time: " + Math.abs(pc) + "% " + (pc > 0 ? "more" : "less"));
        effGauge(s, 160, 608, 290, t.km / t.kwh(), Float.NaN);
        float y = 382;
        line("전비", Format.efficiency(s, t.km, t.kwh()), y, TEXT); y += 43;
        line("Distance", Format.num(t.km / u, 1) + " " + Format.unit(s), y, TEXT); y += 43;
        line("Time", Math.max(1, Math.round(t.ms / 60000f)) + " min", y, TEXT); y += 43;
        if (!Float.isNaN(t.rate)) { line("Cost", "about " + Format.money(Math.max(0, t.kwh()) * t.rate), y, TEXT); y += 43; }
        Drives.Drive best = null;
        for (Drives.Drive d : t.runs) if (d.kwh() > 0 && (best == null || d.kwh() / d.km() < best.kwh() / best.km())) best = d;
        if (best != null) line("Best", Format.num(best.kwh(), 1) + " kWh, " + Format.day(best.start), y, GREEN);
        button("뒤로", 160, 622, 320, 686, false, true, new Runnable() { public void run() { trip = null; showDrives = showTrips = true; } });

        card(664, 24, 1896 + E, 696);
        float end = 1868 + E, l = 752, top = 176, bottom = 526;
        text("최근 주행 기록", 692, 76, 32, TEXT, regular, Paint.Align.LEFT);
        text(us == null ? "" : fitW("Last time: " + tripWhy(us, last), 1150 + E, 26), 692, 114, 26, DIM, regular, Paint.Align.LEFT);
        int n = Math.min(12, t.runs.size()), from = t.runs.size() - n;
        float max = t.kwh();
        for (int i = from; i < t.runs.size(); i++) { float q = 0; for (float v : t.runs.get(i).wh) q += Math.max(0, v); max = Math.max(max, q / 1000); }
        max = max <= 4 ? (float) Math.ceil(max * 2) / 2 : max <= 20 ? (float) Math.ceil(max) : (float) Math.ceil(max / 5) * 5;   // a round number on top
        float step = (end - l) / 12f, wide = Math.min(56, step - 22);
        grid(l, top, end, bottom, 12, 4);
        text(Format.num(max, max < 4 ? 1 : 0), l - 12, top + 8, 24, DIM, regular, Paint.Align.RIGHT);
        text("0", l - 12, bottom + 8, 24, DIM, regular, Paint.Align.RIGHT);
        text("kWh", 692, bottom + 34, 24, DIM, regular, Paint.Align.LEFT);
        for (int i = 0; i < n; i++) {
            final Drives.Drive d = t.runs.get(from + i);
            float x = l + step * (i + 0.5f), b = bottom;
            float[] w = Trips.usual(t, d);
            int q = w == null ? UNKNOWN : Trips.more(w, d);
            for (int k = 0; k < 5; k++) {
                if (d.wh[k] <= 0) continue;
                float h = (bottom - top) * d.wh[k] / 1000 / max;
                p.setStyle(Paint.Style.FILL); p.setColor(USE[k]);
                r.set(x - wide / 2, b - h + (h > 4 ? 2 : 0), x + wide / 2, b); c.drawRoundRect(r, 3, 3, p);
                b -= h;
            }
            // how it did: its energy in the colour of the verdict, an arrow beside it when it isn't about usual
            boolean odd = q != UNKNOWN && Math.abs(q) >= 8;
            String kw = Format.num(d.kwh(), 1);
            p.setTextSize(24); p.setTypeface(medium);
            float tw = p.measureText(kw), tx = x - (tw + (odd ? 20 : 0)) / 2;
            if (odd) mark(tx, bottom + 25, q);
            text(kw, tx + (odd ? 20 : 0), bottom + 34, 24, odd ? tone(q) : TEXT, medium, Paint.Align.LEFT);
            text(Format.day(d.start), x, bottom + 66, 24, DIM, regular, Paint.Align.CENTER);
            if (!Float.isNaN(d.outC)) text(Format.temp(s, d.outC), x, bottom + 96, 24, GREY, regular, Paint.Align.CENTER);
            hit(l + step * i, top, l + step * (i + 1), bottom + 104, new Runnable() { public void run() { drive = d; } });
        }
        float ly = bottom - (bottom - top) * t.kwh() / max;
        p.setColor(0xFFF2FBFE);
        for (float x = l; x < end; x += 18) c.drawRect(x, ly - 1.5f, Math.min(end, x + 10), ly + 1.5f, p);
        float kx = 692;
        for (int k = 0; k < 5; k++) {
            r.set(kx, 656, kx + 16, 672); p.setColor(USE[k]); c.drawRoundRect(r, 4, 4, p);
            kx += 26 + text(Power.NAMES[k], kx + 26, 672, 24, DIM, regular, Paint.Align.LEFT) + 28;
        }
        text((com.nemesis.kilowatch.core.Skin.light() ? "Dashed line: usual" : "White line: usual"), end, 672, 24, DIM, regular, Paint.Align.RIGHT);
    }

    /** "8.1 kWh, usually 6.9: 17% more than usual, mostly climate." */
    private static String tripWhy(float[] us, com.nemesis.kilowatch.core.Drives.Drive d) {
        String w = com.nemesis.kilowatch.core.Drives.why(d, us);
        return Format.num(d.kwh(), 1) + " kWh, usually " + Format.num(Trips.usualKwh(us, d), 1) + (w.isEmpty() || w.startsWith("About") ? "." : ": " + w);
    }

    private Trips.Next nextIs;
    private String nextKey;

    /** parked at one of the owner's places: the usual next outing from here, or null */
    private Trips.Next nextTrip(Snapshot s) {
        if (Monitor.drives == null || Monitor.place.isEmpty() || Float.isNaN(s.soc) || !(s.park || !s.carOn)) return null;
        String k = Monitor.place + "/" + Monitor.drives.history().size() + "/" + s.time / 600000;
        if (!k.equals(nextKey)) {
            nextKey = k;
            nextIs = Trips.next(Monitor.drives.history(), Monitor.place, s.time, java.util.TimeZone.getDefault());
        }
        return nextIs;
    }
    com.nemesis.kilowatch.core.Drives.Drive drive;       // one opened
    private int chargesFrom;
    private int drivesFrom;                              // how many newer ones are paged past
    private static final int LIST_ROWS = 8;

    private static String route(com.nemesis.kilowatch.core.Drives.Drive d) {
        if (d.from.isEmpty() && d.to.isEmpty()) return "";
        if (d.from.equals(d.to)) return "Round trip from " + d.from;
        return d.from.isEmpty() ? "To " + d.to : d.to.isEmpty() ? "From " + d.from : d.from + " \u2192 " + d.to;
    }

    private void drives() {
        final List<com.nemesis.kilowatch.core.Drives.Drive> l = Monitor.drives == null ? new ArrayList<com.nemesis.kilowatch.core.Drives.Drive>() : Monitor.drives.history();
        Snapshot s = Monitor.latest;
        if (l.isEmpty() || s == null) {
            text(prefs().getBoolean("driveLog", true) ? "아직 기록이 없습니다. 차량 전원을 끄면 주행 내역이 표시됩니다." : "The drive log is off (Settings > Help and privacy).", 700, 150, 26, DIM, regular, Paint.Align.LEFT);
            return;
        }
        if (l.size() > LIST_ROWS) {
            button("이전", 1572 + E, 40, 1706 + E, 102, false, drivesFrom > 0, new Runnable() { public void run() { drivesFrom = Math.max(0, drivesFrom - LIST_ROWS); } });
            button("다음", 1722 + E, 40, 1856 + E, 102, false, drivesFrom + LIST_ROWS < l.size(), new Runnable() { public void run() { if (drivesFrom + LIST_ROWS < l.size()) drivesFrom += LIST_ROWS; } });
        }
        float y = 150;
        for (int i = l.size() - 1 - drivesFrom, n = 0; i >= 0 && n < LIST_ROWS; i--, n++, y += 68) {
            final com.nemesis.kilowatch.core.Drives.Drive d = l.get(i);
            text(Format.day(d.start), 700, y, 26, TEXT, regular, Paint.Align.LEFT);
            text(Format.clock(d.start), 790 + Math.min(24, E / 8), y, 24, DIM, regular, Paint.Align.LEFT);
            text(fitW(route(d), 250 + E / 4, 26), 910 + Math.min(60, E / 4), y, 26, DIM, regular, Paint.Align.LEFT);
            text(Format.num(s.miles ? d.km() / 1.609344f : d.km(), 1) + " " + Format.unit(s), 1290 + E / 3, y, 26, TEXT, regular, Paint.Align.RIGHT);
            text(Format.num(d.kwh(), 1) + " kWh", 1420 + E / 2, y, 26, TEXT, regular, Paint.Align.RIGHT);
            splitBar(d.wh, 1440 + E / 2, 1560 + E / 2, y - 15, y - 1);
            int pc = against(usualFor(d), d);   // its efficiency in the colour of how it compares
            float ew = text(Format.efficiency(s, d.km(), d.kwh()), 1740 + E * 3 / 4, y, 26, tone(pc), regular, Paint.Align.RIGHT);
            if (pc != UNKNOWN && Math.abs(pc) >= 8) markEff(s, 1740 + E * 3 / 4 - ew - 22, y - 9, pc);
            text(Float.isNaN(d.rate) ? "" : Format.money(d.cost()), 1856 + E, y, 26, TEXT, regular, Paint.Align.RIGHT);
            p.setColor(0xFF1E2731); thin(700, y + 25, 1856 + E, y + 26);
            hit(700, y - 42, 1856 + E, y + 25, new Runnable() { public void run() { drive = d; } });
        }
    }

    /** the shares as one bar */
    private void splitBar(float[] wh, float l, float rr, float t, float b) {
        float sum = 0; int parts = 0;
        for (float v : wh) if (v > 0) { sum += v; parts++; }
        if (sum <= 0) return;
        float room = rr - l - 2 * (parts - 1) - 3 * parts, at = l;
        for (int i = 0; i < wh.length; i++) if (wh[i] > 0) {
            float w = 3 + room * wh[i] / sum;
            r.set(at, t, at + w, b); p.setColor(USE[i]); c.drawRoundRect(r, 3, 3, p);
            at += w + 2;
        }
    }

    private void drive(Drives.Drive d) {
        Snapshot s = Monitor.latest;
        if (s == null) { waiting(); return; }
        float hours = (d.end - d.start) / 3600000f, u = s.miles ? 1.609344f : 1;
        float[] same = Trips.usual(Trips.of(routes(), d), d), us = usualFor(d);
        int pc = against(us, d);
        card(128, 24, 640, 696);
        label(Format.day(d.start) + " \u00b7 " + Format.clock(d.start) + " \u2013 " + Format.clock(d.end), 160, 66);
        text(fitW(route(d).isEmpty() ? "Drive" : route(d), 448, 30), 160, 104, 30, TEXT, regular, Paint.Align.LEFT);
        String[] e = halves(Format.efficiency(s, d.km(), d.kwh()));
        hero(e[0], e[1], 160, 200);
        if (pc != UNKNOWN) badge(160, 222, pc, used(pc));
        else text(us == null ? "No usual yet to compare with" : "Too short to compare", 160, 252, 26, DIM, regular, Paint.Align.LEFT);
        effGauge(s, 160, 608, 290, d.kwh() > 0 ? d.km() / d.kwh() : Float.NaN, us == null ? Float.NaN : 1000 * us[0] / (us[1] + us[2] + us[3] + us[4] + us[5]));
        float y = 382;
        line("Distance", Format.num(d.km() / u, 1) + " " + Format.unit(s), y, TEXT); y += 43;
        line("에너지", Format.num(d.kwh(), 1) + " kWh", y, TEXT); y += 43;
        if (!Float.isNaN(d.soc0) && !Float.isNaN(d.soc1)) { line("Battery", Format.pct(d.soc0) + "% \u2192 " + Format.pct(d.soc1) + "%", y, TEXT); y += 43; }
        if (!Float.isNaN(d.rate)) { line("Cost", "about " + Format.money(d.cost()), y, TEXT); y += 43; }
        if (hours > 0.02f) { line("Average speed", Math.round(d.km() / u / hours) + (s.miles ? " mph" : " km/h"), y, TEXT); y += 43; }
        if (!Float.isNaN(d.outC)) line("Outside", Format.temp(s, d.outC), y, TEXT);
        button("뒤로", 160, 622, 320, 686, false, true, new Runnable() { public void run() { drive = null; } });

        card(664, 24, 1896 + E, 696);
        float end = 1868 + E;
        chip("에너지", end - 300, 40, end - 156, 98, !driveStyle, new Runnable() { public void run() { driveStyle = false; } });
        chip("주행", end - 144, 40, end, 98, driveStyle, new Runnable() { public void run() { driveStyle = true; } });
        if (driveStyle) { driving(s, d, end); return; }
        text("에너지 사용 내역", 692, 76, 32, TEXT, regular, Paint.Align.LEFT);
        String why = same != null ? tripWhy(same, d) : Drives.why(d, us);
        text(fitW(why.isEmpty() ? (us == null ? "Compared with your usual once there are more drives." : "") : why, end - 692, 26), 692, 130, 26, DIM, regular, Paint.Align.LEFT);
        splitBar(d.wh, 692, end, 152, 186);
        // per distance, this drive over the usual; a part that made a real difference is in its colour
        float max = 1, sum = 0, was = 0;
        for (int i = 0; i < 5; i++) {
            max = Math.max(max, Math.max(d.wh[i] / d.km(), us == null ? 0 : us[i + 1] / us[0]));
            sum += Math.max(0, d.wh[i]);
            if (us != null) was += us[i + 1] / us[0];
        }
        float bl = 1010, br = end - 250;
        String per = " Wh/" + Format.unit(s);
        for (int i = 0; i < 5; i++) {
            float yy = Float.isNaN(d.regen) ? 236 + i * 86 : 222 + i * 67, a = Math.max(0, d.wh[i] / d.km()), b = us == null ? 0 : Math.max(0, us[i + 1] / us[0]);
            int part = pc == UNKNOWN || was <= 0 ? UNKNOWN : Math.round((a - b) / was * 100);
            boolean moved = part != UNKNOWN && Math.abs(part) >= 8;
            p.setStyle(Paint.Style.FILL); p.setColor(tint(USE[i], 0x2C)); c.drawCircle(724, yy, 28, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(USE[i]); c.drawCircle(724, yy, 28, p); p.setStyle(Paint.Style.FILL);
            useIcon(i, 724, yy, TEXT);
            text(Power.NAMES[i], 776, yy - 4, 28, TEXT, regular, Paint.Align.LEFT);
            text((i == 4 && d.guess ? "\u2248 " : "") + Format.num(d.wh[i] / 1000f, 2) + " kWh \u00b7 " + share(Math.max(0, d.wh[i]), sum), 776, yy + 28, 24, DIM, regular, Paint.Align.LEFT);
            p.setColor(0xFF0F1D24); r.set(bl, yy - 13, br, yy + 13); c.drawRoundRect(r, 6, 6, p);
            if (a > 0) {
                String key = "u" + i + "," + (int) bl + "," + (int) br;
                Shader g = cardShaders.get(key);
                if (g == null) cardShaders.put(key, g = new LinearGradient(bl, 0, br, 0, tint(USE[i], 0x99), USE[i], Shader.TileMode.CLAMP));
                p.setColor(0xFFFFFFFF); p.setShader(g); r.set(bl, yy - 13, bl + Math.max(6, (br - bl) * a / max), yy + 13); c.drawRoundRect(r, 6, 6, p); p.setShader(null);
            }
            float vw = text(Math.round(d.wh[i] / d.km() * u) + per, end, yy - 2, 28, moved ? tone(part) : TEXT, regular, Paint.Align.RIGHT);
            if (moved) mark(end - vw - 28, yy - 12, part);
            if (us != null) {
                float x = bl + (br - bl) * b / max;
                p.setColor(0xFFF2FBFE); usualAt(x, yy - 20, yy + 20);
                text("usual " + Math.round(us[i + 1] / us[0] * u), end, yy + 28, 24, DIM, regular, Paint.Align.RIGHT);
            }
        }
        if (!Float.isNaN(d.regen)) recovered(d, bl, br, end);
        String marks = com.nemesis.kilowatch.core.Skin.light() ? "Dark marks" : "White marks";
        text(us == null ? "" : marks + ": your usual" + (same != null ? " on this trip" : ""), 692, 670, 24, GREY, regular, Paint.Align.LEFT);
    }

    private boolean driveStyle;   // a drive's page shows how it was driven

    /** what the motors used, and the part braking gave back */
    private void recovered(Drives.Drive d, float bl, float br, float end) {
        float used = d.wh[0] + d.regen, share = Style.back(d), usual = Style.usualBack(Trips.of(routes(), d), Monitor.drives.history(), d), yy = 588;
        if (Float.isNaN(share)) return;
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF1B3038); thin(692, 530, end, 531);
        p.setColor(tint(GREEN, 0x2C)); c.drawCircle(724, yy, 32, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(GREEN); c.drawCircle(724, yy, 32, p);
        p.setColor(TEXT); p.setStrokeWidth(2.6f); r.set(711, yy - 13, 737, yy + 13); c.drawArc(r, -40, 285, false, p);   // round and back
        p.setStyle(Paint.Style.FILL);
        path.reset(); path.moveTo(725, yy - 19); path.lineTo(725, yy - 5); path.lineTo(715, yy - 12); path.close(); c.drawPath(path, p);
        text("회생 에너지", 776, yy - 4, 28, TEXT, regular, Paint.Align.LEFT);
        text("of " + Format.num(used / 1000f, 2) + " kWh", 776, yy + 28, 24, DIM, regular, Paint.Align.LEFT);
        // the whole bar is what the motors used; the green end came back
        float at = br - (br - bl) * Math.min(1, share);
        p.setColor(tint(USE[0], 0x77)); r.set(bl, yy - 20, br, yy + 20); c.drawRoundRect(r, 6, 6, p);
        p.setColor(GREEN); r.set(at, yy - 20, br, yy + 20); c.drawRoundRect(r, 6, 6, p);
        p.setColor(0x66070D11);
        if (words == null) for (float x = at + 14; x < br - 4; x += 14) { path.reset(); path.moveTo(x, yy - 6); path.lineTo(x - 6, yy); path.lineTo(x, yy + 6); path.lineTo(x + 3, yy + 6); path.lineTo(x - 3, yy); path.lineTo(x + 3, yy - 6); path.close(); c.drawPath(path, p); }
        if (!Float.isNaN(usual)) { float x = br - (br - bl) * Math.min(1, usual); p.setColor(0xFFF2FBFE); usualAt(x, yy - 27, yy + 27); }
        text("+" + Format.num(d.regen / 1000f, 2) + " kWh", end, yy - 2, 28, GREEN, regular, Paint.Align.RIGHT);
        text(Math.round(share * 100) + "%" + (Float.isNaN(usual) ? " came back" : ", usual " + Math.round(usual * 100) + "%"), end, yy + 28, 24, DIM, regular, Paint.Align.RIGHT);
    }

    private static final String[] STEPS = { "평소", "Speed", "Starts and stops", "Climate", "Everything else", "이번 주행" };

    /** from the usual to this drive, a step for each thing that changed it: up used more, down less */
    private void steps(float[] v, boolean same, float end) {
        float l = 692, top = 214, bottom = 408, col = (end - l) / 6, wide = Math.min(132, col - 36);
        // the scale shows the steps: the two totals are cut off below, and fade out to say so
        float lo = Math.min(v[0], v[5]), hi = Math.max(v[0], v[5]), at = v[0];
        for (int i = 1; i < 5; i++) { at += v[i]; lo = Math.min(lo, at); hi = Math.max(hi, at); }
        float least = Math.max(0.05f, Math.abs(v[0]) * 0.12f);
        if (hi - lo < least) { float m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2; }
        float px = (bottom - top - 56) / (hi - lo);
        // the two that are down to the driver, together
        r.set(l + col + 4, 154, l + 3 * col - 4, 450); p.setStyle(Paint.Style.FILL); p.setColor(0x0A5CD3F2); c.drawRoundRect(r, 12, 12, p);
        text(same ? "How you drove" : "Speed and roads", l + 2 * col, 184, 24, TEXT, regular, Paint.Align.CENTER);
        at = v[0];
        for (int i = 0; i < 6; i++) {
            float x = l + col * (i + 0.5f), was = at;
            boolean whole = i == 0 || i == 5;
            if (whole) at = v[i]; else at += v[i];
            float y = top + (hi - at) * px, y0 = whole ? bottom : top + (hi - was) * px;
            boolean some = !whole && Math.abs(v[i]) >= Math.max(0.02f, Math.abs(v[0]) * 0.02f);
            int color = whole ? TEXT : !some ? TEXT : v[i] > 0 ? AMBER : GREEN;
            if (i > 0) {   // on from the one before
                float y1 = top + (hi - (i == 5 ? at : was)) * px;
                p.setColor(0xFF4A6570);
                for (float q = x - col + wide / 2 + 3; q < x - wide / 2 - 2; q += 9) c.drawRect(q, y1 - 1, Math.min(q + 5, x - wide / 2 - 2), y1 + 1, p);
            }
            r.set(x - wide / 2, Math.min(y, y0) - (whole ? 0 : 2), x + wide / 2, Math.max(y, y0) + (whole ? 0 : 2));
            if (whole) {
                int cc = i == 0 ? 0xFF5E7E8C : 0xFF2AA3C7;
                p.setColor(0xFFFFFFFF); p.setShader(new LinearGradient(0, y, 0, bottom, cc, tint(cc, 0x10), Shader.TileMode.CLAMP));
                c.drawRoundRect(r, 6, 6, p); p.setShader(null);
                p.setColor(0xFF0A151A);   // a break: the bar goes on further down than drawn
                for (int k = 0; k < 2; k++) {
                    float b = bottom - 30 + k * 12;
                    path.reset(); path.moveTo(x - wide / 2 - 2, b + 5); path.lineTo(x + wide / 2 + 2, b - 5); path.lineTo(x + wide / 2 + 2, b); path.lineTo(x - wide / 2 - 2, b + 10); path.close();
                    c.drawPath(path, p);
                }
            } else { p.setColor(some ? color : 0xFF7F98A3); c.drawRoundRect(r, 4, 4, p); }
            String say = whole ? Format.num(v[i], 1) + " kWh" : (v[i] >= 0.005f ? "+" : v[i] <= -0.005f ? "\u2212" : "") + Format.num(Math.abs(v[i]), 2);
            text(say, x, whole || v[i] >= 0 ? r.top - 10 : r.bottom + 28, 26, color, medium, Paint.Align.CENTER);
            text(STEPS[i], x, 438, 24, whole || i <= 2 ? TEXT : DIM, regular, Paint.Align.CENTER);
        }
    }

    /** how it was driven, and whether that helped (core/Style) */
    private void driving(Snapshot s, Drives.Drive d, float end) {
        text("운전 습관", 692, 76, 32, TEXT, regular, Paint.Align.LEFT);
        if (!Style.known(d)) {
            wrap(d.style.km <= 0 ? "Nothing here for this drive. Kilowatch started following how you drive in 0.2.0, and needs the car's speed for it."
                    + (ChargePort.speedError == null ? "" : " Speed: " + ChargePort.speedError)
                : d.km() < 1.6f ? "Too short to say anything about."
                : "The car's speed was only seen for part of this drive, or didn't agree with the odometer, so nothing is worked out from it. By speed: "
                    + Format.num((float) d.style.km / (s.miles ? 1.609344f : 1), 1) + " " + Format.unit(s) + " of " + Format.num(d.km() / (s.miles ? 1.609344f : 1), 1) + ".", 692, 150, end - 692, 28, DIM);
            return;
        }
        float u = s.miles ? 1.609344f : 1;
        Trips.Route route = Trips.of(routes(), d);
        Style.Usual us = Style.usual(route, Monitor.drives.history(), d);
        Style y = d.style;
        if (us == null) text("Compared with your usual once there are more drives.", 692, 130, 26, DIM, regular, Paint.Align.LEFT);
        else {
            boolean same = Style.sameTrip(route, d);
            int[] v = Style.parts(d, us);
            int by = v[Style.SPEED] + v[Style.STOPS];
            text(Style.verdict(v, same), 692, 130, 26, Math.abs(by) < 4 ? TEXT : by > 0 ? AMBER : GREEN, regular, Paint.Align.LEFT);
            steps(Style.steps(d, us), same, end);
        }
        float top = us == null ? 176 : 466, w = (end - 692 - 3 * 14) / 4;
        Style o = us == null ? null : us.style;
        tile(692, top, w, "Speed on the move", String.valueOf(Math.round(y.speed() / u)), s.miles ? "mph" : "km/h", o == null ? "without stops" : "usual " + Math.round(o.speed() / u));
        tile(692 + (w + 14), top, w, "Hard starts", String.valueOf(y.go), "", o == null ? "" : often(o.go / o.km * y.km));
        tile(692 + 2 * (w + 14), top, w, "Hard braking", String.valueOf(y.brake), "", o == null ? "" : often(o.brake / o.km * y.km));
        tile(692 + 3 * (w + 14), top, w, "Stops", String.valueOf(y.stops), Math.round(y.stopped / 60) + " min", o == null ? "" : often(o.stops / o.km * y.km));
        // the distance by how fast the road was
        float by = top + 138, room = end - 692 - 4, at = 692;
        double fast = Math.max(0, y.km - y.town - y.road);
        double[] part = { y.town, y.road, fast };
        int[] shade = { 0xFF2AA3C7, 0xFF3FC9A0, 0xFFC6E84E };
        String[] name = s.miles ? new String[] { "under 30 mph", "30 to 55", "over 55" } : new String[] { "under 50 km/h", "50 to 90", "over 90" };
        float kx = 692;
        if (o != null) {   // the usual under it, thinner
            double[] op = { o.town, o.road, Math.max(0, o.km - o.town - o.road) };
            float ox = 692;
            for (int i = 0; i < 3; i++) {
                float pw = (float) (room * op[i] / o.km);
                p.setStyle(Paint.Style.FILL); p.setColor(tint(shade[i], 0x77));
                if (pw >= 1) { r.set(ox, by + 20, ox + pw, by + 26); c.drawRoundRect(r, 3, 3, p); ox += pw + 2; }
            }
        }
        for (int i = 0; i < 3; i++) {
            float pw = (float) (room * part[i] / y.km);
            p.setStyle(Paint.Style.FILL); p.setColor(shade[i]);
            if (pw >= 1) { r.set(at, by, at + pw, by + 16); c.drawRoundRect(r, 4, 4, p); at += pw + 2; }
            r.set(kx, by + 40, kx + 16, by + 56); c.drawRoundRect(r, 4, 4, p);
            kx += 26 + text(name[i] + ": " + Math.round(part[i] / y.km * 100) + "%", kx + 26, by + 56, 24, DIM, regular, Paint.Align.LEFT) + 28;
        }
        text(us == null ? "" : "Estimated. Thin bar: your usual", end, by + 56, 24, GREY, regular, Paint.Align.RIGHT);
    }

    /** the usual count over this drive's distance */
    private static String often(double n) { return n > 0 && n < 0.5 ? "usual under 1" : "usual " + Math.round(n); }

    private void tile(float l, float t, float w, String name, String v, String unit, String under) {
        text(name, l + 18, t + 32, 24, DIM, regular, Paint.Align.LEFT);
        float x = text(v, l + 18, t + 76, 40, TEXT, light, Paint.Align.LEFT);
        text(unit, l + 26 + x, t + 76, 24, DIM, regular, Paint.Align.LEFT);
        text(under, l + 18, t + 108, 24, GREY, regular, Paint.Align.LEFT);
    }

    private static String kind(Sessions.Session x) {
        return "dc".equals(x.kind) ? "DC" : "away".equals(x.kind) ? "While off" : "AC";
    }

    private static boolean power(List<float[]> sm) {
        for (float[] v : sm) if (!Float.isNaN(v[2]) && v[2] > 0) return true;
        return false;
    }

    private void session(Sessions.Session x) {
        List<float[]> sm = Monitor.sessions == null ? new ArrayList<float[]>() : Monitor.sessions.samples(x);
        boolean dc = "dc".equals(x.kind);
        int A = dc ? AMBER : CYAN;
        Snapshot ls = Monitor.latest;
        float hours = (x.end - x.start) / 3600000f;
        card(128, 24, 640, 696);
        label(Format.day(x.end) + " \u00b7 " + Format.clock(x.start) + " \u2013 " + Format.clock(x.end), 160, 66);
        String at = x.where.isEmpty() ? x.place : x.where;
        text(fitW(kind(x) + (at.isEmpty() ? "" : " \u00b7 " + at), 448, 30), 160, 104, 30, A, regular, Paint.Align.LEFT);
        hero((x.estimated ? "\u2248" : "") + Format.num(x.kwh, 1), "kWh", 160, 200);
        text(Format.money(x.cost), 608, 200, 48, TEXT, light, Paint.Align.RIGHT);
        int pc = priced(x);
        if (pc != UNKNOWN) badge(160, 222, pc, perKwh(x) + " per kWh" + (Math.abs(pc) < 8 ? ", as usual" : x.cost < 0.005f ? "" : ", " + Math.abs(pc) + "% " + (pc > 0 ? "more" : "less")));
        else if (x.kwh > 0.05f) text(perKwh(x) + " per kWh", 160, 252, 26, DIM, regular, Paint.Align.LEFT);
        // the part of the battery it filled
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF0F1D24); r.set(160, 290, 608, 312); c.drawRoundRect(r, 5, 5, p);
        float b0 = 160 + 448 * x.soc0 / 100, b1 = Math.max(b0 + 6, 160 + 448 * x.soc1 / 100);
        if (dc) p.setColor(AMBER); else { p.setColor(0xFFFFFFFF); p.setShader(glowAcross(160, 608)); }
        r.set(b0, 290, b1, 312); c.drawRoundRect(r, 5, 5, p); p.setShader(null);
        p.setColor(0x66070D11);
        for (int k = 1; k < 10; k++) { float g = 160 + 448 * k / 10f; if (g > b0 + 3 && g < b1 - 3) c.drawRect(g, 290, g + 1.5f, 312, p); }
        String from = Format.pct(x.soc0) + "%", to = Format.pct(x.soc1) + "%";
        text(from + " \u2192 " + to, 160, 340, 26, TEXT, regular, Paint.Align.LEFT);
        text("+" + Level.gain(x.soc0, x.soc1) + "%", 608, 340, 26, DIM, regular, Paint.Align.RIGHT);
        // rows only for what is known
        float y = 394;
        if (x.wallKwh > x.kwh) {   // what the cost is for
            line("From the wall", "about " + Format.num(x.wallKwh, 1) + " kWh", y, TEXT); y += 43;
        }
        if (!Float.isNaN(x.touRate) && x.touKwh >= 0.05f) {
            line(x.touRate <= 0 ? "Free hours" : "Time-of-use", Format.num(x.touKwh, 1) + " kWh" + (x.touRate <= 0 ? "" : (x.touMixed ? ", avg " + rateText(Math.round(x.touRate * 100) / 100f) : " at " + rateText(x.touRate))), y, x.touRate <= 0 ? GREEN : TEXT); y += 43;
        }
        if (!Float.isNaN(x.peakKw)) { line("Peak power", Format.num(x.peakKw, 1) + " kW", y, TEXT); y += 43; }
        if (hours > 0.05f && !x.estimated) { line("Average power", Format.num(x.kwh / hours, 1) + " kW", y, TEXT); y += 43; }
        float[] d = null;
        List<Sessions.Session> all = Monitor.sessions == null ? null : Monitor.sessions.history();
        if (all != null) for (int i = 1; i < all.size(); i++) if (all.get(i).start == x.start) { d = Sessions.between(all.get(i - 1), x, capKwh()); break; }
        if (d != null && ls != null) {
            // against the same reckoning (the battery level between charges), and not for a short hop: a level step says little there
            float[] us = Sessions.recent(all, capKwh(), 480);
            int q = us == null || !(d[1] > 0) || d[0] < 30 ? UNKNOWN : Math.round((d[1] / d[0] / (us[1] / us[0]) - 1) * 100);
            String say = Format.dist(ls, d[0]) + " " + Format.unit(ls) + " at " + Format.efficiency(ls, d[0], d[1]);
            line(least > 0 ? "Before it" : "Driven before", say, y, tone(q));
            if (q != UNKNOWN && Math.abs(q) >= 8) { p.setTextSize(26); p.setTypeface(regular); markEff(ls, 608 - p.measureText(say) - 24, y - 9, q); }
        }
        // back to where it was opened from: the Charging page's last session card, or History
        button("뒤로", 160, 622, 320, 686, false, true, new Runnable() { public void run() {
            session = null;
            if (sessionFromCharging) { page = 0; sessionFromCharging = false; }
        } });

        card(664, 24, 1896 + E, 696);
        if (sm.size() < 2) {
            text("배터리 잔량", 692, 76, 32, TEXT, regular, Paint.Align.LEFT);
            text(x.estimated ? "Charged while the car was off: worked out from the battery level, no samples."
                : "No samples kept for this session.", 692, 122, 26, DIM, regular, Paint.Align.LEFT);
            return;
        }
        // power above, the battery under it, over the same time: each on its own scale
        float gl = 772, gr = 1868 + E, tmax = Math.max(1, sm.get(sm.size() - 1)[0]), kmax = 1;
        boolean power = power(sm);
        for (float[] v : sm) if (!Float.isNaN(v[2])) kmax = Math.max(kmax, v[2]);
        kmax = (float) Math.ceil(kmax / (kmax > 20 ? 50 : 2)) * (kmax > 20 ? 50 : 2);
        if (power) graph(sm, 2, "Power", kmax, " kW", gl, gr, 70, 118, 350, tmax, dc);
        graph(sm, 1, "배터리 잔량", 100, "%", gl, gr, power ? 410 : 70, power ? 456 : 118, 632, tmax, dc);
        int step = tmax > 240 ? 60 : tmax > 60 ? 30 : 10;
        for (int t = 0; t <= tmax; t += step) {
            float xx = gl + (gr - gl) * t / tmax;
            String say = t == 0 ? "시작" : t >= 60 ? (t / 60) + " h" + (t % 60 == 0 ? "" : " " + t % 60) : t + " min";
            text(say, xx, 668, 24, DIM, regular, t == 0 ? Paint.Align.LEFT : xx > gr - 30 ? Paint.Align.RIGHT : Paint.Align.CENTER);
        }
    }

    /** one line of a charge over its time, glowing, with light under it and its end marked */
    private void graph(List<float[]> sm, int k, String name, float max, String unit, float l, float rr, float ty, float t, float b, float tmax, boolean dc) {
        text(name, 692, ty, 28, TEXT, regular, Paint.Align.LEFT);
        grid(l, t, rr, b, 12, 4);
        text(Format.num(max, 0) + unit, l - 12, t + 8, 24, DIM, regular, Paint.Align.RIGHT);
        text("0", l - 12, b + 8, 24, DIM, regular, Paint.Align.RIGHT);
        path.reset(); shape.reset();
        float x = l, y = b, x0 = l;
        boolean on = false;
        for (float[] v : sm) {
            if (Float.isNaN(v[k])) continue;
            x = l + (rr - l) * v[0] / tmax; y = b - (b - t) * Math.min(1, v[k] / max);
            if (!on) { path.moveTo(x, y); shape.moveTo(x, b); shape.lineTo(x, y); x0 = x; on = true; } else { path.lineTo(x, y); shape.lineTo(x, y); }
        }
        if (!on) return;
        shape.lineTo(x, b); shape.close();
        int top = dc ? AMBER : k == 2 ? GLOW[1] : GLOW[0];
        String key = "s" + k + dc + (int) t + "," + (int) b;
        Shader g = cardShaders.get(key);
        if (g == null) cardShaders.put(key, g = new LinearGradient(0, t, 0, b, tint(top, 0x50), tint(top, 0x04), Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.FILL); p.setColor(0xFFFFFFFF); p.setShader(g); c.drawPath(shape, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        if (dc) p.setColor(AMBER); else p.setShader(glowAcross(l, rr));
        p.setStrokeWidth(12); p.setAlpha(0x26); c.drawPath(path, p);
        p.setStrokeWidth(3.4f); p.setAlpha(0xFF); c.drawPath(path, p);
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        end(x, y, 6, dc ? AMBER : GLOW[2]);
    }

    private final Path shape = new Path();
    private int pricedN = -1;
    private float priceAc, priceDc;   // the average; NaN under three charges

    private float price(List<Sessions.Session> h, boolean dc) {
        List<Sessions.Session> l = new ArrayList<Sessions.Session>();
        for (Sessions.Session x : h) if ("dc".equals(x.kind) == dc) l.add(x);
        return l.size() < 3 ? Float.NaN : Drives.rate(l, 10 * capKwh());
    }

    /** a charge's price per kWh over (+) or under (-) what this kind of charging (fast, or not) lately costs, in % */
    private int priced(Sessions.Session x) {
        List<Sessions.Session> h = Monitor.sessions == null ? null : Monitor.sessions.history();
        if (h == null || !(x.kwh > 0.05f)) return UNKNOWN;
        if (h.size() != pricedN) { pricedN = h.size(); priceAc = price(h, false); priceDc = price(h, true); }
        float priceIs = "dc".equals(x.kind) ? priceDc : priceAc;
        return priceIs > 0 ? Math.round((x.cost / x.kwh / priceIs - 1) * 100) : UNKNOWN;
    }

    private static String perKwh(Sessions.Session x) { return x.cost < 0.005f ? "Free" : Format.money(x.cost / x.kwh); }

    // ---------------------------------------------------------------- remote viewing, Home Assistant, settings

    private String qrFor;
    private boolean[][] qr;

    // ---------------------------------------------------------------- settings

    /** the settings sections, in the list on the left */
    private static final String[] SECTIONS = { "Changing settings", "스마트 충전", "Keys and pop-ups", "Rates and battery", "Remote access", "Backup", "Help and privacy" };
    int section;   // package-visible for the preview
    int remotePage;   // Remote access: 0 its three choices, 1 phone page, 2 Home Assistant, 3 your server

    // ---------------------------------------------------------------- the settings in ccNC's look
    //
    // As its own Setup: the sections' names on the left, a bar at the one that's open; on the right one scrolling list on the
    // wallpaper, each row a title with how it's set under it, a box to tick or a "›"; beside it a word on what it's for. The
    // choices of a row open as a list of their own. In the screen's own pixels, 896 wide as there. Kilowatch's own look has the same list beside its rail.

    int menuSub;                    // a list opened from a row (0: the section's own); package-visible for the preview
    float listY, listMax;   // how far the list is scrolled, and can be
    private int listKey = -1;
    private float ly;               // where the next row goes
    private static final float LT = 62, LL = 512;
    private float LB = 620, LR = 1408, GL = 1462;   // beside Kilowatch's own rail: taller, and a little narrower (settings)

    /** the list's rows are drawn between these two: cut off at its edges */
    private void beginList(int key) {
        if (key != listKey) { listKey = key; listY = 0; flingV = 0; }
        fling();
        listY = Math.max(0, Math.min(listMax, listY));
        ly = LT - listY;
        c.save();
        c.clipRect(LL - 8, LT, LR + 8, LB);
    }

    private void endList() {
        c.restore();
        listMax = Math.max(0, ly + listY - LB);
        if (listMax <= 0) return;
        float high = LB - LT, bar = Math.max(60, high * high / (high + listMax)), y = LT + (high - bar) * Math.min(1, listY / listMax);
        plain = true; p.setStyle(Paint.Style.FILL); p.setColor(com.nemesis.kilowatch.core.Skin.light() ? 0x55203040 : 0x55FFFFFF); plain = false;
        r.set(LR + 12, y, LR + 17, y + bar); c.drawRoundRect(r, 2.5f, 2.5f, p);
    }

    /** room for a row this high; false: not on screen now. Its line is drawn, and all of it is the target. */
    private boolean take(float high, Runnable run) {
        float t = ly, b = ly + high;
        ly = b;
        if (b <= LT || t >= LB) return false;
        if (b < LB) hair(LL, LR, b - 1.5f);
        if (run != null) rowHit(LL, t, LR, b, run);
        return true;
    }

    /** a target in the list: only what shows of it, and only when that's enough to press */
    private void rowHit(float l, float t, float rr, float b, Runnable run) {
        t = Math.max(t, LT); b = Math.min(b, LB);
        if (b - t >= 56) hit(l, t, rr, b, run);
    }

    /** a title and how it's set (null: only the title); "›" when it opens something; run null: only shown */
    private void item(String title, String now, int color, boolean opens, boolean enabled, Runnable run) {
        float x = LL + 44, room = LR - x - (opens ? 90 : 30), high = now == null ? 92 : 80 + wrapHeight(now, room, 28);
        if (!take(high, enabled ? run : null)) return;
        float y = ly - high;
        text(fitW(title, room, 32), x, y + (now == null ? 57 : 52), 32, enabled ? TEXT : GREY, medium, Paint.Align.LEFT);
        if (now != null) wrap(now, x, y + 92, room, 28, color);
        if (opens) chevron(LR - 48, y + high / 2, enabled ? TEXT : GREY);
    }

    private void opens(String title, String now, Runnable run) { item(title, now, DIM, true, true, run); }

    private void chevron(float x, float y, int color) {
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f); p.setStrokeCap(Paint.Cap.ROUND); inked = true; p.setColor(color); inked = false;
        c.drawLine(x - 7, y - 13, x + 6, y, p); c.drawLine(x + 6, y, x - 7, y + 13, p);
        p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.BUTT);
    }

    /** ccNC's tick box (or its round one, for one of several) left of the title */
    private void tick(String title, String now, int color, boolean on, boolean round, Runnable run) {
        float x = LL + 142, room = LR - x - 30, high = now == null ? 92 : 80 + wrapHeight(now, room, 28);
        if (!take(high, run)) return;
        float y = ly - high, bx = LL + 84, by = y + (now == null ? 46 : 41);
        r.set(bx - 20, by - 20, bx + 20, by + 20);
        float k = round ? 20 : 8;
        p.setStyle(Paint.Style.FILL);
        if (on) {
            p.setColor(CYAN); c.drawRoundRect(r, k, k, p);
            inked = true; p.setColor(0xFF06161C); inked = false;
            if (round) c.drawCircle(bx, by, 8, p);
            else {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4.5f); p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(bx - 10, by + 1, bx - 3, by + 8, p); c.drawLine(bx - 3, by + 8, bx + 10, by - 7, p);
                p.setStrokeCap(Paint.Cap.BUTT);
            }
        } else {
            r.inset(1.5f, 1.5f);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); inked = true; p.setColor(DIM); inked = false;
            c.drawRoundRect(r, k, k, p);
        }
        p.setStyle(Paint.Style.FILL);
        text(fitW(title, room, 32), x, y + (now == null ? 57 : 52), 32, TEXT, medium, Paint.Align.LEFT);
        if (now != null) wrap(now, x, y + 92, room, 28, color);
    }

    private void check(String title, String now, boolean on, Runnable run) { tick(title, now, DIM, on, false, run); }

    /** a part of the list with a name of its own */
    private void heading(String title) {
        if (!take(84, null)) return;
        float y = ly - 84;
        p.setStyle(Paint.Style.FILL); p.setColor(CYAN); c.drawRect(LL + 44, y + 28, LL + 47, y + 58, p);
        text(title, LL + 62, y + 53, 28, DIM, regular, Paint.Align.LEFT);
    }

    /** words in the list: something it's found out, or that stops it */
    private void note(String say, int color) {
        float room = LR - LL - 94, high = 34 + wrapHeight(say, room, 28);
        if (take(high, null)) wrap(say, LL + 44, ly - high + 46, room, 28, color);
    }

    /** ccNC's sliding switch: one of a few, side by side under the title. It belongs to the row above, so it's set in like its text. */
    private void segments(String title, String[] names, int now, final Choice pick) {
        if (!take(164, null)) return;
        float y = ly - 164, x = LL + 142, w = Math.min(240, (LR - x - 44) / names.length);
        text(title, x, y + 46, 28, DIM, regular, Paint.Align.LEFT);
        r.set(x, y + 66, x + w * names.length, y + 140);
        wash(r, 12);
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            float l = x + i * w;
            if (i == now) { r.set(l + 4, y + 70, l + w - 4, y + 136); p.setStyle(Paint.Style.FILL); inked = true; p.setColor(CYAN); inked = false; c.drawRoundRect(r, 9, 9, p); }
            text(names[i], l + w / 2, y + 113, 28, i == now ? 0xFF06161C : TEXT, i == now ? medium : regular, Paint.Align.CENTER);
            rowHit(l, y + 66, l + w, y + 140, new Runnable() { public void run() { pick.pick(k); } });
        }
    }

    /** a value with - and + at the right; set in like the row it belongs to */
    private void spin(String title, String now, Runnable minus, Runnable plus) {
        if (!take(96, null)) return;
        float y = ly - 48;
        text(title, LL + 142, y + 10, 28, DIM, regular, Paint.Align.LEFT);
        if (y - 32 < LT || y + 32 > LB) { text(now, LR - 154, y + 10, 32, TEXT, regular, Paint.Align.CENTER); return; }   // half gone at an edge: not to press
        stepper(LR - 154, y, now, 110, minus, plus);
    }

    /** the words beside the list */
    private float guide(String say, float y) { return wrap(say, GL, y, 1876 + E - GL, 28, DIM); }

    /** the first row of a list opened from another: its name, and back */
    private void back(String title, Runnable run) {
        if (!take(92, run)) return;
        float x = LL + 30, y = ly - 46;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f); p.setStrokeCap(Paint.Cap.ROUND); p.setColor(TEXT);
        c.drawLine(x + 6, y - 13, x - 7, y, p); c.drawLine(x - 7, y, x + 6, y + 13, p);
        p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.BUTT);
        text(title, LL + 62, y + 11, 32, TEXT, medium, Paint.Align.LEFT);
    }

    private Runnable sub(final int k) { return new Runnable() { public void run() { menuSub = k; } }; }

    /** what's open, for the bar's title */
    String crumbs() {
        if (page != 3) return "";
        if (section == 4 && remotePage > 0) return REMOTE[remotePage - 1];
        return section == 2 && menuSub > 0 ? menuSub == 1 ? "Head unit star key" : "Steering wheel star key" : "";
    }

    private void settings(Snapshot s) {
        final SharedPreferences sp = prefs();
        LB = low(620); LR = roomy ? 1408 : 1340; GL = LR + 54;
        final float step = roomy ? 79 : 86;
        final Context ctx = getContext();
        if (section != 2) menuSub = 0;
        for (int i = 0; i < SECTIONS.length; i++) {
            final int k = i;
            float y = LT + i * step;
            if (i == section) {
                r.set(0, y, 480, y + step);
                wash(r, 0);
                r.set(6, y + 18, 14, y + 61); p.setColor(CYAN); c.drawRoundRect(r, 4, 4, p);
            }
            text(fitW(SECTIONS[i], 420, 36), 44, y + 52, 36, i == section ? TEXT : DIM, i == section ? medium : regular, Paint.Align.LEFT);
            hit(0, y, 480, y + step, new Runnable() { public void run() { section = k; remotePage = menuSub = 0; } });
        }
        if (remotePage > 0 && section == 4 || menuSub > 0) wayBack = new Runnable() { public void run() { remotePage = menuSub = 0; } };
        beginList(section * 100 + remotePage * 10 + menuSub);
        if (!framed && wayBack != null) back(crumbs(), wayBack);   // ccNC's bar says what's open, and has a back of its own
        switch (section) {
            case 0: listChanges(sp, ctx); break;
            case 1: listSmart(sp, ctx, s); break;
            case 2: listKeys(sp, ctx); break;
            case 3: listRates(sp, s); break;
            case 4:
                if (remotePage == 1) listPhone(sp, ctx);
                else if (remotePage == 2) listMqtt(sp, ctx);
                else if (remotePage == 3) listServer(ctx);
                else listRemote(sp, ctx);
                break;
            case 5: listBackup(sp, ctx); break;
            default: listHelp(sp, ctx, s); break;
        }
    }

    private void listChanges(SharedPreferences sp, Context ctx) {
        boolean allow = sp.getBoolean("allowChanges", true);
        check("Let Kilowatch change charge settings", allow && SmartCharge.offPending(ctx) ? "Putting Smart charging's changes back first, then off"
            : allow ? "Each change is sent when you tap it, and read back" : "Off: Kilowatch only reads", allow, new Runnable() { public void run() { switchChanges(); } });
        heading("With ccNC");
        check("Look like ccNC", "Full screen, with its bars, theme and font", CcncLook.wanted(ctx), new Runnable() { public void run() { switchLook(); } });
        note("If you change off-peak hours in ccNC, Smart charging leaves them alone until you next plug in.", DIM);
        endList();
        guide("Covers everything Kilowatch can send to the car: charge limits, AC current, off-peak hours, departures, full charges, Stop charging and preconditioning. "
            + "The car keeps what it was sent after you switch this off.", 108);
    }

    private void listSmart(final SharedPreferences sp, final Context ctx, Snapshot s) {
        boolean on = SmartCharge.on(ctx), enough = SmartCharge.enough(ctx), warm = SmartCharge.warm(ctx), f = s != null && s.fahrenheit;
        smartStop(ctx, on, enough, warm);
        if (stopSay != null) { item(stopFix, stopSay, AMBER, true, true, stopGo); }
        else if (SmartCharge.tonight(ctx) != null) opens("오늘 밤 충전 계획", tonightSay(), new Runnable() { public void run() { tonightOpen = true; } });
        check("Ready just in time", "Finishes " + SmartCharge.buffer(ctx) + " min before you usually leave " + SmartCharge.home(ctx), on, flip("smartOn", false));
        if (on) {
            final int floor = SmartCharge.floor(ctx);
            spin("Don't hold back below", floor + "%", new Runnable() { public void run() { sp.edit().putInt("smartFloor", Math.max(SmartCharge.FLOOR_MIN, floor - 5)).apply(); } },
                new Runnable() { public void run() { sp.edit().putInt("smartFloor", Math.min(SmartCharge.FLOOR_MAX, floor + 5)).apply(); } });
        }
        check("Just enough for tomorrow", "What that day usually uses, plus some spare", enough, flip("smartEnough", false));
        if (enough) {
            String[] n = new String[SmartCharge.EXTRAS.length];
            int at = -1;
            for (int i = 0; i < n.length; i++) { n[i] = "+" + SmartCharge.EXTRAS[i] + "%"; if (SmartCharge.EXTRAS[i] == SmartCharge.extra(ctx)) at = i; }
            segments("Spare on top of a usual day", n, at, new Choice() { public void pick(int k) { sp.edit().putInt("smartExtra", SmartCharge.EXTRAS[k]).apply(); } });
        }
        check("Warm the car before I leave", "On cold days, with defrost below freezing", warm, flip("smartWarm", false));
        if (warm) {
            final int[] b = { 10, 0, SmartCharge.WARM_ALWAYS };
            String[] n = { "Below " + SmartCharge.temp(b[0], f), "Below " + SmartCharge.temp(b[1], f), "Always" };
            int at = -1;
            for (int i = 0; i < b.length; i++) if (b[i] == SmartCharge.warmBelow(ctx)) at = i;
            segments("When it's this cold outside", n, at, new Choice() { public void pick(int k) { sp.edit().putInt("smartWarmBelow", b[k]).apply(); } });
            final int wt = SmartCharge.warmTemp(ctx);
            spin("Warm to", ChargePlan.tempOk(wt) ? ChargePlan.temp(wt, f) : "Car's", new Runnable() { public void run() {
                    sp.edit().putInt("smartWarmTemp", ChargePlan.tempOk(wt) && wt == ChargePlan.TEMP_MIN ? -1 : stepTemp(wt, -1)).apply();
                } }, new Runnable() { public void run() { sp.edit().putInt("smartWarmTemp", stepTemp(wt, 1)).apply(); } });
        }
        heading("What Kilowatch has learned");
        if (on) {
            final float own = SmartCharge.ownKw(ctx);
            opens("Charger speed at " + SmartCharge.home(ctx), Float.isNaN(own) ? "Learned from your charges" : Format.num(own, 1) + " kW, set by you", new Runnable() { public void run() { askCharger(own); } });
        }
        long now = System.currentTimeMillis();
        if (learned == null || now - learnedAt > 30000) { learned = learn(ctx, s, now); learnedAt = now; }
        for (String l : learned) note(l, DIM);
        endList();
        String st = smartNow(on || enough || warm);
        float y = guide("Kilowatch learns when you usually leave each place and plans the night around it. Your own schedule and limit go back when you unplug.", 108);
        if (stopSay == null && SmartCharge.tonight(ctx) == null && st != null && !st.isEmpty()) guide(st, y + 24);
    }

    private static String tonightSay() {
        com.nemesis.kilowatch.core.JustInTime.Plan a = SmartCharge.active;
        return a == null ? SmartCharge.status : "Starts " + com.nemesis.kilowatch.core.Habits.clock(a.startMin) + ", ready by " + Format.clock(a.ready);
    }

    /** a star key's line: what it does, or how a change is going */
    private void keyItem(String title, int now, StarKey.Pending pending, long stuckMs, String said, long saidAt, boolean fixed, Runnable run) {
        long t = System.currentTimeMillis();
        String say = fixed ? "Set it in the car's button settings" : now == StarKey.OFF ? "As the car's own button settings say" : StarKey.NAMES[now];
        int color = DIM;
        if (pending != null) {
            boolean stuck = t - pending.since > stuckMs;
            say = stuck ? "This change isn't going through. If it stays like this, restart the head unit." : "Changing to " + StarKey.NAMES[pending.what] + "\u2026";
            color = stuck ? AMBER : DIM;
            postInvalidateDelayed(500);
        } else if (said != null && t - saidAt < 15000) { say = said; color = AMBER; postInvalidateDelayed(1000); }
        item(title, say, color, !fixed, !fixed, run);
    }

    private void listKeys(SharedPreferences sp, final Context ctx) {
        final boolean wheel = menuSub == 2, hmg = StarKey.hmgApi();
        if (menuSub > 0) {
            StarKey.Pending go = wheel ? StarKey.wheelPending : StarKey.headPending;
            int now = go != null ? go.what : wheel ? StarKey.wheel() : StarKey.headUnit();
            String[] does = { "The car's own button settings decide", "Starts or cancels battery warming", "Opens it, or closes it while it's open, in Park", "Brings up this screen" };
            for (int i = 0; i < does.length; i++) {
                final int k = i;
                tick(StarKey.NAMES[i], does[i], DIM, i == now, true, new Runnable() { public void run() { StarKey.change(ctx, wheel, k); menuSub = 0; } });
            }
            endList();
            guide("What a press of the star key does.", 108);
            return;
        }
        keyItem("Head unit star key", StarKey.headUnit(), StarKey.headPending, StarKey.STUCK_MS, StarKey.headSaid, StarKey.headSaidAt, false, sub(1));
        keyItem("Steering wheel star key", StarKey.wheel(), StarKey.wheelPending, StarKey.WHEEL_STUCK_MS, StarKey.wheelSaid, StarKey.wheelSaidAt, hmg, sub(2));
        heading("Pop-ups");
        check("When a charge ends", "Finished, or stopped short while still plugged in", sp.getBoolean("chargeEndPopup", true), flip("chargeEndPopup", true));
        final int below = sp.getInt("plugBelow", com.nemesis.kilowatch.core.PlugReminder.DEFAULT_BELOW);
        boolean rem = sp.getBoolean("plugReminder", false), spot = SmartCharge.anySpot(ctx);
        tick("Plug-in reminder", rem && !spot ? "Not working yet: save a place's spot first (Plan, Edit, then the place)" : "When you arrive at a place and don't plug in",
            rem && !spot ? AMBER : DIM, rem, false, flip("plugReminder", false));
        if (rem) spin("Only below", below + "%", new Runnable() { public void run() { prefs().edit().putInt("plugBelow", com.nemesis.kilowatch.core.PlugReminder.level(String.valueOf(below - 5))).apply(); } },
            new Runnable() { public void run() { prefs().edit().putInt("plugBelow", com.nemesis.kilowatch.core.PlugReminder.level(String.valueOf(below + 5))).apply(); } });
        check("Open Kilowatch when you plug in", "If the head unit's screen is on", sp.getBoolean("openOnPlug", false), flip("openOnPlug", false));
        endList();
        guide(hmg ? "With HMG-API, the steering wheel's star key is set in the car's own button settings, where Kilowatch is one of the choices."
            : "The star keys can precondition the battery, open the charge port or open Kilowatch.", 108);
    }

    private void listRates(SharedPreferences sp, Snapshot s) {
        opens("AC (home)", String.format(java.util.Locale.US, "$%.2f per kWh", sp.getFloat("homeRate", 0.17f)), new Runnable() { public void run() { askRate(false); } });
        opens("DC (public)", String.format(java.util.Locale.US, "$%.2f per kWh", sp.getFloat("publicRate", 0.48f)), new Runnable() { public void run() { askRate(true); } });
        heading("Battery size");
        final float own = sp.getFloat("packOwn", Float.NaN);
        final boolean mine = PackSize.valid(own);
        final float whenNew = s == null || Float.isNaN(s.capacityNewKwh) ? Decoder.DEFAULT_CAPACITY_KWH : s.capacityNewKwh, size = mine ? own : PackSize.usable(whenNew);
        opens("Usable size", String.format(java.util.Locale.US, "%.1f kWh", size) + (mine ? ", set by you" : ", from the car"), new Runnable() { public void run() { askSize(size); } });
        item("When new", String.format(java.util.Locale.US, "%.1f kWh", whenNew), DIM, false, true, null);
        item("Battery health", PackSize.health > 0 ? PackSize.health + "%" : "This car hasn't given it", DIM, false, true, null);
        endList();
        float y = guide("AC charges are priced on what came from the wall. A place can have its own rate, and free or cheap hours (Plan, Edit, then the place).", 108);
        guide(mine ? "Clear your size to use the car's." : "If an OBD app shows less than this at 100%, set that size here.", y + 24);
    }

    private void listRemote(SharedPreferences sp, Context ctx) {
        String[] now = {
            sp.getBoolean("remote", false) ? "On" + (sp.getBoolean("remoteStop", false) ? ", can stop a charge" : "") : "Off",
            sp.getBoolean("mqtt", false) ? "off".equals(HomeAssistant.state) ? "On" : "On: " + HomeAssistant.state : "Off",
            Cloud.linked(ctx) ? "Linked: " + Cloud.state : "Not linked",
        };
        for (int i = 0; i < REMOTE.length; i++) {
            final int k = i;
            opens(REMOTE[i], now[i], new Runnable() { public void run() { remotePage = k + 1; } });
        }
        endList();
        guide("See the charge on a phone on the same Wi-Fi, as sensors in Home Assistant, or from anywhere through a server you run.", 108);
    }

    private void listPhone(final SharedPreferences sp, final Context ctx) {
        boolean on = sp.getBoolean("remote", false), stop = sp.getBoolean("remoteStop", false), allow = sp.getBoolean("allowChanges", true);
        check("Status page", on ? "For any phone or computer on the car's Wi-Fi" : "Off: nothing listens", on, new Runnable() { public void run() {
            sp.edit().putBoolean("remote", !sp.getBoolean("remote", false)).apply();
            Remote.apply(ctx);
        } });
        tick("Let the page stop a charge", stop && !allow ? "Needs \u201cLet Kilowatch change charge settings\u201d on too" : "And start it again with Resume", stop && !allow ? AMBER : DIM, stop, false,
            new Runnable() { public void run() { switchRemoteStop(); } });
        String ip = on ? Remote.address() : null, url = "http://" + ip + ":" + Remote.PORT;
        if (on && ip == null) note("Connect the head unit to your home Wi-Fi (its Wi-Fi client) to use this.", AMBER);
        if (ip != null) {
            item("주소", url, TEXT, false, true, null);
            item("PIN: " + Remote.pin(ctx), "Tap for a new one", DIM, false, true, new Runnable() { public void run() { sp.edit().putString("pin", Remote.newPin()).apply(); } });
            long lv = Remote.lastViewed;
            item("최근 조회", lv == 0 ? "아직 없음" : Format.clock(lv), DIM, false, true, null);
            if (Remote.lastError != null) note("Error: " + Remote.lastError, AMBER);
        }
        endList();
        float y = 108;
        if (ip != null) {
            if (!url.equals(qrFor)) { qrFor = url; qr = Qr.encode(url.getBytes(), -1); }
            qrCode(c, GL, 78, 236);
            y = guide("Scan, then enter the PIN.", 356) + 20;
        }
        guide(ip != null ? "The head unit's Wi-Fi can make wireless CarPlay drop every 1\u20132 minutes." : "Uses the head unit's Wi-Fi, which can make wireless CarPlay drop every 1\u20132 minutes. Works only while the head unit is awake.", y);
    }

    private void listMqtt(final SharedPreferences sp, final Context ctx) {
        boolean on = sp.getBoolean("mqtt", false), bad = HomeAssistant.state.startsWith("error");
        tick("Send to Home Assistant", on ? "Status: " + HomeAssistant.state : "Off", on && bad ? AMBER : DIM, on, false, new Runnable() { public void run() {
            sp.edit().putBoolean("mqtt", !sp.getBoolean("mqtt", false)).apply();
            HomeAssistant.apply(ctx);
        } });
        item("Send a test now", HomeAssistant.lastSent > 0 ? "Last sent " + Format.clock(HomeAssistant.lastSent) + ", " + HomeAssistant.lastCount + " values" : "Nothing sent yet", DIM, false, on,
            new Runnable() { public void run() { HomeAssistant.testNow = true; } });
        heading("Connection (MQTT)");
        for (final String[] x : MQTT) opens(x[0], mqttShown(x), new Runnable() { public void run() { askMqtt(x); } });
        endList();
        guide("Each reading becomes a sensor: battery, power, limits, range, drives, energy and cost. It only publishes: nothing can be changed from there. The last values stay while the car is off.", 108);
    }

    private void listServer(final Context ctx) {
        if (Cloud.linked(ctx)) {
            boolean ok = Cloud.state.startsWith("connected");
            item(Cloud.server(ctx).replaceFirst("^https?://", ""), Cloud.state + (Cloud.lastSent > 0 ? ", last sent " + Format.clock(Cloud.lastSent) : ""), ok ? DIM : AMBER, false, true, null);
            item("Unlink", null, DIM, false, true, new Runnable() { public void run() { Cloud.unlink(ctx); } });
        } else opens("Link a server", "Not linked", new Runnable() { public void run() { linkCloud(); } });
        endList();
        float y = guide("Status, sessions, drives and backups while you're away, through a Kilowatch server you run yourself. The guide is server/README.md on GitHub.", 108);
        guide("To stop a charge from there, \u201cLet the page stop a charge\u201d and changing settings must be on.", y + 24);
    }

    private void listBackup(final SharedPreferences sp, final Context ctx) {
        final boolean free = !Backups.busy, linked = Cloud.linked(ctx);
        if (Backups.said != null) note(Backups.said, TEXT);
        heading("USB drive");
        item("USB에 백업", "Holds where your places are: keep it private", DIM, false, free, new Runnable() { public void run() { Backups.toUsb(ctx); } });
        item("USB에서 복원", null, DIM, true, free, new Runnable() { public void run() { Backups.fromUsb(ctx); } });
        heading("Your server");
        if (!linked) opens("Link a server", "Then it backs up by itself", new Runnable() { public void run() { section = 4; remotePage = 3; } });
        else {
            check("Send drives and backups by itself", "About once a day, without positions", Cloud.backsUp(ctx), flip("cloudBackup", true));
            long at = sp.getLong("cloudBackupAt", 0);
            boolean sending = Cloud.backupNow, bad = !sending && !Cloud.backupState.isEmpty();
            item("Back up now", sending ? "Sending with the next check-in\u2026" : bad ? Cloud.backupState : at == 0 ? "None sent yet" : "Last sent " + Format.day(at) + ", " + Format.clock(at),
                bad ? AMBER : DIM, false, free && !sending, new Runnable() { public void run() { Cloud.backupState = ""; Cloud.backupNow = true; } });
            item("Restore from your server", null, DIM, true, free, new Runnable() { public void run() { Backups.fromServer(ctx); } });
        }
        endList();
        float y = guide("Your charges, drives, places and settings in one file. Restoring never deletes a charge or drive.", 108);
        guide("Passwords, the PIN and your server's link aren't in it.", y + 24);
    }

    private void listHelp(SharedPreferences sp, final Context ctx, Snapshot s) {
        opens("새로운 기능", "Kilowatch " + Cloud.version(ctx), new Runnable() { public void run() { newsDue = true; page = 0; } });
        opens("KiloWatch 후원", "It's free and stays free", new Runnable() { public void run() { supportOpen = true; } });
        heading("Logs for a problem report");
        final boolean with = exportDrives;
        check("Include my drives", "This time only", with, new Runnable() { public void run() { exportDrives = !with; } });
        item("로그를 USB에 저장", exportMsg != null ? exportMsg : "Shows when you drove and charged, not where", exportMsg != null ? TEXT : DIM, false, true, new Runnable() { public void run() { saveLogs(with); } });
        heading("주행");
        final boolean keep = sp.getBoolean("driveLog", true);
        check("Keep a drive log", keep ? "Time, distance, energy, places and how you drove" : "Off: new drives aren't kept", keep, new Runnable() { public void run() { forgetAt = 0; flip("driveLog", true).run(); } });
        final int kept = Monitor.drives == null ? 0 : Monitor.drives.history().size();
        item(forgetSure() ? "다시 눌러 삭제" : "주행 기록 삭제", kept == 0 ? "None kept" : kept + (kept == 1 ? " drive kept" : " drives kept"), forgetSure() ? AMBER : DIM, false, kept > 0,
            new Runnable() { public void run() { tapForget(kept); } });
        heading("Screen");
        boolean hw = sp.getBoolean("hwDraw", true);
        check("Hardware drawing", hw ? "Switch it off only if something on screen looks wrong" : "Off: drawn in software, slower", hw, new Runnable() { public void run() { switchHardware(); } });
        for (String l : readings(s)) note(l, DIM);
        endList();
        guide("Open source, by zpoon. Report problems at github.com/zpoon/ gen5w-kilowatch", 108);
    }

    // ---- the list under a finger: dragged along, going on a little when let go

    private boolean dragging, inList;
    private float downY, dragY, flingV;   // px per ms
    private long dragAt, flingAt;

    /** a finger on the settings list; true: it's scrolling, so no tap */
    private boolean scroll(int act, float x, float y) {
        long t = SystemClock.uptimeMillis();
        x -= layX; y -= layY;
        if (act == MotionEvent.ACTION_DOWN) {
            boolean sheet = false;
            for (Hit h : hits) if (h.r.width() > 1500) sheet = true;
            inList = page == 3 && !sheet && popupTitle == null && x > LL - 20 && x < LR + 40 && y > LT && y < LB && listMax > 0;
            boolean rolling = flingV != 0;
            dragging = false; downY = dragY = y; dragAt = t; flingV = 0;
            return inList && rolling && (dragging = true);   // a finger on a list that's still going stops it
        }
        if (!inList) return false;
        if (act == MotionEvent.ACTION_MOVE) {
            if (!dragging && Math.abs(y - downY) < 20) return false;
            if (!dragging) { dragging = true; pressedHit = null; removeCallbacks(again); }
            float dy = dragY - y;
            if (t > dragAt) flingV = 0.6f * flingV + 0.4f * dy / (t - dragAt);
            listY = Math.max(0, Math.min(listMax, listY + dy));
            dragY = y; dragAt = t;
            invalidate();
            return true;
        }
        inList = false;
        if (!dragging) return false;
        dragging = false;
        if (act != MotionEvent.ACTION_UP || t - dragAt > 80 || Math.abs(flingV) < 0.15f || !animations) flingV = 0;
        flingV = Math.max(-4, Math.min(4, flingV));
        flingAt = t;
        invalidate();
        return true;
    }

    private void fling() {
        if (flingV == 0 || dragging || inList) return;
        long t = SystemClock.uptimeMillis();
        float dt = Math.min(50, t - flingAt), to = listY + flingV * dt;
        flingAt = t;
        flingV *= (float) Math.exp(-dt / 325);
        if (Math.abs(flingV) < 0.03f || to <= 0 || to >= listMax) flingV = 0; else postInvalidateDelayed(16);
        listY = to;
    }

    private static final String[] REMOTE = { "Page for your phone", "Home Assistant", "Your server" };

    /** a card that opens something: its name, a line under it, how it's set now on the right with an arrow */
    private void openRow(float l, float rr, float t, String name, String line, String now, boolean on, Runnable run) {
        r.set(l, t, rr, t + 108);
        hair(l, rr, t + 107);
        text(name, l + 24, t + 44, 30, TEXT, regular, Paint.Align.LEFT);
        float nw = 0;
        if (run != null) text("\u203a", rr - 24, t + 64, 32, DIM, regular, Paint.Align.RIGHT);
        if (!now.isEmpty()) nw = text(fitW(now, 420, 26), rr - 56, t + 61, 26, on ? CYAN : DIM, regular, Paint.Align.RIGHT);
        text(fitW(line, rr - l - 110 - nw, 26), l + 24, t + 78, 26, DIM, regular, Paint.Align.LEFT);
        if (run != null) hit(l, t, rr, t + 108, run);
    }

    /** a text cut with an ellipsis to fit a width */
    private String fitW(String s, float width, float size) {
        p.setTextSize(size); p.setTypeface(regular);
        if (p.measureText(s) <= width) return s;
        while (s.length() > 4 && p.measureText(s + "\u2026") > width) s = s.substring(0, s.length() - 1).trim();
        return s + "\u2026";
    }

    private void switchChanges() {
        Context ctx = getContext();
        boolean on = prefs().getBoolean("allowChanges", true);
        // Smart charging's changes go back first: with changes off they couldn't, and the car
        // would keep, say, "charge only 3-10 AM" at every charger
        if (on && SmartCharge.putBackThenOff(ctx)) return;
        prefs().edit().remove("smartOffAfter").putBoolean("allowChanges", !on).apply();
        CarWriter.log(ctx, "changes " + (!on ? "allowed" : "off"));
    }

    private void switchLook() {
        CcncLook.want(getContext(), !CcncLook.wanted(getContext()));
        look();
        if (lookChanged != null) lookChanged.run();
    }

    /** a setting that's on or off, turned round */
    private Runnable flip(final String key, final boolean byDefault) {
        return new Runnable() { public void run() { prefs().edit().putBoolean(key, !prefs().getBoolean(key, byDefault)).apply(); } };
    }

    interface Choice { void pick(int k); }

    /** what Smart charging has learned, worked out at most every 30 s (it reads trips.csv and the sessions) */
    String[] learned;   // package-visible: the preview clears it
    private long learnedAt;
    /** Home's usual departure is known */
    private static boolean learnedHome;

    private void askCharger(final float own) {
        ask(SmartCharge.home(getContext()) + "'s charger, kW as shown while charging (0 or empty: learn it)", Float.isNaN(own) ? "0.0" : Format.num(own, 1),
            InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, new Answer() { public void got(String v) {
                float kw = com.nemesis.kilowatch.core.Habits.typedKw(v);
                if (Float.isNaN(kw)) prefs().edit().remove("smartKw").apply(); else prefs().edit().putFloat("smartKw", kw).apply();
                learned = null;
            } });
    }

    /** one line for what's stopping Smart charging, with the button that fixes it (null: nothing) */
    private String stopSay, stopFix;
    private Runnable stopGo;

    private void smartStop(final Context ctx, boolean on, boolean enough, boolean warm) {
        java.util.List<String> pausedAt = SmartCharge.pausedPlaces(ctx);
        stopSay = stopFix = null; stopGo = null;
        if (on || enough || warm) {
            if (!CarWriter.allowed(ctx)) {
                stopSay = "Not working: \u201cLet Kilowatch change charge settings\u201d is off.";
                stopFix = "Open setting"; stopGo = new Runnable() { public void run() { section = 0; } };
            } else if (on ? !SmartCharge.homeSpot(ctx) : !SmartCharge.anySpot(ctx)) {
                stopSay = "Not working yet: save " + SmartCharge.home(ctx) + "'s spot, so Kilowatch knows when the car is there.";
                stopFix = "Open " + SmartCharge.home(ctx); stopGo = new Runnable() { public void run() { page = 1; editPlace(0); editing = true; } };
            } else if (on && !pausedAt.isEmpty()) {
                final String pl = pausedAt.get(0);
                stopSay = "Ready just in time " + SmartCharge.paused(ctx, pl) + ". Check the charger, then resume.";
                stopFix = "Resume"; stopGo = new Runnable() { public void run() { SmartCharge.resume(ctx, pl); } };
            }
        }
    }

    /** what it's doing now, or that it's still learning; null or empty: nothing to say */
    private static String smartNow(boolean any) {
        String st = SmartCharge.active != null
            ? "Now: starts " + com.nemesis.kilowatch.core.Habits.clock(SmartCharge.active.startMin) + ", ready by " + Format.clock(SmartCharge.active.ready)
                + " (you usually leave at " + Format.clock(SmartCharge.active.departure) + ")"
            : SmartCharge.status;
        if ((st == null || st.isEmpty()) && any && !learnedHome) st = "Still learning: the car charges as usual until then.";
        return st;
    }

    /** per own place: its usual departures and charging speed, or how much is still to learn; then an outing's usual use */
    private static String[] learn(Context ctx, Snapshot s, long now) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        com.nemesis.kilowatch.core.ChargePlan[] all = Plans.all(ctx);
        java.util.List<com.nemesis.kilowatch.core.Habits.Event> ev = SmartCharge.events(ctx);
        for (int i = 0; i < all.length - 1 && out.size() < 3; i++) {
            String name = all[i].name;
            com.nemesis.kilowatch.core.Habits.Departures d =
                com.nemesis.kilowatch.core.Habits.departures(ev, name, now, java.util.TimeZone.getDefault());
            float kw = SmartCharge.rate(ctx, name);
            if (i == 0) learnedHome = d.any();
            if (d.total == 0 && Float.isNaN(kw)) continue;
            String speed = Float.isNaN(kw) ? "charging speed still to learn"
                : String.format(java.util.Locale.US, i == 0 && !Float.isNaN(SmartCharge.ownKw(ctx)) ? "planned at %.1f kW into the battery" : "about %.1f kW reaches the battery", kw);
            out.add(name + ": " + (d.any() ? "you usually leave " + com.nemesis.kilowatch.core.Habits.describe(d)
                : "still learning when you leave (" + d.total + (d.total == 1 ? " departure" : " departures") + " so far, needs 3 on a day)") + " · " + speed + ".");
        }
        if (out.isEmpty()) out.add("Nothing yet. Kilowatch notes when you plug in and unplug at your places (save their spots: Plan, Edit, then the place), and learns from about a week of overnight charges.");
        // a usual day out from the first place that has some
        for (int i = 0; i < all.length - 1; i++) {
            float[] need = com.nemesis.kilowatch.core.Habits.dayNeed(ev, all[i].name, now, java.util.TimeZone.getDefault());
            int most = -1;
            for (int d = 0; d < 7; d++) if (!Float.isNaN(need[d]) && (most < 0 || need[d] > need[most])) most = d;
            if (most < 0) continue;
            int least = most;
            for (int d = 0; d < 7; d++) if (!Float.isNaN(need[d]) && need[d] < need[least]) least = d;
            out.add("A day out from " + all[i].name + " usually takes up to " + Math.round(need[least]) + "%"
                + (need[most] > need[least] + 2 ? " (" + com.nemesis.kilowatch.core.ChargePlan.DAYS[most] + "s " + Math.round(need[most]) + "%)" : "") + ".");
            return out.toArray(new String[0]);
        }
        float use = com.nemesis.kilowatch.core.Habits.outingUse(ev, now);
        if (!Float.isNaN(use) && s != null) {
            float cap = Float.isNaN(s.capacityKwh) ? com.nemesis.kilowatch.core.Decoder.DEFAULT_CAPACITY_KWH : s.capacityKwh;
            out.add(String.format(java.util.Locale.US, "A usual outing uses about %.0f%% of the battery (%.0f kWh).", use, use / 100f * cap));
        }
        return out.toArray(new String[0]);
    }

    private void askRate(boolean dc) {
        SharedPreferences sp = prefs();
        if (dc) ask("DC rate, $ per kWh (0.48, or 48 for 48 cents)", num(sp.getFloat("publicRate", 0.48f)), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, rate(sp, "publicRate"));
        else ask("AC rate, $ per kWh (0.17, or 17 for 17 cents)", num(sp.getFloat("homeRate", 0.17f)), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, rate(sp, "homeRate"));
    }

    private void askSize(float now) {
        final String was = String.format(java.util.Locale.US, "%.1f", now);
        ask("Usable battery size in kWh (empty: from the car)", was, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL,
            new Answer() { public void got(String v) {
                if (v.equals(was)) return;   // OK without a change
                Float f = PackSize.parse(v);
                if (f == null) return;
                if (f.isNaN()) prefs().edit().remove("packOwn").apply(); else prefs().edit().putFloat("packOwn", f).apply();
                Monitor.sessions(getContext());
            } });
    }

    private void switchRemoteStop() {
        prefs().edit().putBoolean("remoteStop", !prefs().getBoolean("remoteStop", false)).apply();
        CarWriter.log(getContext(), "remote stop " + (prefs().getBoolean("remoteStop", false) ? "allowed" : "off"));
    }

    boolean supportOpen;   // Settings > Help and privacy
    private boolean[][] koFi, sponsors;

    /** where to support the project: codes for a phone, as the head unit has no browser to open them in */
    boolean powerOpen;              // Plan > V2L and Utility Mode
    private int v2lTo;              // the V2L limit chosen, not sent yet (0: the car's)
    private long utilityArmed;      // "켜기" tapped once: a second tap within 5 s sends it

    /** power taken from the car while it stands (core/CarPower): each is sent on its own button, nothing by itself */
    private void powerSheet(final Snapshot s) {
        final Context ctx = getContext();
        final boolean ok = CarWriter.allowed(ctx);
        dim(0xC8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(420, 44, 1500, 676); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(420, 44, 1500, 676);
        text("차량 전력 사용", 468, 112, 36, TEXT, light, Paint.Align.LEFT);

        text("V2L 종료 배터리 잔량", 468, 182, 30, TEXT, regular, Paint.Align.LEFT);
        text("연결된 외부 기기의 전원이 차단됩니다", 468, 218, 26, DIM, regular, Paint.Align.LEFT);
        text("이 배터리 잔량에서 종료됩니다.", 468, 250, 26, DIM, regular, Paint.Align.LEFT);
        String no = CarPower.limitBlocked(s, ok);
        final int now = s == null ? -1 : s.v2lStopSoc, to = v2lTo > 0 ? v2lTo : now;
        if (no == null) {
            stepper(1130, 206, to + "%", 100, new Runnable() { public void run() { v2lTo = Math.max(CarPower.MIN, (to - 1) / CarPower.STEP * CarPower.STEP); } },
                new Runnable() { public void run() { v2lTo = Math.min(CarPower.MAX, (to / CarPower.STEP + 1) * CarPower.STEP); } });
            button("전송", 1290, 174, 1460, 238, to != now, to != now, new Runnable() { public void run() {
                powerOpen = false;
                DashView.this.run("V2L limit", new Task() { public List<String> run() { return one(CarWriter.v2lLimit(ctx, to)); } });
            } });
        }
        String note = no != null ? no : CarPower.limitNote(s, to);
        if (!note.isEmpty()) text(note, 468, 294, 24, AMBER, regular, Paint.Align.LEFT);

        p.setColor(0xFF1E2731); thin(468, 326, 1460, 327);
        text("유틸리티 모드", 468, 388, 30, TEXT, regular, Paint.Align.LEFT);
        text("주차 중 구동용 배터리로 공조, 조명 및 오디오를 작동합니다.", 468, 424, 26, DIM, regular, Paint.Align.LEFT);
        text("차량을 주행할 수 없으며 주차 브레이크가 작동합니다.", 468, 456, 26, DIM, regular, Paint.Align.LEFT);
        text("차량 전원 버튼을 눌러야 종료됩니다.", 468, 488, 26, DIM, regular, Paint.Align.LEFT);
        no = CarPower.utilityBlocked(s, ok);
        boolean on = s != null && s.utility, armed = no == null && SystemClock.uptimeMillis() - utilityArmed < 5000 && utilityArmed > 0;
        text(on ? "On" : no != null ? no : armed ? "Sure? Tap again to turn it on." : "Uses the battery until you end it.", 468, 536, 24, on ? CYAN : no != null || armed ? AMBER : GREY, regular, Paint.Align.LEFT);
        if (!on) button(armed ? "다시 누르기" : "켜기", 1250, 500, 1460, 564, armed, no == null, new Runnable() { public void run() {
            long t = SystemClock.uptimeMillis();
            if (utilityArmed == 0 || t - utilityArmed >= 5000) { utilityArmed = t; return; }
            utilityArmed = 0;
            powerOpen = false;
            DashView.this.run("유틸리티 모드", new Task() { public List<String> run() { return one(CarWriter.utility(ctx)); } });
        } });
        button("완료", 1290, 592, 1460, 656, true, true, new Runnable() { public void run() { powerOpen = false; } });
    }

    private void supportSheet() {
        dim(0xC8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(420, 60, 1500, 660); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(420, 60, 1500, 660);
        text("KiloWatch 후원", 468, 128, 36, TEXT, light, Paint.Align.LEFT);
        text("It's free and stays free. If it's useful to you, you can chip in here. Thank you!", 468, 170, 26, DIM, regular, Paint.Align.LEFT);
        if (koFi == null) {
            koFi = Qr.encode("https://ko-fi.com/zpoon".getBytes(), -1);
            sponsors = Qr.encode("https://github.com/sponsors/zpoon".getBytes(), -1);
        }
        String[][] w = { { "Ko-fi", "ko-fi.com/zpoon" }, { "GitHub Sponsors", "github.com/sponsors/zpoon" } };
        for (int i = 0; i < 2; i++) {
            float x = i == 0 ? 690 : 1230;
            if (words == null) qrCode(c, i == 0 ? koFi : sponsors, x - 130, 206, 260);   // in pixel mode the address does
            text(w[i][0], x, 512, 30, TEXT, regular, Paint.Align.CENTER);
            text(w[i][1], x, 548, 26, CYAN, regular, Paint.Align.CENTER);
        }
        text("휴대전화로 스캔", 468, 626, 24, GREY, regular, Paint.Align.LEFT);
        button("완료", 1290, 580, 1460, 644, true, true, new Runnable() { public void run() { supportOpen = false; } });
    }

    private float[] qrAt;   // pixel mode: where the page's code goes, on the screen

    private void qrCode(Canvas on, float l, float t, float size) { qrCode(on, qr, l, t, size); }

    private void qrCode(Canvas on, boolean[][] qr, float l, float t, float size) {
        float m = size / (qr.length + 8);
        plain = true;   // dark on white in every theme: phones don't read it the other way round
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF); r.set(l, t, l + size, t + size); on.drawRoundRect(r, 10, 10, p);
        p.setColor(0xFF000000);
        for (int yy = 0; yy < qr.length; yy++) for (int xx = 0; xx < qr.length; xx++) {
            if (qr[yy][xx]) on.drawRect(l + (xx + 4) * m, t + (yy + 4) * m, l + (xx + 5) * m + .5f, t + (yy + 5) * m + .5f, p);
        }
        plain = false;
    }

    /** name, setting, what it is when nothing's set */
    private static final String[][] MQTT = {
        { "Broker", "mqttHost", "" }, { "Port", "mqttPort", "1883" }, { "User name", "mqttUser", "" },
        { "Password", "mqttPass", "" }, { "Topic", "mqttTopic", "kilowatch" }, { "Send every (s)", "mqttEvery", "60" },
    };

    private static boolean mqttNumber(String[] x) { return "mqttPort".equals(x[1]) || "mqttEvery".equals(x[1]); }

    private String mqttNow(String[] x) {
        return mqttNumber(x) ? String.valueOf(prefs().getInt(x[1], Integer.parseInt(x[2]))) : prefs().getString(x[1], x[2]);
    }

    private String mqttShown(String[] x) {
        String v = mqttNow(x);
        return v.isEmpty() ? Format.DASH : "mqttPass".equals(x[1]) ? "\u2022\u2022\u2022\u2022\u2022\u2022" : v;
    }

    private void askMqtt(final String[] x) {
        final boolean num = mqttNumber(x);
        int type = num ? InputType.TYPE_CLASS_NUMBER : "mqttPass".equals(x[1])
            ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        ask(x[0], mqttNow(x), type, new Answer() { public void got(String v) {
            SharedPreferences.Editor ed = prefs().edit();
            if (num) { try { ed.putInt(x[1], Math.max("mqttEvery".equals(x[1]) ? 10 : 1, Integer.parseInt(v))); } catch (NumberFormatException e) { return; } }
            else ed.putString(x[1], v);
            ed.apply();
            HomeAssistant.apply(getContext());
        } });
    }

    /** a backup was found: what's in it, and what to put back */
    private void restoreSheet(final com.nemesis.kilowatch.core.Backup b) {
        final Context ctx = getContext();
        dim(0xC8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, null);
        r.set(420, 130, 1500, 590); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(420, 130, 1500, 590);
        text("이 백업을 복원할까요?", 468, 198, 36, TEXT, light, Paint.Align.LEFT);
        text("From " + Backups.foundOn + ", made " + Format.day(b.made) + ", " + Format.clock(b.made), 468, 242, 26, DIM, regular, Paint.Align.LEFT);
        String[][] w = { { String.valueOf(b.count(Sessions.LOG)), "charges" }, { String.valueOf(b.count(Drives.LOG)), "drives" }, { String.valueOf(b.places()), "places" } };
        for (int i = 0; i < 3; i++) {
            float x = 468 + i * 240;
            text(w[i][0], x, 324, 48, TEXT, light, Paint.Align.LEFT);
            text(w[i][1], x, 358, 26, DIM, regular, Paint.Align.LEFT);
        }
        wrap("History: adds the charges and drives this car doesn't have. With settings: your places, presets, prices and choices become the backup's.", 468, 412, 990, 26, DIM);
        button("취소", 468, 502, 650, 566, false, true, new Runnable() { public void run() { Backups.found = null; Backups.said = null; } });
        button("기록만 복원", 880, 502, 1110, 566, false, true, new Runnable() { public void run() { Backups.restore(ctx, false); } });
        button("기록 및 설정 복원", 1126, 502, 1460, 566, true, true, new Runnable() { public void run() { Backups.restore(ctx, true); } });
    }

    private boolean exportDrives;
    private long forgetAt;   // "주행 기록 삭제" tapped once, and when

    /** the log, the drive under way, and the copies the NEMESIS package keeps for updates (its root service: svc/star-wheel.sh) */
    private void forgetDrives(Context ctx, int n) {
        Monitor.drives.forget();
        drive = null; trip = null; drivesFrom = 0; usualN = -1; routesN = -1; nextKey = null;
        if (!StarKey.hmgApi()) new Monitor.FileStore(ctx.getFilesDir()).write("forget-drives", System.currentTimeMillis() + "\n");
        // the owner's server deletes them too, with the backups they're in
        if (Cloud.linked(ctx)) prefs().edit().putBoolean("cloudForget", true).putLong("cloudDrivesUpTo", 0).putLong("cloudBackupAt", 0).apply();
        show("Drives deleted", one(n + (n == 1 ? " drive" : " drives") + " deleted" + (Cloud.linked(ctx) ? ", on your server too" : "") + ". Backups on USB stay."), 5000);
    }

    private void saveLogs(final boolean with) {
        exportMsg = "Saving\u2026 leave the drive in.";
        new Thread(new Runnable() { public void run() { exportMsg = Export.run(getContext(), with); postInvalidate(); } }).start();
        exportDrives = false;   // asked for each time
    }

    /** "주행 기록 삭제": the first tap asks, the second within 6 s does it */
    private boolean forgetSure() { return forgetAt > 0 && SystemClock.uptimeMillis() - forgetAt < 6000; }

    private void tapForget(int kept) {
        if (!forgetSure()) { forgetAt = SystemClock.uptimeMillis(); return; }
        forgetAt = 0;
        forgetDrives(getContext(), kept);
    }

    private void switchHardware() {
        boolean on = !prefs().getBoolean("hwDraw", true);
        prefs().edit().putBoolean("hwDraw", on).apply();
        useHardware(on);
    }

    /** three lines for a problem report: the charging readings, the GPS, reading the car */
    private String[] readings(Snapshot s) {
        String ci = ChargeInfo.error;
        long ga = Monitor.fixAge();
        return new String[] {
            "Charging readings: " + (ci != null ? ci : s == null ? "not yet" : "charger " + raw(s, "HS_CCM_EVSEMAINSPWR") + " / "
                + raw(s, "HS_VCMS_EVSEPWRDIS") + " \u00b7 AC " + raw(s, "HS_OBC_ACPWRDIS") + " (EV service " + raw(s, "OBC_ACPWRDIS")
                + ") \u00b7 derating " + raw(s, "BCM_VCMS_CHGPWRDERATING")),
            "GPS: " + (ga == Long.MAX_VALUE ? Monitor.gps : "last position " + (ga < 60000 ? ga / 1000 + " s" : ga / 60000 + " min") + " ago"
                + (Monitor.gps.startsWith("the head") || Monitor.gps.startsWith("no GPS") ? " \u00b7 " + Monitor.gps : "")),
            "Reading the car: " + (Monitor.status == null ? "not yet" : Monitor.status) + (s == null ? "" : " \u00b7 " + s.raw.size() + " values"),
        };
    }

    private static String raw(Snapshot s, String name) {
        Integer v = s.raw.get(name);
        return v == null ? "–" : String.valueOf(v);
    }

    private void linkCloud() {
        final Context ctx = getContext();
        ask("서버 주소를 입력하세요(:8080 포함)", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, new Answer() {
            public void got(final String url) {
                ask("웹페이지의 연결 코드(차량 연결)", "", InputType.TYPE_CLASS_NUMBER, new Answer() {
                    public void got(final String code) {
                        Cloud.state = "linking\u2026";
                        new Thread(new Runnable() { public void run() {
                            Cloud.state = Cloud.link(ctx, url, code);
                            postInvalidate();
                        } }, "kilowatch-link").start();
                    }
                });
            }
        });
    }

    private Answer rate(final SharedPreferences sp, final String key) {
        return new Answer() { public void got(String v) {
            float f = TimeOfUse.typedRate(v);
            if (!Float.isNaN(f)) { sp.edit().putFloat(key, f).apply(); Monitor.sessions(getContext()); }
        } };
    }

    private void away(Sessions.Session a, Snapshot s) {
        dim(0xB8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, new Runnable() { public void run() { Monitor.awaySession = null; } });
        r.set(560, 120, 1360, 600); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(560, 120, 1360, 600);
        text("차량 전원이 꺼져 있을 때", 600, 184, 34, TEXT, light, Paint.Align.LEFT);
        text(Format.day(a.start) + " " + Format.clock(a.start) + " – " + Format.clock(a.end), 600, 220, 26, DIM, regular, Paint.Align.LEFT);
        text(Format.pct(a.soc0) + "% → " + Format.pct(a.soc1) + "%", 600, 310, 56, CYAN, light, Paint.Align.LEFT);
        text("about " + Format.num(a.kwh, 1) + " kWh · about " + Format.money(a.cost), 600, 366, 30, TEXT, regular, Paint.Align.LEFT);
        if (s != null) text("현재 주행 가능 거리 " + Format.dist(s, s.rangeKm) + " " + Format.unit(s), 600, 406, 26, DIM, regular, Paint.Align.LEFT);
        wrap("차량 화면이 절전 상태에서 충전되어 배터리 잔량 변화로 계산한 값입니다.", 600, 456, 720, 24, GREY);
        button("기록", 984, 512, 1160, 576, false, true, new Runnable() { public void run() { Monitor.awaySession = null; page = 2; session = null; drive = null; trip = null; showDrives = false; } });
        button("확인", 1176, 512, 1320, 576, true, true, new Runnable() { public void run() { Monitor.awaySession = null; } });
    }

    /** the What's new card: once after an update (WhatsNew), or from Settings > Help */
    Boolean newsDue;   // null: not checked yet (package-visible for the preview)

    private boolean newsWanted() {
        if (newsDue == null) {
            try { newsDue = WhatsNew.due(getContext()); } catch (Throwable t) { newsDue = false; }
        }
        return newsDue;
    }

    private void news() {
        final Runnable done = new Runnable() { public void run() {
            newsDue = false;
            try { WhatsNew.seen(getContext()); } catch (Throwable ignored) { }
        } };
        wayBack = done;
        dim(0xB8040A0E);
        hit(-E / 2, 0, lw - E / 2, H, done);
        float h = 0;
        for (String line : WhatsNew.LINES) h += wrapHeight(line, 850, 26) + 8;
        float top = Math.max(16, (H - (250 + h)) / 2), bottom = Math.min(H - 16, top + 250 + h);
        r.set(480, top, 1440, bottom); p.setColor(0xFF0F171F); c.drawRoundRect(r, 18, 18, p);
        card(480, top, 1440, bottom);
        text("새로운 기능", 520, top + 64, 34, TEXT, light, Paint.Align.LEFT);
        text("Kilowatch " + Cloud.version(getContext()), 520, top + 100, 26, DIM, regular, Paint.Align.LEFT);
        float y = top + 150;
        for (String line : WhatsNew.LINES) {
            p.setColor(CYAN); c.drawCircle(530, y - 7, 4, p);
            y = wrap(line, 548, y, 850, 26, TEXT) + 8;
        }
        button("확인", 1230, bottom - 84, 1400, bottom - 20, true, true, done);
    }

    // ---------------------------------------------------------------- touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = (e.getX() - ox) / scale, y = (e.getY() - oy) / scale;   // the view's own drawing coordinates
        int act = e.getAction();
        if (dragLimit(act, x, y)) { removeCallbacks(again); pressedHit = null; invalidate(); return true; }
        if (scroll(act, x, y)) return true;
        if (steer(act, x, y)) { removeCallbacks(again); pressedHit = null; invalidate(); return true; }
        if (act == MotionEvent.ACTION_DOWN) {   // shade what's under the finger straight away
            Hit h = find(x, y);
            pressedHit = h != null && h.run != null ? h : null;
            pressedUntil = 0;
            repeated = false;
            removeCallbacks(again);
            if (h != null && h.repeat) { heldX = x; heldY = y; postDelayed(again, 450); }
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) removeCallbacks(again);
        if (act == MotionEvent.ACTION_UP && repeated) { repeated = false; pressedHit = null; invalidate(); return true; }
        if (act == MotionEvent.ACTION_CANCEL) { pressedHit = null; invalidate(); return true; }
        if (act != MotionEvent.ACTION_UP) return true;
        Hit h = find(x, y);
        if (h != null) {
            if (h.run != null) {
                // the head unit's own touch sound, as its stock buttons (and HMG-API's) make;
                // the car's touch-sound setting decides whether it plays
                playSoundEffect(SoundEffectConstants.CLICK);
                h.run.run();
            }
            performClick();
        }
        if (pressedHit != null) pressedUntil = SystemClock.uptimeMillis() + PRESS_MS;
        invalidate();
        return true;
    }

    // ---- the limit on the charging bar, dragged (Nick, 2026-12-26)

    int limitDrag = -1, limitAsk = -1;   // where a finger holds it now, in %; where it was let go, until confirmed. Package-visible for the preview
    /** what the panel beside the car asks while charging: a limit let go, a finish time, the charging speed; package-visible for the preview */
    static final int NONE = 0, LIMIT = 1, TIME = 2, SPEED = 3;
    int ask;
    long readyAt;                            // the finish time chosen; limitAsk is what it comes to
    private long askAt;                      // last touched: unanswered, it goes away
    private int speedSent = -1;
    private long speedSentAt;

    private void ask(int what) { ask = what; limitAsk = -1; askAt = SystemClock.uptimeMillis(); }

    private static final long ASK_MS = 15000;
    private int limitWas, limitSent = -1;   // the car's before; the one just sent, shown until the car reports it
    private long limitSentAt;
    private float pinX = -1, pinL, pinZ, pinT, pinB, grabbed;   // where it's drawn; -1: not there, or not to be moved

    /**
     * A finger on the limit's knob: it follows in steps of 1 %, never to or under the level now (that would end the charge: Stop does that).
     * Letting go sends nothing: it asks (limitPanel), so a brushed screen changes nothing.
     */
    private boolean dragLimit(int act, float x, float y) {
        x -= layX; y -= layY;
        final Snapshot s = Monitor.latest;
        if (act == MotionEvent.ACTION_DOWN) {
            limitDrag = -1;
            if (page != 0 || pinX < 0 || s == null || popupTitle != null || Math.abs(x - pinX) > 64 || y < pinT - 28 || y > pinB + 44) return false;
            for (Hit h : hits) if (h.r.width() > 1500) return false;   // a sheet is over it
            limitWas = Math.round(limitNow(s)); limitDrag = limitAsk >= 0 ? limitAsk : limitWas; ask(ask == TIME ? TIME : LIMIT); grabbed = x - (pinL + pinZ * limitDrag);
            return true;
        }
        if (limitDrag < 0) return false;
        if (pinX < 0 || s == null || act == MotionEvent.ACTION_CANCEL) { limitDrag = -1; if (ask != TIME) ask(NONE); return true; }   // the charge ended under the finger
        int v = Math.round((x - grabbed - pinL) / pinZ), old = limitDrag;
        float per = perPct(s);
        if (ask == TIME && !Float.isNaN(per)) {   // the finish time is what's moved, by whole steps on the clock
            long was = readyAt;
            readyAt = com.nemesis.kilowatch.core.ReadyBy.snap(s.time, s.soc, per, com.nemesis.kilowatch.core.ReadyBy.at(s.time, s.soc, per, (x - grabbed - pinL) / pinZ), java.util.TimeZone.getDefault());
            limitDrag = com.nemesis.kilowatch.core.ReadyBy.limit(s.time, s.soc, per, readyAt); askAt = SystemClock.uptimeMillis();
            if (readyAt != was) playSoundEffect(SoundEffectConstants.CLICK);
            if (act == MotionEvent.ACTION_UP) limitDrag = -1;
            return true;
        }
        // a finger that only rests on it doesn't move it, nor does one rolling off as it lets go
        if (act != MotionEvent.ACTION_UP && !(old == limitWas && Math.abs(x - grabbed - pinL - pinZ * limitWas) < 14)) limitDrag = v == limitWas ? v : Math.max(limitLow(s), Math.min(100, v));
        if (limitDrag / 5 != old / 5) playSoundEffect(SoundEffectConstants.CLICK);   // every 5 % can be heard: each 1 % would be a rattle
        if (act != MotionEvent.ACTION_UP) return true;
        int to = limitDrag;
        ask(to != limitWas ? LIMIT : NONE);
        if (to != limitWas) limitAsk = to;
        limitDrag = -1;
        return true;
    }

    private static int limitLow(Snapshot s) { return com.nemesis.kilowatch.core.ReadyBy.lowest(s.soc); }

    private static float perPct(Snapshot s) { return com.nemesis.kilowatch.core.ReadyBy.perPct(s.minutesLeft, s.targetForState(), s.soc, s.powerKw, capKwh()); }

    /** confirmed: only what was chosen, once, then read back, as from the Plan page; false: nothing went out */
    private boolean sendLive(String title, ChargePlan want) {
        final Snapshot s = Monitor.latest;
        ask(NONE);
        if (s == null || popupBusy) return false;
        final Changes ch = Changes.between(ChargePlan.fromCar(s), want);
        if (ch.none()) { show(title, one(ch.skipped.isEmpty() ? "The car already has it." : "Not sent: " + ch.skipped.get(0) + "."), 5000); return false; }
        final Context ctx = getContext();
        run(title, new Task() { public List<String> run() { return CarWriter.send(ctx, new HevSource(), ch); } });
        return true;
    }

    /** the limit of the charging under way (AC or DC), only that one */
    private void setLimit(int to) {
        Snapshot s = Monitor.latest;
        if (s == null || to < 0) return;
        if (to < com.nemesis.kilowatch.core.ReadyBy.lowest(s.soc) || to <= s.soc) { ask(NONE); show("Limit " + to + "%", one("Not sent: the battery is past that by now."), 5000); return; }
        ChargePlan want = new ChargePlan();
        if (s.fast) want.dcLimit = to; else want.acLimit = to;
        if (sendLive("Limit " + to + "%", want)) { limitSent = to; limitSentAt = SystemClock.uptimeMillis(); }
    }

    private void setSpeed(int k) {
        ChargePlan want = new ChargePlan();
        want.current = k;
        if (sendLive(ChargePlan.CURRENT[k] + " current", want)) { speedSent = k; speedSentAt = SystemClock.uptimeMillis(); }
    }

    /** the AC current setting, or the one just sent while the car hasn't said it yet; -1: not known */
    private int speedNow(Snapshot s) {
        int is = ChargePlan.fromCar(s).current;
        if (speedSent >= 0 && (is == speedSent || SystemClock.uptimeMillis() - speedSentAt > 12000)) speedSent = -1;
        return speedSent >= 0 ? speedSent : is;
    }

    /**
     * Where the graph and the list are, while something is being changed: a new limit with when it's done and the range then, a finish time with
     * the limit it comes to, or the charging speed. All by the car's own figures for the charge under way.
     */
    private void livePanel(final Snapshot s, float l, float rr) {
        final int to = limitDrag >= 0 ? limitDrag : limitAsk;
        float is = s.targetForState(), per = perPct(s), t = roomy ? 426 : 474, b = roomy ? 500 : 558, y0 = roomy ? 286 : 300;
        Runnable no = new Runnable() { public void run() { ask(NONE); } };
        if (ask == SPEED) {
            text("충전 전류", l, y0, 28, DIM, regular, Paint.Align.LEFT);
            float w = (rr - l - 20) / 3, y = roomy ? 314 : 332;
            for (int i = 0; i < 3; i++) {
                final int k = i, now = speedNow(s);
                chip(ChargePlan.CURRENT[i], l + i * (w + 10), y, l + i * (w + 10) + w, y + (roomy ? 72 : 84), now == i, new Runnable() { public void run() { if (k == now) ask(NONE); else setSpeed(k); } });
            }
            button("취소", l, t, l + 150, b, false, true, no);
            wayBack = no;
            return;
        }
        if (ask == TIME) {
            text("완료 예정 시각", l, y0, 28, DIM, regular, Paint.Align.LEFT);
            stepper(rr - 143, y0 - 10, Format.clock(readyAt), 150, new Runnable() { public void run() { stepReady(-1); } }, new Runnable() { public void run() { stepReady(1); } });
        } else {
            text("새 충전 한도", l, y0, 28, DIM, regular, Paint.Align.LEFT);
            text(to + "%", rr, y0 + 7, 56, TEXT, light, Paint.Align.RIGHT);
        }
        hair(l, rr, roomy ? 312 : 334);
        item(ask == TIME ? "한도" : "완료", ask == TIME ? to + "%" : Float.isNaN(per) ? Format.DASH : "about " + Format.clock(com.nemesis.kilowatch.core.ReadyBy.at(s.time, s.soc, per, to)), l, rr, roomy ? 345 : 372, roomy ? 13 : 18, null);
        item("주행 가능 거리", Float.isNaN(s.rangeAtTargetKm) || is <= 0 ? Format.DASH : Format.dist(s, s.rangeAtTargetKm / is * to) + " " + Format.unit(s), l, rr, roomy ? 391 : 428, roomy ? 13 : 18, null);
        if (limitDrag >= 0) return;
        button("취소", l, t, l + 150, b, false, true, no);
        button("다음으로 설정 " + to + "%", l + 166, t, rr, b, to != Math.round(limitNow(s)), to != Math.round(limitNow(s)), new Runnable() { public void run() { setLimit(to); } });
        wayBack = no;
    }

    /** the finish time a step earlier or later */
    private void stepReady(int by) {
        Snapshot s = Monitor.latest;
        float per = s == null ? Float.NaN : perPct(s);
        if (Float.isNaN(per)) return;
        readyAt = com.nemesis.kilowatch.core.ReadyBy.snap(s.time, s.soc, per, readyAt + by * com.nemesis.kilowatch.core.ReadyBy.step(per) * 60000L, java.util.TimeZone.getDefault());
        limitAsk = com.nemesis.kilowatch.core.ReadyBy.limit(s.time, s.soc, per, readyAt);
        askAt = SystemClock.uptimeMillis();
    }

    private void askReady() {
        Snapshot s = Monitor.latest;
        float per = s == null ? Float.NaN : perPct(s);
        if (Float.isNaN(per)) return;
        ask(TIME);
        readyAt = com.nemesis.kilowatch.core.ReadyBy.snap(s.time, s.soc, per, com.nemesis.kilowatch.core.ReadyBy.at(s.time, s.soc, per, limitNow(s)), java.util.TimeZone.getDefault());
        limitAsk = com.nemesis.kilowatch.core.ReadyBy.limit(s.time, s.soc, per, readyAt);
    }

    /** the limit in use, or the one just sent while the car hasn't said it yet (its answer takes a few seconds; after 12 the car's own again) */
    private float limitNow(Snapshot s) {
        float is = s.targetForState();
        if (limitSent > 0 && (Math.round(is) == limitSent || SystemClock.uptimeMillis() - limitSentAt > 12000)) limitSent = -1;
        return limitSent > 0 ? limitSent : is;
    }

    /** a small target counts out to this size around it: about 13 mm on this screen (cars: 12 mm or more) */
    static final float TOUCH = 84;

    /** the tap target at this point: the one on top, else the nearest small one just missed; a sheet keeps what's under it out */
    private Hit find(float x, float y) {
        Hit near = null, under = null, big = null;
        float best = Float.MAX_VALUE;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            boolean in = h.r.contains(x, y);
            if (in && h.r.width() > 1500) { under = h; break; }   // a sheet's or card's surroundings: nothing below counts
            if (in && h.r.height() <= TOUCH) return h;
            if (in) { big = big == null ? h : big; continue; }   // a card: a small button right beside it goes first (Edit, not the preset under it)
            if (h.run == null) continue;
            float ax = Math.max(0, TOUCH - h.r.width()) / 2, ay = Math.max(0, TOUCH - h.r.height()) / 2;
            float dx = Math.max(0, Math.max(h.r.left - x, x - h.r.right)), dy = Math.max(0, Math.max(h.r.top - y, y - h.r.bottom));
            if (dx > ax || dy > ay) continue;
            float d = dx * dx + dy * dy;
            if (d < best) { best = d; near = h; }
        }
        if (big != null) return near != null && best <= 14 * 14 ? near : big;
        return near != null ? near : under;
    }

    /** held on a stepper: again and again, faster than tapping; each time the target as drawn now */
    private float heldX, heldY;
    private boolean repeated;
    private final Runnable again = new Runnable() { public void run() {
        Hit h = find(heldX, heldY);
        if (h == null || !h.repeat || h.run == null) return;
        repeated = true;
        h.run.run();
        invalidate();
        postDelayed(this, 110);
    } };

    /** every tap target of the last frame as {left, top, right, bottom}, for the preview's check */
    List<float[]> targets() {
        List<float[]> o = new ArrayList<float[]>();
        for (Hit h : hits) {
            if (h.r.width() > 1500) o.clear();
            else if (h.run != null) o.add(new float[] { h.r.left, h.r.top, h.r.right, h.r.bottom });
        }
        return o;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
