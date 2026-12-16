package com.akshaykadam.pixelboard.extension.rambler;

import android.graphics.Color;
import android.media.AudioDeviceInfo;
import android.widget.PopupMenu;
import android.content.res.Configuration;
import android.widget.ScrollView;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import com.akshaykadam.pixelboard.extension.keyboard.KeyboardThemeColors;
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
import android.view.ViewGroup;
import java.util.ArrayList;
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
    private Button micPicker;
    private PopupMenu micMenu;
    private final Runnable refreshMic = new Runnable() {
        @Override public void run() {
            if (audio == null || micPicker == null || micPicker.getVisibility() != View.VISIBLE) return;
            AudioDeviceInfo requested = audio.preferredInput();
            AudioDeviceInfo current = audio.routedInput();
            String description = requested == null ? "Microphone: Automatic" :
                    "Microphone preference: " + DeepgramAudio.inputLabel(requested);
            if (audio.recordingInput()) {
                description += ". Actual input: " + DeepgramAudio.inputLabel(current);
                if (requested != null && (audio.routeRequestRejected()
                        || current != null && requested.getId() != current.getId())) {
                    description += ". Requested microphone is not in use";
                }
            }
            String label = current == null ? "Mic" : current.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    ? "Phone mic" : "Ext. mic";
            if (!label.contentEquals(micPicker.getText())) micPicker.setText(label);
            if (!description.contentEquals(micPicker.getContentDescription() == null ? "" : micPicker.getContentDescription()))
                micPicker.setContentDescription(description);
            main.postDelayed(this, 400);
        }
    };
    private LinearLayout controls;
    private FrameLayout choices;
    private ScrollView transcript;
    private LinearLayout list;
    private String selectedId;
    private int surface, ink, keyFill, accent, accentInk;
    private boolean vertical;
    private boolean compact;
    private android.widget.PopupWindow compactWindow;
    private DeepgramBubble bubble;
    private String liveText = "";
    private FrameLayout.LayoutParams expandedPosition;
    private final ArrayList<View> hiddenViews = new ArrayList<>();
    private final Runnable completionTimeout = this::timeout;
    private void timeout() {
        if (audio == null) return;
        returnToIdle();
        Toast.makeText(ime, "Transcription timed out", Toast.LENGTH_SHORT).show();
    }
    private InputConnection stockConnection;
    private boolean followLatest = true;

    private void stockStarted() {
        stockConnection = ime.getCurrentInputConnection();
        main.removeCallbacks(checkStock);
        main.postDelayed(checkStock, 2500);
    }

    // Clear the pending stop when stock dictation ended by itself or via another control.
    private final Runnable checkStock = this::checkStockRecording;
    private void checkStockRecording() {
        if (stockConnection == null) return;
        if (!ime.isInputViewShown() || ime.getCurrentInputConnection() != stockConnection) {
            stockConnection = null;
            return;
        }
        try {
            android.media.AudioManager manager = ime.getSystemService(android.media.AudioManager.class);
            if (manager != null && manager.getActiveRecordingConfigurations().isEmpty()) {
                stockConnection = null;
                return;
            }
        } catch (RuntimeException ignored) {
            // Some devices restrict recording state. The next tap still belongs to Rambler.
        }
        main.postDelayed(checkStock, 750);
    }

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
                if ((existing.audio != null || existing.bubble != null) && existing.current()
                        && allowed(existing.editor.inputType) && DeepgramSettings.enabled(ime)
                        && (existing.bubble == null || existing.bubbleEnabled())) return;
                existing.reset();
                existing.scheduleIdle();
                return;
            }
            if (!DeepgramSettings.enabled(ime)) return;
            DeepgramGesture gesture = new DeepgramGesture(ime, window,
                    new Microphone(window.getDecorView()), DeepgramAudio::new);
            window.setCallback((Window.Callback) Proxy.newProxyInstance(
                    DeepgramGesture.class.getClassLoader(), new Class<?>[]{Window.Callback.class}, gesture));
            gesture.scheduleIdle();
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
            if (compactWindow != null || bubble != null) return false;
            if (vertical && choices != null && choices.isShown()) {
                if (choices.getGlobalVisibleRect(bounds) && bounds.contains((int)event.getX(), (int)event.getY())) return false;
                if (!recordingPanel.getGlobalVisibleRect(bounds) || !bounds.contains((int)event.getX(), (int)event.getY())) {
                    toggleChoices(false);
                    consuming = true;
                    return true;
                }
            }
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
            // Gboard reuses the mic slot for Stop. Give the entire stop gesture to stock.
            if (stockConnection != null && stockConnection != ime.getCurrentInputConnection()) stockConnection = null;
            if (stockConnection != null || mic.isSelected() || mic.isActivated()) {
                main.removeCallbacks(checkStock);
                stockConnection = null;
                return false;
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
            if (down != null) reset();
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
                    stockStarted();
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
        else main.postDelayed(monitor, audio == null ? 300 : 100);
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
            stockStarted();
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
        startSession(false);
    }

    private void startSession(boolean floating) {
        audio = recorder.get();
        DeepgramAudio session = audio;
        showRecordingControls(floating);
        if (floating) bubble.setSession(audio);
        audio.onPreview(text -> {
            if (audio == session && current() && !text.trim().isEmpty()) {
                liveText = text;
                if (bubble != null) bubble.preview(text);
                status.setText(text);
                if (choices.getVisibility() != View.VISIBLE) transcript.setVisibility(View.VISIBLE);
                followTranscript();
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
            returnToIdle();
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

    private void followTranscript() {
        if (!followLatest) return;
        ScrollView view = transcript;
        view.post(() -> {
            if (view == transcript && followLatest) view.scrollTo(0, Math.max(0, status.getHeight() - view.getHeight()));
        });
    }

    private void palette() {
        int bg = KeyboardThemeColors.extractKeyboardBackgroundColor(root);
        if (bg == 0) {
            boolean dark = (ime.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            bg = dark ? 0xff202124 : 0xfff1f3f4;
        }
        View mic = microphone.get();
        int tint = mic == null ? 0 : KeyboardThemeColors.extractForegroundColor(mic);
        surface = KeyboardThemeColors.deriveSurfaceColor(bg, tint, 0.04f);
        ink = KeyboardThemeColors.ensureContrastingIcon(surface, tint);
        if (KeyboardThemeColors.contrastRatio(surface, ink) < 4.5) {
            ink = KeyboardThemeColors.ensureContrastingIcon(surface, 0);
        }
        keyFill = KeyboardThemeColors.deriveSurfaceColor(surface, ink, 0.10f);
        accent = mic == null ? 0 : KeyboardThemeColors.extractKeyFillColor(mic, bg);
        if (accent == 0 || KeyboardThemeColors.contrastRatio(accent, surface) < 1.6) accent = ink;
        accentInk = KeyboardThemeColors.ensureContrastingIcon(accent, 0);
        DeepgramTheme.remember(ime, bg, accent);
    }

    private void styleOption(Button button) {
        boolean selected = selectedId.equals(button.getTag());
        int fill = selected ? accent : vertical ? surface : keyFill;
        int text = selected ? accentInk : KeyboardThemeColors.ensureContrastingIcon(fill, 0);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(16));
        button.setSelected(selected);
        button.setTextColor(text);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((text & 0xffffff) | 0x33000000), shape, null));
    }

    private void option(DeepgramProfile item) {
        Button button = new Button(ime);
        button.setTag(item.prefix);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setGravity(Gravity.CENTER_VERTICAL | (vertical ? Gravity.START : Gravity.CENTER_HORIZONTAL));
        button.setPadding(dp(16), dp(7), dp(16), dp(7));
        button.setMinHeight(dp(44));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setStateListAnimator(null);
        String label = item.name + (item.live ? " · Live" : "");
        button.setText(label);
        button.setContentDescription(label + ", " + item.provider);
        button.setOnClickListener(v -> {
            if (selectedId.equals(item.prefix)) toggleChoices(false);
            else select(item);
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(vertical ? -1 : -2, -2);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        list.addView(button, params);
        styleOption(button);
    }

    private void toggleChoices(boolean open) {
        if (vertical && open && choices.getParent() == null) {
            // Position the floating menu under the actual picker, independently of the transcript.
            int[] anchor = new int[2], origin = new int[2];
            picker.getLocationInWindow(anchor);
            root.getLocationInWindow(origin);
            int edge = dp(8);
            int width = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                Button row = (Button) list.getChildAt(i);
                width = Math.max(width, (int) Math.ceil(row.getPaint().measureText(row.getText().toString())));
            }
            width = Math.min(root.getWidth() - edge * 2, width + dp(52));
            int x = anchor[0] - origin[0] + picker.getWidth() / 2 - width / 2;
            FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.LEFT);
            pos.leftMargin = Math.max(edge, Math.min(x, root.getWidth() - edge - width));
            if (compact) {
                // Keep the list in the IME's touchable area when there are no keys below it.
                LinearLayout.LayoutParams menu = new LinearLayout.LayoutParams(width, -2);
                menu.leftMargin = Math.max(0, pos.leftMargin - edge);
                recordingPanel.addView(choices, 0, menu);
            } else {
                pos.topMargin = anchor[1] - origin[1] + picker.getHeight() + dp(10);
                root.addView(choices, pos);
            }
        }
        if (vertical && !open && choices.getParent() instanceof ViewGroup parent) parent.removeView(choices);
        choices.setVisibility(open ? View.VISIBLE : View.GONE);
        transcript.setVisibility(!open && status.length() > 0 ? View.VISIBLE : View.GONE);
        picker.setText(picker.getTag() + (open != compact ? "  ▴" : "  ▾"));
        if (!open) followTranscript();
    }

    private void select(DeepgramProfile item) {
        followLatest = true;
        liveText = "";
        selectedId = item.prefix;
        audio.select(item);
        picker.setTag(item.name);
        picker.setContentDescription("Choose profile. " + item.name + ", " + item.provider);
        boolean showLabel = item.live && item.prefs.getBoolean("showLiveLabel", false);
        status.setText(showLabel ? "Live · " + item.provider : "");
        for (int i = 0; i < list.getChildCount(); i++) styleOption((Button) list.getChildAt(i));
        toggleChoices(false);
    }

    private void hideDuringDictation(View view) {
        if (view != null && view.getVisibility() == View.VISIBLE && view != recordingPanel) {
            if (!hiddenViews.contains(view)) hiddenViews.add(view);
            // Preserve Gboard's measured keyboard and touchable IME region.
            view.setVisibility(View.INVISIBLE);
        }
    }

    private void restoreKeyboard() {
        if (bubbleLayout) {
            bubbleLayout = false;
            root.getViewTreeObserver().removeOnPreDrawListener(beforeDraw);
            root.requestLayout();
        }
        for (View view : hiddenViews) view.setVisibility(View.VISIBLE);
        hiddenViews.clear();
        compact = false;
    }

    private void detachPanel() {
        if (compactWindow != null) {
            compactWindow.dismiss();
            compactWindow = null;
        }
        if (recordingPanel != null && recordingPanel.getParent() instanceof ViewGroup parent)
            parent.removeView(recordingPanel);
    }

    private void hideKeyboard() {
        View input = root.findViewById(android.R.id.inputArea);
        if (input instanceof ViewGroup host) {
            for (int i = 0; i < host.getChildCount(); i++) hideDuringDictation(host.getChildAt(i));
        } else {
            hideDuringDictation(root.findViewById(android.R.id.content));
        }
        hideDuringDictation(root.findViewById(android.R.id.candidatesArea));
    }

    private void arrangeRecording(boolean hideKeys) {
        detachPanel();
        restoreKeyboard();
        compact = hideKeys;
        // Reorder existing controls without touching the audio session or its transcript.
        recordingPanel.removeView(controls);
        recordingPanel.addView(controls, compact ? recordingPanel.getChildCount() : 0);
        if (compact) {
            hideKeyboard();
            // Gboard can exclude the entire hidden keyboard from its touchable region.
            // An IME subwindow gets its own touch target without moving editor focus.
            FrameLayout holder = new FrameLayout(root.getContext());
            holder.addView(recordingPanel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
            compactWindow = DeepgramBubble.window(root, holder, root.getWidth(), -2);
            int offset = root.getPaddingBottom();
            android.view.WindowInsets insets = root.getRootWindowInsets();
            if (insets != null) {
                int navigation = android.os.Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                        : insets.getSystemWindowInsetBottom();
                offset = Math.max(offset, navigation);
            }
            try {
                compactWindow.showAtLocation(root, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, offset);
            } catch (android.view.WindowManager.BadTokenException denied) {
                arrangeRecording(false);
                return;
            }
        } else {
            root.addView(recordingPanel, expandedPosition);
        }
        wave.setContentDescription((compact ? "Listening. Double tap to show keys" : "Listening. Double tap to hide keys")
                + (bubbleEnabled() ? ". Long press for bubble" : ""));
        toggleChoices(false);
    }

    private boolean bubbleEnabled() {
        return ime.getSharedPreferences(DeepgramProfile.PREFS, 0).getBoolean("recordingBubble", false);
    }

    private void setKeysHidden(boolean hide) {
        toggleChoices(false);
        ime.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("hideRecordingKeys", hide).apply();
        arrangeRecording(hide);
    }

    // The bubble and caption are independent touchable IME subwindows. Leave the
    // editor its full height and let touches outside those windows reach the app.
    public static boolean onBubbleInsets(InputMethodService ime, InputMethodService.Insets insets) {
        if (ime.getWindow() == null || ime.getWindow().getWindow() == null) return false;
        Window.Callback callback = ime.getWindow().getWindow().getCallback();
        return callback != null && Proxy.isProxyClass(callback.getClass())
                && Proxy.getInvocationHandler(callback) instanceof DeepgramGesture gesture
                && gesture.applyBubbleInsets(insets);
    }

    boolean applyBubbleInsets(InputMethodService.Insets insets) {
        if (!bubbleLayout) return false;
        insets.contentTopInsets = root.getHeight();
        insets.visibleTopInsets = root.getHeight();
        insets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        insets.touchableRegion.setEmpty();
        return true;
    }

    private boolean bubbleLayout;
    private final android.view.ViewTreeObserver.OnPreDrawListener beforeDraw = () -> {
        if (bubbleLayout) hideKeyboard();
        return true;
    };

    private void enterBubbleLayout() {
        if (!bubbleLayout) {
            bubbleLayout = true;
            root.getViewTreeObserver().addOnPreDrawListener(beforeDraw);
            root.requestLayout();
        }
        hideKeyboard();
    }

    private final Runnable idleStart = this::showIdle;
    private int idleRetries;

    private void scheduleIdle() {
        if (!bubbleEnabled() || !ime.getSharedPreferences(DeepgramProfile.PREFS, 0)
                .getBoolean("bubbleActive", false)) return;
        EditorInfo info = ime.getCurrentInputEditorInfo();
        if (!DeepgramSettings.enabled(ime) || (info != null && !allowed(info.inputType))) return;
        // Suppress the keyboard before Android's first layout. Only creation of
        // the popup needs to wait for a valid editor and window token.
        if (info != null) enterBubbleLayout();
        idleRetries = 10;
        main.post(idleStart);
    }

    private void returnToIdle() {
        if (bubble == null || !current() || !bubbleEnabled() || !DeepgramSettings.enabled(ime)) {
            reset();
            return;
        }
        clearSession();
        bubble.setSession(null);
        main.postDelayed(monitor, 200);
    }

    // onStartInputView runs before the keyboard is attached on some devices.
    // Restoring the layout must never start a microphone session.
    private void showIdle() {
        if (audio != null || bubble != null || down != null) return;
        EditorInfo info = ime.getCurrentInputEditorInfo();
        if (!bubbleEnabled() || !DeepgramSettings.enabled(ime) || (info != null && !allowed(info.inputType))) {
            restoreKeyboard();
            return;
        }
        if (info == null || ime.getCurrentInputConnection() == null || !ime.isInputViewShown()
                || !root.isShown() || root.getWindowVisibility() != View.VISIBLE || root.getWindowToken() == null) {
            if (--idleRetries > 0) main.postDelayed(idleStart, 50);
            else restoreKeyboard();
            return;
        }
        editor = info;
        connection = ime.getCurrentInputConnection();
        palette();
        openBubble();
        if (bubble != null) main.postDelayed(monitor, 200);
    }

    private boolean showBubble(View pressed) {
        if (audio == null || bubble != null || !bubbleEnabled() || wave.getVisibility() != View.VISIBLE) return false;
        toggleChoices(false);
        detachPanel();
        openBubble();
        return true;
    }

    private void openBubble() {
        enterBubbleLayout();
        bubble = new DeepgramBubble(root, audio, surface, ink, accent, accentInk,
                this::tapBubble, this::exitBubble, this::cancelSession);
        try {
            bubble.show();
            bubble.preview(liveText);
            ime.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("bubbleActive", true).apply();
        } catch (android.view.WindowManager.BadTokenException denied) {
            exitBubble();
        }
    }

    private void tapBubble() {
        if (!current() || !allowed(editor.inputType) || !DeepgramSettings.enabled(ime)) {
            reset();
            return;
        }
        if (audio != null) {
            finishRecording();
            return;
        }
        main.removeCallbacks(monitor);
        View mic = microphone.get();
        if (mic == null || !mic.getGlobalVisibleRect(bounds)) {
            bounds.top = Math.max(0, root.getHeight() - dp(280));
        }
        startSession(true);
    }

    private void cancelSession() {
        if (audio != null) audio.cancelByUser();
        returnToIdle();
    }

    private void exitBubble() {
        if (bubble == null) return;
        ime.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("bubbleActive", false)
                .putBoolean("hideRecordingKeys", false).apply();
        if (audio == null) {
            reset();
            return;
        }
        bubble.close();
        bubble = null;
        arrangeRecording(false);
    }

    private void installGestures(View view) {
        view.setOnLongClickListener(this::showBubble);
        view.setOnClickListener(v -> {
            if (audio != null && bubble == null && wave.getVisibility() == View.VISIBLE) setKeysHidden(!compact);
        });
        android.view.GestureDetector detector = new android.view.GestureDetector(root.getContext(),
                new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public void onLongPress(MotionEvent e) {
                if (view.isShown() && (view == wave || view == controls)) view.performLongClick();
            }
            @Override public boolean onDoubleTapEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP) view.performClick();
                return true;
            }
        });
        view.setOnTouchListener((v, e) -> {
            detector.onTouchEvent(e);
            return true;
        });
    }

    private void showMicrophoneChoices(View anchor) {
        DeepgramAudio session = audio;
        if (session == null || !anchor.isAttachedToWindow()) return;
        toggleChoices(false);
        dismissMicrophoneChoices();
        AudioDeviceInfo[] inputs = DeepgramAudio.availableInputs(ime);
        PopupMenu menu = new PopupMenu(ime, anchor);
        micMenu = menu;
        AudioDeviceInfo current = session.routedInput();
        if (session.recordingInput()) {
            menu.getMenu().add("In use: " + DeepgramAudio.inputLabel(current)).setEnabled(false);
        }
        AudioDeviceInfo preferred = session.preferredInput();
        menu.getMenu().add(1, 1, 0, "Automatic (Android default)").setChecked(preferred == null);
        for (int i = 0; i < inputs.length; i++) {
            AudioDeviceInfo input = inputs[i];
            String name = DeepgramAudio.inputLabel(input);
            int count = 0, number = 0;
            for (AudioDeviceInfo other : inputs) {
                if (!name.equals(DeepgramAudio.inputLabel(other))) continue;
                count++;
                if (other == input) number = count;
            }
            if (count > 1) name += " · " + number;
            menu.getMenu().add(1, i + 2, i + 1, name)
                    .setChecked(preferred != null && preferred.getId() == input.getId());
        }
        if (preferred != null && java.util.Arrays.stream(inputs).noneMatch(d -> d.getId() == preferred.getId()))
            menu.getMenu().add("Unavailable: " + DeepgramAudio.inputLabel(preferred)).setEnabled(false);
        menu.getMenu().setGroupCheckable(1, true, true);
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (audio != session || id < 1 || id > inputs.length + 1) return false;
            session.selectInput(id == 1 ? null : inputs[id - 2]);
            main.removeCallbacks(refreshMic);
            refreshMic.run();
            return true;
        });
        menu.setOnDismissListener(ignored -> { if (micMenu == menu) micMenu = null; });
        try { menu.show(); }
        catch (android.view.WindowManager.BadTokenException gone) { micMenu = null; }
    }

    private void dismissMicrophoneChoices() {
        PopupMenu menu = micMenu;
        micMenu = null;
        if (menu != null) menu.dismiss();
    }

    private void showRecordingControls(boolean floating) {
        palette();
        DeepgramProfile active = DeepgramProfile.active(ime);
        boolean showPicker = active.prefs.getBoolean("showProfilePicker", true);
        vertical = showPicker && active.prefs.getBoolean("verticalProfiles", false);
        recordingPanel = new LinearLayout(ime);
        recordingPanel.setOrientation(LinearLayout.VERTICAL);
        recordingPanel.setClickable(true);
        recordingPanel.setPadding(dp(8), dp(5), dp(8), dp(5));
        GradientDrawable background = new GradientDrawable();
        background.setColor(surface);
        background.setCornerRadius(dp(22));
        recordingPanel.setBackground(background);
        recordingPanel.setElevation(dp(12));
        controls = new LinearLayout(ime);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        recordingPanel.addView(controls);
        cancelButton = icon("Cancel", "×", ink, keyFill);
        cancelButton.setOnClickListener(view -> cancelSession());
        wave = new DeepgramWave(ime, audio, KeyboardThemeColors.blendColors(surface, ink, 0.72f));
        LinearLayout.LayoutParams bars = new LinearLayout.LayoutParams(0, dp(38), 1);
        bars.leftMargin = dp(10);
        if (!showPicker) bars.rightMargin = dp(10);
        controls.addView(wave, bars);
        micPicker = new Button(ime);
        micPicker.setAllCaps(false);
        micPicker.setText("Mic");
        micPicker.setTextSize(12);
        micPicker.setTextColor(ink);
        micPicker.setBackgroundColor(Color.TRANSPARENT);
        micPicker.setMinWidth(0);
        micPicker.setMinimumWidth(0);
        micPicker.setPadding(dp(5), 0, dp(5), 0);
        controls.addView(micPicker, new LinearLayout.LayoutParams(-2, dp(48)));
        micPicker.setOnClickListener(this::showMicrophoneChoices);
        main.removeCallbacks(refreshMic);
        refreshMic.run();
        installGestures(wave);
        installGestures(controls);
        picker = new Button(ime);
        picker.setBackgroundColor(Color.TRANSPARENT);
        picker.setAllCaps(false);
        picker.setTextColor(ink);
        picker.setSingleLine(true);
        picker.setMaxWidth(dp(142));
        picker.setEllipsize(TextUtils.TruncateAt.END);
        picker.setPadding(dp(8), 0, dp(8), 0);
        controls.addView(picker);
        if (!showPicker) picker.setVisibility(View.GONE);
        doneButton = icon("Done", "✓", accentInk, accent);
        doneButton.setOnClickListener(view -> finishRecording());

        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        position.topMargin = Math.max(0, Math.min(bounds.top, root.getHeight() - dp(104)));
        expandedPosition = position;
        int space = Math.max(dp(44), root.getHeight() - position.topMargin - dp(68));
        choices = vertical ? limitedScroll(Math.min(space, dp(212))) : new HorizontalScrollView(ime);
        list = new LinearLayout(ime);
        list.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        choices.addView(list, new FrameLayout.LayoutParams(vertical ? -1 : -2, -2));
        if (vertical) {
            GradientDrawable menu = new GradientDrawable();
            menu.setColor(surface);
            menu.setCornerRadius(dp(20));
            choices.setBackground(menu);
            choices.setClipToOutline(true);
            choices.setPadding(dp(5), dp(5), dp(5), dp(5));
            choices.setElevation(dp(18));
            choices.setClickable(true);
        } else recordingPanel.addView(choices);
        followLatest = true;
        transcript = new ScrollView(ime) {
            @Override protected void onMeasure(int width, int height) {
                if (compact) {
                    int limit = MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED
                            ? space : Math.min(space, MeasureSpec.getSize(height));
                    height = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
                }
                super.onMeasure(width, height);
            }

            @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
                super.onScrollChanged(x, y, oldX, oldY);
                if (!canScrollVertically(1)) followLatest = true;
                else if (y < oldY) followLatest = false;
            }
        };
        transcript.setVerticalScrollBarEnabled(true);
        transcript.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        status = new TextView(ime);
        status.setTextColor(ink);
        status.setTextSize(16);
        status.setPadding(dp(10), dp(5), dp(10), dp(9));
        status.setGravity(Gravity.START);
        status.setHorizontallyScrolling(false);
        status.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (status == v && b - t != ob - ot) followTranscript();
        });
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        transcript.addView(status, new FrameLayout.LayoutParams(-1, -2));
        recordingPanel.addView(transcript);
        select(active);
        for (DeepgramProfile item : DeepgramProfile.list(active.prefs)) {
            if (showPicker && item.hasKey()) option(item);
        }
        if (showPicker) picker.setOnClickListener(v -> toggleChoices(choices.getVisibility() != View.VISIBLE));
        if (!floating) arrangeRecording(active.prefs.getBoolean("hideRecordingKeys", false));
    }

    private ScrollView limitedScroll(int maxHeight) {
        return new ScrollView(ime) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            }
        };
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
        if (doneButton.getVisibility() != View.VISIBLE) return;
        if (bubble != null) bubble.finishing();
        doneButton.setVisibility(View.GONE);
        dismissMicrophoneChoices();
        main.removeCallbacks(refreshMic);
        if (micPicker != null) micPicker.setVisibility(View.GONE);
        toggleChoices(false);
        picker.setVisibility(View.GONE);
        wave.setVisibility(View.GONE);
        transcript.setVisibility(View.GONE);
        TextView progress = new TextView(ime);
        progress.setText("Transcribing…");
        progress.setTextColor(ink);
        progress.setGravity(Gravity.CENTER);
        controls.addView(progress, new LinearLayout.LayoutParams(0, -2, 1));
        audio.finishRecording();
        main.postDelayed(completionTimeout, 30000);
    }

    private void reset() {
        clearSession();
        if (bubble != null) bubble.close();
        bubble = null;
        restoreKeyboard();
        connection = null;
        editor = null;
    }

    private void clearSession() {
        dismissMicrophoneChoices();
        main.removeCallbacks(refreshMic);
        micPicker = null;
        main.removeCallbacks(idleStart);
        main.removeCallbacks(hold);
        main.removeCallbacks(monitor);
        main.removeCallbacks(completionTimeout);
        if (choices != null && choices.getParent() == root) root.removeView(choices);
        if (down != null) down.recycle();
        if (audio != null) audio.cancel();
        liveText = "";
        detachPanel();
        expandedPosition = null;
        down = null;
        audio = null;
        wave = null;
        picker = null;
        choices = null;
        list = null;
        transcript = null;
        controls = null;
        recordingPanel = null;
        status = null;
        doneButton = null;
        cancelButton = null;
    }
}
