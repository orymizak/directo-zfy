package com.directozfy.data;

import com.directozfy.core.data.AudioTagger;
import com.directozfy.core.data.DownloadNames;
import com.directozfy.core.data.DownloadQueue;

import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Descarga archivos de audio a Music/directo-zfy/ conservando el formato original
 * (opus, m4a, webm…). La carátula se guarda en la carpeta propia de la app como
 * "covers/<nombre>.jpg" (Android 11 no permite imágenes en Music/); la biblioteca la usa
 * cuando el archivo no trae imagen incrustada.
 */
public final class DownloadHelper {

    private static final String TAG = "DownloadHelper";
    public static final String DIR_NAME = "directo-zfy";
    static final String[] AUDIO_EXTS = DownloadNames.AUDIO_EXTS;
    private DownloadHelper() {}

    public interface ProgressListener {
        void onProgress(int percent);
        void onComplete(@NonNull File file);
        void onError(@NonNull String error);
    }

    // ---- ¿Ya descargada? (para pintar en verde el botón de descarga) ----

    private static final Object NAMES_LOCK = new Object();
    @Nullable private static java.util.Set<String> downloadedNames;
    private static long downloadedNamesAt = 0;

    /** Vuelve a leer la carpeta la próxima vez (tras terminar una descarga). */
    public static void invalidateDownloaded() {
        synchronized (NAMES_LOCK) {
            downloadedNames = null;
        }
    }

    /**
     * ¿Hay un archivo descargado con alguno de esos títulos? Lee la carpeta una vez y la guarda
     * unos segundos (se llama al pintar cada fila).
     */
    public static boolean isDownloaded(@NonNull String... titles) {
        java.util.Set<String> names;
        synchronized (NAMES_LOCK) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (downloadedNames == null || now - downloadedNamesAt > 10_000L) {
                java.util.Set<String> set = new java.util.HashSet<>();
                File[] files = getDownloadDir().listFiles();
                if (files != null) {
                    for (File f : files) {
                        String n = f.getName();
                        int dot = n.lastIndexOf('.');
                        if (dot <= 0 || f.length() <= 0) continue;
                        String ext = n.substring(dot + 1).toLowerCase(Locale.ROOT);
                        for (String e : AUDIO_EXTS) {
                            if (e.equals(ext)) {
                                set.add(n.substring(0, dot).toLowerCase(Locale.ROOT));
                                break;
                            }
                        }
                    }
                }
                downloadedNames = set;
                downloadedNamesAt = now;
            }
            names = downloadedNames;
        }
        for (String t : titles) {
            if (names.contains(sanitizeFileName(t).toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** Directorio de descargas (Music/directo-zfy/), creado si no existe. */
    @NonNull
    public static File getDownloadDir() {
        File musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        File downloadDir = new File(musicDir, DIR_NAME);
        if (!downloadDir.exists()) {
            downloadDir.mkdirs();
        }
        return downloadDir;
    }

    /** Archivo ya descargado con ese título (cualquier extensión de audio), o null. */
    @Nullable
    public static File findExisting(@NonNull String title) {
        File dir = getDownloadDir();
        String base = sanitizeFileName(title);
        for (String ext : AUDIO_EXTS) {
            File f = new File(dir, base + "." + ext);
            if (f.exists() && f.length() > 0) return f;
        }
        return null;
    }

    /**
     * Descarga el audio y, si hay, la carátula. Bloquea el hilo: llamar desde un executor.
     * Si ya existe un archivo con ese título no descarga nada y avisa con onError.
     */
    /** Carpeta de carátulas de las descargas (almacenamiento propio de la app). */
    @Nullable
    public static File getCoverDir(@NonNull android.content.Context context) {
        File dir = context.getExternalFilesDir("covers");
        if (dir != null && !dir.exists()) dir.mkdirs();
        return dir;
    }

    public static void download(@NonNull android.content.Context context,
                                @Nullable String key,
                                @NonNull String streamUrl,
                                @NonNull String title,
                                @Nullable String format,
                                @Nullable String thumbnailUrl,
                                @Nullable String tagTitle,
                                @Nullable String tagArtist,
                                @NonNull ProgressListener listener) {
        File dest = null;
        File partial = null;
        boolean copying = false;
        try {
            String ext = DownloadNames.guessExtension(format, streamUrl);
            String base = sanitizeFileName(title);
            File destDir = getDownloadDir();
            dest = new File(destDir, base + "." + ext);
            // Se descarga a una carpeta temporal propia y se copia a Music/ al terminar:
            // así nunca queda un archivo a medias en la biblioteca (Music/ además solo admite
            // extensiones de audio, no ".part").
            File tmpDir = context.getExternalFilesDir("partial");
            if (tmpDir == null) tmpDir = context.getCacheDir();
            if (!tmpDir.exists()) tmpDir.mkdirs();
            partial = new File(tmpDir, base + "." + ext);

            DownloadQueue.Active state = DownloadQueue.get(key);
            DownloadQueue.downloadStream(streamUrl, partial, state, listener::onProgress);
            // Carátula (JPEG cuadrado): aparte en covers/ y, si el formato lo permite,
            // dentro del propio archivo junto con título y artista.
            byte[] cover = thumbnailUrl != null && !thumbnailUrl.isEmpty() ? fetchCoverJpeg(thumbnailUrl) : null;
            File coverDir = getCoverDir(context);
            if (cover != null && coverDir != null) {
                try (OutputStream out = new FileOutputStream(new File(coverDir, base + ".jpg"))) {
                    out.write(cover);
                }
            }
            File source = partial;
            File tagged = new File(partial.getParentFile(), "tagged-" + partial.getName());
            try {
                if (AudioTagger.tag(partial, tagged, tagTitle, tagArtist, cover)) source = tagged;
            } catch (IOException e) {
                Log.w(TAG, "Tags not written: " + e);
            }
            copying = true;
            copy(source, dest);
            copying = false;
            partial.delete();
            tagged.delete();
            Log.i(TAG, "Tags " + (source == tagged ? "written" : "skipped") + ", cover "
                    + (cover != null ? cover.length + " bytes" : "none"));
            Log.i(TAG, "Downloaded: " + dest.getAbsolutePath() + " (" + dest.length() + " bytes)");
            listener.onComplete(dest);
        } catch (IOException e) {
            Log.e(TAG, "Download failed", e);
            if (partial != null) partial.delete();
            // Copia interrumpida: no dejar un archivo incompleto en Music/.
            if (copying && dest != null) dest.delete();
            listener.onError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private static void copy(@NonNull File from, @NonNull File to) throws IOException {
        try (InputStream in = new java.io.FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int read;
            while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
        }
    }

    /** Descarga la miniatura y la deja como JPEG cuadrado (recorte centrado, máx. 720 px). */
    @Nullable
    public static byte[] fetchCoverJpeg(@NonNull String url) {
        okhttp3.Request req = new okhttp3.Request.Builder().url(url).build();
        try (okhttp3.Response resp = com.directozfy.core.online.HttpClientProvider.getSharedClient().newCall(req).execute()) {
            okhttp3.ResponseBody body = resp.body();
            if (!resp.isSuccessful() || body == null) {
                Log.w(TAG, "Cover HTTP " + resp.code());
                return null;
            }
            byte[] raw = body.bytes();
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp == null) return null;
            int side = Math.min(bmp.getWidth(), bmp.getHeight());
            android.graphics.Bitmap square = android.graphics.Bitmap.createBitmap(bmp,
                    (bmp.getWidth() - side) / 2, (bmp.getHeight() - side) / 2, side, side);
            if (side > 720) {
                square = android.graphics.Bitmap.createScaledBitmap(square, 720, 720, true);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            square.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out);
            return out.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "Cover not fetched: " + e);
            return null;
        }
    }

    /**
     * Título y artista a partir del nombre de una descarga sin etiquetas
     * ("<artista> - <título>"). Devuelve {título, artista}.
     */
    @NonNull
    public static String[] parseDownloadName(@NonNull String base) {
        return DownloadNames.parseDownloadName(base);
    }

    /** {título, artista}: "Artista - Título (Official…)" → título y artista limpios. */
    @NonNull
    public static String[] splitTitle(@NonNull String rawTitle, @NonNull String fallbackArtist) {
        // Artista conocido (Spotify): el título se deja tal cual, aunque lleve " - ".
        if (!fallbackArtist.trim().isEmpty() && !rawTitle.trim().isEmpty()) {
            return new String[]{rawTitle.trim(), fallbackArtist.trim()};
        }
        String artist = fallbackArtist.replaceAll("(?i)\\s*-\\s*topic$", "").trim();
        String title = new com.directozfy.model.Song(0, rawTitle, artist, null, 0,
                android.net.Uri.EMPTY, "online").displayTitle();
        int sep = title.indexOf(" - ");
        if (sep > 0 && sep + 3 < title.length()) {
            return new String[]{title.substring(sep + 3).trim(), title.substring(0, sep).trim()};
        }
        return new String[]{title, artist};
    }

    /** ¿El archivo ya trae artista y carátula incrustados? */
    public static boolean hasTagsAndCover(@NonNull File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String artist = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
            byte[] pic = r.getEmbeddedPicture();
            return artist != null && !artist.trim().isEmpty() && pic != null && pic.length > 0;
        } catch (Exception e) {
            return true; // si no se puede leer, mejor no tocarlo
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /**
     * Escribe título, artista y carátula en una descarga ya existente (sin etiquetas).
     * Trabaja sobre una copia y solo sustituye el original si todo salió bien.
     */
    public static boolean retag(@NonNull android.content.Context context, @NonNull File audio,
                                @NonNull String title, @NonNull String artist, @Nullable byte[] cover) {
        File tmpDir = context.getExternalFilesDir("partial");
        if (tmpDir == null) tmpDir = context.getCacheDir();
        if (!tmpDir.exists()) tmpDir.mkdirs();
        File tagged = new File(tmpDir, "retag-" + audio.getName());
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot) : "";
        File swap = new File(audio.getParentFile(), (dot > 0 ? name.substring(0, dot) : name) + ".retag" + ext);
        try {
            if (cover != null) {
                File coverDir = getCoverDir(context);
                if (coverDir != null) {
                    try (OutputStream out = new FileOutputStream(new File(coverDir,
                            (dot > 0 ? name.substring(0, dot) : name) + ".jpg"))) {
                        out.write(cover);
                    }
                }
            }
            if (!AudioTagger.tag(audio, tagged, title, artist, cover)) return false;
            copy(tagged, swap);
            if (swap.length() != tagged.length()) throw new IOException("copia incompleta");
            if (!audio.delete() || !swap.renameTo(audio)) {
                // No se pudo sustituir: dejar el original intacto si sigue ahí.
                if (!audio.exists()) copy(swap, audio);
                swap.delete();
                return false;
            }
            return true;
        } catch (IOException e) {
            Log.w(TAG, "Retag failed: " + e);
            swap.delete();
            return false;
        } finally {
            tagged.delete();
        }
    }

    /** Carátula cuadrada JPEG a partir de una imagen ya guardada (covers/). */
    @Nullable
    public static byte[] squareJpeg(@NonNull byte[] raw) {
        android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
        if (bmp == null) return null;
        int side = Math.min(bmp.getWidth(), bmp.getHeight());
        android.graphics.Bitmap square = android.graphics.Bitmap.createBitmap(bmp,
                (bmp.getWidth() - side) / 2, (bmp.getHeight() - side) / 2, side, side);
        if (side > 720) square = android.graphics.Bitmap.createScaledBitmap(square, 720, 720, true);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        square.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out);
        return out.toByteArray();
    }

    @NonNull
    public static String sanitizeFileName(@NonNull String name) {
        return DownloadNames.sanitizeFileName(name);
    }
}
