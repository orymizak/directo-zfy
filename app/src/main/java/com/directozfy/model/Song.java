package com.directozfy.model;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Objects;

/** Una canción: de MediaStore (local/USB indexado), carpeta SAF (USB) o fuente online. */
public class Song {
    public static final String DEFAULT_TITLE = "Sin título";
    public static final String DEFAULT_ARTIST = "Artista desconocido";
    public static final String DEFAULT_ALBUM = "Álbum desconocido";

    public final long id;
    public final String title;
    public final String artist;
    public final String album;
    public final long durationMs; // 0 si se desconoce
    public final Uri uri;
    public final String source; // "local", "usb" u "online"
    @Nullable
    public final String artworkUrl;
    /** URL estable de la página origen (online). El stream expira; esta no. */
    @Nullable
    public final String pageUrl;

    public Song(long id, String title, String artist, String album,
                long durationMs, Uri uri, String source) {
        this(id, title, artist, album, durationMs, uri, source, null);
    }

    public Song(long id, String title, String artist, String album,
                long durationMs, Uri uri, String source, @Nullable String artworkUrl) {
        this(id, title, artist, album, durationMs, uri, source, artworkUrl, null);
    }

    public Song(long id, String title, String artist, String album,
                long durationMs, Uri uri, String source, @Nullable String artworkUrl,
                @Nullable String pageUrl) {
        this.pageUrl = isBlank(pageUrl) ? null : pageUrl.trim();
        this.id = id;
        this.title = isBlank(title) ? DEFAULT_TITLE : title.trim();
        this.artist = isBlank(artist) ? DEFAULT_ARTIST : artist.trim();
        this.album = isBlank(album) ? DEFAULT_ALBUM : album.trim();
        this.durationMs = Math.max(0L, durationMs);
        this.uri = uri;
        this.source = source == null ? "local" : source;
        this.artworkUrl = isBlank(artworkUrl) ? null : artworkUrl.trim();
    }

    @NonNull
    public Song withMetadata(@Nullable String newTitle,
                             @Nullable String newArtist,
                             @Nullable String newAlbum,
                             long newDurationMs,
                             @Nullable String newArtworkUrl) {
        String resolvedTitle = !isBlank(newTitle) ? newTitle.trim() : this.title;
        String resolvedArtist = !isBlank(newArtist) ? newArtist.trim() : this.artist;
        String resolvedAlbum = !isBlank(newAlbum) ? newAlbum.trim() : this.album;
        long resolvedDuration = this.durationMs > 0L ? this.durationMs : Math.max(0L, newDurationMs);
        String resolvedArtwork = !isBlank(this.artworkUrl) ? this.artworkUrl
                : (!isBlank(newArtworkUrl) ? newArtworkUrl.trim() : null);
        return new Song(id, resolvedTitle, resolvedArtist, resolvedAlbum,
                resolvedDuration, uri, source, resolvedArtwork, pageUrl);
    }

    private static final java.util.regex.Pattern NOISE = java.util.regex.Pattern.compile(
            "\\s*[\\(\\[][^\\)\\]]*\\b(official|lyric|lyrics|audio|video|music video|visualizer|hd|hq)\\b[^\\)\\]]*[\\)\\]]",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern DASH = java.util.regex.Pattern.compile("\\s+[-–—]\\s+");

    /**
     * Título de vídeo → [canción, artista]: "Metallica - The Unforgiven (Official Video)" del canal
     * "Warner Records Vault" da ["The Unforgiven", "Metallica"]. Sin guion, el canal (sin " - Topic").
     */
    @NonNull
    public static String[] splitOnline(@Nullable String rawTitle, @Nullable String channel) {
        // Con artista conocido (Spotify siempre lo da) el título es el real: "Hey Brother -
        // Extended Version" no es "artista - canción". Lo de abajo es para títulos sin artista.
        if (channel != null && !channel.trim().isEmpty() && rawTitle != null && !rawTitle.trim().isEmpty()) {
            return new String[]{rawTitle.trim(), channel.trim()};
        }
        String ch = channel == null ? "" : channel.replaceAll("(?i)\\s*-\\s*topic$", "").trim();
        String t = NOISE.matcher(rawTitle == null ? "" : rawTitle).replaceAll("").trim();
        java.util.regex.Matcher m = DASH.matcher(t);
        boolean found = false;
        while (m.find()) {
            // Solo un guion fuera de paréntesis/corchetes: "(Live in Berlin - May 30)" no separa.
            int depth = 0;
            for (int i = 0; i < m.start(); i++) {
                char c = t.charAt(i);
                if (c == '(' || c == '[') depth++;
                else if ((c == ')' || c == ']') && depth > 0) depth--;
            }
            if (depth == 0) { found = true; break; }
        }
        if (found && m.start() > 0 && m.end() < t.length()) {
            String artist = t.substring(0, m.start()).trim();
            String song = t.substring(m.end()).trim();
            if (!artist.isEmpty() && !song.isEmpty()) return new String[]{song, artist};
        }
        return new String[]{t.isEmpty() ? (rawTitle == null ? "" : rawTitle) : t, ch};
    }

    /** Título para mostrar: sin "(Official Video)" ni " - Artista" repetido al final. */
    @NonNull
    public String displayTitle() {
        if (isOnline()) return splitOnline(title, isUnknownValue(artist, DEFAULT_ARTIST) ? "" : artist)[0];
        return localDisplayTitle();
    }

    @NonNull
    private String localDisplayTitle() {
        String t = NOISE.matcher(title == null ? "" : title).replaceAll("").trim();
        if (!isUnknownValue(artist, DEFAULT_ARTIST)) {
            String suffix = " - " + artist.trim();
            if (t.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))
                    && t.length() > suffix.length()) {
                t = t.substring(0, t.length() - suffix.length()).trim();
            }
        }
        return t.isEmpty() ? title : t;
    }

    /** Línea secundaria sin valores desconocidos ni la carpeta de descargas como álbum. */
    @NonNull
    public String displaySubtitle() {
        if (isOnline()) {
            String who = splitOnline(title, isUnknownValue(artist, DEFAULT_ARTIST) ? "" : artist)[1];
            String provider = isUnknownValue(album, DEFAULT_ALBUM) ? "" : album.trim();
            if (who.isEmpty()) return provider;
            return provider.isEmpty() ? who : who + "  ·  " + provider;
        }
        StringBuilder sb = new StringBuilder();
        if (!isUnknownValue(artist, DEFAULT_ARTIST)) sb.append(artist.trim());
        if (!isUnknownValue(album, DEFAULT_ALBUM) && !"directo-zfy".equalsIgnoreCase(album.trim())) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(album.trim());
        }
        if ("usb".equals(source)) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append("USB");
        }
        return sb.toString();
    }

    /** Clave de favoritos/historial: la página origen si es online, si no la URI. */
    @NonNull
    public String favoriteKey() {
        return pageUrl != null ? pageUrl : uri.toString();
    }

    public boolean isOnline() {
        return pageUrl != null;
    }

    public boolean needsMetadataEnrichment() {
        return isUnknownValue(title, DEFAULT_TITLE)
                || isUnknownValue(artist, DEFAULT_ARTIST)
                || isUnknownValue(album, DEFAULT_ALBUM)
                || artworkUrl == null;
    }

    public static boolean isUnknownTitle(@Nullable String value) {
        return isUnknownValue(value, DEFAULT_TITLE);
    }

    public static boolean isUnknownArtist(@Nullable String value) {
        return isUnknownValue(value, DEFAULT_ARTIST);
    }

    public static boolean isUnknownAlbum(@Nullable String value) {
        return isUnknownValue(value, DEFAULT_ALBUM);
    }

    private static boolean isUnknownValue(@Nullable String value, @NonNull String placeholder) {
        if (isBlank(value)) {
            return true;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return placeholder.toLowerCase(Locale.ROOT).equals(lower)
                || "sin titulo".equals(lower)
                || "album desconocido".equals(lower)
                || "unknown".equals(lower)
                || "unknown artist".equals(lower)
                || "unknown album".equals(lower)
                || "<unknown>".equals(lower);
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    public String formatDuration() {
        if (durationMs <= 0) return "--:--";
        long totalSeconds = durationMs / 1000;
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Song)) return false;
        Song song = (Song) o;
        return Objects.equals(uri, song.uri) && Objects.equals(source, song.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uri, source);
    }
}
