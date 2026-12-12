package com.akshaykadam.pixelboard.extension.rambler;

import android.app.Activity;
import java.util.function.Consumer;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.AdapterView;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import java.util.*;
import java.security.KeyStore;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class DeepgramSettings {
    private static final String ALIAS = "pixelboard.deepgram";
    private static final String[] MODELS = {"nova-3", "nova-2"};

    private DeepgramSettings() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(ALIAS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static String model(Context context) {
        return DeepgramProfile.active(context).model;
    }

    static String language(Context context, String model) {
        return DeepgramLanguages.supportedOrMultilingual(model, DeepgramProfile.active(context).language);
    }

    private static void setLanguageOptions(Spinner spinner, String model, String language) {
        List<DeepgramLanguages.Option> options = DeepgramLanguages.options(model);
        spinner.setAdapter(new ArrayAdapter<>(spinner.getContext(),
                android.R.layout.simple_spinner_dropdown_item, options));
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).code.equals(language)) {
                spinner.setSelection(i);
                return;
            }
        }
    }

    private static synchronized SecretKey secret() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    static boolean swapped(Context context) {
        return prefs(context).getBoolean("swapped", false);
    }

    static String token(DeepgramProfile profile) throws Exception {
        SharedPreferences prefs = profile.prefs;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128,
                Base64.decode(prefs.getString(profile.prefix + "iv", ""), Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(prefs.getString(profile.prefix + "key", ""),
                Base64.NO_WRAP)), UTF_8);
    }

    private static LinearLayout form(Activity activity, ScrollView scroll) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad, pad, pad);
        scroll.addView(form);
        return form;
    }

    private static void label(LinearLayout form, String text) {
        TextView label = new TextView(form.getContext());
        label.setText(text);
        label.setPadding(0, 20, 0, 8);
        form.addView(label);
    }

    private static Button button(LinearLayout form, String title, Runnable action) {
        Button button = new Button(form.getContext());
        button.setText(title);
        button.setAllCaps(false);
        button.setOnClickListener(v -> action.run());
        form.addView(button);
        return button;
    }

    public static void show(Activity activity, Consumer<Runnable> requestMicPermission, Runnable close) {
        SharedPreferences prefs = prefs(activity);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = form(activity, scroll);
        activity.setContentView(scroll);
        TextView title = new TextView(activity);
        title.setText("Dictation profiles");
        title.setTextSize(24);
        form.addView(title);
        Runnable refresh = () -> show(activity, requestMicPermission, close);
        DeepgramProfile active = DeepgramProfile.active(activity);
        CheckBox enabled = new CheckBox(activity);
        enabled.setText("Use profiles on the microphone");
        enabled.setChecked(enabled(activity));
        form.addView(enabled);
        enabled.setOnCheckedChangeListener((v, checked) -> {
            if (checked && !active.hasKey()) {
                Toast.makeText(activity, "Save a profile with an API key first", Toast.LENGTH_LONG).show();
                enabled.setChecked(false);
                return;
            }
            prefs.edit().putBoolean("enabled", checked).apply();
            if (checked) requestMicPermission.accept(() -> prefs.edit().putBoolean("enabled", false).apply());
        });
        RadioGroup gestures = new RadioGroup(activity);
        for (String text : new String[]{"Tap Rambler · Hold for profile", "Tap profile · Hold for Rambler"}) {
            RadioButton item = new RadioButton(activity);
            item.setId(View.generateViewId());
            item.setText(text);
            gestures.addView(item);
        }
        gestures.check(gestures.getChildAt(swapped(activity) ? 1 : 0).getId());
        gestures.setOnCheckedChangeListener((group, id) -> prefs.edit()
                .putBoolean("swapped", id == group.getChildAt(1).getId()).apply());
        form.addView(gestures);
        label(form, "Default profile · " + active.name);
        for (DeepgramProfile profile : DeepgramProfile.list(prefs)) {
            boolean current = profile.prefix.equals(active.prefix);
            String mode = profile.gemini()
                    ? DeepgramGemini.LABELS[DeepgramGemini.index(profile.model)] + (profile.smart ? " · Smart" : " · Verbatim")
                    : (profile.google() ? "" : profile.model + " · ") + (profile.live ? "Live" : "Normal");
            label(form, profile.name + (current ? "  ✓" : "") + "\n" + profile.provider + " · " + mode
                    + " · " + profile.language + (profile.hasKey() ? "" : " · Needs key"));
            LinearLayout row = new LinearLayout(activity);
            form.addView(row);
            button(row, "Edit", () -> edit(activity, profile, profile.provider, refresh, requestMicPermission));
            if (!current && profile.hasKey()) button(row, "Set default", () -> {
                prefs.edit().putString("active", profile.prefix).apply();
                refresh.run();
            });
            if (!profile.prefix.isEmpty()) button(row, "Delete", () ->
                    new AlertDialog.Builder(activity).setMessage("Delete " + profile.name + " and its key?")
                    .setNegativeButton("Cancel", null).setPositiveButton("Delete", (d,w) -> {
                        Set<String> ids = new HashSet<>(prefs.getStringSet("profiles", Collections.emptySet()));
                        ids.remove(profile.prefix);
                        SharedPreferences.Editor e = prefs.edit().putStringSet("profiles", ids);
                        for (String k : prefs.getAll().keySet()) if (k.startsWith(profile.prefix)) e.remove(k);
                        if (current) e.remove("active").putBoolean("enabled", false);
                        e.apply();
                        refresh.run();
                    }).show());
        }
        String[] providers = {DeepgramGemini.PROVIDER, "Deepgram", DeepgramProfile.GOOGLE};
        button(form, "+ Add profile", () -> new AlertDialog.Builder(activity).setTitle("Choose a service")
                .setItems(providers, (d,i) -> edit(activity, null, providers[i], refresh, requestMicPermission)).show());
        button(form, "Done", close);
    }

    private static void edit(Activity activity, DeepgramProfile old, String provider, Runnable refresh,
            Consumer<Runnable> requestMicPermission) {
        SharedPreferences prefs = prefs(activity);
        boolean gemini = DeepgramGemini.PROVIDER.equals(provider);
        boolean google = DeepgramProfile.GOOGLE.equals(provider);
        String id = old == null ? UUID.randomUUID().toString() + "." : old.prefix;
        boolean current = prefs.getString("active", "").equals(id);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = form(activity, scroll);
        EditText name = new EditText(activity);
        name.setSingleLine(true);
        name.setHint("Profile name");
        if (old != null) name.setText(old.name);
        form.addView(name);
        if (gemini) label(form, "Use a Gemini API key from Google AI Studio.");
        EditText key = new EditText(activity);
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setHint(old != null && old.hasKey() ? "Key saved · type to replace" : "API key");
        form.addView(key);
        List<DeepgramProfile> sources = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        keys.add(old != null && old.hasKey() ? "Keep key or type a replacement" : "Enter a new key");
        for (DeepgramProfile item : DeepgramProfile.list(prefs)) {
            if (item.hasKey() && provider.equals(item.provider) && !item.prefix.equals(id)) {
                sources.add(item);
                keys.add("Copy saved key from " + item.name);
            }
        }
        Spinner source = new Spinner(activity);
        source.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, keys));
        if (!sources.isEmpty()) form.addView(source);
        if (!gemini) label(form, "Transcription mode");
        Spinner mode = new Spinner(activity);
        mode.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Normal · Send on completion", "Live · Stream while speaking"}));
        mode.setSelection(old != null && old.live ? 1 : 0);
        if (!gemini) form.addView(mode);
        if (!google) label(form, "Transcription model");
        Spinner model = new Spinner(activity);
        model.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
                gemini ? DeepgramGemini.LABELS : new String[]{"Nova-3", "Nova-2"}));
        model.setSelection(old == null ? 0 : gemini ? DeepgramGemini.index(old.model) : old.model.equals("nova-2") ? 1 : 0);
        if (!google) form.addView(model);
        label(form, "Transcription language");
        Spinner language = new Spinner(activity);
        form.addView(language);
        CheckBox smart = new CheckBox(activity);
        EditText vocabulary = new EditText(activity);
        if (gemini) {
            List<String> labels = new ArrayList<>();
            for (String code : DeepgramGemini.LANGUAGES) {
                labels.add("auto".equals(code) ? "Automatic · Multilingual"
                        : Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH) + " · " + code);
            }
            language.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, labels));
            if (old != null) language.setSelection(DeepgramGemini.LANGUAGES.indexOf(old.language));
            smart.setText("Smart transcription · Clean up speech and follow voice edits");
            smart.setChecked(old != null && old.smart);
            form.addView(smart);
            label(form, "Leave Smart off for verbatim text. Live models show words as you speak. Other models send on ✓.");
            vocabulary.setHint("Optional vocabulary · Separate terms with commas");
            vocabulary.setMaxLines(4);
            vocabulary.setSaveEnabled(false);
            if (old != null) vocabulary.setText(old.vocabulary);
            form.addView(vocabulary);
        } else if (google) {
            List<String> names = new ArrayList<>();
            for (String code : DeepgramProfile.GOOGLE_LANGS) {
                names.add(Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH) + " · " + code);
            }
            language.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, names));
            if (old != null) language.setSelection(Arrays.asList(DeepgramProfile.GOOGLE_LANGS).indexOf(old.language));
        } else {
            setLanguageOptions(language, old == null ? MODELS[0] : old.model, old == null ? "multi" : old.language);
            model.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long itemId) {
                    DeepgramLanguages.Option selected = (DeepgramLanguages.Option) language.getSelectedItem();
                    setLanguageOptions(language, MODELS[position], selected == null ? "multi" : selected.code);
                }
                @Override public void onNothingSelected(AdapterView<?> parent) {}
            });
        }
        label(form, (google ? "Enable Speech-to-Text in Google Cloud. " : "")
                + "Live sends audio to " + provider + " as you speak. Cancel cannot recall sent audio. "
                + "If streaming fails, ✓ retries with the full recording. Up to 60 seconds. Charges may apply.");
        CheckBox use = new CheckBox(activity);
        use.setText("Set as default and enable");
        use.setChecked(current || !DeepgramProfile.active(activity).hasKey());
        form.addView(use);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(provider)
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Save", null);
        if (old != null && old.hasKey()) builder.setNeutralButton("Remove key", (dialog, which) -> {
            SharedPreferences.Editor e = prefs.edit().remove(id + "iv").remove(id + "key");
            if (current) e.putBoolean("enabled", false);
            e.apply();
            refresh.run();
        });
        AlertDialog dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Enter a name"); return; }
            for (DeepgramProfile item : DeepgramProfile.list(prefs)) {
                if (!item.prefix.equals(id) && title.equalsIgnoreCase(item.name)) {
                    name.setError("Choose a different name"); return;
                }
            }
            String hints = vocabulary.getText().toString().trim();
            if (gemini && DeepgramGemini.terms(hints).length() > 1000) {
                vocabulary.setError("Use up to 1,000 terms"); return;
            }
            String value = key.getText().toString().trim();
            int copy = source.getSelectedItemPosition();
            SharedPreferences.Editor edit = prefs.edit();
            if (value.isEmpty() && copy > 0) {
                String from = sources.get(copy - 1).prefix;
                edit.putString(id + "iv", prefs.getString(from + "iv", null))
                        .putString(id + "key", prefs.getString(from + "key", null));
            } else if (value.isEmpty() && (old == null || !old.hasKey())) {
                key.setError("Enter an API key"); return;
            } else if (!value.isEmpty()) {
                if (!value.matches("[!-~]+")) { key.setError("Check the key for spaces"); return; }
                try {
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.ENCRYPT_MODE, secret());
                    edit.putString(id + "key", Base64.encodeToString(cipher.doFinal(value.getBytes(UTF_8)), Base64.NO_WRAP));
                    edit.putString(id + "iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
                } catch (Exception error) {
                    key.setError("Could not protect the key"); return;
                }
            }
            Set<String> ids = new HashSet<>(prefs.getStringSet("profiles", Collections.emptySet()));
            if (!id.isEmpty()) ids.add(id);
            String selectedModel = gemini ? DeepgramGemini.MODELS.get(model.getSelectedItemPosition())
                    : google ? "default" : MODELS[model.getSelectedItemPosition()];
            if (gemini) edit.putBoolean(id + "smart", smart.isChecked()).putString(id + "vocabulary", hints);
            edit.putStringSet("profiles", ids).putString(id + "name", title).putString(id + "provider", provider)
                    .putString(id + "model", selectedModel)
                    .putBoolean(id + "live", gemini ? DeepgramGemini.live(selectedModel) : mode.getSelectedItemPosition() == 1)
                    .putString(id + "language", gemini ? DeepgramGemini.LANGUAGES.get(language.getSelectedItemPosition())
                            : google ? DeepgramProfile.GOOGLE_LANGS[language.getSelectedItemPosition()]
                            : ((DeepgramLanguages.Option) language.getSelectedItem()).code);
            if (use.isChecked()) edit.putString("active", id).putBoolean("enabled", true);
            edit.apply();
            dialog.dismiss();
            refresh.run();
            if (use.isChecked()) requestMicPermission.accept(() -> prefs.edit().putBoolean("enabled", false).apply());
        });
    }
}
