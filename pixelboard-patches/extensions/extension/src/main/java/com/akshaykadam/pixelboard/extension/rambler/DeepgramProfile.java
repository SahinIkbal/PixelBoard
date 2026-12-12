package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.Collections;

final class DeepgramProfile {
    static final String PREFS = "pixelboard.deepgram";
    static final String[] SERVICES = {DeepgramGemini.PROVIDER, "Deepgram"};
    // The first profile predates prefixed IDs. Only these fields belong to it.
    private static final String[] FIELDS = {"name", "provider", "model", "language", "key", "iv",
            "smart", "vocabulary", "live"};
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
    boolean supported() { return gemini() || "Deepgram".equals(provider); }
    boolean hasKey() { return supported() && prefs.contains(prefix + "key"); }

    DeepgramProfile(SharedPreferences prefs, String prefix) {
        this.prefs = prefs;
        this.prefix = prefix;
        name = prefs.getString(prefix + "name", prefix.isEmpty() ? "Deepgram" : "");
        provider = prefs.getString(prefix + "provider", "Deepgram");
        String raw = prefs.getString(prefix + "model", "");
        smart = gemini() && prefs.getBoolean(prefix + "smart", false);
        vocabulary = gemini() ? prefs.getString(prefix + "vocabulary", "") : "";
        model = gemini() ? DeepgramGemini.MODELS.get(DeepgramGemini.index(raw)) : ("nova-2".equals(raw) ? raw : "nova-3");
        String code = prefs.getString(prefix + "language", "");
        language = gemini() ? (DeepgramGemini.LANGUAGES.contains(code) ? code : "auto")
                : DeepgramLanguages.supportedOrMultilingual(model, code);
        live = gemini() ? DeepgramGemini.live(model) : prefs.getBoolean(prefix + "live", false);
    }

    static DeepgramProfile active(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        DeepgramProfile active = new DeepgramProfile(prefs, prefs.getString("active", ""));
        if (active.supported()) return active;
        // Never redirect an existing Cloud user's audio to a new provider without an opt-in.
        SharedPreferences.Editor edit = prefs.edit().putBoolean("enabled", false);
        DeepgramProfile next = replacement(prefs, active.prefix);
        edit.putString("active", next.prefix).apply();
        return next;
    }

    static List<DeepgramProfile> list(SharedPreferences prefs) {
        List<DeepgramProfile> items = new ArrayList<>();
        // Original unprefixed settings and encrypted key remain valid on upgrade.
        DeepgramProfile original = new DeepgramProfile(prefs, "");
        if (original.supported() && (original.hasKey() || prefs.contains("name"))) items.add(original);
        for (String id : new TreeSet<>(prefs.getStringSet("profiles", Collections.emptySet()))) {
            DeepgramProfile item = new DeepgramProfile(prefs, id);
            if (!id.isEmpty() && item.supported()) items.add(item);
        }
        return items;
    }

    private static DeepgramProfile replacement(SharedPreferences prefs, String excluding) {
        for (DeepgramProfile candidate : list(prefs)) {
            if (!candidate.prefix.equals(excluding) && candidate.hasKey()) return candidate;
        }
        return new DeepgramProfile(prefs, "");
    }

    void delete() {
        java.util.Set<String> ids = new TreeSet<>(prefs.getStringSet("profiles", Collections.emptySet()));
        ids.remove(prefix);
        SharedPreferences.Editor edit = prefs.edit().putStringSet("profiles", ids);
        for (String field : FIELDS) edit.remove(prefix + field);
        if (prefix.equals(prefs.getString("active", ""))) {
            DeepgramProfile next = replacement(prefs, prefix);
            edit.putString("active", next.prefix).putBoolean("enabled", false);
        }
        edit.apply();
    }

    @Override public String toString() { return name; }
}
