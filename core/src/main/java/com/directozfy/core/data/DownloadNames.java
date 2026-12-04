package com.directozfy.core.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/** Nombres de archivo de las descargas: lógica pura, común a TV y escritorio. */
public final class DownloadNames {

    public static final String[] AUDIO_EXTS = {"m4a", "mp3", "opus", "ogg", "webm", "flac", "wav", "aac"};

    private DownloadNames() {
    }

    /**
     * Título y artista a partir del nombre de una descarga sin etiquetas
     * ("&lt;artista&gt; - &lt;título&gt;"). Devuelve {título, artista}.
     */
    @NonNull
    public static String[] parseDownloadName(@NonNull String base) {
        // Se corta en el primer " - ": un título puede traer " - Remastered 2011", un artista no.
        int first = base.indexOf(" - ");
        if (first > 0 && first + 3 < base.length()) {
            return new String[]{base.substring(first + 3).trim(), base.substring(0, first).trim()};
        }
        return new String[]{base.trim(), ""};
    }

    @NonNull
    public static String guessExtension(@Nullable String format, @NonNull String url) {
        if (format != null) {
            String lower = format.toLowerCase(Locale.ROOT);
            if (lower.contains("m4a") || lower.contains("aac")) return "m4a";
            if (lower.contains("mp3") || lower.contains("mpeg")) return "mp3";
            if (lower.contains("opus")) return "opus";
            if (lower.contains("ogg") || lower.contains("vorbis")) return "ogg";
            if (lower.contains("webm")) return "webm";
            if (lower.contains("flac")) return "flac";
            if (lower.contains("wav")) return "wav";
        }
        String path = url.split("\\?")[0];
        int dot = path.lastIndexOf('.');
        if (dot >= 0) {
            String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
            if (ext.length() <= 5 && ext.matches("[a-z0-9]+")) {
                return ext;
            }
        }
        return "m4a";
    }

    @NonNull
    public static String sanitizeFileName(@NonNull String name) {
        String safe = name.replaceAll("[/\\\\:*?\"<>|]", "_")
                .replaceAll("\\s+", " ")
                .trim();
        if (safe.isEmpty()) safe = "audio";
        if (safe.length() > 120) safe = safe.substring(0, 120).trim();
        return safe;
    }
}
