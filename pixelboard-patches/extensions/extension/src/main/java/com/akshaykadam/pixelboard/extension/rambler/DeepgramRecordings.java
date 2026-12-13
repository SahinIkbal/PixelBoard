package com.akshaykadam.pixelboard.extension.rambler;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/** Local history. Only the explicit Transcribe action sends a recording to a service. */
final class DeepgramRecordings {
    private final Activity activity;
    private final DeepgramTheme theme;
    private final SharedPreferences prefs;
    private final File folder;
    private LinearLayout entries;
    private Thread worker;
    private DeepgramAudio request;

    static void show(Activity activity, SharedPreferences prefs, Runnable refresh) {
        new DeepgramRecordings(activity, prefs).open(refresh);
    }

    private DeepgramRecordings(Activity activity, SharedPreferences prefs) {
        this.activity = activity;
        this.prefs = prefs;
        this.theme = new DeepgramTheme(activity);
        folder = DeepgramHistory.folder(activity);
    }

    private LinearLayout column() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    private Button button(LinearLayout parent, String label, boolean primary, Runnable click) {
        Button b = new Button(activity);
        b.setText(label);
        theme.action(b, primary);
        b.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = theme.dp(6);
        parent.addView(b, lp);
        return b;
    }

    private AlertDialog sheet(String title, LinearLayout content) {
        ScrollView scroll = new ScrollView(activity);
        int pad = theme.dp(18);
        content.setPadding(pad, 0, pad, pad);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title)
                .setView(scroll).setNegativeButton("Close", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        theme.dialog(dialog);
        return dialog;
    }

    private void open(Runnable refresh) {
        LinearLayout box = column();
        theme.heading(box, "Keep the last N recordings", 18);
        theme.heading(box, "0 turns saving off and removes saved audio. Reducing the limit deletes the oldest recordings.", 14)
                .setTextColor(theme.muted);
        EditText number = new EditText(activity);
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setSingleLine(true);
        number.setText(String.valueOf(DeepgramHistory.limit(prefs)));
        number.setSelectAllOnFocus(true);
        number.setTextColor(theme.ink);
        number.setContentDescription("Number of recordings to keep");
        box.addView(number);
        Switch cancelled = theme.toggle(box, "Save cancelled recordings",
                prefs.getBoolean(DeepgramHistory.CANCELLED, false));
        theme.heading(box, "Encrypted on this phone. Applies to Gemini and Deepgram. Saving happens on ✓ and optionally ×.", 14)
                .setTextColor(theme.muted);
        button(box, "Apply settings", true, () -> {
            int limit;
            try {
                limit = Integer.parseInt(number.getText().toString().trim());
                if (limit < 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                number.setError("Enter a whole number of 0 or more");
                return;
            }
            Runnable save = () -> {
                prefs.edit().putBoolean(DeepgramHistory.CANCELLED, cancelled.isChecked()).apply();
                boolean ok = DeepgramHistory.setLimit(activity, prefs, limit);
                Toast.makeText(activity, ok ? "Recording settings saved" : "Some recordings could not be deleted",
                        Toast.LENGTH_SHORT).show();
                populate();
                refresh.run();
            };
            int removed = DeepgramHistory.files(folder).length - limit;
            if (removed > 0) confirm("Delete the oldest " + removed + " recording(s)?", save);
            else save.run();
        });
        entries = column();
        box.addView(entries);
        populate();
        sheet("Recordings", box);
    }

    private void confirm(String message, Runnable action) {
        theme.dialog(new AlertDialog.Builder(activity).setMessage(message).setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> action.run()).show());
    }

    private void populate() {
        entries.removeAllViews();
        File[] files = DeepgramHistory.files(folder);
        theme.heading(entries, files.length == 0 ? "No recordings saved" : "Recent recordings", 18);
        for (File file : files) {
            String stamp = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
                    .format(new Date(file.lastModified()));
            long seconds = Math.round(file.length() / 32000.0);
            String label = stamp + "\n" + String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
                    + (file.getName().endsWith(".cancel.nbrec") ? " · Cancelled" : "");
            button(entries, label, false, () -> detail(file, stamp));
        }
    }

    private void detail(File file, String stamp) {
        LinearLayout box = column();
        ArrayList<DeepgramProfile> profiles = new ArrayList<>();
        for (DeepgramProfile profile : DeepgramProfile.list(prefs)) {
            if (profile.hasKey()) profiles.add(profile);
        }
        Spinner selection = new Spinner(activity);
        selection.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, profiles));
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).prefix.equals(prefs.getString("active", ""))) selection.setSelection(i);
        }
        Button play = button(box, "Play", false, () -> {});
        theme.heading(box, profiles.isEmpty() ? "Save a profile with an API key to transcribe." : "Transcribe with", 16);
        if (!profiles.isEmpty()) box.addView(selection);
        TextView hint = theme.heading(box, "", 14);
        hint.setTextColor(theme.muted);
        selection.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View v, int i, long id) {
                DeepgramProfile p = profiles.get(i);
                String model = p.gemini() ? DeepgramGemini.normal(p.model) : p.model;
                hint.setText("Sends this audio to " + p.provider + " · " + model + " · " + p.language
                        + " for recorded transcription. Charges may apply.");
            }
        });
        Button transcribe = button(box, "Transcribe", true, () -> {});
        transcribe.setEnabled(!profiles.isEmpty());
        TextView result = theme.heading(box, "", 16);
        result.setTextIsSelectable(true);
        result.setSaveEnabled(false);
        Button copy = button(box, "Copy text", false, () -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("Transcript", result.getText().toString()));
        });
        copy.setVisibility(View.GONE);
        Button delete = button(box, "Delete recording", false, () -> {});
        AlertDialog dialog = sheet(stamp, box);
        dialog.getWindow().getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { stop(); }
        });
        Runnable idle = () -> {
            stop();
            play.setText("Play");
            play.setEnabled(true);
            selection.setEnabled(true);
            transcribe.setEnabled(!profiles.isEmpty());
            transcribe.setText("Transcribe");
        };
        play.setOnClickListener(v -> {
            if (worker != null) { idle.run(); return; }
            play.setText("Stop playback");
            transcribe.setEnabled(false);
            run(dialog, idle, () -> { playback(file); return null; }, result, copy);
        });
        transcribe.setOnClickListener(v -> {
            if (worker != null) { idle.run(); result.setText(""); return; }
            DeepgramProfile profile = (DeepgramProfile) selection.getSelectedItem();
            if (profile == null) return;
            transcribe.setText("Cancel transcription");
            result.setText("Transcribing…");
            copy.setVisibility(View.GONE);
            play.setEnabled(false);
            selection.setEnabled(false);
            DeepgramAudio task = new DeepgramAudio();
            request = task;
            run(dialog, idle, () -> {
                StringBuilder text = new StringBuilder();
                DeepgramHistory.each(file, pcm -> {
                    if (pcm.length >= 4000) DeepgramAudio.append(text, task.recognizeSaved(profile, pcm));
                });
                return text.toString();
            }, result, copy);
        });
        delete.setOnClickListener(v -> confirm("Delete this recording?", () -> {
            stop();
            if (!file.delete()) Toast.makeText(activity, "Could not delete recording", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            populate();
        }));
    }

    private void stop() {
        if (request != null) request.cancel();
        if (worker != null) worker.interrupt();
        request = null;
        worker = null;
    }

    private void run(AlertDialog dialog, Runnable idle, java.util.concurrent.Callable<String> action,
            TextView result, Button copy) {
        worker = new Thread(() -> {
            Thread current = Thread.currentThread();
            try {
                String text = action.call();
                activity.runOnUiThread(() -> {
                    if (worker != current || !dialog.isShowing()) return;
                    idle.run();
                    if (text != null) {
                        result.setText(text.isEmpty() ? "No speech detected" : text);
                        copy.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
                    }
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (worker != current || !dialog.isShowing()) return;
                    idle.run();
                    result.setText("Could not process recording. Check audio, connection and API key.");
                    copy.setVisibility(View.GONE);
                });
            }
        }, "NovaBoard-Recording");
        worker.start();
    }

    private static void playback(File file) throws Exception {
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(8192, AudioTrack.getMinBufferSize(16000,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))).build();
        try {
            track.play();
            long[] frames = {0};
            DeepgramHistory.each(file, pcm -> {
                for (int i = 0; i < pcm.length;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    int n = track.write(pcm, i, Math.min(3200, pcm.length - i));
                    if (n <= 0) throw new java.io.IOException();
                    i += n;
                    frames[0] += n / 2;
                }
            });
            // Let the final buffered samples play before releasing the track.
            long deadline = android.os.SystemClock.elapsedRealtime() + 1500;
            while (track.getPlaybackHeadPosition() < frames[0]
                    && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(15);
            track.stop();
        } finally {
            track.release();
        }
    }
}
