package com.directozfy.data;

import android.content.Context;

import androidx.annotation.NonNull;

import com.directozfy.core.data.PlaylistStore;

/** Playlists de la TV: lo común está en {@link PlaylistStore}; aquí, SharedPreferences. */
public final class PlaylistManager extends PlaylistStore {

    private static final String PREFS_NAME = "directo-zfy-playlists";

    public PlaylistManager(@NonNull Context context) {
        super(new PrefsKeyValueStore(context, PREFS_NAME));
    }
}
