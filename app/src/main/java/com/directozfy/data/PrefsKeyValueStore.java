package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.KeyValueStore;

/** {@link KeyValueStore} sobre SharedPreferences (TV). */
final class PrefsKeyValueStore implements KeyValueStore {

    private final SharedPreferences prefs;

    PrefsKeyValueStore(@NonNull Context context, @NonNull String name) {
        prefs = context.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    @Nullable
    @Override
    public String getString(@NonNull String key, @Nullable String defaultValue) {
        return prefs.getString(key, defaultValue);
    }

    @Override
    public void putString(@NonNull String key, @NonNull String value) {
        prefs.edit().putString(key, value).apply();
    }
}
