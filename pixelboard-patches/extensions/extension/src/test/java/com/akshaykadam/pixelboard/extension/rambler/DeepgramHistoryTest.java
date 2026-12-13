package com.akshaykadam.pixelboard.extension.rambler;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import java.io.*;
import java.security.GeneralSecurityException;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeepgramHistoryTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void cancelledRequiresBothOptInsAndExplicitCancel() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        SharedPreferences prefs = host.getSharedPreferences(DeepgramProfile.PREFS, 0);
        prefs.edit().clear().apply();
        assertNull(DeepgramHistory.begin(host));
        assertFalse(DeepgramHistory.keep(prefs, true, false));
        prefs.edit().putInt(DeepgramHistory.LIMIT, 3).apply();
        assertTrue(DeepgramHistory.keep(prefs, true, false));
        assertFalse(DeepgramHistory.keep(prefs, false, true));
        prefs.edit().putBoolean(DeepgramHistory.CANCELLED, true).apply();
        assertTrue(DeepgramHistory.keep(prefs, false, true));
        assertFalse(DeepgramHistory.keep(prefs, false, false));
        DeepgramHistory.setLimit(host, prefs, 0);
        assertFalse(DeepgramHistory.keep(prefs, false, true));
    }

    @Test public void limitCountsBothKindsInTimeOrder() throws Exception {
        File oldest = folder.newFile("100.done.nbrec");
        File newest = folder.newFile("300.done.nbrec");
        File cancelled = folder.newFile("200.cancel.nbrec");
        File partial = folder.newFile("400.partial");
        assertTrue(DeepgramHistory.trim(folder.getRoot(), 2));
        assertFalse(oldest.exists());
        assertArrayEquals(new File[]{newest, cancelled}, DeepgramHistory.files(folder.getRoot()));
        assertTrue(DeepgramHistory.trim(folder.getRoot(), 0));
        assertEquals(0, DeepgramHistory.files(folder.getRoot()).length);
        assertTrue(partial.exists());
    }

    @Test public void encryptedWindowsAuthenticateRecordingAndPosition() throws Exception {
        SecretKeySpec key = new SecretKeySpec(new byte[16], "AES");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        byte[] first = new byte[1920000], second = {2, 3, 4, 5};
        DeepgramHistory.write(out, key, "id", 0, first);
        DeepgramHistory.write(out, key, "id", 1, second);
        byte[] data = bytes.toByteArray();
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        assertArrayEquals(first, DeepgramHistory.read(in, key, "id", 0));
        assertArrayEquals(second, DeepgramHistory.read(in, key, "id", 1));
        for (String id : new String[]{"id", "other"}) {
            try {
                DeepgramHistory.read(new DataInputStream(new ByteArrayInputStream(data)), key, id,
                        id.equals("id") ? 1 : 0);
                fail("Reordered or substituted audio was accepted");
            } catch (GeneralSecurityException expected) {}
        }
    }

    @Test public void applyPersistsIndependentCancelledSwitch() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        SharedPreferences prefs = host.getSharedPreferences(DeepgramProfile.PREFS, 0);
        prefs.edit().clear().apply();
        DeepgramRecordings.show(host, prefs, () -> {});
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View root = dialog.getWindow().getDecorView();
        EditText count = find(root, EditText.class, null);
        Switch cancelled = find(root, Switch.class, "Save cancelled recordings");
        assertEquals("0", count.getText().toString());
        assertFalse(cancelled.isChecked());
        count.setText("7");
        cancelled.performClick();
        find(root, Button.class, "Apply settings").performClick();
        assertEquals(7, DeepgramHistory.limit(prefs));
        assertTrue(DeepgramHistory.keep(prefs, false, true));
        dialog.dismiss();
    }

    private static <T extends android.widget.TextView> T find(View view, Class<T> type, String label) {
        if (type.isInstance(view) && (label == null || label.contentEquals(type.cast(view).getText())))
            return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T hit = find(group.getChildAt(i), type, label);
                if (hit != null) return hit;
            }
        }
        return null;
    }
}
