package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.DownloadNames;
import com.directozfy.core.data.DownloadQueue;
import com.directozfy.core.online.ExtractedSource;
import com.directozfy.core.online.HttpClientProvider;
import com.directozfy.core.online.OnlineSourceExtractor;
import com.directozfy.core.online.OnlineTrack;
import com.directozfy.core.spotify.PlaybackUnavailableException;
import com.directozfy.core.spotify.SessionUnavailableException;
import com.directozfy.core.spotify.SpotifySourceExtractor;
import com.directozfy.core.util.Log;

import javafx.application.Platform;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;

import javax.imageio.ImageIO;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Gestor de descargas del escritorio sobre {@link DownloadQueue}: descarga a la carpeta elegida en
 * {@link DesktopSettings}, guarda carátula, etiqueta y convierte al formato preferido con
 * {@link FfmpegConverter} (Ogg sin convertir por defecto; MP3, FLAC o M4A con ffmpeg).
 */
public final class DesktopDownloader {

    private static final String TAG = "DesktopDownloader";

    public interface Listener {
        void onStateChanged();
        void onNotice(@NonNull String message);
        void onDownloadCompleted(@NonNull Path file);
    }

    private final DesktopSettings settings;
    private final OnlineSourceExtractor extractor;
    private final Path coversDir;
    private final Path partialDir;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> convertingKeys = ConcurrentHashMap.newKeySet();

    private final Object cacheLock = new Object();
    @Nullable private Set<String> downloadedBases;
    private long cacheLoadedAtMs = 0L;
    @Nullable private Path cachedFolder;

    public DesktopDownloader(@NonNull DesktopSettings settings,
                             @NonNull DesktopSession session,
                             @NonNull Path dataDir,
                             @NonNull Path cacheDir) {
        this(settings, new SpotifySourceExtractor(session), dataDir, cacheDir);
    }

    DesktopDownloader(@NonNull DesktopSettings settings,
                      @NonNull OnlineSourceExtractor extractor,
                      @NonNull Path dataDir,
                      @NonNull Path cacheDir) {
        this.settings = settings;
        this.extractor = extractor;
        this.coversDir = dataDir.resolve("covers");
        this.partialDir = cacheDir.resolve("partial");
        DownloadQueue.setOnEnd(this::invalidateDownloadedCache);
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    public boolean isConverting(@Nullable String key) {
        return key != null && convertingKeys.contains(key);
    }

    public void invalidateDownloadedCache() {
        synchronized (cacheLock) {
            downloadedBases = null;
        }
    }

    @NonNull
    public static String baseNameFor(@NonNull String title, @NonNull String artist) {
        String cleanArtist = artist.trim();
        String cleanTitle = title.trim();
        String combined = cleanArtist.isEmpty() ? cleanTitle : (cleanArtist + " - " + cleanTitle);
        return DownloadNames.sanitizeFileName(combined);
    }

    @Nullable
    public Path findExisting(@NonNull String title, @NonNull String artist) {
        Path dir = settings.getDownloadFolder();
        if (!Files.isDirectory(dir)) return null;
        String base = baseNameFor(title, artist);
        for (String ext : DownloadNames.AUDIO_EXTS) {
            Path p = dir.resolve(base + "." + ext);
            try {
                if (Files.isRegularFile(p) && Files.size(p) > 0) return p;
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    public boolean isDownloaded(@NonNull String title, @NonNull String artist) {
        Path folder = settings.getDownloadFolder().toAbsolutePath().normalize();
        Set<String> names;
        synchronized (cacheLock) {
            long now = System.currentTimeMillis();
            if (downloadedBases == null || !folder.equals(cachedFolder) || now - cacheLoadedAtMs > 10_000L) {
                Set<String> set = new HashSet<>();
                File[] files = folder.toFile().listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (!f.isFile() || f.length() <= 0) continue;
                        String n = f.getName();
                        int dot = n.lastIndexOf('.');
                        if (dot <= 0) continue;
                        String ext = n.substring(dot + 1).toLowerCase(Locale.ROOT);
                        for (String e : DownloadNames.AUDIO_EXTS) {
                            if (e.equals(ext)) {
                                set.add(n.substring(0, dot).toLowerCase(Locale.ROOT));
                                break;
                            }
                        }
                    }
                }
                downloadedBases = set;
                cachedFolder = folder;
                cacheLoadedAtMs = now;
            }
            names = downloadedBases;
        }
        String base = baseNameFor(title, artist).toLowerCase(Locale.ROOT);
        return names.contains(base);
    }

    /** Encola una descarga individual con aviso de inicio / ya descargada. */
    public boolean enqueue(@NonNull OnlineTrack track) {
        return enqueueInternal(track, true);
    }

    /** Encola sin emitir aviso de inicio por cada pista (para descarga de playlists). */
    public boolean enqueueQuiet(@NonNull OnlineTrack track) {
        return enqueueInternal(track, false);
    }

    private boolean enqueueInternal(@NonNull OnlineTrack track, boolean notifyStart) {
        if (DownloadQueue.isActive(track.pageUrl)) {
            if (notifyStart) notifyNotice(I18n.t("download_in_progress"));
            return false;
        }
        Path existing = findExisting(track.title, track.artistOrChannel);
        if (existing != null) {
            if (notifyStart) notifyNotice(I18n.t("download_already", existing.getFileName().toString()));
            return false;
        }
        DownloadQueue.Active job = DownloadQueue.begin(track.pageUrl, track.title);
        if (job == null) {
            if (notifyStart) notifyNotice(I18n.t("download_in_progress"));
            return false;
        }
        if (notifyStart) notifyNotice(I18n.t("download_starting"));
        notifyStateChanged();

        try {
            DownloadQueue.execute(() -> runDownloadJob(track, job));
            return true;
        } catch (RejectedExecutionException e) {
            DownloadQueue.end(job);
            notifyStateChanged();
            return false;
        }
    }

    private void runDownloadJob(@NonNull OnlineTrack track, @NonNull DownloadQueue.Active job) {
        if (!DownloadQueue.claim(job)) {
            notifyNotice(I18n.t("download_cancelled"));
            notifyStateChanged();
            return;
        }
        Path partial = null;
        Path processed = null;
        try {
            if (findExisting(track.title, track.artistOrChannel) != null) return;

            ExtractedSource source = extractor.extract(track);
            String base = baseNameFor(track.title, track.artistOrChannel);
            String srcExt = DownloadNames.guessExtension(source.formatName, source.streamUrl);
            String targetFmt = FfmpegConverter.normalizeFormat(settings.getDownloadFormat());

            Files.createDirectories(partialDir);
            partial = partialDir.resolve(base + "." + srcExt + ".part");
            Files.deleteIfExists(partial);

            DownloadQueue.downloadStream(source.streamUrl, partial.toFile(), job, percent -> {
                DownloadQueue.setPercent(track.pageUrl, percent);
                notifyStateChanged();
            });
            if (job.cancelled) {
                notifyNotice(I18n.t("download_cancelled"));
                return;
            }

            // Carátula (JPEG cuadrado): copia de respaldo en dataDir/covers/ + incrustada en el archivo.
            byte[] cover = (track.thumbnailUrl != null && !track.thumbnailUrl.isEmpty())
                    ? fetchCoverJpeg(track.thumbnailUrl)
                    : null;
            if (cover != null) {
                try {
                    Files.createDirectories(coversDir);
                    Files.write(coversDir.resolve(base + ".jpg"), cover);
                } catch (IOException e) {
                    Log.w(TAG, "No se pudo guardar carátula lateral", e);
                }
            }

            if (!DesktopSettings.FORMAT_OGG.equals(targetFmt)) {
                convertingKeys.add(track.pageUrl);
                notifyStateChanged();
            }

            processed = partialDir.resolve("out-" + base + "." + targetFmt);
            Files.deleteIfExists(processed);
            FfmpegConverter.process(partial, processed, targetFmt,
                    track.title, track.artistOrChannel, null, cover);

            if (job.cancelled) {
                notifyNotice(I18n.t("download_cancelled"));
                return;
            }

            Path destDir = settings.getDownloadFolder();
            Files.createDirectories(destDir);
            Path dest = destDir.resolve(base + "." + targetFmt);
            moveOrCopy(processed, dest);

            invalidateDownloadedCache();
            Log.i(TAG, "Descargado: " + dest.toAbsolutePath() + " (" + Files.size(dest) + " bytes)");
            notifyCompleted(dest);
            notifyNotice(I18n.t("download_complete", dest.getFileName().toString()));
        } catch (DownloadQueue.Cancelled e) {
            notifyNotice(I18n.t("download_cancelled"));
        } catch (PlaybackUnavailableException e) {
            String msg = e.reason == PlaybackUnavailableException.Reason.FREE
                    ? I18n.t("online_playback_free")
                    : I18n.t("online_playback_blocked");
            notifyNotice(msg);
        } catch (SessionUnavailableException e) {
            notifyNotice(I18n.t("online_session_unavailable"));
        } catch (Exception e) {
            Log.w(TAG, "Error descargando " + track.title, e);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            notifyNotice(I18n.t("download_error", msg));
        } finally {
            convertingKeys.remove(track.pageUrl);
            deleteQuietly(partial);
            deleteQuietly(processed);
            DownloadQueue.end(job);
            notifyStateChanged();
        }
    }

    private static void moveOrCopy(@NonNull Path src, @NonNull Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Distinto sistema de archivos: copiar y borrar origen.
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(src);
        }
    }

    private static void deleteQuietly(@Nullable Path p) {
        if (p == null) return;
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    @Nullable
    static byte[] fetchCoverJpeg(@NonNull String url) {
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", HttpClientProvider.userAgent())
                .build();
        try (Response resp = HttpClientProvider.getSharedClient().newCall(req).execute()) {
            ResponseBody body = resp.body();
            if (!resp.isSuccessful() || body == null) return null;
            return squareJpeg(body.bytes());
        } catch (Exception e) {
            Log.w(TAG, "No se pudo descargar carátula: " + e.getMessage());
            return null;
        }
    }

    @Nullable
    static byte[] squareJpeg(@NonNull byte[] raw) {
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(raw));
            if (src == null) return null;
            int w = src.getWidth();
            int h = src.getHeight();
            int side = Math.min(w, h);
            int target = Math.min(side, 720);
            BufferedImage out = new BufferedImage(target, target, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(src, 0, 0, target, target,
                        (w - side) / 2, (h - side) / 2,
                        (w + side) / 2, (h + side) / 2, null);
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!ImageIO.write(out, "jpg", baos)) return null;
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private void notifyStateChanged() {
        dispatch(() -> {
            for (Listener l : listeners) l.onStateChanged();
        });
    }

    private void notifyNotice(@NonNull String msg) {
        dispatch(() -> {
            for (Listener l : listeners) l.onNotice(msg);
        });
    }

    private void notifyCompleted(@NonNull Path file) {
        dispatch(() -> {
            for (Listener l : listeners) l.onDownloadCompleted(file);
        });
    }

    private static void dispatch(@NonNull Runnable r) {
        try {
            if (Platform.isFxApplicationThread()) r.run();
            else Platform.runLater(r);
        } catch (IllegalStateException ignored) {
            r.run();
        }
    }
}
