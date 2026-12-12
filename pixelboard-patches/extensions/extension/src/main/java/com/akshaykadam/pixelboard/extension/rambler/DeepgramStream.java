package com.akshaykadam.pixelboard.extension.rambler;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;

/** One live session. Only a completed stream may replace the normal final request. */
final class DeepgramStream {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .readTimeout(75, TimeUnit.SECONDS).build();
    private static final byte[] END = new byte[0];
    final DeepgramProfile profile;
    private final Consumer<String> preview;
    private final LinkedBlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();
    private final CountDownLatch complete = new CountDownLatch(1);
    private final StringBuilder confirmed = new StringBuilder();
    private volatile boolean closed;
    private volatile boolean heardWords;
    private volatile boolean ending;
    private volatile boolean success;
    private volatile WebSocket socket;

    DeepgramStream(DeepgramProfile profile, Consumer<String> preview) {
        this.profile = profile;
        this.preview = preview;
    }

    void start() {
        new Thread(() -> {
            try {
                String key = DeepgramSettings.token(profile);
                if (closed) return;
                if (profile.gemini()) gemini(key);
                else deepgram(key);
            } catch (Exception e) {
                fail();
            }
        }, "NovaBoard-Live").start();
    }

    boolean disconnected() { return closed && !ending; }

    void send(byte[] pcm) {
        if (!closed && !ending) frames.offer(pcm);
    }

    String finishWindow(byte[] pcm) throws InterruptedException {
        if (!heardWords && !DeepgramAudio.hasVoiceEnergy(pcm)) {
            cancel();
            return "";
        }
        return finish();
    }

    String finish() throws InterruptedException {
        ending = true;
        frames.offer(END);
        if (!complete.await(3, TimeUnit.SECONDS)) {
            if (!heardWords && !closed) {
                cancel();
                return "";
            }
            if (!complete.await(7, TimeUnit.SECONDS)) cancel();
        }
        return success ? confirmed.toString().trim() : null;
    }

    void cancel() {
        closed = true;
        frames.clear();
        frames.offer(END);
        if (socket != null) socket.cancel();
        complete.countDown();
    }

    private void fail() {
        // Never send transport status to the transcript. Done can retry the stored audio.
        cancel();
    }

    private void completed() {
        if (!ending) { fail(); return; }
        success = !closed;
        closed = true;
        complete.countDown();
    }

    void update(String text, boolean isFinal) {
        if (closed || text.trim().isEmpty()) return;
        heardWords = true;
        String next = (confirmed.length() == 0 ? "" : " ") + text.trim();
        if (isFinal) {
            confirmed.append(next);
            preview.accept(confirmed.toString());
        } else preview.accept(confirmed.toString() + next);
    }

    static String url(DeepgramProfile profile) {
        return "wss://api.deepgram.com/v1/listen?encoding=linear16&sample_rate=16000&channels=1"
                + "&interim_results=true&smart_format=true&model=" + profile.model
                + "&language=" + profile.language;
    }

    void message(String body) throws Exception {
        JSONObject obj = new JSONObject(body);
        if ("Error".equals(obj.optString("type"))) throw new IOException();
        if (!"Results".equals(obj.optString("type"))) return;
        update(obj.getJSONObject("channel").getJSONArray("alternatives")
                .getJSONObject(0).getString("transcript"), obj.optBoolean("is_final"));
    }

    private void deepgram(String key) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        Request request = new Request.Builder().url(url(profile)).header("Authorization", "Token " + key).build();
        socket = CLIENT.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response response) { ready.countDown(); }
            @Override public void onMessage(WebSocket ws, String body) {
                try { message(body); } catch (Exception error) { fail(); }
            }
            @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
                fail();
                ready.countDown();
            }
            @Override public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(1000, null);
                if (code == 1000 || code == 1005) completed();
                else fail();
            }
        });
        if (closed) { socket.cancel(); return; }
        if (!ready.await(10, TimeUnit.SECONDS)) throw new IOException();
        while (!closed) {
            byte[] bytes = frames.take();
            if (closed) return;
            if (bytes == END) {
                if (!socket.send("{\"type\":\"CloseStream\"}")) fail();
                return;
            }
            if (!socket.send(ByteString.of(bytes))) throw new IOException();
        }
    }

    // Manual activity detection makes the whole recording one turn, even across pauses.
    boolean geminiMessage(String body) throws Exception {
        JSONObject event = new JSONObject(body);
        if (event.has("error")) throw new IOException("Gemini Live error");
        JSONObject content = event.optJSONObject("serverContent");
        if (content == null) return false;
        JSONObject result = content.optJSONObject("inputTranscription");
        if (result != null) {
            if (profile.smart) confirmed.setLength(0);
            update(result.optString("text", ""), true);
            return true;
        }
        JSONObject interim = content.optJSONObject("interimInputTranscription");
        if (interim != null) update(interim.optString("text", ""), false);
        if (ending && content.optBoolean("turnComplete") && !heardWords) return true;
        return false;
    }

    private void gemini(String key) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        String setup = DeepgramGemini.setup(profile).toString();
        Request request = new Request.Builder().url(DeepgramGemini.LIVE_URL)
                .header("x-goog-api-key", key).build();
        socket = CLIENT.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response response) {
                if (!ws.send(setup)) fail();
            }
            @Override public void onMessage(WebSocket ws, ByteString bytes) {
                onMessage(ws, bytes.utf8());
            }
            @Override public void onMessage(WebSocket ws, String body) {
                if (closed) return;
                try {
                    if (ready.getCount() > 0 && new JSONObject(body).has("setupComplete")) {
                        ready.countDown();
                    } else if (geminiMessage(body) && ending) {
                        completed();
                        ws.close(1000, null);
                    }
                } catch (Exception error) { fail(); ready.countDown(); }
            }
            @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
                if (!closed) fail();
                ready.countDown();
            }
            @Override public void onClosing(WebSocket ws, int code, String reason) {
                if (!closed) fail();
                ready.countDown();
            }
        });
        if (closed) { socket.cancel(); return; }
        if (!ready.await(10, TimeUnit.SECONDS)) throw new IOException("Gemini setup timeout");
        if (closed) return;
        if (!socket.send("{\"realtimeInput\":{\"activityStart\":{}}}")) throw new IOException();
        while (!closed) {
            byte[] bytes = frames.take();
            if (closed) return;
            if (bytes == END) {
                if (!socket.send("{\"realtimeInput\":{\"activityEnd\":{}}}")) fail();
                return;
            }
            if (!socket.send(DeepgramGemini.audio(bytes))) throw new IOException();
        }
    }

}
