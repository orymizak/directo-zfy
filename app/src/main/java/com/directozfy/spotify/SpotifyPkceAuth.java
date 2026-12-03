package com.directozfy.spotify;

import android.net.Uri;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.online.HttpClientProvider;
import com.google.protobuf.ByteString;
import com.spotify.Authentication;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Flujo OAuth 2.0 Authorization Code + PKCE (RFC 7636) contra accounts.spotify.com,
 * equivalente al de {@code xyz.gianlu.librespot.core.OAuth} pero:
 * <ul>
 *     <li>codifica bien los parámetros (URL y formulario),</li>
 *     <li>añade {@code state} (anti-CSRF) y lo comprueba al volver,</li>
 *     <li>lee el cuerpo del error de Spotify (librespot solo muestra {@code InputStream@...}),</li>
 *     <li>es de un solo uso: un código de autorización no se puede canjear dos veces.</li>
 * </ul>
 * Cliente y alcances siguen el modelo de Zotify (Googolplexed0/zotify, {@code LoginHandler} y
 * {@code const.SCOPES}, consultado el 02-12-2026).
 */
final class SpotifyPkceAuth {

    /** {@code MercuryRequests.KEYMASTER_CLIENT_ID} de librespot-java (mismo que usa Zotify vía librespot-python). */
    static final String CLIENT_ID = "65b708073fc0480ea92a077233ca87bd";
    /** URI de retorno de librespot-java; en el móvil no cargará y el usuario reenvía la URL a la TV. */
    static final String REDIRECT_URI = "http://127.0.0.1:5588/login";

    private static final String AUTHORIZE_URL = "https://accounts.spotify.com/authorize";
    private static final String TOKEN_URL = "https://accounts.spotify.com/api/token";

    /** Copia literal de {@code SCOPES} en zotify/const.py. */
    private static final String[] SCOPES = {
            "streaming",
            "playlist-read-private",
            "playlist-read-collaborative",
            "user-follow-read",
            "user-read-playback-position",
            "user-top-read",
            "user-read-recently-played",
            "user-library-read",
            "user-read-email",
            "user-read-private",
    };

    enum Reason {
        /** Texto vacío o sin {@code code}. El QR actual sigue siendo válido. */
        BAD_INPUT,
        /** El usuario canceló o Spotify devolvió {@code error=...} en la redirección. */
        AUTH_DENIED,
        /** La URL pertenece a otro QR (state distinto). */
        STATE_MISMATCH,
        /** Este QR ya se usó (código consumido o en proceso). */
        ALREADY_USED,
        /** Spotify rechazó el canje del código (p. ej. invalid_grant). */
        TOKEN_REJECTED,
        /** Error de red al canjear el código. */
        NETWORK,
        /** El token se obtuvo, pero librespot no pudo abrir la sesión. */
        SESSION,
        /** La cuenta no es Premium (librespot lo exige). */
        PREMIUM_REQUIRED,
    }

    static final class AuthException extends Exception {
        final Reason reason;
        /** {@code true} si hay que generar un QR nuevo para reintentar. */
        final boolean needsNewQr;

        AuthException(@NonNull Reason reason, @NonNull String detail, boolean needsNewQr) {
            super(detail);
            this.reason = reason;
            this.needsNewQr = needsNewQr;
        }

        AuthException(@NonNull Reason reason, @NonNull String detail, boolean needsNewQr, @NonNull Throwable cause) {
            super(detail, cause);
            this.reason = reason;
            this.needsNewQr = needsNewQr;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String codeVerifier;
    private final String state;
    private final AtomicBoolean used = new AtomicBoolean(false);

    SpotifyPkceAuth() {
        this.codeVerifier = randomUrlSafe(64); // 86 caracteres (RFC 7636: 43–128)
        this.state = randomUrlSafe(16);
    }

    @NonNull
    String getAuthUrl() {
        return HttpUrl.get(AUTHORIZE_URL).newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", CLIENT_ID)
                .addQueryParameter("redirect_uri", REDIRECT_URI)
                .addQueryParameter("code_challenge", codeChallenge(codeVerifier))
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("scope", String.join(" ", SCOPES))
                .addQueryParameter("state", state)
                .build()
                .toString();
    }

    boolean isUsed() {
        return used.get();
    }

    /**
     * Extrae el código de lo que pegó el usuario: la URL completa de redirección,
     * solo la query ({@code code=...&state=...}) o el código suelto.
     */
    @NonNull
    String extractCode(@NonNull String input) throws AuthException {
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            throw new AuthException(Reason.BAD_INPUT, "empty", false);
        }
        Uri uri = null;
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            uri = Uri.parse(trimmed);
        } else if (trimmed.contains("code=") || trimmed.contains("error=")) {
            String query = trimmed.startsWith("?") ? trimmed.substring(1) : trimmed;
            uri = Uri.parse("http://127.0.0.1/?" + query);
        }
        if (uri == null) {
            // Código suelto: no trae state; PKCE impide canjear un código ajeno a este verifier.
            if (!trimmed.matches("[A-Za-z0-9_\\-]+")) {
                throw new AuthException(Reason.BAD_INPUT, "not a code", false);
            }
            return trimmed;
        }
        String error = uri.getQueryParameter("error");
        if (error != null && !error.isEmpty()) {
            throw new AuthException(Reason.AUTH_DENIED, error, true);
        }
        String returnedState = uri.getQueryParameter("state");
        if (returnedState != null && !returnedState.equals(state)) {
            throw new AuthException(Reason.STATE_MISMATCH, "state", false);
        }
        String code = uri.getQueryParameter("code");
        if (code == null || code.isEmpty()) {
            throw new AuthException(Reason.BAD_INPUT, "no code", false);
        }
        return code;
    }

    /**
     * Canjea el código por un access token y devuelve credenciales para librespot
     * ({@code AUTHENTICATION_SPOTIFY_TOKEN}, igual que {@code OAuth.getCredentials()}).
     * Solo se puede llamar una vez por instancia.
     */
    @NonNull
    Authentication.LoginCredentials exchange(@NonNull String code) throws AuthException {
        if (!used.compareAndSet(false, true)) {
            throw new AuthException(Reason.ALREADY_USED, "already used", true);
        }
        Request request = new Request.Builder()
                .url(TOKEN_URL)
                .header("User-Agent", HttpClientProvider.USER_AGENT)
                .post(new FormBody.Builder()
                        .add("grant_type", "authorization_code")
                        .add("client_id", CLIENT_ID)
                        .add("redirect_uri", REDIRECT_URI)
                        .add("code", code)
                        .add("code_verifier", codeVerifier)
                        .build())
                .build();
        String body;
        int status;
        try (Response response = HttpClientProvider.getSharedClient().newCall(request).execute()) {
            status = response.code();
            ResponseBody rb = response.body();
            body = rb != null ? rb.string() : "";
        } catch (IOException e) {
            throw new AuthException(Reason.NETWORK, describe(e), true, e);
        }
        if (status != 200) {
            throw new AuthException(Reason.TOKEN_REJECTED, "HTTP " + status + ": " + describeOAuthError(body), true);
        }
        String accessToken;
        try {
            accessToken = new JSONObject(body).optString("access_token", "");
        } catch (Exception e) {
            throw new AuthException(Reason.TOKEN_REJECTED, "invalid JSON", true, e);
        }
        if (accessToken.isEmpty()) {
            throw new AuthException(Reason.TOKEN_REJECTED, "no access_token", true);
        }
        return Authentication.LoginCredentials.newBuilder()
                .setTyp(Authentication.AuthenticationType.AUTHENTICATION_SPOTIFY_TOKEN)
                .setAuthData(ByteString.copyFromUtf8(accessToken))
                .build();
    }

    @NonNull
    private static String describeOAuthError(@Nullable String body) {
        if (body == null || body.isEmpty()) {
            return "(empty body)";
        }
        try {
            JSONObject json = new JSONObject(body);
            String error = json.optString("error", "");
            String desc = json.optString("error_description", "");
            if (!error.isEmpty()) {
                return desc.isEmpty() ? error : error + " (" + desc + ")";
            }
        } catch (Exception ignored) {
        }
        return body.length() > 200 ? body.substring(0, 200) + "…" : body;
    }

    @NonNull
    static String describe(@NonNull Throwable e) {
        String msg = e.getMessage();
        return msg != null && !msg.isEmpty() ? msg : e.getClass().getSimpleName();
    }

    @NonNull
    private static String randomUrlSafe(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        return Base64.encodeToString(buf, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    @NonNull
    private static String codeChallenge(@NonNull String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
