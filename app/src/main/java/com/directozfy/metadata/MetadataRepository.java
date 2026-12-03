package com.directozfy.metadata;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.library.LibraryScanner;
import com.directozfy.model.Song;
import com.directozfy.settings.AppSettings;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Orquesta el enriquecimiento de metadatos de canciones locales y USB en segundo plano
 * utilizando {@link MetadataCoordinator}, caché persistente en disco y las preferencias
 * configuradas en {@link AppSettings}.
 */
public class MetadataRepository {

    public static final double MIN_RELIABLE_CONFIDENCE = 0.65;
    private static final String CACHE_FILE_NAME = "metadata_cache_v1.json";
    private static final int MAX_PERSISTENT_ENTRIES = 500;
    private static final long POSITIVE_PERSIST_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long NEGATIVE_PERSIST_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final int MAX_LIBRARY_ENRICH_PER_SCAN = 40;

    public interface EnrichListener {
        void onSongEnriched(@NonNull Song updatedSong);
    }

    private final Context appContext;
    private final AppSettings settings;
    private final MetadataCoordinator coordinator;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-metadata");
        t.setDaemon(true);
        return t;
    });

    private final Object diskCacheLock = new Object();
    private final Map<String, CachedRecord> diskCache;
    private final Set<String> sessionCheckedUris =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicInteger libraryGeneration = new AtomicInteger(0);
    private volatile long lastKnownCacheClearedAt;

    public MetadataRepository(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.settings = new AppSettings(this.appContext);
        this.coordinator = new MetadataCoordinator(this.appContext);
        this.lastKnownCacheClearedAt = settings.getMetadataCacheClearedAt();
        this.diskCache = loadDiskCache(this.appContext);
        syncProviderPreferences();
    }

    /** Sincroniza las preferencias actuales de proveedores y limpia caché si el usuario la borró en Ajustes. */
    public void syncPreferences() {
        long clearedAt = settings.getMetadataCacheClearedAt();
        if (clearedAt > lastKnownCacheClearedAt) {
            lastKnownCacheClearedAt = clearedAt;
            clearAllCachesInMemory();
        }
        syncProviderPreferences();
    }

    private void syncProviderPreferences() {
        coordinator.setProviderEnabled(
                AppSettings.META_PROVIDER_SPOTIFY,
                settings.isMetadataProviderEnabled(AppSettings.META_PROVIDER_SPOTIFY));
    }

    /** Aplica caché local/persistente inmediata sin red para mostrar metadatos ya conocidos. */
    @NonNull
    public List<Song> applyCachedMetadata(@NonNull List<Song> songs) {
        long now = System.currentTimeMillis();
        List<Song> out = new ArrayList<>(songs.size());
        synchronized (diskCacheLock) {
            for (Song song : songs) {
                if (song.uri == null) {
                    out.add(song);
                    continue;
                }
                CachedRecord record = diskCache.get(song.uri.toString());
                if (record != null && record.expiresAtMs > now && record.hasData()) {
                    out.add(mergeTrustedRecord(song, record));
                } else {
                    out.add(song);
                }
            }
        }
        return out;
    }

    /** Inicia el enriquecimiento progresivo en segundo plano de canciones con datos incompletos. */
    public void enrichLibraryAsync(@NonNull List<Song> songs, @NonNull EnrichListener listener) {
        syncPreferences();
        final int generation = libraryGeneration.incrementAndGet();
        final List<Song> snapshot = new ArrayList<>(songs);

        backgroundExecutor.execute(() -> {
            int enrichedLookups = 0;
            for (Song song : snapshot) {
                if (generation != libraryGeneration.get() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (song.uri == null || "online".equals(song.source)) {
                    continue;
                }
                String key = song.uri.toString();
                if (!sessionCheckedUris.add(key)) {
                    continue;
                }

                Song current = song;
                if ("usb".equals(current.source)) {
                    Song tagged = LibraryScanner.extractLocalTags(appContext, current);
                    if (!sameDisplayFields(current, tagged)) {
                        current = tagged;
                        notifyEnriched(current, listener);
                    }
                }

                if (!settings.isAutoMetadataEnabled() || !current.needsMetadataEnrichment()) {
                    continue;
                }
                if (hasFreshCacheEntry(key)) {
                    continue;
                }
                if (enrichedLookups >= MAX_LIBRARY_ENRICH_PER_SCAN) {
                    continue;
                }
                if (!hasAnyMetadataProviderEnabled()) {
                    continue;
                }

                enrichedLookups++;
                Song updated = lookupAndApply(current);
                if (!sameDisplayFields(current, updated)) {
                    notifyEnriched(updated, listener);
                }
            }
        });
    }

    /** Prioriza la identificación de la canción actualmente en reproducción. */
    public void enrichSongPriority(@NonNull Song song, @NonNull EnrichListener listener) {
        if (song.uri == null || "online".equals(song.source)) {
            return;
        }
        syncPreferences();
        backgroundExecutor.execute(() -> {
            Song current = song;
            if ("usb".equals(current.source)) {
                Song tagged = LibraryScanner.extractLocalTags(appContext, current);
                if (!sameDisplayFields(current, tagged)) {
                    current = tagged;
                    notifyEnriched(current, listener);
                }
            }

            if (!settings.isAutoMetadataEnabled() || !current.needsMetadataEnrichment()) {
                return;
            }
            String key = current.uri.toString();
            if (hasFreshCacheEntry(key) || !hasAnyMetadataProviderEnabled()) {
                return;
            }
            Song updated = lookupAndApply(current);
            if (!sameDisplayFields(current, updated)) {
                notifyEnriched(updated, listener);
            }
        });
    }

    @NonNull
    private Song lookupAndApply(@NonNull Song song) {
        if (song.uri == null) {
            return song;
        }
        String cacheKey = song.uri.toString();
        MetadataResult result = coordinator.lookup(song);
        Song updated = applyReliableMatch(song, result);

        long now = System.currentTimeMillis();
        if (result != null && result.getConfidence() >= MIN_RELIABLE_CONFIDENCE) {
            CachedRecord record = new CachedRecord(
                    updated.title,
                    updated.artist,
                    updated.album,
                    updated.durationMs,
                    updated.artworkUrl,
                    now + POSITIVE_PERSIST_TTL_MS);
            saveDiskCacheEntry(cacheKey, record);
        } else {
            saveDiskCacheEntry(cacheKey, new CachedRecord(null, null, null, 0L, null,
                    now + NEGATIVE_PERSIST_TTL_MS));
        }
        return updated;
    }

    /**
     * Aplica un {@link MetadataResult} únicamente si supera el umbral de confianza y sin
     * sobrescribir metadatos válidos existentes en la canción.
     */
    @NonNull
    public static Song applyReliableMatch(@NonNull Song original, @Nullable MetadataResult match) {
        if (match == null || match.getConfidence() < MIN_RELIABLE_CONFIDENCE) {
            return original;
        }
        String newTitle = Song.isUnknownTitle(original.title) ? match.getTitle() : null;
        String newArtist = Song.isUnknownArtist(original.artist) ? match.getArtist() : null;
        String newAlbum = Song.isUnknownAlbum(original.album) ? match.getAlbum() : null;
        long newDuration = original.durationMs <= 0L ? match.getDurationMs() : 0L;
        String newArtwork = original.artworkUrl == null ? match.getArtworkUrl() : null;
        return original.withMetadata(newTitle, newArtist, newAlbum, newDuration, newArtwork);
    }

    public void clearCache() {
        clearAllCachesInMemory();
        clearPersistentCache(appContext);
        settings.markMetadataCacheCleared();
        lastKnownCacheClearedAt = settings.getMetadataCacheClearedAt();
    }

    public static void clearPersistentCache(@NonNull Context context) {
        File file = new File(context.getApplicationContext().getCacheDir(), CACHE_FILE_NAME);
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    public void shutdown() {
        libraryGeneration.incrementAndGet();
        backgroundExecutor.shutdownNow();
        coordinator.shutdown();
    }

    private void clearAllCachesInMemory() {
        coordinator.clearCache();
        coordinator.resetAllCircuitBreakers();
        sessionCheckedUris.clear();
        synchronized (diskCacheLock) {
            diskCache.clear();
        }
    }

    private boolean hasAnyMetadataProviderEnabled() {
        return settings.isMetadataProviderEnabled(AppSettings.META_PROVIDER_SPOTIFY);
    }

    private boolean hasFreshCacheEntry(@NonNull String uriKey) {
        long now = System.currentTimeMillis();
        synchronized (diskCacheLock) {
            CachedRecord record = diskCache.get(uriKey);
            return record != null && record.expiresAtMs > now;
        }
    }

    @NonNull
    private static Song mergeTrustedRecord(@NonNull Song song, @NonNull CachedRecord record) {
        String newTitle = Song.isUnknownTitle(song.title) ? record.title : null;
        String newArtist = Song.isUnknownArtist(song.artist) ? record.artist : null;
        String newAlbum = Song.isUnknownAlbum(song.album) ? record.album : null;
        long newDuration = song.durationMs <= 0L ? record.durationMs : 0L;
        String newArtwork = song.artworkUrl == null ? record.artworkUrl : null;
        return song.withMetadata(newTitle, newArtist, newAlbum, newDuration, newArtwork);
    }

    private static boolean sameDisplayFields(@NonNull Song a, @NonNull Song b) {
        return a.title.equals(b.title)
                && a.artist.equals(b.artist)
                && a.album.equals(b.album)
                && a.durationMs == b.durationMs
                && ((a.artworkUrl == null && b.artworkUrl == null)
                || (a.artworkUrl != null && a.artworkUrl.equals(b.artworkUrl)));
    }

    private void notifyEnriched(@NonNull Song updatedSong, @NonNull EnrichListener listener) {
        mainHandler.post(() -> listener.onSongEnriched(updatedSong));
    }

    private void saveDiskCacheEntry(@NonNull String key, @NonNull CachedRecord record) {
        synchronized (diskCacheLock) {
            diskCache.put(key, record);
            persistDiskCacheLocked();
        }
    }

    private void persistDiskCacheLocked() {
        File file = new File(appContext.getCacheDir(), CACHE_FILE_NAME);
        try {
            JSONObject root = new JSONObject();
            long now = System.currentTimeMillis();
            for (Map.Entry<String, CachedRecord> entry : diskCache.entrySet()) {
                CachedRecord rec = entry.getValue();
                if (rec == null || rec.expiresAtMs <= now) continue;
                JSONObject obj = new JSONObject();
                if (rec.title != null) obj.put("t", rec.title);
                if (rec.artist != null) obj.put("a", rec.artist);
                if (rec.album != null) obj.put("al", rec.album);
                if (rec.durationMs > 0L) obj.put("d", rec.durationMs);
                if (rec.artworkUrl != null) obj.put("art", rec.artworkUrl);
                obj.put("exp", rec.expiresAtMs);
                root.put(entry.getKey(), obj);
            }
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file), StandardCharsets.UTF_8)) {
                writer.write(root.toString());
            }
        } catch (Exception ignored) {
            // La caché persistente es best-effort; no interrumpe la app.
        }
    }

    @NonNull
    private static Map<String, CachedRecord> loadDiskCache(@NonNull Context context) {
        Map<String, CachedRecord> map = new LinkedHashMap<String, CachedRecord>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedRecord> eldest) {
                return size() > MAX_PERSISTENT_ENTRIES;
            }
        };
        File file = new File(context.getCacheDir(), CACHE_FILE_NAME);
        if (!file.exists()) {
            return map;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            JSONObject root = new JSONObject(sb.toString());
            long now = System.currentTimeMillis();
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject obj = root.optJSONObject(key);
                if (obj == null) continue;
                long exp = obj.optLong("exp", 0L);
                if (exp <= now) continue;
                map.put(key, new CachedRecord(
                        obj.optString("t", null),
                        obj.optString("a", null),
                        obj.optString("al", null),
                        obj.optLong("d", 0L),
                        obj.optString("art", null),
                        exp));
            }
        } catch (Exception ignored) {
            // Si la caché en disco está corrupta, se ignora y se reconstruye.
        }
        return map;
    }

    private static final class CachedRecord {
        @Nullable final String title;
        @Nullable final String artist;
        @Nullable final String album;
        final long durationMs;
        @Nullable final String artworkUrl;
        final long expiresAtMs;

        CachedRecord(@Nullable String title,
                     @Nullable String artist,
                     @Nullable String album,
                     long durationMs,
                     @Nullable String artworkUrl,
                     long expiresAtMs) {
            this.title = emptyToNull(title);
            this.artist = emptyToNull(artist);
            this.album = emptyToNull(album);
            this.durationMs = Math.max(0L, durationMs);
            this.artworkUrl = emptyToNull(artworkUrl);
            this.expiresAtMs = expiresAtMs;
        }

        boolean hasData() {
            return title != null || artist != null || album != null || durationMs > 0L || artworkUrl != null;
        }

        @Nullable
        private static String emptyToNull(@Nullable String s) {
            if (s == null) return null;
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }
}
