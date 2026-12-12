package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

class DeepgramAudio {
    private static final int RATE = 16000;
    private static final int LIMIT = RATE * 2 * 60;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean finished;
    private volatile boolean cancelled;

    private volatile DeepgramProfile profile;
    private volatile DeepgramStream stream;
    private java.util.function.Consumer<String> preview;
    private volatile float level;

    float level() { return level; }
    void select(DeepgramProfile profile) { this.profile = profile; }
    void onPreview(java.util.function.Consumer<String> preview) { this.preview = preview; }

    interface Listener {
        void complete(String text, String error);
    }

    void finishRecording() {
        finished = true;
    }

    void cancel() {
        cancelled = true;
        DeepgramStream live = stream;
        if (live != null) live.cancel();
    }

    void start(Context context, Listener listener) {
        if (profile == null) profile = DeepgramProfile.active(context);
        new Thread(() -> {
            try {
                byte[] pcm = record(context);
                if (cancelled) return;
                if (!finished || pcm.length >= LIMIT) {
                    result(listener, null, "60 second limit reached. Recording discarded.");
                    return;
                }
                if (pcm.length < RATE / 4) {
                    result(listener, null, "Recording was too short");
                    return;
                }
                DeepgramProfile selected = profile;
                DeepgramStream live = stream;
                if (live != null && live.profile == selected && DeepgramSettings.enabled(context)) {
                    String transcript = live.finish();
                    if (cancelled) return;
                    if (transcript != null) {
                        result(listener, transcript, transcript.isEmpty() ? "No speech detected" : null);
                        return;
                    }
                }
                String token;
                try {
                    token = DeepgramSettings.token(selected);
                } catch (Exception e) {
                    result(listener, null, "Re-enter the key in Dictation profiles");
                    return;
                }
                if (!DeepgramSettings.enabled(context)) {
                    result(listener, null, "Dictation profiles are disabled");
                } else if (!cancelled) {
                    if (selected.gemini() || selected.google()) {
                        String text = selected.gemini() ? DeepgramGemini.recognize(selected, token, pcm)
                                : DeepgramGoogle.recognize(token, selected.language, pcm);
                        result(listener, text, text.isEmpty() ? "No speech detected" : null);
                    } else {
                        transcribe(token, selected.model, selected.language, pcm, listener);
                    }
                }
            } catch (DeepgramGoogle.ServiceError | DeepgramGemini.ServiceError e) {
                result(listener, null, e.getMessage());
            } catch (Exception e) {
                result(listener, null, finished ? "Transcription failed. Check your connection."
                        : "Microphone unavailable. Check Gboard microphone permission.");
            } finally {
                if (stream != null) stream.cancel();
            }
        }, "PixelBoard-Deepgram").start();
    }

    private void result(Listener listener, String text, String error) {
        main.post(() -> {
            if (!cancelled) listener.complete(text, error);
        });
    }

    private void postPreview(DeepgramProfile target, String text) {
        main.post(() -> {
            if (!cancelled && !finished && profile == target && preview != null) preview.accept(text);
        });
    }

    private byte[] record(Context context) throws Exception {
        int channel = AudioFormat.CHANNEL_IN_MONO;
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioRecord.getMinBufferSize(RATE, channel, encoding);
        if (min <= 0) throw new IllegalStateException();
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, channel, encoding,
                Math.max(min, 8192));
        try {
            if (cancelled || finished) return new byte[0];
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException();
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[1600];
            DeepgramProfile previous = null;
            while (!finished && !cancelled && data.size() < LIMIT) {
                int count = mic.read(buffer, 0, buffer.length);
                if (count <= 0) throw new IllegalStateException();
                data.write(buffer, 0, count);
                int peak = 0;
                for (int i = 1; i < count; i += 2) {
                    peak = Math.max(peak, Math.abs((buffer[i] << 8) | (buffer[i - 1] & 255)));
                }
                level = Math.min(1f, (float) Math.sqrt(peak / 16000f));
                DeepgramProfile target = profile;
                if (cancelled) break;
                if (previous != target) {
                    previous = target;
                    if (stream != null) stream.cancel();
                    stream = null;
                    if (target.live && DeepgramSettings.enabled(context)) {
                        stream = new DeepgramStream(target, text -> postPreview(target, text));
                        if (cancelled) break;
                        stream.start();
                        // When switching mid-recording include earlier speech in the new transcript.
                        byte[] history = data.toByteArray();
                        for (int i = 0; i < history.length && !cancelled; i += 3200) {
                            stream.send(java.util.Arrays.copyOfRange(history, i, Math.min(i + 3200, history.length)));
                        }
                    }
                } else if (stream != null) {
                    stream.send(java.util.Arrays.copyOf(buffer, count));
                }
            }
            return data.toByteArray();
        } finally {
            mic.release();
        }
    }

    static byte[] wav(byte[] pcm) {
        return ByteBuffer.allocate(pcm.length + 44).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x46464952).putInt(pcm.length + 36).putInt(0x45564157) // RIFF, WAVE
                .putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .putInt(0x61746164).putInt(pcm.length).put(pcm).array();
    }

    static String transcript(String body) throws Exception {
        return new JSONObject(body).getJSONObject("results").getJSONArray("channels")
                .getJSONObject(0).getJSONArray("alternatives").getJSONObject(0)
                .getString("transcript").trim();
    }

    static URL listenUrl(String model, String language) throws Exception {
        return new URL("https://api.deepgram.com/v1/listen?smart_format=true&model=" + model
                + "&language=" + DeepgramLanguages.supportedOrMultilingual(model, language));
    }

    private void transcribe(String token, String model, String language, byte[] pcm, Listener listener)
            throws Exception {
        HttpsURLConnection request = (HttpsURLConnection) listenUrl(model, language).openConnection();
        try {
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(10000);
            request.setReadTimeout(30000);
            request.setRequestMethod("POST");
            request.setDoOutput(true);
            request.setRequestProperty("Authorization", "Token " + token);
            request.setRequestProperty("Content-Type", "audio/wav");
            request.setFixedLengthStreamingMode(pcm.length + 44);
            if (cancelled) return;
            try (OutputStream out = request.getOutputStream()) {
                if (!cancelled) out.write(wav(pcm));
            }
            int status = request.getResponseCode();
            if (status != 200) {
                result(listener, null, status == 401 || status == 403 ? "Check your Deepgram API key"
                        : "Deepgram returned HTTP " + status);
                return;
            }
            try (InputStream in = request.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) data.write(buffer, 0, n);
                String text = transcript(data.toString("UTF-8"));
                result(listener, text, text.isEmpty() ? "No speech detected" : null);
            }
        } finally {
            request.disconnect();
        }
    }
}
