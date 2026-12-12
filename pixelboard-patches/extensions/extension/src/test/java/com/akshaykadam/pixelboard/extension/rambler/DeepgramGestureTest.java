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
}
