package com.akshaykadam.pixelboard.extension.rambler;

import android.util.Base64;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/** Gemini Developer API dictation. Keep Gemini keys separate from Cloud Speech profiles. */
final class DeepgramGemini {
    static final String PROVIDER = "Google Gemini";
    static final String LIVE_URL = "wss://generativelanguage.googleapis.com/ws/"
            + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    static final String[] LABELS = {"Gemini Transcribe 1", "Gemini Transcribe Live 1",
            "Gemini 3.5 Transcribe", "Gemini 3.5 Transcribe Live"};
    static final List<String> MODELS = Arrays.asList("gemini-transcribe-1", "gemini-transcribe-live-1",
            "gemini-3.5-transcribe", "gemini-3.5-transcribe-live");
    // Shared locale hints listed in the Gemini transcription and Live API guides.
    static final List<String> LANGUAGES = Arrays.asList(
            "auto", "bn-IN", "bn-BD", "en-IN", "hi-IN", "en-US", "en-GB",
            "af-ZA","am-ET","ar-EG","as-IN","az-AZ","be-BY","bg-BG","bs-BA","ca-ES","cmn-Hans-CN",
            "cs-CZ","da-DK","de-DE","el-GR","es-419","es-US","et-EE","fa-IR","fi-FI","fil-PH","fr-FR",
            "gl-ES","gu-IN","ha-NG","he-IL","hr-HR","hu-HU","hy-AM","id-ID","is-IS","it-IT","ja-JP",
            "jv-ID","ka-GE","kea-CV","kk-KZ","km-KH","kn-IN","ko-KR","ky-KG","ln-CD","lt-LT","lv-LV",
            "mk-MK","ml-IN","mn-MN","mr-IN","ms-MY","mt-MT","my-MM","nb-NO","ne-NP","nl-NL","or-IN",
            "pa-Guru-IN","pa-IN","pl-PL","pt-BR","pt-PT","ro-RO","ru-RU","rup-BG","sd-Arab-IN","sk-SK",
            "sl-SI","sr-RS","sv-SE","sw-KE","te-IN","tg-TJ","th-TH","tr-TR","uk-UA","uz-UZ","vi-VN","yue-Hant-HK");

    static int index(String model) { return Math.max(0, MODELS.indexOf(model)); }
    static boolean live(String model) { return index(model) % 2 == 1; }
    static String normal(String model) { return MODELS.get(index(model) & ~1); }

    static JSONArray terms(String text) {
        JSONArray terms = new JSONArray();
        for (String term : text.split("[,\n]")) if (!term.trim().isEmpty()) terms.put(term.trim());
        return terms;
    }

    static JSONObject config(DeepgramProfile profile) throws Exception {
        JSONObject config = new JSONObject().put("mode", profile.smart ? "SMART" : "VERBATIM");
        if (!"auto".equals(profile.language)) config.put("languageCodes", new JSONArray().put(profile.language));
        JSONArray words = terms(profile.vocabulary);
        if (words.length() > 0) config.put("customVocabulary", words);
        return config;
    }

    static JSONObject setup(DeepgramProfile profile) throws Exception {
        JSONObject detection = new JSONObject().put("automaticActivityDetection", new JSONObject().put("disabled", true));
        JSONObject generation = new JSONObject().put("responseModalities", new JSONArray().put("TEXT"));
        return new JSONObject().put("setup", new JSONObject().put("model", "models/" + profile.model)
                .put("generationConfig", generation).put("realtimeInputConfig", detection)
                .put("inputAudioTranscription", config(profile)));
    }

    private static JSONObject data(String mime, byte[] bytes) throws Exception {
        return new JSONObject().put("mimeType", mime).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP));
    }

    static String audio(byte[] pcm) throws Exception {
        return new JSONObject().put("realtimeInput", new JSONObject()
                .put("audio", data("audio/pcm;rate=16000", pcm))).toString();
    }

    static JSONObject payload(DeepgramProfile profile, byte[] pcm) throws Exception {
        JSONObject part = new JSONObject().put("inlineData", data("audio/wav", DeepgramAudio.wav(pcm)));
        JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
        return new JSONObject().put("contents", new JSONArray().put(content))
                .put("generationConfig", new JSONObject().put("audioTranscriptionConfig", config(profile)));
    }

    static String transcript(String body) throws Exception {
        JSONArray candidates = new JSONObject(body).optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) return "";
        JSONArray parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            JSONObject segment = part.optJSONObject("audioTranscription");
            String value = (segment == null ? part : segment).optString("text", "").trim();
            if (value.isEmpty()) continue;
            if (text.length() > 0) text.append(' ');
            text.append(value);
        }
        return text.toString();
    }

    static final class ServiceError extends IOException {
        ServiceError(int status) {
            super("Gemini HTTP " + status + (status == 429 ? " · Check quota and billing"
                    : " · Check your Gemini API key and model access"));
        }
    }

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).retryOnConnectionFailure(false).readTimeout(45, TimeUnit.SECONDS).build();

    static String recognize(DeepgramProfile profile, String key, byte[] pcm) throws Exception {
        Request request = new Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/" + normal(profile.model) + ":generateContent")
                .header("x-goog-api-key", key)
                .post(RequestBody.create(MediaType.parse("application/json"), payload(profile, pcm).toString())).build();
        try (Response response = CLIENT.newCall(request).execute()) {
            if (!response.isSuccessful()) throw new ServiceError(response.code());
            return transcript(response.body().string());
        }
    }
}
