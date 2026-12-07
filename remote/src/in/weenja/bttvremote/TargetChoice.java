package in.weenja.bttvremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import in.weenja.bttvremote.common.Cards;

/**
 * Two choices side by side, like a segmented switch: the panel's "Send keys to: TV | Box".
 * A tap only asks (Listener); the owner moves the selection with setChecked once the switch happened.
 */
final class TargetChoice extends View {

    interface Listener {
        /** second: the right choice (the box). */
        void chose(boolean second);
    }

    private final String first, second;
    private final Listener listener;
    private final float dp;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float ascentFix;
    private boolean checked;
    private float pos;   // 0 = first, 1 = second; animated
    private ValueAnimator slide;

    TargetChoice(Context context, String first, String second, Listener listener) {
        super(context);
        this.first = first;
        this.second = second;
        this.listener = listener;
        dp = context.getResources().getDisplayMetrics().density;
        text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15, context.getResources().getDisplayMetrics()));
        text.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = text.getFontMetrics();
        ascentFix = -(fm.ascent + fm.descent) / 2;
        setClickable(true);
        setFocusable(true);
        describe();
    }

    /** true: the second choice (the box) is selected. */
    void setChecked(boolean on) {
        if (on == checked) return;
        checked = on;
        describe();
        if (slide != null) slide.cancel();
        if (!isLaidOut()) {
            pos = on ? 1f : 0f;
            invalidate();
            return;
        }
        slide = ValueAnimator.ofFloat(pos, on ? 1f : 0f).setDuration(180);
        slide.addUpdateListener(a -> {
            pos = (float) a.getAnimatedValue();
            invalidate();
        });
        slide.start();
    }

    boolean isChecked() {
        return checked;
    }

    private void describe() {
        setContentDescription("Send keys to " + (checked ? second : first) + ". Tap to switch");
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = 14 * dp, inset = 3 * dp;
        rect.set(0, 0, w, h);
        fill.setColor(Cards.PILL);
        c.drawRoundRect(rect, r, r, fill);
        float half = w / 2;
        rect.set(pos * half + inset, inset, pos * half + half - inset, h - inset);
        fill.setColor(MenuArt.fade(Cards.ACCENT, 0.24f));
        c.drawRoundRect(rect, r - inset, r - inset, fill);
        text.setColor(pos < 0.5f ? Cards.ACCENT : Cards.SUBTEXT);
        c.drawText(first, half / 2, h / 2 + ascentFix, text);
        text.setColor(pos >= 0.5f ? Cards.ACCENT : Cards.SUBTEXT);
        c.drawText(second, half + half / 2, h / 2 + ascentFix, text);
    }

    private float downX;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                setPressed(true);
                return true;
            case MotionEvent.ACTION_UP:
                setPressed(false);
                if (e.getY() >= 0 && e.getY() <= getHeight()) {
                    boolean right = downX > getWidth() / 2f;
                    if (right != checked) listener.chose(right);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                return true;
        }
        return true;
    }

    /** Accessibility: a click switches to the other choice. */
    @Override
    public boolean performClick() {
        super.performClick();
        listener.chose(!checked);
        return true;
    }
}
