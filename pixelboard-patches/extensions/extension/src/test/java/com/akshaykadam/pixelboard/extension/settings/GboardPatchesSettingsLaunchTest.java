package com.akshaykadam.pixelboard.extension.settings;

import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "en")
public class GboardPatchesSettingsLaunchTest {
    @Test
    @Config(qualifiers = "en-notnight")
    public void displaysSettingsSectionsInLightMode() throws Exception {
        checkSettingsContent();
    }

    @Test
    @Config(qualifiers = "en-night")
    public void displaysSettingsSectionsInDarkMode() throws Exception {
        checkSettingsContent();
    }

    private void checkSettingsContent() throws Exception {
        try (ActivityController<GboardPatchesSettingsActivity> controller =
                     Robolectric.buildActivity(GboardPatchesSettingsActivity.class).setup()) {
            GboardPatchesSettingsActivity activity = controller.get();
            ExecutorService executor = ReflectionHelpers.getField(activity, "screenBuildExecutor");
            // Wait behind the initial screen build and then apply its result on the UI thread.
            executor.submit(() -> {}).get(10, TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            LinearLayout panel = ReflectionHelpers.getField(activity, "panelContainer");
            TextView toolbar = ReflectionHelpers.getField(activity, "toolbarTitleView");
            assertNotNull(panel);
            assertNotNull(toolbar);
            assertFalse(toolbar.getText().toString().isEmpty());
            assertEquals(View.VISIBLE, panel.getVisibility());
            assertTrue(panel.getChildCount() >= 3);
        }
    }
}
