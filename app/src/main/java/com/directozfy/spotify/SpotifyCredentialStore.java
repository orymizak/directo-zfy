package com.directozfy.spotify;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.spotify.Authentication;

import java.io.IOException;
import java.security.GeneralSecurityException;

/**
 * Almacén cifrado (Android Keystore) para las credenciales reutilizables de Spotify.
 */
public final class SpotifyCredentialStore implements com.directozfy.core.spotify.CredentialStore {

    private static final String TAG = "SpotifyCredStore";
    private static final String PREFS_NAME = "directo_zfy_spotify_auth";
    private static final String KEY_CREDENTIALS_B64 = "login_credentials_b64";
    private static final String KEY_USERNAME = "username";

    private final Context appContext;
    private SharedPreferences encryptedPrefs;

    public SpotifyCredentialStore(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Nullable
    private synchronized SharedPreferences getPrefs() {
        if (encryptedPrefs != null) {
            return encryptedPrefs;
        }
        try {
            encryptedPrefs = createEncryptedPrefs();
            return encryptedPrefs;
        } catch (GeneralSecurityException | IOException e) {
            Log.w(TAG, "Error abriendo EncryptedSharedPreferences; reiniciando almacén", e);
            appContext.deleteSharedPreferences(PREFS_NAME);
            try {
                encryptedPrefs = createEncryptedPrefs();
                return encryptedPrefs;
            } catch (GeneralSecurityException | IOException retryEx) {
                Log.e(TAG, "No se pudo inicializar EncryptedSharedPreferences", retryEx);
                return null;
            }
        }
    }

    @NonNull
    private SharedPreferences createEncryptedPrefs() throws GeneralSecurityException, IOException {
        String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
        return EncryptedSharedPreferences.create(
                PREFS_NAME,
                masterKeyAlias,
                appContext,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        );
    }

    public void saveCredentials(@NonNull Authentication.LoginCredentials creds) {
        SharedPreferences prefs = getPrefs();
        if (prefs == null) {
            return;
        }
        String b64 = Base64.encodeToString(creds.toByteArray(), Base64.NO_WRAP);
        prefs.edit()
                .putString(KEY_CREDENTIALS_B64, b64)
                .putString(KEY_USERNAME, creds.getUsername())
                .apply();
    }

    @Nullable
    public Authentication.LoginCredentials loadCredentials() {
        SharedPreferences prefs = getPrefs();
        if (prefs == null) {
            return null;
        }
        String b64 = prefs.getString(KEY_CREDENTIALS_B64, null);
        if (b64 == null || b64.isEmpty()) {
            return null;
        }
        try {
            byte[] raw = Base64.decode(b64, Base64.NO_WRAP);
            return Authentication.LoginCredentials.parseFrom(raw);
        } catch (Exception e) {
            Log.w(TAG, "Credenciales guardadas inválidas; limpiando", e);
            clear();
            return null;
        }
    }

    public boolean hasCredentials() {
        SharedPreferences prefs = getPrefs();
        return prefs != null && prefs.contains(KEY_CREDENTIALS_B64);
    }

    @Nullable
    public String getSavedUsername() {
        SharedPreferences prefs = getPrefs();
        return prefs != null ? prefs.getString(KEY_USERNAME, null) : null;
    }

    public void clear() {
        SharedPreferences prefs = getPrefs();
        if (prefs != null) {
            prefs.edit().clear().apply();
        }
    }
}
