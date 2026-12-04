package com.directozfy.data;

import android.content.Context;

import androidx.annotation.NonNull;

import com.directozfy.core.data.FavoritesStore;
import com.directozfy.model.Song;

/** Favoritos de la TV: lo común está en {@link FavoritesStore}; aquí, SharedPreferences y {@link Song}. */
public final class FavoritesManager extends FavoritesStore {

    private static final String PREFS_NAME = "directo-zfy-favorites";

    public FavoritesManager(@NonNull Context context) {
        super(new PrefsKeyValueStore(context, PREFS_NAME));
    }

    public boolean isFavorite(@NonNull Song song) {
        return isFavorite(song.favoriteKey());
    }

    /** Alterna el favorito. Devuelve true si queda marcado. */
    public boolean toggle(@NonNull Song song) {
        return toggle(new Entry(song.favoriteKey(), song.title, song.artist, song.album,
                song.isOnline() ? song.album : "local", song.artworkUrl, song.durationMs));
    }
}
