package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.model.Song;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Favoritos persistentes (locales y online). Guarda los metadatos, no solo la URI,
 * para poder mostrarlos y reproducirlos aunque el stream haya caducado.
 */
public final class FavoritesManager {

    private static final String PREFS_NAME = "directo-zfy-favorites";
    private static final String KEY_LEGACY = "favorites_json";
    private static final String KEY_V2 = "favorites_v2";

    public static final class Entry {
        @NonNull public final String key;       // URI local o pageUrl online
        @NonNull public final String title;
        @NonNull public final String artist;
        @NonNull public final String album;
        @NonNull public final String provider;  // "local" o nombre del proveedor
        @Nullable public final String thumbnail;
        public final long durationMs;

        public Entry(@NonNull String key, @NonNull String title, @NonNull String artist,
                     @NonNull String album, @NonNull String provider,
                     @Nullable String thumbnail, long durationMs) {
            this.key = key;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.provider = provider;
            this.thumbnail = thumbnail;
            this.durationMs = durationMs;
        }

        public boolean isOnline() {
            return key.startsWith("http://") || key.startsWith("https://") || key.startsWith("spotify:");
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("key", key);
            o.put("title", title);
            o.put("artist", artist);
            o.put("album", album);
            o.put("provider", provider);
            if (thumbnail != null) o.put("thumb", thumbnail);
            o.put("dur", durationMs);
            return o;
        }

        static Entry fromJson(JSONObject o) {
            return new Entry(o.optString("key"), o.optString("title"), o.optString("artist"),
                    o.optString("album"), o.optString("provider", "local"),
                    o.has("thumb") ? o.optString("thumb") : null, o.optLong("dur", 0L));
        }
    }

    private final SharedPreferences prefs;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public FavoritesManager(@NonNull Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        try {
            String v2 = prefs.getString(KEY_V2, null);
            if (v2 != null) {
                JSONArray arr = new JSONArray(v2);
                for (int i = 0; i < arr.length(); i++) {
                    Entry e = Entry.fromJson(arr.getJSONObject(i));
                    if (!e.key.isEmpty()) entries.put(e.key, e);
                }
                return;
            }
            // Migración: formato anterior = lista de URIs sin metadatos.
            JSONArray old = new JSONArray(prefs.getString(KEY_LEGACY, "[]"));
            for (int i = 0; i < old.length(); i++) {
                String uri = old.getString(i);
                entries.put(uri, new Entry(uri, "", "", "", "local", null, 0L));
            }
            if (old.length() > 0) save();
        } catch (JSONException ignored) {
            // Datos corruptos: se empieza de cero.
        }
    }

    private void save() {
        JSONArray arr = new JSONArray();
        for (Entry e : entries.values()) {
            try {
                arr.put(e.toJson());
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString(KEY_V2, arr.toString()).apply();
    }

    public boolean isFavorite(@NonNull String key) {
        return entries.containsKey(key);
    }

    public boolean isFavorite(@NonNull Song song) {
        return entries.containsKey(song.favoriteKey());
    }

    /** Alterna el favorito. Devuelve true si queda marcado. */
    public boolean toggle(@NonNull Song song) {
        String key = song.favoriteKey();
        if (entries.remove(key) != null) {
            save();
            return false;
        }
        entries.put(key, new Entry(key, song.title, song.artist, song.album,
                song.isOnline() ? song.album : "local", song.artworkUrl, song.durationMs));
        save();
        return true;
    }

    /** Alterna por clave (resultado online sin Song). Devuelve true si queda marcado. */
    public boolean toggle(@NonNull String key, @NonNull String title, @NonNull String artist,
                          @NonNull String provider, @Nullable String thumbnail, long durationMs) {
        if (entries.remove(key) != null) {
            save();
            return false;
        }
        entries.put(key, new Entry(key, title, artist, provider, provider, thumbnail, durationMs));
        save();
        return true;
    }

    @NonNull
    public List<Entry> getEntries() {
        return new ArrayList<>(entries.values());
    }

    @NonNull
    public Set<String> getAllFavoriteUris() {
        return new LinkedHashSet<>(entries.keySet());
    }

    public int getCount() {
        return entries.size();
    }
}
