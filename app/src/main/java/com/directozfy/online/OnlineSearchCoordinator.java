package com.directozfy.online;

import com.directozfy.core.online.OnlineTrack;
import com.directozfy.spotify.SpotifySessionManager;
import com.directozfy.core.online.OnlineSearchProvider;
import com.directozfy.core.online.SearchThrottle;

import android.content.Context;

import androidx.annotation.NonNull;

import com.directozfy.settings.AppSettings;
import com.directozfy.core.spotify.SpotifySearchProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Búsqueda online por páginas sobre el proveedor activo (habilitado en {@link AppSettings}).
 */
public class OnlineSearchCoordinator {

    private static final long PROVIDER_TIMEOUT_SECONDS = 15L;

    public static final class SearchOutcome {
        @NonNull
        public final List<OnlineTrack> tracks;
        @NonNull
        public final List<String> errors;
        public final boolean noProvidersEnabled;
        /** Hay más resultados (solo con un proveedor preferido). */
        public boolean hasMore;

        public SearchOutcome(@NonNull List<OnlineTrack> tracks,
                             @NonNull List<String> errors,
                             boolean noProvidersEnabled) {
            this.tracks = Collections.unmodifiableList(tracks);
            this.errors = Collections.unmodifiableList(errors);
            this.noProvidersEnabled = noProvidersEnabled;
        }

        public boolean isTotalFailure() {
            return !noProvidersEnabled && tracks.isEmpty() && !errors.isEmpty();
        }
    }

    private final AppSettings settings;
    private final List<OnlineSearchProvider> allProviders;
    private final ExecutorService executor;
    private final boolean ownsExecutor;

    /** Texto de la interfaz para un 429 (lo pone la app; core solo lanza {@code RateLimitedException}). */
    private String rateLimitedText = "";

    public OnlineSearchCoordinator(@NonNull Context context) {
        this(new AppSettings(context), createDefaultProviders(context), null);
        this.rateLimitedText = context.getString(com.directozfy.R.string.online_search_limited);
    }

    public OnlineSearchCoordinator(@NonNull AppSettings settings,
                                   @NonNull List<OnlineSearchProvider> providers,
                                   ExecutorService executor) {
        this.settings = settings;
        this.allProviders = new ArrayList<>(providers);
        if (executor != null) {
            this.executor = executor;
            this.ownsExecutor = false;
        } else {
            this.executor = Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "directo-zfy-online-search");
                t.setDaemon(true);
                return t;
            });
            this.ownsExecutor = true;
        }
    }

    @NonNull
    public static List<OnlineSearchProvider> createDefaultProviders() {
        return Collections.emptyList();
    }

    @NonNull
    public static List<OnlineSearchProvider> createDefaultProviders(@NonNull Context context) {
        return Collections.singletonList(new SpotifySearchProvider(SpotifySessionManager.getInstance(context)));
    }

    /** {@code true} si hay más de un proveedor: solo entonces tiene sentido "otro proveedor". */
    public static boolean hasAlternatives(@NonNull Context context) {
        return createDefaultProviders(context).size() > 1;
    }

    /** Proveedor activo: el preferido si está habilitado; si no, el primero habilitado. */
    @androidx.annotation.Nullable
    private OnlineSearchProvider activeProvider() {
        String preferred = settings.getPreferredOnlineProvider();
        OnlineSearchProvider first = null;
        for (OnlineSearchProvider p : allProviders) {
            if (!settings.isOnlineProviderEnabled(p.getId())) continue;
            if (p.getId().equalsIgnoreCase(preferred)) return p;
            if (first == null) first = p;
        }
        return first;
    }

    private String lastQuery;
    private OnlineSearchProvider lastProvider;
    private int nextOffset;

    /** Primera página de resultados. Bloquea: llamar desde un hilo de fondo. */
    @NonNull
    public SearchOutcome search(@NonNull String query) {
        OnlineSearchProvider provider = activeProvider();
        if (provider == null) {
            return new SearchOutcome(Collections.emptyList(), Collections.emptyList(), true);
        }
        synchronized (this) {
            lastQuery = query;
            lastProvider = provider;
            nextOffset = 0;
        }
        return page(provider, query, 0);
    }

    /** Siguiente página de la última búsqueda ("Ver más"). Bloquea: llamar desde un hilo de fondo. */
    @NonNull
    public SearchOutcome searchMore() {
        OnlineSearchProvider provider;
        String query;
        int offset;
        synchronized (this) {
            provider = lastProvider;
            query = lastQuery;
            offset = nextOffset;
        }
        if (provider == null || query == null) {
            return new SearchOutcome(new ArrayList<>(), new ArrayList<>(), false);
        }
        return page(provider, query, offset);
    }

    @NonNull
    private SearchOutcome page(@NonNull OnlineSearchProvider provider, @NonNull String query, int offset) {
        List<OnlineTrack> list = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        try {
            list.addAll(executor.submit(() -> provider.search(query, offset))
                    .get(PROVIDER_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (Exception e) {
            Throwable root = e.getCause() != null ? e.getCause() : e;
            String msg = root instanceof com.directozfy.core.spotify.RateLimitedException
                    && !rateLimitedText.isEmpty() ? rateLimitedText : root.getMessage();
            if (msg == null || msg.trim().isEmpty()) msg = e.getClass().getSimpleName();
            String name = provider.getDisplayName();
            errors.add(name.isEmpty() ? msg : name + ": " + msg);
        }
        synchronized (this) {
            if (query.equals(lastQuery) && provider == lastProvider) {
                nextOffset = offset + list.size();
            }
        }
        SearchOutcome outcome = new SearchOutcome(list, errors, false);
        outcome.hasMore = list.size() >= SearchThrottle.PAGE_SIZE;
        return outcome;
    }

    @NonNull
    public List<OnlineTrack> searchOtherProviders(@NonNull String query, @NonNull String excludeProviderId,
                                                  int perProvider) {
        Map<OnlineSearchProvider, Future<List<OnlineTrack>>> futures = new LinkedHashMap<>();
        for (OnlineSearchProvider provider : allProviders) {
            if (provider.getId().equalsIgnoreCase(excludeProviderId)) continue;
            if (!settings.isOnlineProviderEnabled(provider.getId())) continue;
            futures.put(provider, executor.submit(() -> provider.search(query, 0)));
        }
        List<OnlineTrack> out = new ArrayList<>();
        for (Map.Entry<OnlineSearchProvider, Future<List<OnlineTrack>>> e : futures.entrySet()) {
            try {
                List<OnlineTrack> list = e.getValue().get(PROVIDER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (list == null) continue;
                for (int i = 0; i < list.size() && i < perProvider; i++) out.add(list.get(i));
            } catch (Exception ex) {
                e.getValue().cancel(true);
            }
        }
        return out;
    }

    public void shutdown() {
        if (ownsExecutor) {
            executor.shutdownNow();
        }
    }
}
