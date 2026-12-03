package com.directozfy.metadata;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contrato común para proveedores públicos de metadatos musicales.
 *
 * <p>Convención:
 * <ul>
 *   <li>Retorna {@link MetadataResult} si encontró una coincidencia aceptable.</li>
 *   <li>Retorna {@code null} si el servicio respondió correctamente pero sin resultados.</li>
 *   <li>Lanza excepción ante errores de red, límite de tasa (429/503), bloqueo (403) o fallo HTTP.</li>
 * </ul>
 */
public interface MetadataProvider {

    String DEFAULT_USER_AGENT = "DirectoZfy/" + com.directozfy.BuildConfig.VERSION_NAME + " (+https://github.com/orymizak/directo-zfy)";
    int DEFAULT_CONNECT_TIMEOUT_MS = 8_000;
    int DEFAULT_READ_TIMEOUT_MS = 10_000;
    Pattern YEAR_PATTERN = Pattern.compile("^(\\d{4})");

    /** Identificador único del proveedor. */
    @NonNull
    String getName();

    /** Prioridad de consulta (menor valor = se consulta primero). */
    default int getPriority() {
        return 100;
    }

    /** Indica si el proveedor está habilitado para realizar consultas. */
    default boolean isAvailable() {
        return true;
    }

    /** Limitador de solicitudes propio de este proveedor, o {@code null} si no aplica. */
    @Nullable
    default ProviderRateLimiter getRateLimiter() {
        return null;
    }

    /**
     * Busca metadatos por título, artista y álbum.
     */
    @Nullable
    MetadataResult search(@Nullable String title, @Nullable String artist, @Nullable String album)
            throws Exception;

    /**
     * Busca metadatos incluyendo duración conocida en milisegundos para desempate.
     */
    @Nullable
    default MetadataResult search(@Nullable String title,
                                  @Nullable String artist,
                                  @Nullable String album,
                                  long durationMs) throws Exception {
        return search(title, artist, album);
    }

    /**
     * Excepción HTTP con código de estado y cabecera {@code Retry-After} para
     * que el circuit breaker aplique las políticas correspondientes (429, 403, 503).
     */
    class HttpStatusException extends IOException {
        private final int statusCode;
        @Nullable
        private final String retryAfterHeader;
        @Nullable
        private final String responseBody;

        public HttpStatusException(int statusCode,
                                   @NonNull String message,
                                   @Nullable String retryAfterHeader,
                                   @Nullable String responseBody) {
            super(message);
            this.statusCode = statusCode;
            this.retryAfterHeader = retryAfterHeader;
            this.responseBody = responseBody;
        }

        public int getStatusCode() {
            return statusCode;
        }

        @Nullable
        public String getRetryAfterHeader() {
            return retryAfterHeader;
        }

        @Nullable
        public String getResponseBody() {
            return responseBody;
        }

        /**
         * Interpreta {@code Retry-After} (segundos o fecha HTTP RFC 1123) en milisegundos,
         * o retorna {@code -1} si no está presente o no es válido.
         */
        public long parseRetryAfterMs(long nowMs) {
            return MetadataProvider.parseRetryAfterMs(retryAfterHeader, nowMs);
        }
    }

    /** Ejecuta HTTP GET en UTF-8 respetando timeouts, User-Agent y captura de Retry-After. */
    @NonNull
    static String httpGet(@NonNull String urlString,
                          @Nullable String userAgent,
                          int connectTimeoutMs,
                          int readTimeoutMs) throws IOException {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(urlString);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Charset", StandardCharsets.UTF_8.name());
            connection.setRequestProperty("User-Agent",
                    userAgent != null && !userAgent.trim().isEmpty() ? userAgent : DEFAULT_USER_AGENT);

            int status = connection.getResponseCode();
            String retryAfter = connection.getHeaderField("Retry-After");
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String body = stream != null ? readAll(stream) : "";

            if (status < 200 || status >= 300) {
                throw new HttpStatusException(
                        status,
                        "HTTP " + status + " al consultar " + urlString,
                        retryAfter,
                        body);
            }
            return body;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    @NonNull
    private static String readAll(@NonNull InputStream stream) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Lectura HTTP interrumpida");
                }
                sb.append(buffer, 0, read);
            }
        }
        return sb.toString();
    }

    /** Interpreta la cabecera {@code Retry-After} en milisegundos o retorna {@code -1}. */
    static long parseRetryAfterMs(@Nullable String headerValue, long nowMs) {
        if (headerValue == null) {
            return -1L;
        }
        String trimmed = headerValue.trim();
        if (trimmed.isEmpty()) {
            return -1L;
        }
        try {
            long seconds = Long.parseLong(trimmed);
            if (seconds <= 0L) {
                return 0L;
            }
            return seconds > Long.MAX_VALUE / 1_000L ? Long.MAX_VALUE : seconds * 1_000L;
        } catch (NumberFormatException ignored) {
            // Intentar formato de fecha HTTP (RFC 1123).
        }
        String[] patterns = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"
        };
        for (String pattern : patterns) {
            SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("GMT"));
            try {
                Date date = format.parse(trimmed);
                if (date != null) {
                    return Math.max(0L, date.getTime() - nowMs);
                }
            } catch (ParseException ignored) {
                // Probar siguiente formato.
            }
        }
        return -1L;
    }

    /** Codifica un parámetro de URL en UTF-8 (compatible con minSdk 24). */
    @NonNull
    static String urlEncode(@NonNull String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 no soportado", e);
        }
    }

    /** Limpia cadenas nulas, vacías o marcadores locales de ausencia de metadatos. */
    @Nullable
    static String sanitizeQueryField(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("sin título".equals(lower)
                || "sin titulo".equals(lower)
                || "artista desconocido".equals(lower)
                || "álbum desconocido".equals(lower)
                || "album desconocido".equals(lower)
                || "unknown".equals(lower)
                || "unknown artist".equals(lower)
                || "unknown album".equals(lower)
                || "<unknown>".equals(lower)) {
            return null;
        }
        return trimmed;
    }

    /** Normaliza texto eliminando diacríticos y signos para comparar coincidencias. */
    @NonNull
    static String normalizeText(@Nullable String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        String withoutDiacritics = decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return withoutDiacritics
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{Alnum}\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Une una lista de cadenas con un separador (compatible con API 24+). */
    @NonNull
    static String joinParts(@NonNull String delimiter, @NonNull Iterable<String> parts) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String part : parts) {
            if (part == null) {
                continue;
            }
            if (!first) {
                sb.append(delimiter);
            }
            sb.append(part);
            first = false;
        }
        return sb.toString();
    }

    /** Extrae el año de 4 dígitos al inicio de una fecha o devuelve 0. */
    static int parseYear(@Nullable String dateString) {
        if (dateString == null) {
            return 0;
        }
        Matcher matcher = YEAR_PATTERN.matcher(dateString.trim());
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * Calcula una puntuación de similitud [0.0, 1.0] considerando título, artista,
     * álbum y duración.
     */
    static double computeMatchConfidence(@Nullable String queryTitle,
                                         @Nullable String queryArtist,
                                         @Nullable String queryAlbum,
                                         long queryDurationMs,
                                         @Nullable String candidateTitle,
                                         @Nullable String candidateArtist,
                                         @Nullable String candidateAlbum,
                                         long candidateDurationMs) {
        String cleanTitle = sanitizeQueryField(queryTitle);
        String cleanArtist = sanitizeQueryField(queryArtist);
        String cleanAlbum = sanitizeQueryField(queryAlbum);

        double weightedSum = 0.0;
        double totalWeight = 0.0;

        if (cleanTitle != null) {
            weightedSum += stringSimilarity(cleanTitle, candidateTitle) * 0.55;
            totalWeight += 0.55;
        }
        if (cleanArtist != null) {
            weightedSum += stringSimilarity(cleanArtist, candidateArtist) * 0.30;
            totalWeight += 0.30;
        }
        if (cleanAlbum != null) {
            weightedSum += stringSimilarity(cleanAlbum, candidateAlbum) * 0.15;
            totalWeight += 0.15;
        }

        double score = totalWeight > 0.0 ? weightedSum / totalWeight : 0.0;

        if (queryDurationMs > 0 && candidateDurationMs > 0) {
            long diffMs = Math.abs(queryDurationMs - candidateDurationMs);
            if (diffMs <= 3_000L) {
                score = Math.min(1.0, score + 0.08);
            } else if (diffMs <= 10_000L) {
                score = Math.min(1.0, score + 0.03);
            } else if (diffMs > 30_000L) {
                score = Math.max(0.0, score - 0.15);
            }
        }
        return Math.max(0.0, Math.min(1.0, score));
    }

    private static double stringSimilarity(@Nullable String a, @Nullable String b) {
        String normA = normalizeText(a);
        String normB = normalizeText(b);
        if (normA.isEmpty() || normB.isEmpty()) {
            return 0.0;
        }
        if (normA.equals(normB)) {
            return 1.0;
        }
        if (normA.contains(normB) || normB.contains(normA)) {
            return 0.85;
        }
        Set<String> tokensA = new HashSet<>(Arrays.asList(normA.split(" ")));
        Set<String> tokensB = new HashSet<>(Arrays.asList(normB.split(" ")));
        int intersection = 0;
        for (String token : tokensA) {
            if (tokensB.contains(token)) {
                intersection++;
            }
        }
        int union = tokensA.size() + tokensB.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }
}
