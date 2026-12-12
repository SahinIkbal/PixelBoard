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
}
