package com.directozfy.update;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.BuildConfig;
import com.directozfy.core.online.HttpClientProvider;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.Locale;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Consulta la última versión publicada en GitHub Releases
 * ({@code GET /repos/{owner}/{repo}/releases/latest}, sin autenticación: excluye borradores y
 * pre-releases). No envía datos del usuario: solo un User-Agent genérico de la app.
 */
public final class UpdateChecker {

    /** Intervalo mínimo entre comprobaciones automáticas (la API anónima permite 60/h por IP). */
    public static final long AUTO_INTERVAL_MS = 6L * 60L * 60L * 1000L;

    private static final String API_URL = "https://api.github.com/repos/" + BuildConfig.REPO_SLUG + "/releases/latest";

    /** Versión publicada y sus archivos. */
    public static final class Release {
        /** Versión sin la "v" inicial, p. ej. {@code 1.2.0}. */
        @NonNull public final String version;
        @NonNull public final String notes;
        @NonNull public final String pageUrl;
        @Nullable public final String apkUrl;
        @Nullable public final String apkName;
        public final long apkSize;
        @Nullable public final String sumsUrl;

        Release(@NonNull String version, @NonNull String notes, @NonNull String pageUrl,
                @Nullable String apkUrl, @Nullable String apkName, long apkSize, @Nullable String sumsUrl) {
            this.version = version;
            this.notes = notes;
            this.pageUrl = pageUrl;
            this.apkUrl = apkUrl;
            this.apkName = apkName;
            this.apkSize = apkSize;
            this.sumsUrl = sumsUrl;
        }

        /** Se puede instalar desde la app: hay APK y SHA256SUMS para verificarlo. */
        public boolean isInstallable() {
            return apkUrl != null && apkName != null && sumsUrl != null;
        }
    }

    private UpdateChecker() {
    }

    /**
     * Devuelve la última versión publicada, o {@code null} si el repositorio aún no tiene
     * releases (404). Bloqueante: llamar fuera del hilo principal.
     */
    @Nullable
    public static Release fetchLatest() throws IOException {
        Request request = new Request.Builder()
                .url(API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", HttpClientProvider.userAgent())
                .get()
                .build();
        try (Response response = HttpClientProvider.getSharedClient().newCall(request).execute()) {
            if (response.code() == 404) {
                return null;
            }
            ResponseBody rb = response.body();
            String body = rb != null ? rb.string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code());
            }
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) {
                throw new IOException("Unexpected response");
            }
            return parse(parsed.getAsJsonObject());
        }
    }

    @Nullable
    static Release parse(@NonNull JsonObject obj) {
        String tag = str(obj, "tag_name");
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        String version = normalize(tag);
        String notes = str(obj, "body");
        String page = str(obj, "html_url");
        String apkUrl = null;
        String apkName = null;
        long apkSize = 0L;
        String sumsUrl = null;
        JsonElement assetsEl = obj.get("assets");
        if (assetsEl != null && assetsEl.isJsonArray()) {
            JsonArray assets = assetsEl.getAsJsonArray();
            for (JsonElement el : assets) {
                if (!el.isJsonObject()) continue;
                JsonObject asset = el.getAsJsonObject();
                String name = str(asset, "name");
                String url = str(asset, "browser_download_url");
                if (name == null || url == null) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".apk")) {
                    // Si hay varias, preferir la de release (no debug).
                    boolean better = apkName == null
                            || (apkName.toLowerCase(Locale.ROOT).contains("debug") && !lower.contains("debug"));
                    if (better) {
                        apkUrl = url;
                        apkName = name;
                        JsonElement size = asset.get("size");
                        apkSize = size != null && size.isJsonPrimitive() ? size.getAsLong() : 0L;
                    }
                } else if (lower.equals("sha256sums") || lower.equals("sha256sums.txt")) {
                    sumsUrl = url;
                }
            }
        }
        return new Release(version, notes != null ? notes.trim() : "",
                page != null ? page : BuildConfig.REPO_URL + "/releases",
                apkUrl, apkName, apkSize, sumsUrl);
    }

    /** {@code v1.2.0} → {@code 1.2.0}. */
    @NonNull
    static String normalize(@NonNull String tag) {
        String t = tag.trim();
        if (t.startsWith("v") || t.startsWith("V")) {
            t = t.substring(1);
        }
        return t;
    }

    /**
     * {@code true} si {@code remote} es mayor que {@code local}, comparando números separados por
     * punto ({@code 1.10} &gt; {@code 1.9}; {@code 1.2} = {@code 1.2.0}). Un sufijo
     * ({@code -beta}) cuenta como anterior a la versión sin sufijo.
     */
    public static boolean isNewer(@NonNull String remote, @NonNull String local) {
        String[] r = core(remote).split("\\.");
        String[] l = core(local).split("\\.");
        int n = Math.max(r.length, l.length);
        for (int i = 0; i < n; i++) {
            long a = i < r.length ? num(r[i]) : 0L;
            long b = i < l.length ? num(l[i]) : 0L;
            if (a != b) {
                return a > b;
            }
        }
        boolean remoteSuffix = hasSuffix(remote);
        boolean localSuffix = hasSuffix(local);
        return !remoteSuffix && localSuffix;
    }

    @NonNull
    private static String core(@NonNull String v) {
        String s = normalize(v);
        int cut = indexOfSuffix(s);
        return cut >= 0 ? s.substring(0, cut) : s;
    }

    private static boolean hasSuffix(@NonNull String v) {
        return indexOfSuffix(normalize(v)) >= 0;
    }

    private static int indexOfSuffix(@NonNull String s) {
        int dash = s.indexOf('-');
        int plus = s.indexOf('+');
        if (dash < 0) return plus;
        if (plus < 0) return dash;
        return Math.min(dash, plus);
    }

    private static long num(@NonNull String part) {
        int end = 0;
        while (end < part.length() && Character.isDigit(part.charAt(end))) end++;
        if (end == 0) return 0L;
        try {
            return Long.parseLong(part.substring(0, end));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    @Nullable
    private static String str(@NonNull JsonObject obj, @NonNull String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        return el.getAsString();
    }
}
