package com.directozfy.core.spotify;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.spotify.Authentication;

/** Almacén de las credenciales reutilizables de Spotify. Siempre cifrado: lo implementa cada app. */
public interface CredentialStore {

    boolean hasCredentials();

    @Nullable
    String getSavedUsername();

    void saveCredentials(@NonNull Authentication.LoginCredentials creds);

    @Nullable
    Authentication.LoginCredentials loadCredentials();

    void clear();
}
