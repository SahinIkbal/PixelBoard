package com.akshaykadam.pixelboard.extension.rambler;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import android.view.HapticFeedbackConstants;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** IME-attached windows let the user drag beyond the keyboard without overlay permission. */
final class DeepgramBubble {
    private final View root;
    private final PopupWindow handle, caption;
    private final FrameLayout orb;
    private final ScrollView scroll;
    private final TextView text;
    private final int size, gap, slop;
    private final Runnable restore, cancel;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextView cross;
    private final int accentInk;
    private final PopupWindow target;
    private final Rect drop = new Rect();
    private boolean recording;
    private boolean held, ignored, second, pending;
    private float lastX, lastY;
    private final Runnable click = this::confirmTap;
    private final Rect area = new Rect();
    private int x, y, startX, startY;
    private float downX, downY;
    private boolean dragging, closed, follow = true;
    private final Runnable hold = this::longPress;

    static PopupWindow window(View root, View content, int width, int height) {
        PopupWindow popup = new PopupWindow(root.getContext());
        popup.setContentView(content);
        popup.setWidth(width);
        popup.setHeight(height);
        popup.setFocusable(false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setAnimationStyle(0);
        popup.setBackgroundDrawable(null);
        popup.setClippingEnabled(false);
        return popup;
    }

    private int dp(int n) { return Math.round(n * root.getResources().getDisplayMetrics().density); }

    DeepgramBubble(View root, DeepgramAudio audio, int surface, int ink, int accent, int accentInk,
            Runnable tap, Runnable restore, Runnable cancel) {
        this.cancel = cancel;
        this.accentInk = accentInk;
        prefs = root.getContext().getSharedPreferences(DeepgramProfile.PREFS, 0);
        this.root = root;
        this.restore = restore;
        size = dp(56);
        gap = dp(8);
        slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
        orb = new FrameLayout(root.getContext());
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(accent);
        orb.setBackground(background);
        cross = new TextView(root.getContext());
        cross.setText("×");
        cross.setTextSize(34);
        cross.setTextColor(0xffffffff);
        cross.setGravity(Gravity.CENTER);
        cross.setContentDescription("Drop to cancel");
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xffb3261e);
        cross.setBackground(circle);
        target = window(root, cross, size, size);
        target.setTouchable(false);
        orb.setOnClickListener(v -> tap.run());
        orb.setOnLongClickListener(v -> { beginDrag(); return true; });
        orb.setOnTouchListener(this::touch);
        handle = window(root, orb, size, size);
        scroll = new ScrollView(root.getContext()) {
            @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
                super.onScrollChanged(x, y, oldX, oldY);
                if (!canScrollVertically(1)) follow = true;
                else if (y < oldY) follow = false;
            }
        };
        GradientDrawable card = new GradientDrawable();
        card.setColor(surface);
        card.setCornerRadius(dp(18));
        scroll.setBackground(card);
        text = new TextView(root.getContext());
        text.setTextSize(16);
        text.setTextColor(ink);
        text.setPadding(dp(14), dp(9), dp(14), dp(9));
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        scroll.addView(text, new FrameLayout.LayoutParams(-1, -2));
        caption = window(root, scroll, -2, -2);
        setSession(audio);
    }

    void show() {
        int[] origin = new int[2];
        root.getLocationOnScreen(origin);
        android.util.DisplayMetrics metrics = root.getResources().getDisplayMetrics();
        area.set(0, 0, metrics.widthPixels, metrics.heightPixels);
        if (root.getDisplay() != null) {
            android.graphics.Point real = new android.graphics.Point();
            root.getDisplay().getRealSize(real);
            if (real.x > 0 && real.y > 0) area.set(0, 0, real.x, real.y);
        }
        WindowInsets insets = root.getRootWindowInsets();
        if (android.os.Build.VERSION.SDK_INT >= 30 && insets != null) {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            area.inset(bars.left, Math.max(bars.top, dp(28)), bars.right, bars.bottom);
        } else {
            area.top += dp(32);
            area.bottom -= dp(48);
        }
        area.inset(gap, gap);
        area.offset(-origin[0], -origin[1]);
        x = area.left + Math.round(prefs.getFloat("bubbleX", 1f) * Math.max(0, area.width() - size));
        y = area.top + Math.round(prefs.getFloat("bubbleY", 1f) * Math.max(0, area.height() - size));
        handle.showAtLocation(root, Gravity.TOP | Gravity.LEFT, x, y);
    }

    // Keep the touch window attached across idle, recording and insertion.
    void setSession(DeepgramAudio audio) {
        handler.removeCallbacks(hold);
        handler.removeCallbacks(click);
        pending = second = held = dragging = false;
        ignored = true;
        target.dismiss();
        caption.dismiss();
        text.setText("");
        follow = true;
        recording = audio != null;
        orb.setAlpha(1f);
        orb.removeAllViews();
        orb.setContentDescription(recording
                ? "Tap to finish. Hold and drag to cancel. Double tap for keyboard."
                : "Tap to dictate. Hold to move. Double tap for keyboard.");
        if (recording) {
            orb.addView(new DeepgramWave(root.getContext(), audio, accentInk),
                    new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
        } else {
            android.widget.ImageView mic = new android.widget.ImageView(root.getContext());
            mic.setImageResource(android.R.drawable.ic_btn_speak_now);
            mic.setColorFilter(accentInk);
            orb.addView(mic, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        }
    }

    void finishing() {
        orb.setContentDescription("Transcribing. Hold and drag to cancel. Double tap for keyboard.");
    }

    private void confirmTap() {
        pending = false;
        if (!closed) orb.performClick();
    }

    private void longPress() {
        if (!closed && !ignored) orb.performLongClick();
    }

    private void beginDrag() {
        held = true;
        orb.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (!recording) return;
        int cx = area.centerX();
        // Keep the target clear of a handle already parked at bottom center.
        if (Math.abs(x + size / 2 - cx) < size && y > area.bottom - size * 2)
            cx = x + size / 2 >= cx ? area.left + size / 2 : area.right - size / 2;
        drop.set(cx - size / 2, area.bottom - size - gap, cx + size / 2, area.bottom - gap);
        caption.dismiss();
        target.showAtLocation(root, Gravity.TOP | Gravity.LEFT, drop.left, drop.top);
    }

    private boolean overTarget() {
        return target.isShowing() && drop.contains(x + size / 2, y + size / 2);
    }

    private boolean touch(View v, MotionEvent e) {
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                second = pending && Math.hypot(e.getRawX() - lastX, e.getRawY() - lastY)
                        <= ViewConfiguration.get(root.getContext()).getScaledDoubleTapSlop();
                handler.removeCallbacks(click);
                pending = false;
                downX = e.getRawX(); downY = e.getRawY();
                startX = x; startY = y;
                dragging = held = ignored = false;
                handler.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                break;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.hypot(dx, dy) <= slop) break;
                if (!held) {
                    ignored = true;
                    handler.removeCallbacks(hold);
                    break;
                }
                dragging = true;
                x = Math.max(area.left, Math.min(area.right - size, startX + Math.round(dx)));
                y = Math.max(area.top, Math.min(area.bottom - size, startY + Math.round(dy)));
                handle.update(x, y, -1, -1);
                orb.setAlpha(overTarget() ? 0.35f : 1f);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(hold);
                boolean released = e.getActionMasked() == MotionEvent.ACTION_UP;
                boolean discard = released && dragging && overTarget();
                target.dismiss();
                orb.setAlpha(1f);
                if (held) {
                    held = false;
                    if (discard) { cancel.run(); return true; }
                    if (dragging && released) {
                        prefs.edit().putFloat("bubbleX", (x - area.left) / (float)Math.max(1, area.width() - size))
                                .putFloat("bubbleY", (y - area.top) / (float)Math.max(1, area.height() - size)).apply();
                    } else if (!released) {
                        x = startX; y = startY;
                        handle.update(x, y, -1, -1);
                    }
                    positionText();
                } else if (released && !ignored && !closed) {
                    if (second) restore.run();
                    else {
                        pending = true;
                        lastX = downX; lastY = downY;
                        handler.postDelayed(click, ViewConfiguration.getDoubleTapTimeout());
                    }
                }
                break;
        }
        return true;
    }

    void preview(String value) {
        if (closed || value.isEmpty()) return;
        text.setText(value);
        positionText();
        scroll.post(() -> {
            if (!closed && follow) scroll.scrollTo(0, Math.max(0, text.getHeight() - scroll.getHeight()));
        });
    }

    private void positionText() {
        if (closed || held || text.length() == 0) return;
        int left = x - area.left - gap, right = area.right - x - size - gap;
        int above = y - area.top - gap, below = area.bottom - y - size - gap;
        boolean side = Math.max(left, right) >= dp(190);
        int width = Math.min(dp(320), side ? Math.max(left, right) : area.width());
        int height = Math.min(dp(220), side ? area.height() : Math.max(above, below));
        if (width <= 0 || height <= 0) return;
        text.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        width = Math.min(width, Math.max(dp(54), text.getMeasuredWidth()));
        height = Math.min(height, text.getMeasuredHeight());
        int tx = side ? (left > right ? x - width - gap : x + size + gap)
                : Math.max(area.left, Math.min(area.right - width, x + (size - width) / 2));
        int ty = side ? Math.max(area.top, Math.min(area.bottom - height, y + (size - height) / 2))
                : (above > below ? y - gap - height : y + size + gap);
        if (caption.isShowing()) caption.update(tx, ty, width, height);
        else {
            caption.setWidth(width);
            caption.setHeight(height);
            caption.showAtLocation(root, Gravity.TOP | Gravity.LEFT, tx, ty);
        }
    }

    void close() {
        closed = true;
        handler.removeCallbacks(hold);
        handler.removeCallbacks(click);
        target.dismiss();
        caption.dismiss();
        handle.dismiss();
    }
}
