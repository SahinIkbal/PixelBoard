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
        DeepgramTheme theme = new DeepgramTheme(this);
        boolean dark = com.akshaykadam.pixelboard.extension.keyboard.KeyboardThemeColors.isDark(theme.bg);
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedState);
        getWindow().setStatusBarColor(theme.bg);
        getWindow().setNavigationBarColor(theme.bg);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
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
