package in.weenja.bttvremote;

import android.animation.ArgbEvaluator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * The quiet bar at the top of the remote: power on the left, where the keys go in the middle (a chip, with the
 * status line under it) and ••• on the right. Gray and small, with touch targets of 44 dp or more. Only its
 * buttons take touches: a swipe that starts anywhere else in the bar goes to the gesture surface below.
 */
final class TopBar extends FrameLayout {

    interface Actions {
        /** Whether the TV is on, as far as the app knows. */
        boolean tvOn();

        void power(boolean on);

        /** Keys to the other target: the box, or back to the TV. */
        void switchTarget();

        void openPanel();

        /** A light tick, for the hint after a short tap on power. */
        void tick();
    }

    private static final long HOLD_MS = 600;
    private static final long HINT_MS = 1800;
    private static final float STATUS_ALPHA = 0.7f;
    private static final int GRAY = Color.GRAY;
    private static final int DANGER = Color.rgb(240, 120, 110);

    /** The status line under the chip (setting STATUS_LINE shows or hides it). */
    final TextView status;
    private final TextView hint;
    private final Chip chip;
    private final Actions actions;
    private final MenuArt art;
    private final float dp;
    private boolean quiet;

    TopBar(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        dp = context.getResources().getDisplayMetrics().density;
        art = new MenuArt(context, 14);

        Power power = new Power(context);
        LayoutParams powerLp = new LayoutParams(px(48), px(48), Gravity.TOP | Gravity.START);
        powerLp.leftMargin = px(4);
        powerLp.topMargin = px(6);
        addView(power, powerLp);

        chip = new Chip(context);
        LayoutParams chipLp = new LayoutParams(-1, px(44), Gravity.TOP);
        chipLp.leftMargin = chipLp.rightMargin = px(60);
        chipLp.topMargin = px(8);
        addView(chip, chipLp);

        TextView more = new TextView(context);
        more.setText("•••");
        more.setTextColor(GRAY);
        more.setTextSize(18);
        more.setGravity(Gravity.CENTER);
        more.setPadding(px(16), 0, px(16), 0);
        more.setContentDescription("More");
        more.setOnClickListener(v -> actions.openPanel());
        LayoutParams moreLp = new LayoutParams(-2, px(48), Gravity.TOP | Gravity.END);
        moreLp.topMargin = px(6);
        addView(more, moreLp);

        status = line(context, Color.GRAY);
        status.setAlpha(STATUS_ALPHA);
        status.setText("starting…");
        hint = line(context, Color.rgb(230, 230, 235));
        hint.setAlpha(0f);

        // The remote hides the system bars and draws under the camera hole: keep the bar below it (and beside it
        // in landscape).
        setOnApplyWindowInsetsListener((v, insets) -> {
            Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
            v.setPadding(cut.left, cut.top, cut.right, 0);
            return insets;
        });
    }

    private TextView line(Context context, int color) {
        TextView t = new TextView(context);
        t.setTextColor(color);
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams lp = new LayoutParams(-1, -2, Gravity.TOP);
        lp.leftMargin = lp.rightMargin = px(20);
        lp.topMargin = px(54);
        addView(t, lp);
        return t;
    }

    /** color: the link state of the current target. line: the status line. target: "TV" or the box's name. */
    void setStatus(int color, String line, String target) {
        status.setText(line);
        chip.set(target, color);
    }

    /** Animations off: the chip changes at once. */
    void setQuiet(boolean quiet) {
        this.quiet = quiet;
    }

    /** A short note in place of the status line (shown even when the status line is off). */
    void showHint(String text) {
        hint.setText(text);
        removeCallbacks(endHint);
        fadeTo(hint, 0.95f);
        fadeTo(status, 0f);
        postDelayed(endHint, HINT_MS);
    }

    private final Runnable endHint = this::hideHint;

    private void hideHint() {
        fadeTo(hint, 0f);
        fadeTo(status, STATUS_ALPHA);
    }

    private void fadeTo(View v, float alpha) {
        v.animate().cancel();
        if (quiet) v.setAlpha(alpha);
        else v.animate().alpha(alpha).setDuration(180);
    }

    private int px(int v) {
        return Math.round(v * dp);
    }

    private static float ease(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    // ---- power: tap = on; with the TV on, a tap says "hold", and a 600 ms hold (a ring fills) turns it off ----

    private final class Power extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arc = new RectF();
        private long downAt;    // 0 = not pressed
        private boolean armed;  // the TV was on at the press: holding turns it off
        private long firedAt;

        private final Runnable fire = () -> {
            if (downAt == 0 || !armed) return;
            downAt = 0;
            armed = false;
            firedAt = SystemClock.uptimeMillis();
            actions.power(false);
            postInvalidateOnAnimation();
        };

        Power(Context context) {
            super(context);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            setClickable(true);
            setLongClickable(true);
            setFocusable(true);
            setContentDescription("TV power. Tap to turn on, touch and hold to turn off");
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downAt = SystemClock.uptimeMillis();
                    armed = actions.tvOn();
                    if (armed) postDelayed(fire, HOLD_MS);
                    postInvalidateOnAnimation();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float slop = 12 * dp;
                    if (downAt != 0 && (e.getX() < -slop || e.getY() < -slop
                            || e.getX() > getWidth() + slop || e.getY() > getHeight() + slop)) release();
                    return true;
                case MotionEvent.ACTION_UP:
                    if (downAt != 0) {   // let go before the hold fired: a tap
                        release();
                        performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    release();
                    return true;
            }
            return true;
        }

        private void release() {
            removeCallbacks(fire);
            downAt = 0;
            invalidate();
        }

        @Override
        public boolean performClick() {
            super.performClick();
            if (actions.tvOn()) {
                showHint("hold to turn the TV off");
                actions.tick();
            } else {
                actions.power(true);
            }
            return true;
        }

        /** Accessibility: TalkBack's double-tap and hold. */
        @Override
        public boolean performLongClick() {
            if (actions.tvOn()) actions.power(false);
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            boolean pressed = downAt != 0;
            if (pressed) {
                fill.setColor(Color.argb(22, 255, 255, 255));
                c.drawCircle(cx, cy, 16 * dp, fill);
            }
            line.setStrokeWidth(1 * dp);
            line.setColor(MenuArt.fade(GRAY, pressed ? 0.8f : 0.45f));
            c.drawCircle(cx, cy, 15 * dp, line);
            art.glyph(c, MenuArt.POWER, cx, cy, 15 * dp, MenuArt.fade(GRAY, pressed ? 1f : 0.85f));

            float r = 19 * dp;
            arc.set(cx - r, cy - r, cx + r, cy + r);
            line.setStrokeWidth(2.5f * dp);
            boolean busy = false;
            if (pressed && armed) {
                long held = now - downAt;
                if (held > 90) {
                    line.setColor(MenuArt.fade(DANGER, 0.9f));
                    c.drawArc(arc, -90, 360 * Math.min(1f, held / (float) HOLD_MS), false, line);
                }
                busy = true;
            } else if (firedAt > 0 && now - firedAt < 400) {   // full ring, fading out
                line.setColor(MenuArt.fade(DANGER, 0.9f * (1f - (now - firedAt) / 400f)));
                c.drawCircle(cx, cy, r, line);
                busy = true;
            }
            if (busy) postInvalidateOnAnimation();
        }
    }

    // ---- target chip: "● TV ⇄" or "● Ugoos ⇄"; a tap switches, the name rolls over ----

    private final class Chip extends View {
        private static final long ROLL_MS = 280;
        private static final long COLOR_MS = 220;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final ArgbEvaluator argb = new ArgbEvaluator();
        private final RectF pill = new RectF();
        private final float textAscentFix;
        private String label = "", fromLabel = "";
        private float fromWidth;
        private long rolledAt;     // 0 = no roll running
        private int color = GRAY, fromColor = GRAY;
        private long coloredAt;
        private boolean pressed;

        Chip(Context context) {
            super(context);
            line.setStyle(Paint.Style.STROKE);
            text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14,
                    context.getResources().getDisplayMetrics()));
            Paint.FontMetrics fm = text.getFontMetrics();
            textAscentFix = -(fm.ascent + fm.descent) / 2;
            setClickable(true);
            setFocusable(true);
        }

        void set(String target, int linkColor) {
            long now = SystemClock.uptimeMillis();
            boolean first = label.isEmpty();
            boolean animate = !first && !quiet && isLaidOut();
            if (!target.equals(label)) {
                fromWidth = width(now);
                fromLabel = label;
                label = target;
                rolledAt = animate ? now : 0;
                setContentDescription("Keys go to " + target + ". Tap to switch");
            }
            if (linkColor != color) {
                fromColor = color(now);
                color = linkColor;
                coloredAt = animate ? now : 0;
            }
            invalidate();
        }

        private float roll(long now) {
            return rolledAt == 0 ? 1f : Math.min(1f, (now - rolledAt) / (float) ROLL_MS);
        }

        private int color(long now) {
            float t = coloredAt == 0 ? 1f : Math.min(1f, (now - coloredAt) / (float) COLOR_MS);
            return (int) argb.evaluate(t, fromColor, color);
        }

        // left: padding 12, dot 7, gap 8. right: gap 10, icon 14, padding 12.
        private float chrome() {
            return 63 * dp;
        }

        private float widthFor(String s) {
            return Math.min(chrome() + text.measureText(s), getWidth() - 2 * dp);
        }

        private float width(long now) {
            float t = roll(now);
            return t >= 1f ? widthFor(label) : fromWidth + (widthFor(label) - fromWidth) * ease(t);
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            float t = roll(now), e = ease(t);
            float w = Math.max(width(now), 64 * dp), h = 32 * dp;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            c.save();
            if (t < 1f) {
                float bump = 1f + 0.05f * (float) Math.sin(Math.PI * t);
                c.scale(bump, bump, cx, cy);
            }
            pill.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
            fill.setColor(pressed ? Color.rgb(44, 45, 52) : Color.rgb(20, 21, 25));
            c.drawRoundRect(pill, h / 2, h / 2, fill);
            line.setStrokeWidth(1 * dp);
            line.setColor(Color.rgb(52, 53, 60));
            c.drawRoundRect(pill, h / 2, h / 2, line);

            fill.setColor(MenuArt.fade(color(now), 0.85f));
            c.drawCircle(pill.left + 15.5f * dp, cy, 3.5f * dp, fill);

            float tx = pill.left + 27 * dp, room = w - chrome();
            c.save();
            c.clipRect(tx, pill.top, tx + room, pill.bottom);
            float shift = 10 * dp;
            // Each name fits its own final width (no "…" while the pill grows or shrinks); the clip trims the rest.
            if (t < 1f && !fromLabel.isEmpty()) {
                drawLabel(c, fromLabel, tx, cy - shift * e, widthFor(fromLabel) - chrome(), 1f - e);
            }
            drawLabel(c, label, tx, cy + shift * (1f - e), widthFor(label) - chrome(), t < 1f ? e : 1f);
            c.restore();

            float ix = pill.right - 19 * dp;
            c.save();
            if (t < 1f) c.rotate(180 * e, ix, cy);
            art.glyph(c, MenuArt.SWITCH, ix, cy, 14 * dp, MenuArt.fade(GRAY, pressed ? 1f : 0.9f));
            c.restore();
            c.restore();
            if (t < 1f || (coloredAt != 0 && now - coloredAt < COLOR_MS)) postInvalidateOnAnimation();
        }

        private void drawLabel(Canvas c, String s, float x, float cy, float room, float alpha) {
            CharSequence fit = TextUtils.ellipsize(s, text, room, TextUtils.TruncateAt.END);
            text.setColor(MenuArt.fade(Color.rgb(184, 186, 194), alpha));
            c.drawText(fit, 0, fit.length(), x, cy + textAscentFix, text);
        }

        /** Only the pill (and a little around it) is a button; elsewhere the touch goes on to the surface. */
        private boolean hit(float x) {
            float w = Math.max(width(SystemClock.uptimeMillis()), 64 * dp);
            return Math.abs(x - getWidth() / 2f) <= w / 2 + 8 * dp;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (!hit(e.getX())) return false;
                    pressed = true;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (pressed && (!hit(e.getX()) || e.getY() < -12 * dp || e.getY() > getHeight() + 12 * dp)) {
                        pressed = false;
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (pressed) {
                        pressed = false;
                        invalidate();
                        performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    pressed = false;
                    invalidate();
                    return true;
            }
            return true;
        }

        @Override
        public boolean performClick() {
            super.performClick();
            actions.switchTarget();
            return true;
        }
    }
}
