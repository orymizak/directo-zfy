package com.directozfy.core.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Almacenamiento de cadenas por clave: SharedPreferences en la TV, archivo JSON en el escritorio. */
public interface KeyValueStore {

    @Nullable
    String getString(@NonNull String key, @Nullable String defaultValue);

    void putString(@NonNull String key, @NonNull String value);
}
