package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Playlists del usuario (locales y online mezcladas). Cada canción se guarda con sus
 * metadatos (mismo formato que los favoritos) para poder mostrarla aunque el stream caduque.
 */
public final class PlaylistManager {

    private static final String PREFS_NAME = "directo-zfy-playlists";
    private static final String KEY = "playlists_v1";

    public static final class Playlist {
        @NonNull public final String id;
        @NonNull public String name;
        @NonNull public final List<FavoritesManager.Entry> entries = new ArrayList<>();

        /** Canciones según Spotify (rootlist) mientras no se ha abierto; -1 en las locales. */
        public int remoteLength = -1;
        /** Portada de la playlist de Spotify (si tiene propia). */
        @Nullable public String remoteThumb;
        /**
         * En una playlist local: URI de la playlist de Spotify de la que se copió/descargó
         * (para actualizarla en lugar de crear otra al volver a descargar).
         */
        @Nullable public String sourceUri;

        Playlist(@NonNull String id, @NonNull String name) {
            this.id = id;
            this.name = name;
        }

        /** Playlist de la cuenta de Spotify (no se guarda aquí): id = URI spotify:playlist:… */
        @NonNull
        public static Playlist remote(@NonNull String uri, @NonNull String name, int length,
                                      @Nullable String thumb) {
            Playlist p = new Playlist(uri, name);
            p.remoteLength = length;
            p.remoteThumb = thumb;
            return p;
        }

        public boolean isRemote() {
            return id.startsWith("spotify:playlist:");
        }

        public boolean contains(@NonNull String key) {
            for (FavoritesManager.Entry e : entries) {
                if (e.key.equals(key)) return true;
            }
            return false;
        }

        @Nullable
        public String firstThumbnail() {
            if (remoteThumb != null) return remoteThumb;
            for (FavoritesManager.Entry e : entries) {
                if (e.thumbnail != null) return e.thumbnail;
            }
            return null;
        }
    }

    private final SharedPreferences prefs;
    private final List<Playlist> playlists = new ArrayList<>();

    public PlaylistManager(@NonNull Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Playlist p = new Playlist(o.optString("id"), o.optString("name"));
                String src = o.optString("source", "");
                if (!src.isEmpty()) p.sourceUri = src;
                JSONArray items = o.optJSONArray("items");
                if (items != null) {
                    for (int j = 0; j < items.length(); j++) {
                        FavoritesManager.Entry e = FavoritesManager.Entry.fromJson(items.getJSONObject(j));
                        if (!e.key.isEmpty()) p.entries.add(e);
                    }
                }
                if (!p.id.isEmpty()) playlists.add(p);
            }
        } catch (JSONException ignored) {
            // Datos corruptos: se empieza de cero.
        }
    }

    private void save() {
        JSONArray arr = new JSONArray();
        for (Playlist p : playlists) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                if (p.sourceUri != null) o.put("source", p.sourceUri);
                JSONArray items = new JSONArray();
                for (FavoritesManager.Entry e : p.entries) items.put(e.toJson());
                o.put("items", items);
                arr.put(o);
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString(KEY, arr.toString()).apply();
    }

    @NonNull
    public List<Playlist> getAll() {
        return new ArrayList<>(playlists);
    }

    @Nullable
    public Playlist get(@Nullable String id) {
        if (id == null) return null;
        for (Playlist p : playlists) {
            if (p.id.equals(id)) return p;
        }
        return null;
    }

    @NonNull
    public Playlist create(@NonNull String name) {
        Playlist p = new Playlist(Long.toString(System.currentTimeMillis(), 36), name.trim());
        playlists.add(p);
        save();
        return p;
    }

    /** Playlist local copiada de esa playlist de Spotify, o null. */
    @Nullable
    public Playlist findBySource(@Nullable String sourceUri) {
        if (sourceUri == null) return null;
        for (Playlist p : playlists) {
            if (sourceUri.equals(p.sourceUri)) return p;
        }
        return null;
    }

    /**
     * Copia local de esa playlist de Spotify: la vinculada o, si no hay, una local sin vínculo
     * con el mismo nombre (copias hechas antes de existir el vínculo). {@code null} si no hay.
     */
    @Nullable
    public Playlist findCopyOf(@NonNull Playlist remote) {
        Playlist p = findBySource(remote.id);
        if (p != null) return p;
        for (Playlist q : playlists) {
            if (q.sourceUri == null && q.name.equalsIgnoreCase(remote.name.trim())) return q;
        }
        return null;
    }

    /**
     * Copia local de una playlist de Spotify: la crea la primera vez y después la actualiza
     * (nombre y canciones), siempre la misma.
     */
    @NonNull
    public Playlist upsertFromRemote(@NonNull Playlist remote) {
        Playlist p = findCopyOf(remote);
        if (p == null) {
            p = new Playlist(Long.toString(System.currentTimeMillis(), 36), remote.name.trim());
            playlists.add(p);
        }
        p.sourceUri = remote.id;
        p.name = remote.name.trim();
        p.entries.clear();
        p.entries.addAll(remote.entries);
        save();
        return p;
    }

    public void rename(@NonNull String id, @NonNull String name) {
        Playlist p = get(id);
        if (p == null) return;
        p.name = name.trim();
        save();
    }

    public void delete(@NonNull String id) {
        Playlist p = get(id);
        if (p == null) return;
        playlists.remove(p);
        save();
    }

    /** Devuelve false si la canción ya estaba en la playlist. */
    public boolean add(@NonNull String id, @NonNull FavoritesManager.Entry entry) {
        Playlist p = get(id);
        if (p == null || p.contains(entry.key)) return false;
        p.entries.add(entry);
        save();
        return true;
    }

    /** Sustituye el contenido de la playlist (selector "Añadir canciones"). */
    public void setEntries(@NonNull String id, @NonNull List<FavoritesManager.Entry> entries) {
        Playlist p = get(id);
        if (p == null) return;
        p.entries.clear();
        p.entries.addAll(entries);
        save();
    }

    private static final String KEY_LAST = "last_used_playlist";

    /** Última playlist a la que se añadió algo (acceso rápido en el menú), o null. */
    @Nullable
    public Playlist getLastUsed() {
        return get(prefs.getString(KEY_LAST, null));
    }

    public void setLastUsed(@NonNull String id) {
        prefs.edit().putString(KEY_LAST, id).apply();
    }

    public void remove(@NonNull String id, @NonNull String key) {
        Playlist p = get(id);
        if (p == null) return;
        for (int i = 0; i < p.entries.size(); i++) {
            if (p.entries.get(i).key.equals(key)) {
                p.entries.remove(i);
                save();
                return;
            }
        }
    }
}
