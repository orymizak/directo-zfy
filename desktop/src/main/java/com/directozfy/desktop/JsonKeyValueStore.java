package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.KeyValueStore;
import com.directozfy.core.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link KeyValueStore} respaldado por un archivo JSON en disco con escritura atómica.
 * Lo usan los ajustes y los stores compartidos de {@code :core} (favoritos, playlists, historial).
 */
public final class JsonKeyValueStore implements KeyValueStore {

    private static final String TAG = "JsonKeyValueStore";

    private final Path file;
    private final Map<String, String> values = new LinkedHashMap<>();

    public JsonKeyValueStore(@NonNull Path file) {
        this.file = file;
        load();
    }

    private synchronized void load() {
        if (!Files.isRegularFile(file)) return;
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            for (String key : obj.keySet()) {
                Object v = obj.opt(key);
                if (v != null && v != JSONObject.NULL) {
                    values.put(key, String.valueOf(v));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo leer " + file + "; se empieza limpio", e);
        }
    }

    private void saveLocked() {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            JSONObject obj = new JSONObject();
            for (Map.Entry<String, String> e : values.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, obj.toString(2), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo guardar " + file, e);
        }
    }

    @Nullable
    @Override
    public synchronized String getString(@NonNull String key, @Nullable String defaultValue) {
        return values.getOrDefault(key, defaultValue);
    }

    @Override
    public synchronized void putString(@NonNull String key, @NonNull String value) {
        values.put(key, value);
        saveLocked();
    }

    public boolean getBoolean(@NonNull String key, boolean defaultValue) {
        String v = getString(key, null);
        return v == null ? defaultValue : Boolean.parseBoolean(v);
    }

    public void putBoolean(@NonNull String key, boolean value) {
        putString(key, Boolean.toString(value));
    }

    public int getInt(@NonNull String key, int defaultValue) {
        String v = getString(key, null);
        if (v == null) return defaultValue;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public void putInt(@NonNull String key, int value) {
        putString(key, Integer.toString(value));
    }

    @NonNull
    public List<String> getStringList(@NonNull String key) {
        List<String> out = new ArrayList<>();
        String raw = getString(key, null);
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public void putStringList(@NonNull String key, @NonNull List<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        putString(key, arr.toString());
    }
}
