package com.directozfy.core.data;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;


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
public class FavoritesStore {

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

        public JSONObject toJson() throws JSONException {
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

        public static Entry fromJson(JSONObject o) {
            return new Entry(o.optString("key"), o.optString("title"), o.optString("artist"),
                    o.optString("album"), o.optString("provider", "local"),
                    o.has("thumb") ? o.optString("thumb") : null, o.optLong("dur", 0L));
        }
    }

    private final KeyValueStore prefs;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public FavoritesStore(@NonNull KeyValueStore store) {
        prefs = store;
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
        prefs.putString(KEY_V2, arr.toString());
    }

    public boolean isFavorite(@NonNull String key) {
        return entries.containsKey(key);
    }

    /** Alterna la entrada (por su clave). Devuelve true si queda marcada. */
    public boolean toggle(@NonNull Entry entry) {
        if (entries.remove(entry.key) != null) {
            save();
            return false;
        }
        entries.put(entry.key, entry);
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
