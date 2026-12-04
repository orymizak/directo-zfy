package com.directozfy.data;

import android.content.Context;

import androidx.annotation.NonNull;

import com.directozfy.core.data.HistoryStore;

/** Historial de la TV: lo común está en {@link HistoryStore}; aquí, SharedPreferences. */
public final class HistoryManager extends HistoryStore {

    private static final String PREFS_NAME = "directo-zfy-history";

    public HistoryManager(@NonNull Context context) {
        super(new PrefsKeyValueStore(context, PREFS_NAME));
    }
}
