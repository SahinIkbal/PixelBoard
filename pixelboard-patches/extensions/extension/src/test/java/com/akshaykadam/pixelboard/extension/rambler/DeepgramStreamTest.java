package com.akshaykadam.pixelboard.extension.rambler;

import java.util.ArrayList;
import java.util.Arrays;
import okio.Buffer;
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

    private byte[] result(String text, boolean done) throws Exception {
        byte[] alternative = DeepgramGrpc.encode(out -> out.writeString(1, text));
        return DeepgramGrpc.encode(out -> {
            out.writeByteArray(1, alternative);
            out.writeBool(2, done);
        });
    }

    @Test public void googleReadsFinalAndPendingResultsFromSameFrame() throws Exception {
        Buffer source = new Buffer();
        byte[] first = result("বাংলা", true);
        byte[] second = result("কথা", false);
        DeepgramGrpc.frame(source, DeepgramGrpc.encode(out -> {
            out.writeByteArray(2, first);
            out.writeByteArray(2, second);
        }));
        ArrayList<String> items = new ArrayList<>();
        DeepgramGrpc.read(source, (text, done) -> items.add(text.trim() + done));
        assertEquals(Arrays.asList("বাংলাtrue", "কথাfalse"), items);
        assertTrue(new Buffer().write(DeepgramGrpc.config("bn-IN")).readUtf8().contains("bn-IN"));
    }

    @Test(expected = java.io.IOException.class)
    public void rejectsGoogleServiceErrors() throws Exception {
        Buffer source = new Buffer();
        DeepgramGrpc.frame(source, DeepgramGrpc.encode(out -> out.writeByteArray(1, new byte[0])));
        DeepgramGrpc.read(source, (text, done) -> fail());
    }
}
