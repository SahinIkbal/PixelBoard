package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.text.InputType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeepgramTest {
    @Test public void disabledByDefaultAndOnlySupportedModelsAllowed() {
        Context context = RuntimeEnvironment.getApplication();
        assertFalse(DeepgramSettings.enabled(context));
        assertEquals("nova-3", DeepgramSettings.model(context));
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("pixelboard.deepgram", Context.MODE_PRIVATE);
        prefs.edit().putString("model", "nova-2").apply();
        assertEquals("nova-2", DeepgramSettings.model(context));
        prefs.edit().putString("model", "unknown").apply();
        assertEquals("nova-3", DeepgramSettings.model(context));
    }

    @Test public void skipsPasswordFields() {
        assertTrue(DeepgramGesture.allowed(InputType.TYPE_CLASS_TEXT));
        assertFalse(DeepgramGesture.allowed(InputType.TYPE_NULL));
        assertFalse(DeepgramGesture.allowed(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
        assertFalse(DeepgramGesture.allowed(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD));
        assertFalse(DeepgramGesture.allowed(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD));
    }

    @Test public void formatsMonoPcmForDeepgram() {
        ByteBuffer wav = ByteBuffer.wrap(DeepgramAudio.wav(new byte[]{1,2})).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(46, wav.capacity());
        assertEquals(38, wav.getInt(4));
        assertEquals(1, wav.getShort(22));
        assertEquals(16000, wav.getInt(24));
        assertEquals(16, wav.getShort(34));
        assertEquals(2, wav.getInt(40));
        assertEquals(513, wav.getShort(44));
    }

    @Test public void readsFirstTranscript() throws Exception {
        assertEquals("Hello!", DeepgramAudio.transcript(
                "{\"results\":{\"channels\":[{\"alternatives\":[{\"transcript\":\" Hello! \"}]}]}}"));
    }
    @Test public void usesSelectedLanguageAndDefaultsExistingInstallsToMultilingual() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals("multi", DeepgramSettings.language(context, "nova-3"));
        context.getSharedPreferences("pixelboard.deepgram", Context.MODE_PRIVATE)
                .edit().putString("language", "te").apply();
        assertEquals("te", DeepgramSettings.language(context, "nova-3"));
        assertEquals("multi", DeepgramSettings.language(context, "nova-2"));
        assertTrue(DeepgramAudio.listenUrl("nova-3", "en-IN").getQuery().endsWith("language=en-IN"));
        assertTrue(DeepgramAudio.listenUrl("nova-3", "hi").getQuery().endsWith("language=hi"));
        assertTrue(DeepgramAudio.listenUrl("nova-3", "bn").getQuery().endsWith("language=bn"));
        assertTrue(DeepgramLanguages.options("nova-3").stream()
                .anyMatch(option -> option.code.equals("bn") && option.toString().equals("Bengali (বাংলা)")));
        assertFalse(DeepgramLanguages.options("nova-2").stream()
                .anyMatch(option -> option.code.equals("bn")));
        assertTrue(DeepgramAudio.listenUrl("nova-2", "bad value").getQuery().endsWith("language=multi"));
    }

    @Test public void defaultProfileRetainsLegacyKeyAndSeparatesLanguages() {
        Context context = RuntimeEnvironment.getApplication();
        android.content.SharedPreferences prefs = context.getSharedPreferences("pixelboard.deepgram", 0);
        prefs.edit().putString("key", "encrypted").putString("language", "bn")
                .putStringSet("profiles", java.util.Collections.singleton("one."))
                .putString("one.provider", DeepgramProfile.GOOGLE).putString("one.name", "Work")
                .putBoolean("one.live", true).putString("one.language", "bn-IN").apply();
        assertEquals(2, DeepgramProfile.list(prefs).size());
        assertTrue(DeepgramProfile.active(context).hasKey());
        assertEquals("bn", DeepgramProfile.active(context).language);
        prefs.edit().putString("active", "one.").apply();
        DeepgramProfile profile = DeepgramProfile.active(context);
        assertTrue(profile.google());
        assertTrue(profile.live);
        assertFalse(profile.hasKey());
        assertEquals("Work", profile.name);
        assertEquals("bn-IN", profile.language);
    }

    @Test public void googleRequestAndResponse() throws Exception {
        org.json.JSONObject body = DeepgramGoogle.payload("bn-BD", new byte[]{1,2});
        assertEquals("bn-BD", body.getJSONObject("config").getString("languageCode"));
        assertEquals("AQI=", body.getJSONObject("audio").getString("content"));
        assertEquals("Hello world", DeepgramGoogle.text(
                "{'results':[{'alternatives':[{'transcript':'Hello'}]},{'alternatives':[{'transcript':' world'}]}]}"));
        assertEquals("", DeepgramGoogle.text("{}"));
    }

    @Test public void opensProfileSettings() {
        DeepgramSettingsActivity activity = org.robolectric.Robolectric
                .buildActivity(DeepgramSettingsActivity.class).setup().get();
        assertFalse(activity.isFinishing());
        android.view.ViewGroup content = activity.findViewById(android.R.id.content);
        assertTrue(content.getChildCount() > 0);
    }
}
