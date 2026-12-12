package com.akshaykadam.pixelboard.extension.rambler;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.Spinner;
import java.util.ArrayList;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeepgramGeminiTest {
    private DeepgramProfile profile(String model) {
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences(DeepgramProfile.PREFS, 0);
        prefs.edit().putString("provider", DeepgramGemini.PROVIDER).putString("model", model)
                .putString("language", "bn-IN").putBoolean("smart", true)
                .putString("vocabulary", " NovaBoard, , বাংলা\nKolkata").apply();
        return new DeepgramProfile(prefs, "");
    }

    @Test public void modesFollowModelAndRetryStaysInFamily() {
        for (String model : DeepgramGemini.MODELS) {
            DeepgramProfile p = profile(model);
            assertEquals(model, p.model);
            assertEquals(model.contains("live"), p.live);
            assertEquals(model.replace("-live", ""), DeepgramGemini.normal(model));
            assertFalse(p.google());
        }
        assertEquals("gemini-transcribe-1", profile("unexpected").model);
    }

    @Test public void normalUsesWaveAndSmartVocabulary() throws Exception {
        JSONObject request = DeepgramGemini.payload(profile("gemini-transcribe-1"), new byte[]{1,2});
        JSONObject config = request.getJSONObject("generationConfig").getJSONObject("audioTranscriptionConfig");
        assertEquals("SMART", config.getString("mode"));
        assertEquals("bn-IN", config.getJSONArray("languageCodes").getString(0));
        assertEquals(3, config.getJSONArray("customVocabulary").length());
        JSONObject audio = request.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
                .getJSONObject(0).getJSONObject("inlineData");
        assertEquals("audio/wav", audio.getString("mimeType"));
        assertTrue(audio.getString("data").startsWith("UklGR"));
    }

    @Test public void autoOmitsHintsAndReadsTranscriptSegments() throws Exception {
        DeepgramProfile p = profile("gemini-transcribe-1");
        p.prefs.edit().putString("language", "auto").apply();
        assertFalse(DeepgramGemini.config(new DeepgramProfile(p.prefs, "")).has("languageCodes"));
        assertEquals("আমি ভালো", DeepgramGemini.transcript(
                "{'candidates':[{'content':{'parts':[{'audioTranscription':{'text':'আমি'}},{'text':'ভালো'}]}}]}"));
    }

    @Test public void liveUsesPcmAndReplacesSmartResults() throws Exception {
        DeepgramProfile p = profile("gemini-transcribe-live-1");
        JSONObject setup = DeepgramGemini.setup(p).getJSONObject("setup");
        assertEquals("models/gemini-transcribe-live-1", setup.getString("model"));
        assertTrue(setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getBoolean("disabled"));
        assertEquals("audio/pcm;rate=16000", new JSONObject(DeepgramGemini.audio(new byte[]{1,2}))
                .getJSONObject("realtimeInput").getJSONObject("audio").getString("mimeType"));
        ArrayList<String> texts = new ArrayList<>();
        DeepgramStream stream = new DeepgramStream(p, texts::add);
        assertFalse(stream.geminiMessage("{'serverContent':{'interimInputTranscription':{'text':'Hi'}}}"));
        assertTrue(stream.geminiMessage("{'serverContent':{'inputTranscription':{'text':'Hi there'}}}"));
        assertTrue(stream.geminiMessage("{'serverContent':{'inputTranscription':{'text':'Hello'}}}"));
        assertEquals(Arrays.asList("Hi", "Hi there", "Hello"), texts);
    }

    private void walk(View v, ArrayList<View> views) {
        views.add(v);
        if (v instanceof ViewGroup group) for (int i=0; i<group.getChildCount(); i++) walk(group.getChildAt(i), views);
    }

    @Test public void editingGeminiProfilePersistsLiveModelAndBengali() {
        DeepgramProfile p = profile("gemini-transcribe-1");
        p.prefs.edit().putString("key", "saved").apply();
        DeepgramSettingsActivity activity = Robolectric.buildActivity(DeepgramSettingsActivity.class).setup().get();
        ArrayList<View> views = new ArrayList<>();
        walk(activity.getWindow().getDecorView(), views);
        for (View v : views) if (v instanceof Button b && "Edit".contentEquals(b.getText())) b.performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        views.clear();
        walk(dialog.getWindow().getDecorView(), views);
        for (View v : views) if (v instanceof Spinner s) {
            if (s.getCount() == 4) s.setSelection(1);
            if (s.getCount() > 4) s.setSelection(DeepgramGemini.LANGUAGES.indexOf("bn-BD"));
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        DeepgramProfile saved = DeepgramProfile.active(activity);
        assertEquals("gemini-transcribe-live-1", saved.model);
        assertEquals("bn-BD", saved.language);
        assertTrue(saved.live);
        assertTrue(saved.hasKey());
    }
}
