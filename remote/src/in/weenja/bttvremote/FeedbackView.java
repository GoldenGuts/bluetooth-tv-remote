package in.weenja.bttvremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The gesture surface. It draws quiet feedback: thin gray lines, one dim accent, short fades.
 * Nothing blinks, so it stays out of the way while the eyes are on the TV.
 * Only while the thumb menu is held does it show more: a dark scrim (over the bar and texts too) and big pills.
 */
final class FeedbackView extends View {

    static final int UP = 0, RIGHT = 1, DOWN = 2, LEFT = 3;

    private static final int ACCENT = Color.rgb(138, 180, 248);
    private static final int ERROR = Color.rgb(200, 90, 80);
    private String[] menuLabels = {"Home", "Settings", "Input list", "Mute"};   // by direction UP..LEFT
    private int[] menuGlyphs = {MenuArt.HOME, MenuArt.SETTINGS, MenuArt.INPUT, MenuArt.MUTE};
    private String centerLabel = "Play/Pause";
    private boolean centerEmpty;
    private boolean quiet;
    private final MenuArt art;
    private final MenuArt small;
    private final Paint scrim = new Paint();
    private final ColorDrawable black = new ColorDrawable(Color.BLACK);
    /** While the menu shows, the surface sits above its sibling views (bar, hints) so the scrim dims them. */
    private boolean raised;

    private final float dp;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final Path path = new Path();

    /** Short-lived marks: a step arrow, a tap ripple, an error ring. */
    private static final class Mark {
        final int kind;   // 0 arrow, 1 ripple, 2 error, 3 back
        final float x, y;
        final int dir;
        final long start;
        final long life;

        Mark(int kind, float x, float y, int dir, long life) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.dir = dir;
            this.start = SystemClock.uptimeMillis();
            this.life = life;
        }
    }

    private final List<Mark> marks = new ArrayList<>();

    // the current touch
    private boolean down;
    private float startX, startY, x, y;
    private long downAt;
    private boolean holdPossible;
    private long holdMs = 400;
    private float slopPx;

    // thumb menu
    private boolean menuOpen;
    private float menuX, menuY;
    private int menuPick = -1;   // -1 none, 0..3 direction, 4 center
    private long menuPickAt;
    private long menuOpenedAt;
    private long menuClosedAt;
    private int knobSteps;
    private boolean knobUsed;

    private int quarterTurns;

    FeedbackView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(13 * dp);
        art = new MenuArt(context, 17);
        small = new MenuArt(context, 15);
        setBackground(black);
    }

    void setHold(long menuArmMs, float slopMm, float pxPerMm) {
        holdMs = menuArmMs;
        slopPx = slopMm * pxPerMm;
    }

    void setMenuLabels(String[] byDir, String center) {
        menuLabels = byDir;
        menuGlyphs = new int[byDir.length];
        for (int i = 0; i < byDir.length; i++) menuGlyphs[i] = MenuArt.glyphFor(byDir[i]);
        centerLabel = center;
        centerEmpty = MenuArt.glyphFor(center) == MenuArt.EMPTY;
    }

    /** Animations off: only the touch point and the menu labels, no arrows or ripples. */
    void setQuiet(boolean quiet) {
        this.quiet = quiet;
    }

    /** Gravity turn, so arrows point where the step went on the screen. */
    void setQuarterTurns(int turns) {
        quarterTurns = turns;
    }

    // ---- input from the activity ----

    void touchDown(float px, float py) {
        down = true;
        startX = x = px;
        startY = y = py;
        downAt = SystemClock.uptimeMillis();
        holdPossible = true;
        menuOpen = false;
        menuPick = -1;
        knobSteps = 0;
        knobUsed = false;
        raise(false);
        animate(true);
    }

    void touchMove(float px, float py) {
        x = px;
        y = py;
        if (Math.hypot(px - startX, py - startY) > slopPx) holdPossible = false;
    }

    void touchUp() {
        down = false;
        holdPossible = false;
        if (menuOpen) {
            menuClosedAt = SystemClock.uptimeMillis();
            menuOpen = false;
        }
        animate(true);
    }

    /** A D-pad or seek step in a logical direction. */
    void step(int dir) {
        holdPossible = false;
        marks.add(new Mark(0, x, y, screenDir(dir), 380));
        animate(true);
    }

    void tap() {
        marks.add(new Mark(1, x, y, 0, 260));
        animate(true);
    }

    void back(boolean fromRight) {
        marks.add(new Mark(3, fromRight ? getWidth() - 24 * dp : 24 * dp, getHeight() / 2f, fromRight ? LEFT : RIGHT, 420));
        animate(true);
    }

    void error() {
        marks.add(new Mark(2, x, y, 0, 600));
        animate(true);
    }

    void menuOpened() {
        menuOpen = true;
        holdPossible = false;
        menuX = x;
        menuY = y;
        menuOpenedAt = SystemClock.uptimeMillis();
        // Darkest around the thumb; the bar and the texts above the surface stay faintly visible.
        scrim.setShader(new RadialGradient(menuX, menuY, 280 * dp, Color.argb(235, 0, 0, 0),
                Color.argb(185, 0, 0, 0), Shader.TileMode.CLAMP));
        raise(true);
        animate(true);
    }

    /** dir 0..3 = UP..LEFT (logical), 4 = center (Play/Pause). */
    void menuPicked(int dir) {
        menuPick = dir == 4 ? 4 : screenDir(dir);
        menuPickAt = SystemClock.uptimeMillis();
        if (!down) menuClosedAt = menuPickAt;
        animate(true);
    }

    void knob(int delta) {
        knobUsed = true;
        knobSteps += delta;
        animate(true);
    }

    private int screenDir(int dir) {
        return (dir + quarterTurns) % 4;
    }

    /** Up: above the bar and texts (no own background, so they show dimmed under the scrim). Down: back below. */
    private void raise(boolean up) {
        if (raised == up) return;
        raised = up;
        setBackground(up ? null : black);
        setTranslationZ(up ? 4 * dp : 0);
    }

    private final Runnable lower = () -> {
        if (!menuOpen) raise(false);
    };

    // ---- drawing ----

    private boolean animating;

    private void animate(boolean start) {
        if (start && !animating) {
            animating = true;
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        boolean busy = down;

        if (down) {
            // the finger and the start point
            line.setStrokeWidth(1.5f * dp);
            line.setColor(gray(70));
            c.drawCircle(startX, startY, 16 * dp, line);
            fill.setColor(gray(90));
            c.drawCircle(x, y, 5 * dp, fill);
            if (Math.hypot(x - startX, y - startY) > 16 * dp) {
                line.setColor(gray(40));
                c.drawLine(startX, startY, x, y, line);
            }
            // hold timer: the ring fills until the menu opens. Wider than the thumb, so it shows around it.
            if (holdPossible && !menuOpen) {
                float p = Math.min(1f, (now - downAt) / (float) holdMs);
                if (p > 0.15f) {
                    float r = 26 * dp;
                    line.setStrokeWidth(3 * dp);
                    line.setColor(gray(45));
                    c.drawCircle(startX, startY, r, line);
                    line.setColor(alpha(ACCENT, 220));
                    arc.set(startX - r, startY - r, startX + r, startY + r);
                    c.drawArc(arc, -90 + 90 * quarterTurns, 360 * p, false, line);
                }
            }
        }

        // thumb menu labels, and a short fade after a pick
        long sinceClose = menuClosedAt > 0 ? now - menuClosedAt : 0;
        boolean menuVisible = menuOpen || (menuPick >= 0 && sinceClose < 450);
        if (menuVisible) {
            float fade = menuOpen ? 1f : 1f - sinceClose / 450f;
            drawMenu(c, fade, now);
            busy = true;
        } else if (raised) {
            post(lower);
        }

        if (quiet) marks.removeIf(m -> m.kind != 2);   // keep "not sent"
        for (Iterator<Mark> it = marks.iterator(); it.hasNext(); ) {
            Mark m = it.next();
            float t = (now - m.start) / (float) m.life;
            if (t >= 1f) {
                it.remove();
                continue;
            }
            busy = true;
            drawMark(c, m, t);
        }

        if (busy) {
            postInvalidateOnAnimation();
        } else {
            animating = false;
        }
    }

    /**
     * The open thumb menu: a dark scrim, a pill with an icon per slide direction, and what lifting does (or the
     * seek dial after a twist). The words stand upright for the hand (gravity turn) and stay on the screen.
     */
    private void drawMenu(Canvas c, float fade, long now) {
        int w = getWidth(), h = getHeight();
        float in = quiet ? 1f : Math.min(1f, (now - menuOpenedAt) / 140f);
        float a = fade * in;
        float deg = 90 * quarterTurns;
        boolean odd = (quarterTurns & 1) == 1;
        float margin = 8 * dp;

        scrim.setAlpha(Math.round(255 * a));
        c.drawRect(0, 0, w, h, scrim);

        line.setStrokeWidth(1.5f * dp);
        line.setColor(gray((int) (60 * a)));
        c.drawCircle(menuX, menuY, 40 * dp, line);

        for (int d = 0; d < 4; d++) {
            int glyph = d < menuGlyphs.length ? menuGlyphs[d] : MenuArt.NONE;
            if (glyph == MenuArt.EMPTY) continue;   // "Nothing": no pill
            String name = menuLabels[d];
            int sd = screenDir(d);
            float pw = art.pillWidth(name, glyph), ph = art.pillHeight();
            float sw = odd ? ph : pw, sh = odd ? pw : ph;   // size on the screen
            float along = sd == LEFT || sd == RIGHT ? sw : sh;
            // Up leaves room for the lift line above the thumb; down sits further out, past the thumb.
            float gap = d == UP ? 84 * dp : d == DOWN ? 66 * dp : 54 * dp;
            float[] v = vector(sd);
            float cx = clamp(menuX + v[0] * (gap + along / 2), margin + sw / 2, w - margin - sw / 2);
            float cy = clamp(menuY + v[1] * (gap + along / 2), margin + sh / 2, h - margin - sh / 2);
            boolean picked = menuPick == sd;
            boolean dim = (menuPick >= 0 && !picked) || knobUsed;
            float grow = picked ? 1f + 0.12f * (quiet ? 1f : ease(Math.min(1f, (now - menuPickAt) / 140f))) : 1f;
            art.pill(c, name, glyph, cx, cy, deg, grow, a * (dim ? 0.35f : 1f), picked);
        }

        // above the thumb (for the hand): what lifting does, or the seek count
        float[] up = vector(screenDir(UP));
        String says;
        int color;
        if (knobUsed) {
            says = "seek " + (knobSteps > 0 ? "+" : "") + knobSteps;
            color = alpha(ACCENT, (int) (255 * a));
            float kr = 46 * dp;
            line.setStrokeWidth(3 * dp);
            line.setColor(gray((int) (45 * a)));
            c.drawCircle(menuX, menuY, kr, line);
            line.setColor(alpha(ACCENT, (int) (230 * a)));
            arc.set(menuX - kr, menuY - kr, menuX + kr, menuY + kr);
            c.drawArc(arc, -90 + deg + knobSteps * 15 - 20, 40, false, line);
        } else {
            says = centerEmpty ? "lift to close" : "lift: " + centerLabel;
            boolean picked = menuPick == 4;
            color = picked ? alpha(ACCENT, (int) (255 * a))
                    : MenuArt.fade(MenuArt.TEXT, a * (menuPick >= 0 ? 0.35f : 0.85f));
        }
        float tw = small.text.measureText(says), th = small.textPx * 1.4f;
        float sw = odd ? th : tw, sh = odd ? tw : th;
        float dist = 52 * dp;
        float rx = clamp(menuX + up[0] * dist, margin + sw / 2, w - margin - sw / 2);
        float ry = clamp(menuY + up[1] * dist, margin + sh / 2, h - margin - sh / 2);
        small.caption(c, says, rx, ry, deg, color);
    }

    private static float ease(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private void drawMark(Canvas c, Mark m, float t) {
        int a = (int) (255 * (1 - t));
        switch (m.kind) {
            case 0: {   // step arrow: a chevron that drifts out and fades
                float[] v = vector(m.dir);
                float dist = (34 + 14 * t) * dp;
                chevron(c, m.x + v[0] * dist, m.y + v[1] * dist, v, 9 * dp, alpha(ACCENT, (int) (a * 0.7f)));
                break;
            }
            case 1: {   // tap ripple
                line.setStrokeWidth(2 * dp);
                line.setColor(alpha(ACCENT, (int) (a * 0.6f)));
                c.drawCircle(m.x, m.y, (10 + 30 * t) * dp, line);
                break;
            }
            case 2: {   // not sent
                line.setStrokeWidth(2.5f * dp);
                line.setColor(alpha(ERROR, (int) (a * 0.8f)));
                c.drawCircle(m.x, m.y, 22 * dp, line);
                text.setColor(alpha(ERROR, a));
                text.setTextSize(13 * dp);
                c.drawText("not sent", m.x, m.y - 32 * dp, text);
                break;
            }
            case 3: {   // back: a chevron at the edge
                float[] v = vector(m.dir == LEFT ? RIGHT : LEFT);   // points back toward the edge
                chevron(c, m.x, m.y, v, 14 * dp, alpha(ACCENT, (int) (a * 0.7f)));
                break;
            }
        }
    }

    private void chevron(Canvas c, float cx, float cy, float[] v, float size, int color) {
        // tip in direction v, two arms back
        float px = -v[1], py = v[0];
        path.reset();
        path.moveTo(cx - v[0] * size + px * size, cy - v[1] * size + py * size);
        path.lineTo(cx, cy);
        path.lineTo(cx - v[0] * size - px * size, cy - v[1] * size - py * size);
        line.setStrokeWidth(2.5f * dp);
        line.setColor(color);
        c.drawPath(path, line);
    }

    private static float[] vector(int dir) {
        switch (dir) {
            case UP: return new float[]{0, -1};
            case RIGHT: return new float[]{1, 0};
            case DOWN: return new float[]{0, 1};
            default: return new float[]{-1, 0};
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int gray(int a) {
        return Color.argb(Math.max(0, Math.min(255, a)), 220, 220, 225);
    }

    private static int alpha(int color, int a) {
        return Color.argb(Math.max(0, Math.min(255, a)), Color.red(color), Color.green(color), Color.blue(color));
    }
}
