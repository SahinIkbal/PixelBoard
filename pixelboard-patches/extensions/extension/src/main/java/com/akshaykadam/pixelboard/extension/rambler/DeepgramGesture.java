package com.akshaykadam.pixelboard.extension.rambler;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.widget.HorizontalScrollView;
import android.graphics.Rect;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.akshaykadam.pixelboard.extension.keyboard.GboardExpressiveLookRuntime;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Observe the IME window before Gboard's own key gesture recognizer starts. */
public final class DeepgramGesture implements InvocationHandler {
    private final InputMethodService ime;
    private final Window.Callback original;
    private final FrameLayout root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Rect bounds = new Rect();
    private boolean swapped;
    private final Runnable hold = this::longPress;
    private final Runnable monitor = this::checkEditor;
    private MotionEvent down;
    private boolean consuming;
    private InputConnection connection;
    private EditorInfo editor;
    private DeepgramAudio audio;
    private LinearLayout recordingPanel;
    private TextView status;
    private Button doneButton;
    private Button cancelButton;
    private DeepgramWave wave;
    private Button picker;
    private LinearLayout controls;
    private HorizontalScrollView choices;

    private final Supplier<DeepgramAudio> recorder;
    private final Supplier<View> microphone;

    DeepgramGesture(InputMethodService ime, Window window, Supplier<View> microphone,
            Supplier<DeepgramAudio> recorder) {
        this.microphone = microphone;
        this.recorder = recorder;
        this.ime = ime;
        original = window.getCallback();
        root = (FrameLayout) window.getDecorView();
    }

    private static final class Microphone implements Supplier<View> {
        private final View root;
        private WeakReference<View> cached = new WeakReference<>(null);

        Microphone(View root) {
            this.root = root;
        }

        public View get() {
            View mic = cached.get();
            if (mic == null || !mic.isShown()) {
                mic = GboardExpressiveLookRuntime.findMicrophone(root);
                cached = new WeakReference<>(mic);
            }
            return mic;
        }
    }

    public static void onInputStart(InputMethodService ime) {
        try {
            Window window = ime.getWindow().getWindow();
            Window.Callback callback = window.getCallback();
            if (callback == null) return;
            if (Proxy.isProxyClass(callback.getClass())
                    && Proxy.getInvocationHandler(callback) instanceof DeepgramGesture existing) {
                existing.reset();
                return;
            }
            if (!DeepgramSettings.enabled(ime)) return;
            DeepgramGesture gesture = new DeepgramGesture(ime, window,
                    new Microphone(window.getDecorView()), DeepgramAudio::new);
            window.setCallback((Window.Callback) Proxy.newProxyInstance(
                    DeepgramGesture.class.getClassLoader(), new Class<?>[]{Window.Callback.class}, gesture));
        } catch (RuntimeException ignored) {
            // A locked user profile or an unavailable window must not prevent keyboard startup.
        }
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("dispatchTouchEvent".equals(method.getName()) && touch((MotionEvent) args[0])) return true;
        try {
            return method.invoke(original, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static boolean allowed(int type) {
        int variation = type & InputType.TYPE_MASK_VARIATION;
        switch (type & InputType.TYPE_MASK_CLASS) {
            case InputType.TYPE_CLASS_TEXT:
                return variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                        && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            case InputType.TYPE_CLASS_NUMBER:
                return variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            default:
                return type != InputType.TYPE_NULL;
        }
    }

    boolean touch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            consuming = false;
            if (down != null) reset();
            if (recordingPanel != null && recordingPanel.getGlobalVisibleRect(bounds)
                    && bounds.contains((int) event.getX(), (int) event.getY())) return false;
            if (!ime.isInputViewShown() || !DeepgramSettings.enabled(ime)) return false;
            View mic = microphone.get();
            if (mic == null || !mic.isShown() || !mic.isEnabled() || !mic.getGlobalVisibleRect(bounds)
                    || !bounds.contains((int) event.getX(), (int) event.getY())) return false;
            EditorInfo info = ime.getCurrentInputEditorInfo();
            if (info == null || !allowed(info.inputType)) return false;
            if (audio != null) {
                consuming = true;
                return true;
            }
            editor = info;
            connection = ime.getCurrentInputConnection();
            if (connection == null) return false;
            int slop = ViewConfiguration.get(ime).getScaledTouchSlop();
            bounds.inset(-slop, -slop);
            swapped = DeepgramSettings.swapped(ime);
            down = MotionEvent.obtain(event);
            consuming = true;
            main.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
            return true;
        }
        if (!consuming) return false;
        if (action == MotionEvent.ACTION_CANCEL) {
            reset();
        } else if (down != null) {
            // Before the hold is recognized, moving off the mic cancels the pending gesture.
            if (event.getPointerCount() > 1
                    || !bounds.contains((int) event.getX(), (int) event.getY())) {
                reset();
            } else if (action == MotionEvent.ACTION_UP && current()) {
                main.removeCallbacks(hold);
                if (swapped) {
                    begin();
                    consuming = false;
                    return true;
                }
                MotionEvent tap = down;
                down = null;
                editor = null;
                connection = null;
                try {
                    original.dispatchTouchEvent(tap);
                    original.dispatchTouchEvent(event);
                } finally {
                    tap.recycle();
                }
            } else if (action == MotionEvent.ACTION_UP) {
                reset();
            }
        }
        // Once recording starts, lifting or moving the original finger leaves it running.
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) consuming = false;
        return true;
    }

    private boolean current() {
        return ime.isInputViewShown() && root.isShown() && root.getWindowVisibility() == View.VISIBLE
                && ime.getCurrentInputConnection() == connection && ime.getCurrentInputEditorInfo() == editor;
    }

    private void checkEditor() {
        if (!current()) reset();
        else main.postDelayed(monitor, 100);
    }

    private void longPress() {
        if (!swapped) {
            begin();
            return;
        }
        if (down == null || !current()) {
            reset();
            return;
        }
        // Forward a fresh, short tap so stock Gboard never observes a long press.
        long now = SystemClock.uptimeMillis();
        MotionEvent tap = MotionEvent.obtain(down);
        MotionEvent press = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                tap.getX(), tap.getY(), tap.getMetaState());
        press.setSource(tap.getSource());
        MotionEvent release = MotionEvent.obtain(press);
        release.setAction(MotionEvent.ACTION_UP);
        tap.recycle();
        reset();
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        try {
            original.dispatchTouchEvent(press);
            original.dispatchTouchEvent(release);
        } finally {
            press.recycle();
            release.recycle();
        }
    }

    private void begin() {
        if (down == null || !current()) {
            reset();
            return;
        }
        down.recycle();
        down = null;
        if (!swapped) root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        audio = recorder.get();
        DeepgramAudio session = audio;
        showRecordingControls();
        audio.onPreview(text -> {
            if (audio == session && current()) {
                status.setText(text.length() > 54 ? "…" + text.substring(text.offsetByCodePoints(text.length(), -Math.min(48, text.codePointCount(0, text.length())))) : text);
                status.setVisibility(View.VISIBLE);
            }
        });
        main.postDelayed(monitor, 100);
        audio.start(ime, (text, error) -> {
            if (audio != session) return;
            if (current()) {
                if (error != null) Toast.makeText(ime, error, Toast.LENGTH_LONG).show();
                else if (!connection.commitText(text, 1)) {
                    Toast.makeText(ime, "Could not insert transcript", Toast.LENGTH_SHORT).show();
                }
            }
            reset();
        });
    }

    private Button icon(String action, String symbol, int color, int fill) {
        Button button = new Button(ime) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                android.graphics.Paint paint = getPaint();
                paint.setTextAlign(android.graphics.Paint.Align.CENTER);
                paint.setColor(color);
                canvas.drawText(symbol, getWidth() / 2f,
                        (getHeight() - paint.ascent() - paint.descent()) / 2f, paint);
            }
        };
        button.setText(action);
        button.setContentDescription(action);
        button.setTextSize(24);
        button.setPadding(0, 0, 0, 0);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(fill);
        button.setBackground(circle);
        controls.addView(button, new LinearLayout.LayoutParams(dp(46), dp(46)));
        return button;
    }

    private void select(DeepgramProfile item) {
        audio.select(item);
        picker.setText(item.name + " ⇕");
        picker.setContentDescription("Choose profile. " + item.name + ", " + item.provider);
        choices.setVisibility(View.GONE);
        controls.setVisibility(View.VISIBLE);
        status.setText("Live · " + item.provider);
        status.setVisibility(item.live ? View.VISIBLE : View.GONE);
    }

    private void showRecordingControls() {
        recordingPanel = new LinearLayout(ime);
        recordingPanel.setOrientation(LinearLayout.VERTICAL);
        recordingPanel.setClickable(true);
        recordingPanel.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff202020);
        background.setCornerRadius(dp(26));
        recordingPanel.setBackground(background);
        recordingPanel.setElevation(dp(16));
        controls = new LinearLayout(ime);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        recordingPanel.addView(controls);
        cancelButton = icon("Cancel", "×", Color.WHITE, 0xff333333);
        cancelButton.setOnClickListener(view -> reset());
        wave = new DeepgramWave(ime, audio);
        LinearLayout.LayoutParams bars = new LinearLayout.LayoutParams(0, dp(38), 1);
        bars.leftMargin = dp(10);
        controls.addView(wave, bars);
        picker = new Button(ime);
        picker.setBackgroundColor(Color.TRANSPARENT);
        picker.setAllCaps(false);
        picker.setTextColor(0xffdddddd);
        picker.setSingleLine(true);
        picker.setMaxWidth(dp(128));
        picker.setEllipsize(TextUtils.TruncateAt.END);
        picker.setPadding(dp(8), 0, dp(8), 0);
        controls.addView(picker);
        doneButton = icon("Done", "✓", Color.BLACK, Color.WHITE);
        doneButton.setOnClickListener(view -> finishRecording());

        choices = new HorizontalScrollView(ime);
        LinearLayout list = new LinearLayout(ime);
        choices.addView(list);
        recordingPanel.addView(choices);
        status = new TextView(ime);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        recordingPanel.addView(status);
        DeepgramProfile active = DeepgramProfile.active(ime);
        select(active);
        Button back = new Button(ime);
        back.setText("Back");
        back.setOnClickListener(v -> {
            choices.setVisibility(View.GONE);
            controls.setVisibility(View.VISIBLE);
        });
        list.addView(back);
        for (DeepgramProfile item : DeepgramProfile.list(active.prefs)) {
            if (!item.hasKey()) continue;
            Button option = new Button(ime);
            option.setAllCaps(false);
            option.setText(item.name + (item.gemini() ? " · Gemini" : item.google() ? " · Google" : " · Deepgram") + (item.live ? " Live" : ""));
            option.setOnClickListener(v -> select(item));
            list.addView(option);
        }
        picker.setOnClickListener(v -> {
            choices.setVisibility(View.VISIBLE);
            controls.setVisibility(View.GONE);
        });

        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        position.topMargin = Math.max(0, Math.min(bounds.top, root.getHeight() - dp(96)));
        root.addView(recordingPanel, position);
    }

    private int dp(int value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }

    private void finishRecording() {
        if (audio == null) return;
        if (!current()) {
            reset();
            return;
        }
        doneButton.setVisibility(View.GONE);
        cancelButton.setVisibility(View.GONE);
        controls.setVisibility(View.GONE);
        status.setPadding(0, dp(12), 0, dp(12));
        status.setText("Transcribing…");
        status.setVisibility(View.VISIBLE);
        audio.finishRecording();
    }

    private void reset() {
        main.removeCallbacks(hold);
        main.removeCallbacks(monitor);
        if (down != null) down.recycle();
        if (audio != null) audio.cancel();
        if (recordingPanel != null) root.removeView(recordingPanel);
        down = null;
        audio = null;
        wave = null;
        picker = null;
        choices = null;
        controls = null;
        recordingPanel = null;
        status = null;
        doneButton = null;
        cancelButton = null;
        connection = null;
        editor = null;
    }
}
