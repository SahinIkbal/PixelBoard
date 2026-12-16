package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

class DeepgramAudio {
    private static final int RATE = 16000;
    private static final int LIMIT = RATE * 2 * 60;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CountDownLatch decision = new CountDownLatch(1);
    private volatile boolean finished;
    private final ArrayList<Segment> segments = new ArrayList<>();
    private final StringBuilder prefix = new StringBuilder();
    private volatile int generation;
    private String partial = "";

    // Finish each window independently so the microphone never has to wait for a server.
    private static final class Segment {
        final DeepgramProfile target;
        volatile DeepgramStream live;
        final CompletableFuture<String> result = new CompletableFuture<>();
        byte[] retry;
        String lastPreview = ""; // Accessed on the main thread only.

        Segment(DeepgramProfile target, DeepgramStream live, byte[] bytes) {
            this.target = target;
            this.live = live;
            retry = bytes;
        }
    }
    private volatile boolean cancelled;
    private volatile boolean cancelledByUser;
    private DeepgramHistory history;

    void cancelByUser() {
        cancelledByUser = true;
        cancel();
    }

    private volatile DeepgramProfile profile;
    private volatile DeepgramStream stream;
    private java.util.function.Consumer<String> preview;
    private volatile float level;

    // The route preference belongs to this AudioRecord only. A successful request
    // is not proof that Android actually routed capture to the requested device.
    private volatile AudioDeviceInfo preferredInput;
    private volatile AudioDeviceInfo routedInput;
    private volatile boolean recordingInput;
    private volatile boolean routeRequestRejected;

    void selectInput(AudioDeviceInfo device) { preferredInput = device; }
    AudioDeviceInfo preferredInput() { return preferredInput; }
    AudioDeviceInfo routedInput() { return routedInput; }
    boolean recordingInput() { return recordingInput; }
    boolean routeRequestRejected() { return routeRequestRejected; }

    static AudioDeviceInfo[] availableInputs(Context context) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        return manager == null ? new AudioDeviceInfo[0] : manager.getDevices(AudioManager.GET_DEVICES_INPUTS);
    }

    static String inputLabel(AudioDeviceInfo device) {
        if (device == null) return "Not reported by Android";
        return switch (device.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET ->
                    device.getProductName() + " (Bluetooth)";
            case AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                    device.getProductName() + " (USB)";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET -> device.getProductName() + " (wired)";
            default -> device.getProductName().toString();
        };
    }

    private void requestInput(AudioRecord mic, AudioDeviceInfo input) {
        try {
            routeRequestRejected = !mic.setPreferredDevice(input);
            if (routeRequestRejected) mic.setPreferredDevice(null);
        } catch (RuntimeException ignored) {
            routeRequestRejected = true;
            try { mic.setPreferredDevice(null); } catch (RuntimeException ignoredAgain) { }
        }
    }

    float level() { return level; }
    void select(DeepgramProfile profile) { this.profile = profile; }
    void onPreview(java.util.function.Consumer<String> preview) { this.preview = preview; }

    interface Listener {
        void complete(String text, String error);
    }

    void finishRecording() {
        finished = true;
        decision.countDown();
    }

    void cancel() {
        cancelled = true;
        decision.countDown();
        synchronized (segments) {
            for (Segment part : segments) {
                DeepgramStream pending = part.live;
                if (pending != null) pending.cancel();
            }
        }
        DeepgramStream live = stream;
        if (live != null) live.cancel();
    }

    void start(Context context, Listener listener) {
        if (profile == null) profile = DeepgramProfile.active(context);
        new Thread(() -> {
            try {
                history = DeepgramHistory.begin(context);
                byte[] pcm = record(context);
                if (cancelled) return;
                if (!finished) {
                    postPreview(profile, "60 seconds recorded · Tap ✓ to transcribe or × to discard");
                    decision.await();
                    if (cancelled) return;
                }
                closeHistory();
                if (pcm.length < RATE / 4 && segments.isEmpty()) {
                    result(listener, null, "Recording was too short");
                    return;
                }
                DeepgramProfile selected = profile;
                DeepgramStream live = stream;
                String last = null;
                if (live != null && live.profile == selected) last = live.finishWindow(pcm);
                StringBuilder full = new StringBuilder();
                for (Segment part : segments) {
                    if (cancelled) return;
                    String text = part.result.get();
                    if (text == null) text = recognize(context, part.target, part.retry);
                    append(full, text);
                }
                if (cancelled) return;
                if (last == null && pcm.length >= RATE / 4) last = recognize(context, selected, pcm);
                append(full, last);
                result(listener, full.toString(), full.length() == 0 ? "No speech detected" : null);
            } catch (DictationError e) {
                result(listener, null, e.getMessage());
            } catch (DeepgramGemini.ServiceError e) {
                result(listener, null, e.getMessage());
            } catch (Exception e) {
                result(listener, null, finished ? "Transcription failed. Check your connection."
                        : "Microphone unavailable. Check Gboard microphone permission.");
            } finally {
                closeHistory();
                if (stream != null) stream.cancel();
            }
        }, "PixelBoard-Deepgram").start();
    }

    private void closeHistory() {
        if (history != null) history.finish(finished, cancelledByUser);
        history = null;
    }

    private static final class DictationError extends Exception {
        DictationError(String message) { super(message); }
    }

    private String recognize(Context context, DeepgramProfile target, byte[] bytes) throws Exception {
        if (!DeepgramSettings.enabled(context)) throw new DictationError("Dictation profiles are disabled");
        return recognizeSaved(target, bytes);
    }

    String recognizeSaved(DeepgramProfile target, byte[] bytes) throws Exception {
        String key;
        try { key = DeepgramSettings.token(target); }
        catch (Exception e) { throw new DictationError("Re-enter the key in Dictation profiles"); }
        if (cancelled) return "";
        if (target.gemini()) return DeepgramGemini.recognize(target, key, bytes);
        return transcribe(key, target.model, target.language, bytes);
    }

    static void append(StringBuilder text, String part) {
        if (part == null || part.trim().isEmpty()) return;
        if (text.length() > 0) text.append(' ');
        text.append(part.trim());
    }

    // Two 20 ms frames above a conservative noise floor. A provider transcript always wins.
    static boolean hasVoiceEnergy(byte[] pcm) {
        int voiced = 0;
        for (int start = 0; start + 640 <= pcm.length; start += 640) {
            long energy = 0;
            for (int i = start; i < start + 640; i += 2) {
                int sample = (pcm[i + 1] << 8) | (pcm[i] & 255);
                energy += sample * sample;
            }
            if (energy > 320L * 75 * 75 && ++voiced >= 2) return true;
        }
        return false;
    }

    static boolean rotate(int bytes, int quietBytes) {
        return bytes >= RATE * 2 * 55 || (bytes >= RATE * 2 * 35 && quietBytes >= RATE);
    }

    private void rotateStream(byte[] bytes) {
        if (history != null) history.append(bytes);
        DeepgramStream previous = stream;
        Segment segment = new Segment(previous.profile, previous, bytes);
        synchronized (segments) {
            if (cancelled) return;
            segments.add(segment);
        }
        stream = null;
        generation++;
        main.post(() -> {
            segment.lastPreview = partial;
            append(prefix, segment.lastPreview);
            partial = "";
        });
        new Thread(() -> {
            String text = null;
            try {
                if (!cancelled) text = previous.finishWindow(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                previous.cancel();
                segment.live = null;
            }
            if (text != null) segment.retry = null;
            segment.result.complete(text);
            main.post(() -> {
                if (cancelled || finished) return;
                prefix.setLength(0);
                synchronized (segments) {
                    for (Segment part : segments) {
                        // Keep the last hypothesis visible for pending and failed windows.
                        String value = part.result.getNow(null);
                        append(prefix, value == null ? part.lastPreview : value);
                    }
                }
                display();
            });
        }, "NovaBoard-Finalize").start();
    }

    private void display() {
        StringBuilder text = new StringBuilder(prefix);
        append(text, partial);
        if (preview != null && text.length() > 0) preview.accept(text.toString());
    }

    private void result(Listener listener, String text, String error) {
        main.post(() -> {
            if (!cancelled) listener.complete(text, error);
        });
    }

    private void postPreview(DeepgramProfile target, String text) {
        postPreview(target, text, generation);
    }

    private void postPreview(DeepgramProfile target, String text, int id) {
        main.post(() -> {
            if (!cancelled && !finished && profile == target && generation == id) {
                partial = text;
                display();
            }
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
            AudioDeviceInfo appliedInput = preferredInput;
            if (appliedInput != null) requestInput(mic, appliedInput);
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException();
            }
            recordingInput = true;
            long nextReadback = 0;
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[1600];
            int quiet = 0;
            boolean retried = false;
            DeepgramProfile previous = null;
            while (!finished && !cancelled && data.size() < LIMIT) {
                AudioDeviceInfo requested = preferredInput;
                if (requested != appliedInput) {
                    appliedInput = requested;
                    requestInput(mic, requested);
                    nextReadback = 0;
                }
                int count = mic.read(buffer, 0, buffer.length);
                if (count <= 0) throw new IllegalStateException();
                long now = android.os.SystemClock.elapsedRealtime();
                if (now >= nextReadback) {
                    routedInput = mic.getRoutedDevice();
                    nextReadback = now + 300;
                }
                data.write(buffer, 0, count);
                int peak = 0;
                for (int i = 1; i < count; i += 2) {
                    peak = Math.max(peak, Math.abs((buffer[i] << 8) | (buffer[i - 1] & 255)));
                }
                level = Math.min(1f, (float) Math.sqrt(peak / 16000f));
                boolean resumed = quiet >= RATE * 2 && peak >= 400;
                quiet = peak < 400 ? quiet + count : 0;
                DeepgramProfile target = profile;
                if (cancelled) break;
                // Reopen a dropped Live socket on speech after silence. Replay only this window.
                if (previous != target) retried = false;
                if (!retried && resumed && stream != null && stream.disconnected()) {
                    retried = true;
                    previous = null;
                }
                if (previous != target) {
                    previous = target;
                    if (stream != null) stream.cancel();
                    stream = null;
                    if (target.live && DeepgramSettings.enabled(context)) {
                        int id = ++generation;
                        stream = new DeepgramStream(target, text -> postPreview(target, text, id));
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
                if (stream != null && !finished && rotate(data.size(), quiet)) {
                    rotateStream(data.toByteArray());
                    previous = null;
                    data.reset();
                    quiet = 0;
                }
            }
            byte[] tail = data.toByteArray();
            if (history != null) history.append(tail);
            return tail;
        } finally {
            recordingInput = false;
            routedInput = null;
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

    private String transcribe(String token, String model, String language, byte[] pcm)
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
            if (cancelled) return "";
            try (OutputStream out = request.getOutputStream()) {
                if (!cancelled) out.write(wav(pcm));
            }
            int status = request.getResponseCode();
            if (status != 200) {
                throw new DictationError(status == 401 || status == 403 ? "Check your Deepgram API key"
                        : "Deepgram returned HTTP " + status);
            }
            try (InputStream in = request.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) data.write(buffer, 0, n);
                return transcript(data.toString("UTF-8"));
            }
        } finally {
            request.disconnect();
        }
    }
}
