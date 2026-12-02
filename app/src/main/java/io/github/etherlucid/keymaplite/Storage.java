package io.github.etherlucid.keymaplite;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The imported backup, kept unchanged in the app's private storage, and a few settings. */
final class Storage {
    private static final String FILE = "keymapper-backup.json";
    private static final String PREFS = "settings";

    private Storage() {
    }

    static KeyMaps load(Context context) {
        File file = new File(context.getFilesDir(), FILE);
        if (!file.exists()) return KeyMaps.empty();
        try (InputStream in = new FileInputStream(file)) {
            return KeyMaps.parse(new String(readAll(in), StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(Injector.TAG, "cannot read the imported key maps", e);
            return KeyMaps.empty();
        }
    }

    /** Reads a Key Mapper backup (.zip with data.json, or the .json itself), checks it and keeps it. */
    static KeyMaps importBackup(Context context, InputStream in) throws Exception {
        byte[] bytes = readAll(in);
        String json = null;
        if (bytes.length > 1 && bytes[0] == 'P' && bytes[1] == 'K') {
            try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.getName().endsWith("data.json")) {
                        json = new String(readAll(zip), StandardCharsets.UTF_8);
                        break;
                    }
                }
            }
            if (json == null) throw new IOException("The zip has no data.json. Is it a Key Mapper backup?");
        } else {
            json = new String(bytes, StandardCharsets.UTF_8);
        }
        KeyMaps maps = KeyMaps.parse(json);
        if (maps.maps.isEmpty()) throw new IOException("No key maps found in this file.");
        File tmp = new File(context.getFilesDir(), FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(new File(context.getFilesDir(), FILE))) throw new IOException("Could not save the key maps.");
        return maps;
    }

    static void save(Context context, KeyMaps maps) throws IOException {
        File tmp = new File(context.getFilesDir(), FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(maps.toJson().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(new File(context.getFilesDir(), FILE))) throw new IOException("Could not save the key maps.");
    }

    /** Writes a backup Key Mapper can also read: a zip with data.json. */
    static void exportBackup(KeyMaps maps, java.io.OutputStream out) throws IOException {
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("data.json"));
            zip.write(maps.toJson().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    static boolean paused(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("paused", false);
    }

    static void setPaused(Context context, boolean value) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("paused", value).commit();
    }

    static boolean logKeys(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("log_keys", false);
    }

    static void setLogKeys(Context context, boolean value) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("log_keys", value).apply();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
