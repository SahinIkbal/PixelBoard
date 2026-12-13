package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.io.*;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A recording consists of ordered, independently authenticated 16 kHz mono PCM windows. */
final class DeepgramHistory {
    static final String LIMIT = "recordingLimit";
    static final String CANCELLED = "keepCancelledRecordings";
    private static final String KEY_ALIAS = "novaboard.recording.audio";
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private final Context context;
    private final SharedPreferences prefs;
    private final File directory;
    private final File temp;
    private final String id = System.currentTimeMillis() + "-" + UUID.randomUUID();
    private int index;
    private boolean failed;

    static File folder(Context context) {
        return new File(context.getNoBackupFilesDir(), "dictation-recordings");
    }

    static int limit(SharedPreferences prefs) { return Math.max(0, prefs.getInt(LIMIT, 0)); }

    static boolean keep(SharedPreferences prefs, boolean done, boolean cancelledByUser) {
        return limit(prefs) > 0 && (done || (cancelledByUser && prefs.getBoolean(CANCELLED, false)));
    }

    private static boolean started;

    static synchronized DeepgramHistory begin(Context context) {
        // Only the recorder process creates windows. Clean up after a previous process death
        // before queuing any new writes.
        if (!started) {
            started = true;
            File directory = folder(context);
            WRITER.execute(() -> {
                File[] stale = directory.listFiles((dir, name) -> name.endsWith(".partial"));
                if (stale != null) for (File file : stale) file.delete();
            });
        }
        SharedPreferences prefs = context.getSharedPreferences(DeepgramProfile.PREFS, 0);
        return limit(prefs) == 0 ? null : new DeepgramHistory(context.getApplicationContext(), prefs);
    }

    private DeepgramHistory(Context context, SharedPreferences prefs) {
        this.context = context;
        this.prefs = prefs;
        directory = folder(context);
        temp = new File(directory, id + ".partial");
    }

    static synchronized File[] files(File directory) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".nbrec"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        return files;
    }

    static synchronized boolean trim(File directory, int limit) {
        File[] recordings = files(directory);
        boolean ok = true;
        for (int i = Math.max(0, limit); i < recordings.length; i++) {
            if (!recordings[i].delete() && recordings[i].exists()) ok = false;
        }
        return ok;
    }

    static synchronized boolean setLimit(Context context, SharedPreferences prefs, int limit) {
        prefs.edit().putInt(LIMIT, limit).apply();
        return trim(folder(context), limit);
    }

    // AudioRecord hands off a fresh byte array per window. Never block the microphone on storage.
    void append(byte[] pcm) {
        if (pcm.length == 0) return;
        WRITER.execute(() -> {
            if (failed || limit(prefs) == 0) { failed = true; return; }
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
                try (DataOutputStream out = new DataOutputStream(new FileOutputStream(temp, true))) {
                    write(out, DeepgramSettings.secret(KEY_ALIAS), id, index++, pcm);
                }
            } catch (Exception e) { failed = true; }
        });
    }

    void finish(boolean done, boolean cancelledByUser) {
        WRITER.execute(() -> {
            try {
                synchronized (DeepgramHistory.class) {
                    if (!keep(prefs, done, cancelledByUser)) return;
                    if (failed) throw new IOException();
                    if (index == 0) return;
                    File destination = new File(directory, id + (done ? ".done" : ".cancel") + ".nbrec");
                    if (!temp.renameTo(destination) || !trim(directory, limit(prefs))) throw new IOException();
                }
            } catch (Exception e) {
                new Handler(Looper.getMainLooper()).post(() ->
                        Toast.makeText(context, "Could not update saved recordings", Toast.LENGTH_LONG).show());
            } finally {
                if (temp.exists()) temp.delete();
            }
        });
    }

    static void write(DataOutputStream out, SecretKey key, String id, int index, byte[] pcm) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD((id + ":" + index).getBytes(UTF_8));
        byte[] encrypted = cipher.doFinal(pcm);
        if (cipher.getIV().length != 12) throw new IOException();
        out.writeInt(encrypted.length);
        out.write(cipher.getIV());
        out.write(encrypted);
    }

    static byte[] read(DataInputStream in, SecretKey key, String id, int index) throws Exception {
        int size = in.readInt();
        if (size <= 16 || size > 2000000) throw new IOException();
        byte[] iv = new byte[12];
        in.readFully(iv);
        byte[] encrypted = new byte[size];
        in.readFully(encrypted);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD((id + ":" + index).getBytes(UTF_8));
        return cipher.doFinal(encrypted);
    }

    interface Window { void accept(byte[] pcm) throws Exception; }

    static void each(File file, Window consumer) throws Exception {
        String id = file.getName().split("\\.")[0];
        SecretKey key = DeepgramSettings.secret(KEY_ALIAS);
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            int index = 0;
            while (input.available() > 0) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                consumer.accept(read(input, key, id, index++));
            }
        }
    }
}
