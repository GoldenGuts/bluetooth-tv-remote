package in.weenja.bttvremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.DisplayMetrics;
import android.util.TypedValue;

import in.weenja.bttvremote.common.Protocol;

/**
 * The look of the thumb menu and the top bar: rounded pills with a simple line icon, drawn on the Canvas
 * (no image files). Shared by the remote surface, the tutorial demo and the top bar.
 */
final class MenuArt {

    // icons
    static final int NONE = 0, EMPTY = 1, HOME = 2, SETTINGS = 3, INPUT = 4, MUTE = 5, BACK = 6, PLAY = 7, OK = 8,
            SWITCH = 9, TOUCHPAD = 10, POWER = 11;

    static final int ACCENT = Color.rgb(138, 180, 248);
    static final int TEXT = Color.rgb(236, 236, 240);
    private static final int PILL = Color.argb(245, 30, 31, 36);
    private static final int EDGE = Color.argb(200, 74, 76, 84);
    private static final int ON_ACCENT = Color.rgb(14, 18, 26);

    private final float dp;
    final float textPx;
    private final float padX, gap, iconPx, pillH, ascentFix;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private float ox, oy, os;   // the icon being drawn: center and size

    /** textSp: the label size. Large font settings grow it, up to 1.3 times, so the pills still fit. */
    MenuArt(Context context, float textSp) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        dp = dm.density;
        textPx = Math.min(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSp, dm), textSp * dp * 1.3f);
        padX = 14 * dp;
        gap = 8 * dp;
        iconPx = textPx * 1.2f;
        pillH = Math.max(40 * dp, textPx + 22 * dp);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        text.setTextSize(textPx);
        text.setTextAlign(Paint.Align.LEFT);
        Paint.FontMetrics fm = text.getFontMetrics();
        ascentFix = -(fm.ascent + fm.descent) / 2;
    }

    /** The icon for a thumb-menu name (Tuning.MENU_CHOICE_NAMES); NONE = text only, EMPTY = "Nothing". */
    static int glyphFor(String name) {
        int action = -1;
        for (int i = 0; i < Tuning.MENU_CHOICE_NAMES.length; i++) {
            if (Tuning.MENU_CHOICE_NAMES[i].equals(name)) action = Tuning.MENU_CHOICES[i];
        }
        switch (action) {
            case 0: return EMPTY;
            case Protocol.HOME: return HOME;
            case Protocol.SETTINGS: return SETTINGS;
            case Protocol.INPUT: return INPUT;
            case Protocol.MUTE: return MUTE;
            case Protocol.BACK: return BACK;
            case Protocol.PLAY_PAUSE: return PLAY;
            case Protocol.OK: return OK;
            case Tuning.SWITCH_TARGET: return SWITCH;
            case Tuning.TOUCHPAD: return TOUCHPAD;
            default: return NONE;
        }
    }

    float pillWidth(String label, int glyph) {
        float w = text.measureText(label) + 2 * padX;
        return glyph > EMPTY ? w + iconPx + gap : w;
    }

    float pillHeight() {
        return pillH;
    }

    /**
     * One pill, centered at (cx, cy), turned by deg (the gravity turn, so the words stand upright for the hand).
     * alpha 0..1 fades all of it. picked: filled with the accent.
     */
    void pill(Canvas c, String label, int glyph, float cx, float cy, float deg, float scale, float alpha, boolean picked) {
        float w = pillWidth(label, glyph), h = pillH;
        c.save();
        c.translate(cx, cy);
        if (deg != 0) c.rotate(deg);
        if (scale != 1f) c.scale(scale, scale);
        rect.set(-w / 2, -h / 2, w / 2, h / 2);
        fill.setColor(fade(picked ? ACCENT : PILL, alpha));
        c.drawRoundRect(rect, h / 2, h / 2, fill);
        if (!picked) {
            line.setStrokeWidth(1 * dp);
            line.setColor(fade(EDGE, alpha));
            c.drawRoundRect(rect, h / 2, h / 2, line);
        }
        int fg = fade(picked ? ON_ACCENT : TEXT, alpha);
        float x = -w / 2 + padX;
        if (glyph > EMPTY) {
            glyph(c, glyph, x + iconPx / 2, 0, iconPx, fg);
            x += iconPx + gap;
        }
        text.setColor(fg);
        c.drawText(label, x, ascentFix, text);
        c.restore();
    }

    /** Text centered at (cx, cy), turned by deg. */
    void caption(Canvas c, String s, float cx, float cy, float deg, int color) {
        c.save();
        c.translate(cx, cy);
        if (deg != 0) c.rotate(deg);
        text.setColor(color);
        c.drawText(s, -text.measureText(s) / 2, ascentFix, text);
        c.restore();
    }

    /** A line icon in a box of size s, centered at (cx, cy). */
    void glyph(Canvas c, int kind, float cx, float cy, float s, int color) {
        ox = cx;
        oy = cy;
        os = s;
        line.setColor(color);
        line.setStrokeWidth(Math.max(1.5f * dp, s * 0.09f));
        fill.setColor(color);
        path.reset();
        switch (kind) {
            case HOME:
                m(-0.48f, -0.02f); l(0, -0.44f); l(0.48f, -0.02f);
                m(-0.34f, -0.14f); l(-0.34f, 0.42f); l(0.34f, 0.42f); l(0.34f, -0.14f);
                m(-0.09f, 0.42f); l(-0.09f, 0.16f); l(0.09f, 0.16f); l(0.09f, 0.42f);
                c.drawPath(path, line);
                break;
            case SETTINGS: {
                c.drawCircle(cx, cy, 0.27f * s, line);
                c.drawCircle(cx, cy, 0.09f * s, line);
                float width = line.getStrokeWidth();
                line.setStrokeCap(Paint.Cap.BUTT);
                line.setStrokeWidth(0.14f * s);
                for (int k = 0; k < 8; k++) {
                    double a = k * Math.PI / 4;
                    float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
                    c.drawLine(cx + cos * 0.30f * s, cy + sin * 0.30f * s, cx + cos * 0.47f * s, cy + sin * 0.47f * s, line);
                }
                line.setStrokeCap(Paint.Cap.ROUND);
                line.setStrokeWidth(width);
                break;
            }
            case INPUT:   // an arrow into a box
                m(-0.04f, -0.40f); l(0.42f, -0.40f); l(0.42f, 0.40f); l(-0.04f, 0.40f);
                m(-0.48f, 0); l(0.18f, 0);
                m(-0.02f, -0.20f); l(0.18f, 0); l(-0.02f, 0.20f);
                c.drawPath(path, line);
                break;
            case MUTE:   // a speaker with a slash
                m(-0.42f, -0.13f); l(-0.20f, -0.13f); l(0.06f, -0.38f); l(0.06f, 0.38f); l(-0.20f, 0.13f);
                l(-0.42f, 0.13f); path.close();
                m(0.24f, -0.20f); path.quadTo(cx + 0.36f * s, cy, cx + 0.24f * s, cy + 0.20f * s);
                m(-0.46f, -0.46f); l(0.46f, 0.46f);
                c.drawPath(path, line);
                break;
            case BACK:   // ↩
                m(-0.14f, -0.42f); l(-0.42f, -0.16f); l(-0.14f, 0.10f);
                m(-0.42f, -0.16f); l(0.10f, -0.16f);
                path.cubicTo(cx + 0.50f * s, cy - 0.16f * s, cx + 0.50f * s, cy + 0.42f * s, cx + 0.10f * s, cy + 0.42f * s);
                l(-0.18f, 0.42f);
                c.drawPath(path, line);
                break;
            case PLAY:   // ▶‖
                m(-0.46f, -0.34f); l(-0.46f, 0.34f); l(0.06f, 0); path.close();
                c.drawPath(path, fill);
                c.drawRect(cx + 0.18f * s, cy - 0.34f * s, cx + 0.28f * s, cy + 0.34f * s, fill);
                c.drawRect(cx + 0.36f * s, cy - 0.34f * s, cx + 0.46f * s, cy + 0.34f * s, fill);
                break;
            case OK:
                c.drawCircle(cx, cy, 0.40f * s, line);
                c.drawCircle(cx, cy, 0.12f * s, fill);
                break;
            case SWITCH:   // ⇄
                m(-0.44f, -0.17f); l(0.44f, -0.17f);
                m(0.24f, -0.36f); l(0.44f, -0.17f); l(0.24f, 0.02f);
                m(0.44f, 0.17f); l(-0.44f, 0.17f);
                m(-0.24f, -0.02f); l(-0.44f, 0.17f); l(-0.24f, 0.36f);
                c.drawPath(path, line);
                break;
            case TOUCHPAD:
                rect.set(cx - 0.46f * s, cy - 0.36f * s, cx + 0.46f * s, cy + 0.36f * s);
                c.drawRoundRect(rect, 0.1f * s, 0.1f * s, line);
                m(-0.46f, 0.12f); l(0.46f, 0.12f);
                m(0, 0.12f); l(0, 0.36f);
                c.drawPath(path, line);
                break;
            case POWER:   // ⏻
                rect.set(cx - 0.36f * s, cy - 0.32f * s, cx + 0.36f * s, cy + 0.40f * s);
                c.drawArc(rect, -52, 284, false, line);
                c.drawLine(cx, cy - 0.48f * s, cx, cy - 0.02f * s, line);
                break;
        }
    }

    private void m(float x, float y) {
        path.moveTo(ox + x * os, oy + y * os);
    }

    private void l(float x, float y) {
        path.lineTo(ox + x * os, oy + y * os);
    }

    /** The color with its alpha times a (0..1). */
    static int fade(int color, float a) {
        int alpha = Math.round(Color.alpha(color) * Math.max(0f, Math.min(1f, a)));
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
