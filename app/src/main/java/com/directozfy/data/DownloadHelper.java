package com.directozfy.data;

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
    private static final int BUFFER_SIZE = 8192;
    private static final int CONNECT_TIMEOUT = 15_000;
    private static final int READ_TIMEOUT = 60_000;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    static final String[] AUDIO_EXTS = {"m4a", "mp3", "opus", "ogg", "webm", "flac", "wav", "aac"};

    public interface ProgressListener {
        void onProgress(int percent);
        void onComplete(@NonNull File file);
        void onError(@NonNull String error);
    }

    /** Estado de una descarga, para el gestor de descargas en curso. */
    public static final class Active {
        @NonNull public final String key;
        @NonNull public final String title;
        public volatile int percent = -2; // -2 = en espera, -1 = preparando (extrayendo la fuente)
        /** Pausada desde el gestor: la conexión se cierra y se retoma con Range al reanudar. */
        public volatile boolean paused = false;
        /** Cancelada desde el gestor: se borra lo descargado y no se guarda nada. */
        public volatile boolean cancelled = false;
        /** La tarea ya empezó (salió de la cola de espera). */
        volatile boolean started = false;

        Active(@NonNull String key, @NonNull String title) {
            this.key = key;
            this.title = title;
        }
    }

    private static final Map<String, Active> ACTIVE = new LinkedHashMap<>();

    /**
     * Cola de descargas del proceso (no de la actividad): antes era de MainActivity y se apagaba
     * con shutdownNow() al recrearla (cambio de tamaño de interfaz, salir de la app). Las tareas
     * en espera se descartaban sin llamar a end() y la descarga quedaba "en curso" para siempre
     * (al reintentar: "ya se está descargando"), sin nada en progreso. Dos a la vez como máximo.
     */
    private static final java.util.concurrent.ExecutorService EXECUTOR =
            java.util.concurrent.Executors.newFixedThreadPool(2);

    private DownloadHelper() {}

    /** Encola una tarea de descarga (ver {@link #claim}/{@link #end(Active)}). */
    public static void execute(@NonNull Runnable task) {
        EXECUTOR.execute(task);
    }

    /** Registra una descarga; devuelve null si esa clave ya se está descargando. */
    @Nullable
    public static synchronized Active begin(@NonNull String key, @NonNull String title) {
        if (ACTIVE.containsKey(key)) return null;
        Active a = new Active(key, title);
        ACTIVE.put(key, a);
        return a;
    }

    /**
     * La tarea empieza: false si mientras esperaba se canceló (o la quitaron), y entonces no
     * debe hacer nada.
     */
    public static synchronized boolean claim(@NonNull Active a) {
        if (ACTIVE.get(a.key) != a || a.cancelled) {
            if (ACTIVE.get(a.key) == a) ACTIVE.remove(a.key);
            return false;
        }
        a.started = true;
        a.percent = -1;
        return true;
    }

    public static synchronized boolean isActive(@NonNull String key) {
        return ACTIVE.containsKey(key);
    }

    public static synchronized int activeCount() {
        return ACTIVE.size();
    }

    public static synchronized void setPercent(@NonNull String key, int percent) {
        Active a = ACTIVE.get(key);
        if (a != null) a.percent = percent;
    }

    /** Mensaje de error que indica que la descarga se canceló (no es un fallo). */
    public static final String CANCELLED = "__cancelled__";

    /** Pausa o reanuda; devuelve el estado nuevo (true = en pausa). */
    public static synchronized boolean togglePause(@NonNull String key) {
        Active a = ACTIVE.get(key);
        if (a == null) return false;
        a.paused = !a.paused;
        return a.paused;
    }

    /** Cancela; si aún estaba en espera, sale ya de la lista (su tarea no hará nada). */
    public static synchronized void cancel(@NonNull String key) {
        Active a = ACTIVE.get(key);
        if (a == null) return;
        a.cancelled = true;
        if (!a.started) ACTIVE.remove(key);
    }

    public static synchronized boolean isCancelled(@NonNull String key) {
        Active a = ACTIVE.get(key);
        return a != null && a.cancelled;
    }

    @Nullable
    private static synchronized Active get(@Nullable String key) {
        return key == null ? null : ACTIVE.get(key);
    }

    /** Espera mientras esté en pausa; lanza {@link Cancelled} si se cancela. */
    private static void waitWhilePaused(@Nullable Active a) throws Cancelled {
        if (a == null) return;
        while (a.paused && !a.cancelled) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancelled();
            }
        }
        if (a.cancelled) throw new Cancelled();
    }

    private static final class Cancelled extends IOException {
        Cancelled() { super(CANCELLED); }
    }

    /** Fin de la descarga: solo quita la entrada si sigue siendo esa misma. */
    public static synchronized void end(@NonNull Active a) {
        if (ACTIVE.get(a.key) == a) ACTIVE.remove(a.key);
        invalidateDownloaded();
    }

    @NonNull
    public static synchronized List<Active> getActive() {
        return new ArrayList<>(ACTIVE.values());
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
        HttpURLConnection conn = null;
        File dest = null;
        File partial = null;
        boolean copying = false;
        try {
            String ext = guessExtension(format, streamUrl);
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

            Active state = get(key);
            long total = -1;
            long downloaded = 0;
            int lastPercent = -1;
            // Bucle de conexiones: una pausa cierra la conexión (si no, el servidor la cortaría)
            // y al reanudar se pide el resto con Range. Si el servidor no admite Range, se
            // vuelve a empezar desde cero.
            while (true) {
                waitWhilePaused(state);
                conn = (HttpURLConnection) new URL(streamUrl).openConnection();
                conn.setConnectTimeout(CONNECT_TIMEOUT);
                conn.setReadTimeout(READ_TIMEOUT);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                if (downloaded > 0) conn.setRequestProperty("Range", "bytes=" + downloaded + "-");
                conn.connect();

                int code = conn.getResponseCode();
                if (code != 200 && code != 206) {
                    listener.onError("HTTP " + code);
                    if (partial.exists()) partial.delete();
                    return;
                }
                if (downloaded > 0 && code == 200) downloaded = 0; // sin Range: desde el principio
                long length = conn.getContentLength();
                if (total < 0 && length > 0) total = downloaded + length;

                boolean pausedNow = false;
                try (InputStream in = new BufferedInputStream(conn.getInputStream(), BUFFER_SIZE);
                     OutputStream out = new FileOutputStream(partial, downloaded > 0)) {
                    byte[] buf = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        if (state != null && state.cancelled) throw new Cancelled();
                        out.write(buf, 0, read);
                        downloaded += read;
                        if (total > 0) {
                            int percent = (int) (downloaded * 100 / total);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                listener.onProgress(percent);
                            }
                        }
                        if (state != null && state.paused) {
                            pausedNow = true;
                            break;
                        }
                    }
                }
                conn.disconnect();
                conn = null;
                if (!pausedNow) break;
            }
            if (state != null && state.cancelled) throw new Cancelled();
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
        } finally {
            if (conn != null) conn.disconnect();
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
        try (okhttp3.Response resp = com.directozfy.online.HttpClientProvider.getSharedClient().newCall(req).execute()) {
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
        // Las descargas se guardan como "<artista> - <título>" (downloadNames en MainActivity).
        // Se corta en el primer " - ": un título puede traer " - Remastered 2011", un artista no.
        int first = base.indexOf(" - ");
        if (first > 0 && first + 3 < base.length()) {
            return new String[]{base.substring(first + 3).trim(), base.substring(0, first).trim()};
        }
        return new String[]{base.trim(), ""};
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
    private static String guessExtension(@Nullable String format, @NonNull String url) {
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
