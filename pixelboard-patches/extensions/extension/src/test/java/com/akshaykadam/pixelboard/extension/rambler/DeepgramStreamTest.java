package com.akshaykadam.pixelboard.extension.rambler;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DeepgramStreamTest {
    @Test public void deepgramReplacesInterimAndIgnoresCancelledResults() throws Exception {
        RuntimeEnvironment.getApplication().getSharedPreferences("pixelboard.deepgram", 0)
                .edit().putString("language", "bn").putBoolean("live", true).apply();
        DeepgramProfile profile = DeepgramProfile.active(RuntimeEnvironment.getApplication());
        assertTrue(profile.live);
        assertTrue(DeepgramStream.url(profile).contains("interim_results=true"));
        assertTrue(DeepgramStream.url(profile).endsWith("model=nova-3&language=bn"));
        ArrayList<String> output = new ArrayList<>();
        DeepgramStream stream = new DeepgramStream(profile, output::add);
        stream.message("{'type':'Results','channel':{'alternatives':[{'transcript':'He'}]}}");
        stream.message("{'type':'Results','is_final':true,'channel':{'alternatives':[{'transcript':'Hello'}]}}");
        stream.update("world", false);
        stream.update("world!", true);
        stream.cancel();
        stream.update("late", true);
        assertEquals(Arrays.asList("He", "Hello", "Hello world", "Hello world!"), output);
        assertNull(stream.finish());
    }

    @Test public void silentWindowsCloseWithoutWaitingOrRetrying() throws Exception {
        DeepgramProfile profile = DeepgramProfile.active(RuntimeEnvironment.getApplication());
        DeepgramStream stream = new DeepgramStream(profile, text -> fail());
        assertEquals("", stream.finishWindow(new byte[32000]));
    }

    @Test public void isolatedClickDoesNotCountAsSpeech() {
        byte[] samples = new byte[3200];
        samples[1] = 90;
        assertFalse(DeepgramAudio.hasVoiceEnergy(samples));
        Arrays.fill(samples, (byte) 5);
        assertTrue(DeepgramAudio.hasVoiceEnergy(samples));
    }
}
