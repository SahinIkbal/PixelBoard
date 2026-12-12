package com.akshaykadam.pixelboard.extension.rambler;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

public final class DeepgramSettingsActivity extends Activity {
    private static final int REQUEST_MIC = 1;
    private Runnable onDenied;
    private boolean requesting;

    @Override
    protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        DeepgramSettings.show(this, this::requestMic, () -> {
            if (!requesting) finish();
        });
    }

    private void requestMic(Runnable denied) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) return;
        onDenied = denied;
        requesting = true;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQUEST_MIC) return;
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            if (onDenied != null) onDenied.run();
            Toast.makeText(this, "Allow microphone access to enable dictation profiles", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
