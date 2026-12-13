package com.akshaykadam.pixelboard.extension.rambler;

import android.app.Activity;
import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.os.Looper;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeepgramGestureTest {
    public static class Host extends Activity {
        final ArrayList<Integer> events = new ArrayList<>();
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            events.add(event.getActionMasked());
            return true;
        }
    }

    private static class Recorder extends DeepgramAudio {
        boolean started, sent, cancelled;
        Listener listener;
        @Override void start(Context context, Listener callback) {
            started = true;
            listener = callback;
        }
        @Override void finishRecording() { sent = true; }
        @Override void cancel() { cancelled = true; }
    }

    private final Recorder recorder = new Recorder();
    private final EditorInfo editor = new EditorInfo();
    private Host host;
    private DeepgramGesture gesture;
    private InputConnection connection;
    private String inserted;

    @Before public void setup() {
        host = Robolectric.buildActivity(Host.class).setup().get();
        View mic = host.getWindow().getDecorView();
        // Robolectric attaches the decor but leaves its window marked GONE.
        Object attachInfo = ReflectionHelpers.getField(mic, "mAttachInfo");
        ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
        editor.inputType = InputType.TYPE_CLASS_TEXT;
        connection = new BaseInputConnection(mic, true) {
            @Override public boolean commitText(CharSequence text, int cursor) {
                inserted = text.toString();
                return true;
            }
        };
        InputMethodService ime = new InputMethodService() {
            { attachBaseContext(host); }
            @Override public boolean isInputViewShown() { return true; }
            @Override public EditorInfo getCurrentInputEditorInfo() { return editor; }
            @Override public InputConnection getCurrentInputConnection() { return connection; }
        };
        ime.getSharedPreferences("pixelboard.deepgram", Context.MODE_PRIVATE)
                .edit().putBoolean("enabled", true).apply();
        assertTrue(mic.isShown());
        assertEquals(View.VISIBLE, mic.getWindowVisibility());
        assertSame(connection, ime.getCurrentInputConnection());
        assertSame(editor, ime.getCurrentInputEditorInfo());
        gesture = new DeepgramGesture(ime, host.getWindow(), () -> mic, () -> recorder);
    }

    private void touch(int action) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, 20, 40, 0);
        assertTrue(gesture.touch(event));
        event.recycle();
    }

    private void hold() {
        touch(MotionEvent.ACTION_DOWN);
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout() + 1,
                TimeUnit.MILLISECONDS);
        assertTrue(recorder.started);
    }

    private void pressButton(String label) {
        ViewGroup decor = (ViewGroup) host.getWindow().getDecorView();
        ViewGroup panel = (ViewGroup) ((ViewGroup) decor.getChildAt(decor.getChildCount() - 1)).getChildAt(0);
        for (int i = 0; i < panel.getChildCount(); i++) {
            if (panel.getChildAt(i) instanceof Button button && label.contentEquals(button.getText())) {
                assertTrue(button.performClick());
                return;
            }
        }
        fail("Missing " + label + " button");
    }

    @Test public void quickTapForwardsExactlyOneGesture() {
        touch(MotionEvent.ACTION_DOWN);
        touch(MotionEvent.ACTION_UP);
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
        assertEquals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), host.events);
        assertFalse(recorder.started);
    }

    @Test public void longPressStartsAndOnlyDoneSends() {
        hold();
        touch(MotionEvent.ACTION_UP);
        assertFalse(recorder.sent);
        pressButton("Done");
        assertTrue(recorder.sent);
        recorder.listener.complete("Test transcript", null);
        assertEquals("Test transcript", inserted);
        assertTrue(host.events.isEmpty());
    }

    @Test public void cancelDiscardsRecording() {
        hold();
        touch(MotionEvent.ACTION_UP);
        pressButton("Cancel");
        assertTrue(recorder.cancelled);
        assertFalse(recorder.sent);
        assertTrue(host.events.isEmpty());
    }

    @Test public void changedEditorRejectsLateResult() {
        hold();
        touch(MotionEvent.ACTION_UP);
        pressButton("Done");
        connection = null;
        recorder.listener.complete("Private", null);
        assertNull(inserted);
    }

    private void swap() {
        host.getSharedPreferences("pixelboard.deepgram", Context.MODE_PRIVATE)
                .edit().putBoolean("swapped", true).apply();
    }

    @Test public void reversedTapStartsProfile() {
        swap();
        touch(MotionEvent.ACTION_DOWN);
        touch(MotionEvent.ACTION_UP);
        assertTrue(recorder.started);
        assertTrue(host.events.isEmpty());
        pressButton("Done");
        assertTrue(recorder.sent);
    }

    @Test public void reversedHoldSendsOneStockTap() {
        swap();
        touch(MotionEvent.ACTION_DOWN);
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
        touch(MotionEvent.ACTION_UP);
        assertFalse(recorder.started);
        assertEquals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), host.events);
    }

    @Test public void reversedHoldThenTapStopsRamblerWithoutStartingProfile() {
        reversedHoldSendsOneStockTap();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(1001, 1001, action, 20, 40, 0);
            assertFalse(gesture.touch(event));
            event.recycle();
        }
        assertFalse(recorder.started);
        touch(MotionEvent.ACTION_DOWN);
        touch(MotionEvent.ACTION_UP);
        assertTrue(recorder.started);
        pressButton("Cancel");
    }

    @Test public void verticalPickerKeepsControlsAndReturnsToRecording() {
        host.getSharedPreferences("pixelboard.deepgram", 0).edit()
                .putString("key", "saved").putBoolean("verticalProfiles", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        android.widget.Button picker = ReflectionHelpers.getField(gesture, "picker");
        picker.performClick();
        View choices = ReflectionHelpers.getField(gesture, "choices");
        android.widget.LinearLayout list = ReflectionHelpers.getField(gesture, "list");
        assertTrue(choices instanceof android.widget.ScrollView);
        assertSame(host.getWindow().getDecorView(), choices.getParent());
        assertTrue(choices.getLayoutParams().width > 0);
        assertTrue(choices.getLayoutParams().width < host.getWindow().getDecorView().getWidth());
        assertEquals(android.widget.LinearLayout.VERTICAL, list.getOrientation());
        assertEquals(View.VISIBLE, choices.getVisibility());
        assertTrue(list.getChildAt(0).isSelected());
        list.getChildAt(0).performClick();
        assertEquals(View.GONE, choices.getVisibility());
        assertFalse(recorder.sent);
        pressButton("Cancel");
    }

    @Test public void liveLabelIsHiddenUntilSpeechByDefault() {
        host.getSharedPreferences("pixelboard.deepgram", 0).edit().putBoolean("live", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        android.widget.TextView status = ReflectionHelpers.getField(gesture, "status");
        android.widget.ScrollView transcript = ReflectionHelpers.getField(gesture, "transcript");
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        assertEquals("", status.getText().toString());
        assertEquals(View.GONE, transcript.getVisibility());
        preview.accept("  ");
        assertEquals(View.GONE, transcript.getVisibility());
        preview.accept("Hello");
        assertEquals(View.VISIBLE, transcript.getVisibility());
        assertEquals("Hello", status.getText().toString());
        pressButton("Cancel");
    }

    @Test public void optionalProviderLabelIsReplacedWhenSpeechArrives() {
        host.getSharedPreferences("pixelboard.deepgram", 0).edit()
                .putBoolean("live", true).putBoolean("showLiveLabel", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        android.widget.TextView status = ReflectionHelpers.getField(gesture, "status");
        assertEquals("Live · Deepgram", status.getText().toString());
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        preview.accept("বাংলা");
        assertEquals("বাংলা", status.getText().toString());
        pressButton("Cancel");
    }

    @Test public void failedWindowRetainsSpeechWithoutRetryText() throws Exception {
        DeepgramProfile profile = DeepgramProfile.active(host);
        DeepgramAudio audio = new DeepgramAudio();
        audio.select(profile);
        ArrayList<String> output = new ArrayList<>();
        audio.onPreview(output::add);
        DeepgramStream stream = new DeepgramStream(profile, output::add);
        stream.update("first words", false);
        ReflectionHelpers.callInstanceMethod(stream, "fail");
        assertEquals(Arrays.asList("first words"), output);
        ReflectionHelpers.setField(audio, "stream", stream);
        ReflectionHelpers.setField(audio, "partial", "first words");
        ReflectionHelpers.callInstanceMethod(audio, "rotateStream",
                ReflectionHelpers.ClassParameter.from(byte[].class, new byte[]{0, 1}));
        for (int i=0; i<100 && output.size()<2; i++) {
            Thread.sleep(5);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals(Arrays.asList("first words", "first words"), output);
        ReflectionHelpers.setField(audio, "partial", "more words");
        ReflectionHelpers.callInstanceMethod(audio, "display");
        assertEquals("first words more words", output.get(2));
        audio.cancel();
    }

    @Test public void liveTextWrapsPastFourLinesAndSurvivesPauses() {
        host.getSharedPreferences("pixelboard.deepgram", 0).edit().putBoolean("live", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        String text = "বাংলা\nsecond\nthird\nfourth\nfifth\n" + "long dictation\n".repeat(40);
        preview.accept(text);
        android.widget.TextView status = ReflectionHelpers.getField(gesture, "status");
        android.widget.ScrollView transcript = ReflectionHelpers.getField(gesture, "transcript");
        int width = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY);
        transcript.measure(width, View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.AT_MOST));
        transcript.layout(0, 0, 360, transcript.getMeasuredHeight());
        assertEquals(text, status.getText().toString());
        assertNull(status.getEllipsize());
        assertTrue(status.getLineCount() > 4);
        assertTrue(transcript.getMeasuredHeight() >= status.getLineHeight() * 4);
        transcript.scrollTo(0, status.getHeight());
        assertTrue("Content " + status.getHeight() + " viewport " + transcript.getHeight(), transcript.getScrollY() > 0);
        transcript.scrollTo(0, 0);
        assertFalse((boolean) ReflectionHelpers.getField(gesture, "followLatest"));
        transcript.scrollTo(0, status.getHeight());
        assertTrue((boolean) ReflectionHelpers.getField(gesture, "followLatest"));
        shadowOf(Looper.getMainLooper()).idleFor(65, TimeUnit.SECONDS);
        assertFalse(recorder.cancelled);
        assertFalse(recorder.sent);
        pressButton("Done");
        assertTrue(recorder.sent);
    }

    @Test public void longLiveWindowsPreferQuietBreaksAndJoinInOrder() {
        int second = 32000;
        assertFalse(DeepgramAudio.rotate(20 * second, 10 * second));
        assertFalse(DeepgramAudio.rotate(38 * second, 0));
        assertTrue(DeepgramAudio.rotate(38 * second, second));
        assertTrue(DeepgramAudio.rotate(55 * second, 0));
        StringBuilder text = new StringBuilder();
        DeepgramAudio.append(text, "before");
        DeepgramAudio.append(text, "  ");
        DeepgramAudio.append(text, " after ");
        assertEquals("before after", text.toString());
    }

    @Test public void hiddenPickerUsesDefaultAndLeavesSpaceForWaveform() {
        host.getSharedPreferences("pixelboard.deepgram", 0).edit().putBoolean("showProfilePicker", false)
                .putBoolean("verticalProfiles", true).putString("key", "saved").apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        Button picker = ReflectionHelpers.getField(gesture, "picker");
        assertEquals(View.GONE, picker.getVisibility());
        assertFalse(picker.performClick());
        android.widget.LinearLayout list = ReflectionHelpers.getField(gesture, "list");
        assertEquals(0, list.getChildCount());
        View wave = ReflectionHelpers.getField(gesture, "wave");
        assertEquals(1f, ((android.widget.LinearLayout.LayoutParams) wave.getLayoutParams()).weight, 0f);
        pressButton("Cancel");
    }

    @Test public void stalledServiceCanBeCancelledAndTimesOut() {
        hold();
        touch(MotionEvent.ACTION_UP);
        pressButton("Done");
        Button cancel = ReflectionHelpers.getField(gesture, "cancelButton");
        assertEquals(View.VISIBLE, cancel.getVisibility());
        shadowOf(Looper.getMainLooper()).idleFor(31, TimeUnit.SECONDS);
        assertTrue(recorder.cancelled);
        assertNull(ReflectionHelpers.getField(gesture, "recordingPanel"));
        recorder.listener.complete("late", null);
        assertNull(inserted);
    }

    private android.widget.FrameLayout inputFrame() {
        android.widget.FrameLayout input = new android.widget.FrameLayout(host);
        input.setId(android.R.id.inputArea);
        input.addView(new View(host), new ViewGroup.LayoutParams(-1, 550));
        host.setContentView(input);
        return input;
    }

    @Test public void waveformTogglesKeysWithoutRestartingOrLosingText() {
        android.widget.FrameLayout input = inputFrame();
        View keys = input.getChildAt(0);
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("live", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        preview.accept("first line\nsecond line");
        View waveform = ReflectionHelpers.getField(gesture, "wave");
        doubleTap(waveform);
        assertEquals(View.INVISIBLE, keys.getVisibility());
        assertTrue(host.getSharedPreferences(DeepgramProfile.PREFS, 0).getBoolean("hideRecordingKeys", false));
        ViewGroup panel = ReflectionHelpers.getField(gesture, "recordingPanel");
        View controls = ReflectionHelpers.getField(gesture, "controls");
        View transcript = ReflectionHelpers.getField(gesture, "transcript");
        assertNotSame(host.getWindow().getDecorView(), panel.getRootView());
        assertTrue(panel.indexOfChild(transcript) < panel.indexOfChild(controls));
        preview.accept("first line\nsecond line\nthird line");
        android.widget.TextView status = ReflectionHelpers.getField(gesture, "status");
        assertEquals("first line\nsecond line\nthird line", status.getText().toString());
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS);
        doubleTap(waveform);
        assertEquals(View.VISIBLE, keys.getVisibility());
        assertTrue(panel.indexOfChild(transcript) > panel.indexOfChild(controls));
        assertFalse(host.getSharedPreferences(DeepgramProfile.PREFS, 0).getBoolean("hideRecordingKeys", true));
        assertSame(recorder, ReflectionHelpers.getField(gesture, "audio"));
        assertFalse(recorder.cancelled);
        assertFalse(recorder.sent);
        pressButton("Cancel");
    }

    private void doubleTap(View wave) {
        long start = android.os.SystemClock.uptimeMillis();
        for (int i = 0; i < 2; i++) {
            long down = start + i * 120;
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent e = MotionEvent.obtain(down, down + 30 * action, action, 10, 10, 0);
                assertTrue(wave.dispatchTouchEvent(e));
                e.recycle();
            }
        }
    }

    @Test public void bubbleOptInDragAndRestorePreserveLiveRecording() {
        android.widget.FrameLayout input = inputFrame();
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("live", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        View wave = ReflectionHelpers.getField(gesture, "wave");
        wave.performLongClick();
        assertNull(ReflectionHelpers.getField(gesture, "bubble"));
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("recordingBubble", true).apply();
        doubleTap(wave);
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        assertTrue(wave.performLongClick());
        DeepgramBubble bubble = ReflectionHelpers.getField(gesture, "bubble");
        assertNotNull(bubble);
        android.widget.PopupWindow caption = ReflectionHelpers.getField(bubble, "caption");
        assertFalse(caption.isShowing());
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        preview.accept("live caption");
        assertTrue(caption.isShowing());
        View orb = ReflectionHelpers.getField(bubble, "orb");
        android.graphics.Rect area = ReflectionHelpers.getField(bubble, "area");
        int originalX = ReflectionHelpers.getField(bubble, "x");
        bubbleTouch(orb, MotionEvent.ACTION_DOWN, 10, 10);
        bubbleTouch(orb, MotionEvent.ACTION_MOVE, -2000, -2000);
        bubbleTouch(orb, MotionEvent.ACTION_UP, -2000, -2000);
        assertEquals(originalX, (int) ReflectionHelpers.getField(bubble, "x"));
        bubbleTouch(orb, MotionEvent.ACTION_DOWN, 10, 10);
        waitForHold();
        bubbleTouch(orb, MotionEvent.ACTION_MOVE, -2000, -2000);
        bubbleTouch(orb, MotionEvent.ACTION_UP, -2000, -2000);
        assertEquals(area.left, (int) ReflectionHelpers.getField(bubble, "x"));
        assertEquals(area.top, (int) ReflectionHelpers.getField(bubble, "y"));
        assertTrue(caption.isShowing());
        doubleTap(orb);
        waitForTap();
        assertFalse(caption.isShowing());
        assertNull(ReflectionHelpers.getField(gesture, "bubble"));
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
        assertFalse(host.getSharedPreferences(DeepgramProfile.PREFS, 0).getBoolean("hideRecordingKeys", true));
        android.widget.TextView status = ReflectionHelpers.getField(gesture, "status");
        assertEquals("live caption", status.getText().toString());
        assertFalse(recorder.cancelled);
        assertFalse(recorder.sent);
        pressButton("Cancel");
    }

    private void bubbleTouch(View orb, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(0, 1, action, x, y, 0);
        assertTrue(orb.dispatchTouchEvent(e));
        e.recycle();
    }

    private void waitForHold() {
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout() + 1, TimeUnit.MILLISECONDS);
    }

    private void waitForTap() {
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getDoubleTapTimeout() + 1, TimeUnit.MILLISECONDS);
    }

    private void enableBubble() {
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit()
                .putBoolean("recordingBubble", true).putBoolean("bubbleActive", true).apply();
        ReflectionHelpers.callInstanceMethod(gesture, "scheduleIdle");
        shadowOf(Looper.getMainLooper()).idle();
    }

    private View currentOrb() {
        DeepgramBubble b = ReflectionHelpers.getField(gesture, "bubble");
        assertNotNull(b);
        return ReflectionHelpers.getField(b, "orb");
    }

    private void tapOrb() {
        View orb = currentOrb();
        bubbleTouch(orb, MotionEvent.ACTION_DOWN, 10, 10);
        bubbleTouch(orb, MotionEvent.ACTION_UP, 10, 10);
        waitForTap();
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void rememberedBubbleSuppressesFirstKeyboardLayoutBeforePopupExists() {
        android.widget.FrameLayout input = inputFrame();
        View root = host.getWindow().getDecorView();
        root.layout(0, 0, 640, 1200);
        InputMethodService.Insets insets = new InputMethodService.Insets();
        insets.contentTopInsets = 650;
        insets.touchableRegion.set(0, 650, 640, 1200);
        assertFalse(gesture.applyBubbleInsets(insets));
        assertEquals(650, insets.contentTopInsets);
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit()
                .putBoolean("recordingBubble", true).putBoolean("bubbleActive", true).apply();
        ReflectionHelpers.callInstanceMethod(gesture, "scheduleIdle");
        assertNull(ReflectionHelpers.getField(gesture, "bubble"));
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        assertTrue(gesture.applyBubbleInsets(insets));
        assertEquals(root.getHeight(), insets.contentTopInsets);
        assertEquals(root.getHeight(), insets.visibleTopInsets);
        assertEquals(InputMethodService.Insets.TOUCHABLE_INSETS_REGION, insets.touchableInsets);
        assertTrue(insets.touchableRegion.isEmpty());
        shadowOf(Looper.getMainLooper()).idle();
        doubleTap(currentOrb());
        assertFalse(gesture.applyBubbleInsets(insets));
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
    }

    @Test public void rememberedBubbleRequiresTapForAudioAndReturnsIdleAfterDone() {
        android.widget.FrameLayout input = inputFrame();
        enableBubble();
        assertFalse(recorder.started);
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        ViewGroup orb = (ViewGroup) currentOrb();
        View popup = orb.getRootView();
        tapOrb();
        assertTrue(recorder.started);
        assertFalse(recorder.sent);
        assertSame(orb, currentOrb());
        assertEquals(1, orb.getChildCount());
        View waveform = orb.getChildAt(0);
        assertTrue(waveform instanceof DeepgramWave);
        tapOrb();
        assertTrue(recorder.sent);
        assertSame(waveform, orb.getChildAt(0));
        recorder.listener.complete("bubble test", null);
        assertSame(orb, currentOrb());
        assertSame(popup, currentOrb().getRootView());
        assertTrue(gesture.applyBubbleInsets(new InputMethodService.Insets()));
        assertTrue(orb.getChildAt(0) instanceof android.widget.ImageView);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("bubble test", inserted);
        assertNull(ReflectionHelpers.getField(gesture, "audio"));
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        doubleTap(currentOrb());
        waitForTap();
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
        ReflectionHelpers.callInstanceMethod(gesture, "scheduleIdle");
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(ReflectionHelpers.getField(gesture, "bubble"));
    }

    @Test public void dropOnCrossCancelsAndKeepsBubbleIdle() {
        inputFrame();
        enableBubble();
        tapOrb();
        View orb = currentOrb();
        DeepgramBubble bubble = ReflectionHelpers.getField(gesture, "bubble");
        int x = ReflectionHelpers.getField(bubble, "x");
        int y = ReflectionHelpers.getField(bubble, "y");
        bubbleTouch(orb, MotionEvent.ACTION_DOWN, 0, 0);
        waitForHold();
        android.widget.PopupWindow target = ReflectionHelpers.getField(bubble, "target");
        assertTrue(target.isShowing());
        android.graphics.Rect drop = ReflectionHelpers.getField(bubble, "drop");
        bubbleTouch(orb, MotionEvent.ACTION_MOVE, drop.left - x, drop.top - y);
        assertFalse(recorder.cancelled);
        bubbleTouch(orb, MotionEvent.ACTION_UP, drop.left - x, drop.top - y);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(target.isShowing());
        assertTrue(recorder.cancelled);
        assertFalse(recorder.sent);
        assertSame(orb, currentOrb());
        assertNull(ReflectionHelpers.getField(gesture, "audio"));
    }

    @Test public void rememberedBubbleSkipsPasswordFields() {
        android.widget.FrameLayout input = inputFrame();
        editor.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        enableBubble();
        assertNull(ReflectionHelpers.getField(gesture, "bubble"));
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
        assertFalse(recorder.started);
    }

    private int controlsBottom() {
        View decor = host.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1500, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 720, 1500);
        View controls = ReflectionHelpers.getField(gesture, "controls");
        View window = controls.getRootView();
        assertNotSame(decor, window);
        android.view.WindowManager.LayoutParams lp = (android.view.WindowManager.LayoutParams) window.getLayoutParams();
        assertEquals(android.view.Gravity.BOTTOM, lp.gravity & android.view.Gravity.VERTICAL_GRAVITY_MASK);
        assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        assertTrue((lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
        window.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1500, View.MeasureSpec.AT_MOST));
        window.layout(0, 0, 720, window.getMeasuredHeight());
        return window.getHeight() - inWindow(controls).bottom + lp.y;
    }

    private android.graphics.Rect inWindow(View view) {
        android.graphics.Rect bounds = new android.graphics.Rect(0, 0, view.getWidth(), view.getHeight());
        ((ViewGroup) view.getRootView()).offsetDescendantRectToMyCoords(view, bounds);
        return bounds;
    }

    private void tapAtButton(String field) {
        View button = ReflectionHelpers.getField(gesture, field);
        android.graphics.Rect xy = inWindow(button);
        long now = android.os.SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(now, now, action, xy.centerX(), xy.centerY(), 0);
            assertTrue(button.getRootView().dispatchTouchEvent(e));
            e.recycle();
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void bottomBarStaysTouchableAndRememberedAcrossSessions() {
        android.widget.FrameLayout input = inputFrame();
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("live", true).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        View waveform = ReflectionHelpers.getField(gesture, "wave");
        doubleTap(waveform);
        int bottom = controlsBottom();
        assertEquals(550, input.getChildAt(0).getMeasuredHeight());
        java.util.function.Consumer<String> preview = ReflectionHelpers.getField(recorder, "preview");
        preview.accept("one\ntwo\nthree\nfour\nfive\nsix");
        assertEquals(bottom, controlsBottom());
        tapAtButton("cancelButton");
        assertTrue(recorder.cancelled);
        assertFalse(recorder.sent);
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
        hold();
        touch(MotionEvent.ACTION_UP);
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        assertEquals(bottom, controlsBottom());
        tapAtButton("doneButton");
        assertTrue(recorder.sent);
        recorder.listener.complete("saved", null);
        assertEquals("saved", inserted);
    }

    @Test public void compactDefaultRestoresKeyboardAfterDone() {
        android.widget.FrameLayout input = inputFrame();
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("hideRecordingKeys", true)
                .putBoolean("showProfilePicker", false).apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        assertEquals(View.INVISIBLE, input.getChildAt(0).getVisibility());
        Button done = ReflectionHelpers.getField(gesture, "doneButton");
        assertTrue(done.performClick());
        recorder.listener.complete("Done", null);
        assertEquals("Done", inserted);
        assertEquals(1, input.getChildCount());
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
    }

    @Test public void compactPickerOpensAboveBarAndRestoresKeysOnCancel() {
        android.widget.FrameLayout input = inputFrame();
        host.getSharedPreferences(DeepgramProfile.PREFS, 0).edit().putBoolean("hideRecordingKeys", true)
                .putBoolean("verticalProfiles", true).putString("key", "saved").apply();
        hold();
        touch(MotionEvent.ACTION_UP);
        Button picker = ReflectionHelpers.getField(gesture, "picker");
        assertTrue(picker.performClick());
        ViewGroup panel = ReflectionHelpers.getField(gesture, "recordingPanel");
        View choices = ReflectionHelpers.getField(gesture, "choices");
        assertEquals(0, panel.indexOfChild(choices));
        assertEquals(View.VISIBLE, choices.getVisibility());
        Button cancel = ReflectionHelpers.getField(gesture, "cancelButton");
        assertTrue(cancel.performClick());
        assertEquals(View.VISIBLE, input.getChildAt(0).getVisibility());
        assertEquals(1, input.getChildCount());
    }
}
