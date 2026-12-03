package com.directozfy.metadata;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.model.Song;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinador central de identificación y enriquecimiento de metadatos musicales.
 *
 * <p>Responsabilidades:
 * <ul>
 *   <li>Orquestar consultas ordenadas por prioridad (MusicBrainz → iTunes → Deezer) con fallback.</li>
 *   <li>Aplicar rate limiting independiente y circuit breaker persistente por proveedor.</li>
 *   <li>Mantener caché en memoria (LRU con TTL) y deduplicar consultas simultáneas idénticas.</li>
 *   <li>Completar campos faltantes (por ejemplo portada) usando proveedores de respaldo si es necesario.</li>
 * </ul>
 */
public class MetadataCoordinator {

    private static final String TAG = "MetadataCoordinator";

    public static final int DEFAULT_CACHE_MAX_ENTRIES = 500;
    public static final long DEFAULT_POSITIVE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L; // 6 horas
    public static final long DEFAULT_NEGATIVE_CACHE_TTL_MS = 10L * 60L * 1000L;     // 10 minutos
    private static final long CACHE_DURATION_BUCKET_MS = 5_000L;

    public interface LookupCallback {
        void onResult(@Nullable MetadataResult result);
    }

    private static final class ProviderSlot {
        final MetadataProvider provider;
        final ProviderCircuitBreaker circuitBreaker;
        final Object requestLock = new Object();

        ProviderSlot(MetadataProvider provider, ProviderCircuitBreaker circuitBreaker) {
            this.provider = provider;
            this.circuitBreaker = circuitBreaker;
        }
    }

    private static final class CacheEntry {
        @Nullable
        final MetadataResult result;
        final long expiresAtMs;

        CacheEntry(@Nullable MetadataResult result, long expiresAtMs) {
            this.result = result;
            this.expiresAtMs = expiresAtMs;
        }

        boolean isExpired(long nowMs) {
            return nowMs >= expiresAtMs;
        }
    }

    private final List<ProviderSlot> providerSlots;
    private final Map<String, CacheEntry> cache;
    private final ConcurrentHashMap<String, CompletableFuture<MetadataResult>> inFlightLookups =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> providerEnabledMap =
            new ConcurrentHashMap<>();
    private final Object cacheLock = new Object();
    private final ExecutorService executorService;
    private final boolean ownsExecutor;
    private final long positiveCacheTtlMs;
    private final long negativeCacheTtlMs;
    private final boolean enrichPartialResults;

    /** Crea un coordinador con los proveedores públicos por defecto y persistencia en SharedPreferences. */
    public MetadataCoordinator(@NonNull Context context) {
        this(
                context.getApplicationContext().getSharedPreferences(
                        ProviderCircuitBreaker.DEFAULT_PREFS_NAME, Context.MODE_PRIVATE),
                createDefaultProviders(context),
                null,
                DEFAULT_CACHE_MAX_ENTRIES,
                DEFAULT_POSITIVE_CACHE_TTL_MS,
                DEFAULT_NEGATIVE_CACHE_TTL_MS,
                true
        );
    }

    /** Constructor configurable para pruebas o inyección de proveedores/SharedPreferences. */
    public MetadataCoordinator(@Nullable SharedPreferences circuitBreakerPrefs,
                               @NonNull List<MetadataProvider> providers,
                               @Nullable ExecutorService executorService,
                               int maxCacheEntries,
                               long positiveCacheTtlMs,
                               long negativeCacheTtlMs,
                               boolean enrichPartialResults) {
        List<MetadataProvider> sorted = new ArrayList<>(providers);
        Collections.sort(sorted, Comparator.comparingInt(MetadataProvider::getPriority));

        List<ProviderSlot> slots = new ArrayList<>(sorted.size());
        for (MetadataProvider provider : sorted) {
            ProviderCircuitBreaker cb = new ProviderCircuitBreaker(
                    circuitBreakerPrefs, provider.getName());
            slots.add(new ProviderSlot(provider, cb));
        }
        this.providerSlots = Collections.unmodifiableList(slots);

        int capacity = Math.max(16, maxCacheEntries);
        this.cache = new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > capacity;
            }
        };

        if (executorService != null) {
            this.executorService = executorService;
            this.ownsExecutor = false;
        } else {
            this.executorService = createDefaultExecutor();
            this.ownsExecutor = true;
        }

        this.positiveCacheTtlMs = Math.max(0L, positiveCacheTtlMs);
        this.negativeCacheTtlMs = Math.max(0L, negativeCacheTtlMs);
        this.enrichPartialResults = enrichPartialResults;
    }

    @NonNull
    public static List<MetadataProvider> createDefaultProviders() {
        return Collections.emptyList();
    }

    @NonNull
    public static List<MetadataProvider> createDefaultProviders(@NonNull Context context) {
        return Collections.singletonList(new SpotifyMetadataProvider(context));
    }

    /** Busca metadatos para una canción del modelo local sin modificarla. */
    @Nullable
    public MetadataResult lookup(@NonNull Song song) {
        return lookup(song.title, song.artist, song.album, song.durationMs);
    }

    @Nullable
    public MetadataResult lookup(@Nullable String title,
                                 @Nullable String artist,
                                 @Nullable String album) {
        return lookup(title, artist, album, 0L);
    }

    /**
     * Ejecuta la búsqueda síncrona con caché, deduplicación de consultas en vuelo,
     * rate limiting por proveedor, circuit breaker persistente y fallback.
     */
    @Nullable
    public MetadataResult lookup(@Nullable String title,
                                 @Nullable String artist,
                                 @Nullable String album,
                                 long durationMs) {
        String cleanTitle = MetadataProvider.sanitizeQueryField(title);
        String cleanArtist = MetadataProvider.sanitizeQueryField(artist);
        String cleanAlbum = MetadataProvider.sanitizeQueryField(album);

        if (cleanTitle == null && cleanArtist == null && cleanAlbum == null) {
            return null;
        }

        String cacheKey = buildCacheKey(cleanTitle, cleanArtist, cleanAlbum, durationMs);
        CacheEntry cached = getCachedEntry(cacheKey);
        if (cached != null) {
            return cached.result;
        }

        CompletableFuture<MetadataResult> newFuture = new CompletableFuture<>();
        CompletableFuture<MetadataResult> existingFuture =
                inFlightLookups.putIfAbsent(cacheKey, newFuture);

        if (existingFuture != null) {
            try {
                return existingFuture.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Error) {
                    throw (Error) e.getCause();
                }
                return null;
            }
        }

        try {
            MetadataResult resolved = executeProviderPipeline(
                    cleanTitle, cleanArtist, cleanAlbum, durationMs, cacheKey);
            newFuture.complete(resolved);
            return resolved;
        } catch (RuntimeException e) {
            newFuture.complete(null);
            Log.e(TAG, "Error inesperado en búsqueda de metadatos", e);
            return null;
        } catch (Error e) {
            newFuture.completeExceptionally(e);
            throw e;
        } finally {
            inFlightLookups.remove(cacheKey, newFuture);
        }
    }

    /** Ejecuta la búsqueda de forma asíncrona devolviendo un {@link Future}. */
    @NonNull
    public Future<MetadataResult> lookupAsync(@NonNull Song song) {
        return lookupAsync(song.title, song.artist, song.album, song.durationMs, null);
    }

    /** Ejecuta la búsqueda de forma asíncrona con callback opcional. */
    @NonNull
    public Future<MetadataResult> lookupAsync(@Nullable String title,
                                              @Nullable String artist,
                                              @Nullable String album,
                                              long durationMs,
                                              @Nullable LookupCallback callback) {
        return executorService.submit(() -> {
            MetadataResult result = lookup(title, artist, album, durationMs);
            if (callback != null) {
                callback.onResult(result);
            }
            return result;
        });
    }

    @NonNull
    public List<ProviderHealth> getProvidersHealth() {
        List<ProviderHealth> healthList = new ArrayList<>(providerSlots.size());
        for (ProviderSlot slot : providerSlots) {
            healthList.add(slot.circuitBreaker.getHealth());
        }
        return Collections.unmodifiableList(healthList);
    }

    @Nullable
    public ProviderHealth getProviderHealth(@NonNull String providerName) {
        for (ProviderSlot slot : providerSlots) {
            if (slot.provider.getName().equalsIgnoreCase(providerName)) {
                return slot.circuitBreaker.getHealth();
            }
        }
        return null;
    }

    public void resetCircuitBreaker(@NonNull String providerName) {
        for (ProviderSlot slot : providerSlots) {
            if (slot.provider.getName().equalsIgnoreCase(providerName)) {
                slot.circuitBreaker.reset();
                return;
            }
        }
    }

    public void resetAllCircuitBreakers() {
        for (ProviderSlot slot : providerSlots) {
            slot.circuitBreaker.reset();
        }
    }

    public void clearCache() {
        synchronized (cacheLock) {
            cache.clear();
        }
    }

    public void setProviderEnabled(@NonNull String providerName, boolean enabled) {
        String key = providerName.toLowerCase(Locale.ROOT);
        Boolean previous = providerEnabledMap.put(key, enabled);
        if (previous == null || previous != enabled) {
            clearCache();
        }
    }

    public boolean isProviderEnabled(@NonNull String providerName) {
        Boolean enabled = providerEnabledMap.get(providerName.toLowerCase(Locale.ROOT));
        return enabled == null || enabled;
    }

    public void shutdown() {
        if (ownsExecutor) {
            executorService.shutdownNow();
        }
    }

    @Nullable
    private MetadataResult executeProviderPipeline(@Nullable String title,
                                                   @Nullable String artist,
                                                   @Nullable String album,
                                                   long durationMs,
                                                   @NonNull String cacheKey) {
        MetadataResult aggregated = null;
        boolean hadProviderErrorsOrSkips = false;
        boolean ranAtLeastOneProvider = false;

        for (ProviderSlot slot : providerSlots) {
            if (Thread.currentThread().isInterrupted()) {
                hadProviderErrorsOrSkips = true;
                break;
            }
            if (!isProviderEnabled(slot.provider.getName())) {
                continue;
            }
            if (!slot.provider.isAvailable() || slot.circuitBreaker.isCurrentlyBlocked()) {
                hadProviderErrorsOrSkips = true;
                continue;
            }

            boolean stopPipeline = false;
            synchronized (slot.requestLock) {
                if (Thread.currentThread().isInterrupted()) {
                    hadProviderErrorsOrSkips = true;
                    break;
                }
                if (!slot.circuitBreaker.allowRequest()) {
                    hadProviderErrorsOrSkips = true;
                    continue;
                }

                ranAtLeastOneProvider = true;
                long startMs = System.currentTimeMillis();
                try {
                    MetadataResult candidate = slot.provider.search(title, artist, album, durationMs);
                    long latencyMs = System.currentTimeMillis() - startMs;
                    slot.circuitBreaker.recordSuccess(latencyMs);

                    if (candidate != null && candidate.hasUsefulMetadata()) {
                        aggregated = aggregated == null
                                ? candidate
                                : aggregated.mergeWith(candidate);
                        if (aggregated.isComplete() || !enrichPartialResults) {
                            stopPipeline = true;
                        }
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        hadProviderErrorsOrSkips = true;
                        stopPipeline = true;
                    }
                } catch (InterruptedException e) {
                    slot.circuitBreaker.cancelPendingProbe();
                    Thread.currentThread().interrupt();
                    hadProviderErrorsOrSkips = true;
                    stopPipeline = true;
                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) {
                        slot.circuitBreaker.cancelPendingProbe();
                        hadProviderErrorsOrSkips = true;
                        stopPipeline = true;
                    } else {
                        long latencyMs = System.currentTimeMillis() - startMs;
                        slot.circuitBreaker.recordFailure(e, latencyMs);
                        hadProviderErrorsOrSkips = true;
                        Log.w(TAG, "Fallo en proveedor " + slot.provider.getName() + ": " + e.getMessage());
                    }
                }
            }
            if (stopPipeline) {
                break;
            }
        }

        if (aggregated != null && aggregated.hasUsefulMetadata()) {
            putCachedEntry(cacheKey, aggregated, positiveCacheTtlMs);
            return aggregated;
        }

        // Solo cachear ausencia de resultados cuando al menos un proveedor respondió sin errores.
        if (!hadProviderErrorsOrSkips && ranAtLeastOneProvider && negativeCacheTtlMs > 0L) {
            putCachedEntry(cacheKey, null, negativeCacheTtlMs);
        }
        return null;
    }

    @Nullable
    private CacheEntry getCachedEntry(@NonNull String cacheKey) {
        synchronized (cacheLock) {
            CacheEntry entry = cache.get(cacheKey);
            if (entry == null) {
                return null;
            }
            if (entry.isExpired(System.currentTimeMillis())) {
                cache.remove(cacheKey);
                return null;
            }
            return entry;
        }
    }

    private void putCachedEntry(@NonNull String cacheKey,
                                @Nullable MetadataResult result,
                                long ttlMs) {
        if (ttlMs <= 0L) {
            return;
        }
        long expiresAt = System.currentTimeMillis() + ttlMs;
        synchronized (cacheLock) {
            cache.put(cacheKey, new CacheEntry(result, expiresAt));
        }
    }

    @NonNull
    static String buildCacheKey(@Nullable String title,
                                @Nullable String artist,
                                @Nullable String album,
                                long durationMs) {
        long durationBucket = durationMs > 0L
                ? Math.round((double) durationMs / CACHE_DURATION_BUCKET_MS)
                : -1L;
        return MetadataProvider.normalizeText(title)
                + "|" + MetadataProvider.normalizeText(artist)
                + "|" + MetadataProvider.normalizeText(album)
                + "|" + durationBucket;
    }

    @NonNull
    private static ExecutorService createDefaultExecutor() {
        AtomicInteger counter = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "metadata-lookup-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newFixedThreadPool(2, factory);
    }
}
