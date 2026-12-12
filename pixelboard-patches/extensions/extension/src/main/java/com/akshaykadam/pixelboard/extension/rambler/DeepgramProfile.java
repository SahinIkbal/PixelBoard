package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.Collections;

final class DeepgramProfile {
    static final String PREFS = "pixelboard.deepgram";
    static final String GOOGLE = "Google Cloud Speech-to-Text";
    static final String[] GOOGLE_LANGS = {"en-IN","bn-IN","bn-BD","hi-IN","en-US","en-GB","as-IN",
            "gu-IN","kn-IN","ml-IN","mr-IN","pa-IN","ta-IN","te-IN","ur-IN","ar-SA","de-DE",
            "es-ES","fr-FR","id-ID","it-IT","ja-JP","ko-KR","pt-BR","ru-RU","th-TH","tr-TR","vi-VN"};
    final SharedPreferences prefs;
    final String prefix;
    final String name;
    final String provider;
    final String model;
    final String language;
    final boolean live;
    final boolean smart;
    final String vocabulary;
    boolean gemini() { return DeepgramGemini.PROVIDER.equals(provider); }
    boolean google() { return GOOGLE.equals(provider); }
    boolean hasKey() { return prefs.contains(prefix + "key"); }

    DeepgramProfile(SharedPreferences prefs, String prefix) {
        this.prefs = prefs;
        this.prefix = prefix;
        name = prefs.getString(prefix + "name", prefix.isEmpty() ? "Deepgram" : "");
        provider = prefs.getString(prefix + "provider", "Deepgram");
        String raw = prefs.getString(prefix + "model", "");
        smart = gemini() && prefs.getBoolean(prefix + "smart", false);
        vocabulary = gemini() ? prefs.getString(prefix + "vocabulary", "") : "";
        model = gemini() ? DeepgramGemini.MODELS.get(DeepgramGemini.index(raw)) : google() ? "default" : ("nova-2".equals(raw) ? raw : "nova-3");
        String code = prefs.getString(prefix + "language", "");
        language = gemini() ? (DeepgramGemini.LANGUAGES.contains(code) ? code : "auto")
                : google() ? (java.util.Arrays.asList(GOOGLE_LANGS).contains(code) ? code : "en-IN")
                : DeepgramLanguages.supportedOrMultilingual(model, code);
        live = gemini() ? DeepgramGemini.live(model) : prefs.getBoolean(prefix + "live", false);
    }

    static DeepgramProfile active(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new DeepgramProfile(prefs, prefs.getString("active", ""));
    }

    static List<DeepgramProfile> list(SharedPreferences prefs) {
        List<DeepgramProfile> items = new ArrayList<>();
        // Original unprefixed settings and encrypted key remain valid on upgrade.
        items.add(new DeepgramProfile(prefs, ""));
        for (String id : new TreeSet<>(prefs.getStringSet("profiles", Collections.emptySet()))) {
            items.add(new DeepgramProfile(prefs, id));
        }
        return items;
    }

    @Override public String toString() { return name; }
}
