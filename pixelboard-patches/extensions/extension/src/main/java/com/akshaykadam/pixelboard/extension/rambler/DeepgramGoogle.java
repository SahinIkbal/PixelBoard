package com.akshaykadam.pixelboard.extension.rambler;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class DeepgramGoogle {
    static JSONObject payload(String language, byte[] pcm) throws Exception {
        JSONObject config = new JSONObject().put("encoding", "LINEAR16").put("sampleRateHertz", 16000)
                .put("languageCode", language).put("enableAutomaticPunctuation", true);
        return new JSONObject().put("config", config).put("audio", new JSONObject()
                .put("content", Base64.encodeToString(pcm, Base64.NO_WRAP)));
    }

    static String text(String body) throws Exception {
        JSONArray results = new JSONObject(body).optJSONArray("results");
        StringBuilder text = new StringBuilder();
        if (results != null) for (int i = 0; i < results.length(); i++) {
            String segment = results.getJSONObject(i).getJSONArray("alternatives")
                    .getJSONObject(0).getString("transcript").trim();
            if (text.length() > 0) text.append(' ');
            text.append(segment);
        }
        return text.toString().trim();
    }

    static String recognize(String key, String language, byte[] pcm) throws Exception {
        HttpsURLConnection request = (HttpsURLConnection) new URL(
                "https://speech.googleapis.com/v1/speech:recognize").openConnection();
        try {
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(10000);
            request.setReadTimeout(30000);
            request.setRequestMethod("POST");
            request.setDoOutput(true);
            request.setRequestProperty("X-Goog-Api-Key", key);
            request.setRequestProperty("Content-Type", "application/json");
            byte[] body = payload(language, pcm).toString().getBytes(StandardCharsets.UTF_8);
            request.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = request.getOutputStream()) { out.write(body); }
            int status = request.getResponseCode();
            if (status != 200) throw new ServiceError(status);
            try (InputStream in = request.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) data.write(buffer, 0, n);
                return text(data.toString("UTF-8"));
            }
        } finally {
            request.disconnect();
        }
    }

    static final class ServiceError extends Exception {
        ServiceError(int status) {
            super("Google Cloud HTTP " + status + " · Check API key, Speech-to-Text access and billing");
        }
    }
}
