package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Historial de reproducción persistente (últimas 200 canciones).
 * Se guarda como JSON en SharedPreferences.
 */
public final class HistoryManager {

    private static final String PREFS_NAME = "directo-zfy-history";
    private static final String KEY_HISTORY = "history_json";
    private static final int MAX_ENTRIES = 200;

    private final SharedPreferences prefs;
    private final List<HistoryEntry> entries;

    public static final class HistoryEntry {
        @NonNull public final String title;
        @NonNull public final String artist;
        @NonNull public final String album;
        @NonNull public final String uri;
        /** URL original del proveedor (puede diferir del stream temporal). */
        @NonNull public final String originalUrl;
        /** Identificador del proveedor (local, spotify, etc.). */
        @NonNull public final String provider;
        public final long timestampMs;
        /** Carátula (solo la URL: la imagen la guarda la caché de miniaturas en disco). */
        @androidx.annotation.Nullable public final String artworkUrl;
        public final long durationMs;

        public HistoryEntry(@NonNull String title, @NonNull String artist,
                            @NonNull String album, @NonNull String uri, long timestampMs) {
            this(title, artist, album, uri, uri, "local", timestampMs, null, 0L);
        }

        public HistoryEntry(@NonNull String title, @NonNull String artist,
                            @NonNull String album, @NonNull String uri,
                            @NonNull String originalUrl, @NonNull String provider,
                            long timestampMs, @androidx.annotation.Nullable String artworkUrl,
                            long durationMs) {
            this.artworkUrl = artworkUrl == null || artworkUrl.isEmpty() ? null : artworkUrl;
            this.durationMs = Math.max(0L, durationMs);
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.uri = uri;
            this.originalUrl = originalUrl == null || originalUrl.isEmpty() ? uri : originalUrl;
            this.provider = provider == null ? "" : provider;
            this.timestampMs = timestampMs;
        }

        @NonNull
        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("title", title);
            obj.put("artist", artist);
            obj.put("album", album);
            obj.put("uri", uri);
            obj.put("originalUrl", originalUrl);
            obj.put("provider", provider);
            obj.put("ts", timestampMs);
            if (artworkUrl != null) obj.put("art", artworkUrl);
            if (durationMs > 0) obj.put("dur", durationMs);
            return obj;
        }

        @NonNull
        static HistoryEntry fromJson(@NonNull JSONObject obj) throws JSONException {
            String uri = obj.getString("uri");
            return new HistoryEntry(
                    obj.getString("title"),
                    obj.getString("artist"),
                    obj.optString("album", ""),
                    uri,
                    obj.optString("originalUrl", uri),
                    obj.optString("provider", ""),
                    obj.getLong("ts"),
                    obj.optString("art", null),
                    obj.optLong("dur", 0L));
        }
    }

    public HistoryManager(@NonNull Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        entries = new ArrayList<>();
        load();
    }

    private void load() {
        String json = prefs.getString(KEY_HISTORY, "[]");
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                entries.add(HistoryEntry.fromJson(arr.getJSONObject(i)));
            }
        } catch (JSONException ignored) {
            // Corrupted, start fresh
        }
    }

    private void save() {
        JSONArray arr = new JSONArray();
        for (HistoryEntry entry : entries) {
            try {
                arr.put(entry.toJson());
            } catch (JSONException ignored) {}
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply();
    }

    /**
     * Registra una canción en el historial. Si ya existía, se mueve al principio.
     */
    public void recordPlay(@NonNull String title, @NonNull String artist,
                           @NonNull String album, @NonNull String uri) {
        recordPlay(title, artist, album, uri, uri, "local");
    }

    public void recordPlay(@NonNull String title, @NonNull String artist,
                           @NonNull String album, @NonNull String uri,
                           @NonNull String originalUrl, @NonNull String provider) {
        recordPlay(title, artist, album, uri, originalUrl, provider, null, 0L);
    }

    public void recordPlay(@NonNull String title, @NonNull String artist,
                           @NonNull String album, @NonNull String uri,
                           @NonNull String originalUrl, @NonNull String provider,
                           @androidx.annotation.Nullable String artworkUrl, long durationMs) {
        // Remove existing entry for same URI or original URL
        for (int i = entries.size() - 1; i >= 0; i--) {
            HistoryEntry e = entries.get(i);
            if (e.uri.equals(uri) || (!originalUrl.isEmpty() && e.originalUrl.equals(originalUrl))) {
                entries.remove(i);
            }
        }
        // Add at the beginning (most recent)
        entries.add(0, new HistoryEntry(title, artist, album, uri, originalUrl, provider,
                System.currentTimeMillis(), artworkUrl, durationMs));
        // Trim
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(entries.size() - 1);
        }
        save();
    }

    @NonNull
    public List<HistoryEntry> getAll() {
        return new ArrayList<>(entries);
    }

    public int getCount() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
        save();
    }
}
