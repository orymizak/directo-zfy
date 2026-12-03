package com.directozfy.spotify;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.R;
import com.directozfy.online.OnlineSearchProvider;
import com.directozfy.online.OnlineTrack;
import com.directozfy.online.SearchThrottle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import xyz.gianlu.librespot.core.Session;

/**
 * Búsqueda de canciones con la sesión de librespot mediante <b>pathfinder</b>, la API GraphQL con
 * la que buscan los clientes oficiales: consulta persistida {@code searchTracks}, como go-librespot
 * ({@code spclient/pathfinder.go} y {@code daemon/search.go}, GPL-3.0, consultado el 03-12-2026).
 * No comparte el límite de la Web API ({@code /v1/search}, client id compartido: 429 constantes).
 *
 * <p>Spotify cambia el hash de la consulta de vez en cuando (responde 412): entonces hay que
 * actualizar {@link #SEARCH_TRACKS_HASH}. Páginas de {@link SearchThrottle#PAGE_SIZE}; ante un 429
 * no se reintenta aquí: se avisa a {@link SearchThrottle} con el {@code Retry-After}.</p>
 */
public final class SpotifySearchProvider implements OnlineSearchProvider {

    public static final String ID = "spotify";
    /** Sin nombre visible: fuera de Configuración › Avanzado la app no menciona el servicio. */
    public static final String DISPLAY_NAME = "";
    private static final String TAG = "SpotifySearch";

    private static final String PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v2/query";
    private static final String SEARCH_TRACKS_OPERATION = "searchTracks";
    /** sha256 de la consulta persistida {@code searchTracks} del reproductor web (vía go-librespot). */
    private static final String SEARCH_TRACKS_HASH = "b02683192a98dde7966b5e6655a79eeb62713eab703eda9902c932818dd52751";
    /** Pathfinder rechaza con 403 un User-Agent que no parezca el de un cliente de escritorio. */
    private static final String PATHFINDER_USER_AGENT = "Spotify/127700358 Linux/0 (librespot-java; directo-zfy)";
    /** Espera supuesta si Spotify no manda {@code Retry-After}. */
    private static final int DEFAULT_RETRY_AFTER_S = 30;

    /** Exactamente {@code application/json}: pathfinder responde 415 si lleva {@code charset}. */
    private static final MediaType JSON = MediaType.get("application/json");

    private final Context appContext;

    public SpotifySearchProvider(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String getDisplayName() {
        return DISPLAY_NAME;
    }

    /** Spotify respondió 429. */
    private static final class RateLimitedException extends IOException {
        final int retryAfterSeconds;

        RateLimitedException(int retryAfterSeconds, @NonNull String detail) {
            super(detail);
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    @NonNull
    @Override
    public List<OnlineTrack> search(@NonNull String query, int offset) throws Exception {
        String trimmed = query.trim();
        if (trimmed.isEmpty()) {
            return new ArrayList<>();
        }
        Session session = SpotifySessionManager.getInstance(appContext).getSession();
        if (session == null || !session.isValid()) {
            throw new IllegalStateException("session not connected");
        }
        try {
            List<OnlineTrack> out = searchPathfinder(session, trimmed, offset);
            Log.i(TAG, "Búsqueda: " + out.size() + " resultados (offset " + offset + ")");
            return out;
        } catch (RateLimitedException e) {
            Log.w(TAG, "429 (" + e.getMessage() + "), Retry-After " + e.retryAfterSeconds + " s");
            SearchThrottle.get().onRateLimited(e.retryAfterSeconds);
            throw new IOException(appContext.getString(R.string.online_search_limited), e);
        } catch (Exception e) {
            Log.w(TAG, "Búsqueda fallida: " + e, e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ Pathfinder

    @NonNull
    private static List<OnlineTrack> searchPathfinder(@NonNull Session session, @NonNull String query, int offset)
            throws Exception {
        JsonObject variables = new JsonObject();
        variables.addProperty("searchTerm", query);
        variables.addProperty("offset", offset);
        variables.addProperty("limit", SearchThrottle.PAGE_SIZE);
        variables.addProperty("numberOfTopResults", 20);
        variables.addProperty("includeAudiobooks", true);
        variables.addProperty("includePreReleases", false);
        variables.addProperty("includeAuthors", true);
        variables.addProperty("includeEpisodeContentRatingsV2", true);
        JsonObject persisted = new JsonObject();
        persisted.addProperty("version", 1);
        persisted.addProperty("sha256Hash", SEARCH_TRACKS_HASH);
        JsonObject extensions = new JsonObject();
        extensions.add("persistedQuery", persisted);
        JsonObject body = new JsonObject();
        body.add("variables", variables);
        body.addProperty("operationName", SEARCH_TRACKS_OPERATION);
        body.add("extensions", extensions);

        Headers headers = new Headers.Builder()
                .add("Content-Type", "application/json")
                .add("Accept", "application/json")
                .add("User-Agent", PATHFINDER_USER_AGENT)
                // El cliente de librespot comprime con gzip todo cuerpo sin Content-Encoding, y
                // pathfinder responde 415 a un cuerpo comprimido.
                .add("Content-Encoding", "identity")
                .build();
        // ApiClient del fork acepta una URL absoluta y añade el token de acceso y el client-token.
        SearchThrottle.get().onRequest();
        // Bytes (no String): OkHttp añadiría "; charset=utf-8" al Content-Type.
        try (Response response = session.api().send("POST", PATHFINDER_URL, headers,
                RequestBody.create(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), JSON))) {
            String text = readBody(response);
            if (response.code() == 429) {
                throw new RateLimitedException(retryAfter(response), "pathfinder 429");
            }
            if (!response.isSuccessful()) {
                String hint = response.code() == 412 ? " (hash de searchTracks desactualizado)" : "";
                String www = response.header("www-authenticate");
                throw new IOException("pathfinder HTTP " + response.code() + hint + ": " + snippet(text)
                        + (www != null ? " [www-authenticate: " + www + "]" : ""));
            }
            JsonObject data = optObject(asObject(text), "data");
            JsonObject searchV2 = data != null ? optObject(data, "searchV2") : null;
            JsonObject tracksV2 = searchV2 != null ? optObject(searchV2, "tracksV2") : null;
            if (tracksV2 == null) {
                throw new IOException("pathfinder sin searchV2.tracksV2: " + snippet(text));
            }
            List<OnlineTrack> out = new ArrayList<>();
            JsonElement items = tracksV2.get("items");
            if (items != null && items.isJsonArray()) {
                for (JsonElement el : items.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject item = optObject(el.getAsJsonObject(), "item");
                    JsonObject track = item != null ? optObject(item, "data") : null;
                    OnlineTrack t = track != null ? parsePathfinderTrack(track) : null;
                    if (t != null) out.add(t);
                }
            }
            return out;
        }
    }

    @Nullable
    private static OnlineTrack parsePathfinderTrack(@NonNull JsonObject obj) {
        String uri = optString(obj, "uri");
        String title = optString(obj, "name");
        if (uri == null || !uri.startsWith("spotify:track:") || title == null || title.isEmpty()) {
            return null;
        }
        StringBuilder artists = new StringBuilder();
        JsonObject artistsObj = optObject(obj, "artists");
        JsonElement artistItems = artistsObj != null ? artistsObj.get("items") : null;
        if (artistItems != null && artistItems.isJsonArray()) {
            for (JsonElement a : artistItems.getAsJsonArray()) {
                if (!a.isJsonObject()) continue;
                JsonObject profile = optObject(a.getAsJsonObject(), "profile");
                String name = profile != null ? optString(profile, "name") : null;
                if (name == null || name.isEmpty()) continue;
                if (artists.length() > 0) artists.append(", ");
                artists.append(name);
            }
        }
        JsonObject duration = optObject(obj, "duration");
        long durationMs = duration != null ? optLong(duration, "totalMilliseconds") : 0L;
        String image = null;
        JsonObject album = optObject(obj, "albumOfTrack");
        JsonObject cover = album != null ? optObject(album, "coverArt") : null;
        JsonElement sources = cover != null ? cover.get("sources") : null;
        if (sources != null && sources.isJsonArray()) {
            image = pickImage(sources.getAsJsonArray());
        }
        return new OnlineTrack(ID, DISPLAY_NAME, title, artists.length() > 0 ? artists.toString() : null,
                durationMs, image, uri);
    }

    /** La imagen más cercana a 300 px (lista de la TV), o la primera. */
    @Nullable
    private static String pickImage(@NonNull JsonArray sources) {
        String best = null;
        long bestDiff = Long.MAX_VALUE;
        for (JsonElement el : sources) {
            if (!el.isJsonObject()) continue;
            String url = normalizeImageUri(optString(el.getAsJsonObject(), "url"));
            if (url == null) continue;
            long width = optLong(el.getAsJsonObject(), "width");
            long diff = width > 0 ? Math.abs(width - 300) : Long.MAX_VALUE - 1;
            if (best == null || diff < bestDiff) {
                best = url;
                bestDiff = diff;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ Utilidades

    private static int retryAfter(@NonNull Response response) {
        String h = response.header("Retry-After");
        if (h != null) {
            try {
                return Math.max(1, Integer.parseInt(h.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_RETRY_AFTER_S;
    }

    @NonNull
    private static String readBody(@NonNull Response response) throws IOException {
        ResponseBody rb = response.body();
        return rb != null ? rb.string() : "";
    }

    @NonNull
    private static String snippet(@NonNull String text) {
        String t = text.replace('\n', ' ');
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }

    @NonNull
    private static JsonObject asObject(@NonNull String text) throws IOException {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(text);
        } catch (Exception e) {
            throw new IOException("invalid JSON", e);
        }
        if (!parsed.isJsonObject()) {
            throw new IOException("unexpected JSON");
        }
        return parsed.getAsJsonObject();
    }

    @Nullable
    static String normalizeImageUri(@Nullable String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("spotify:image:")) {
            return "https://i.scdn.co/image/" + s.substring("spotify:image:".length());
        }
        if (s.startsWith("http://") || s.startsWith("https://")) {
            return s;
        }
        return null;
    }

    @Nullable
    private static JsonObject optObject(@NonNull JsonObject parent, @NonNull String key) {
        JsonElement el = parent.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    @Nullable
    private static String optString(@NonNull JsonObject parent, @NonNull String key) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        return el.getAsString().trim();
    }

    private static long optLong(@NonNull JsonObject parent, @NonNull String key) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return 0L;
        try {
            return el.getAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }
}
