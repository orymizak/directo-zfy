package com.directozfy.online;

import android.os.SystemClock;

/**
 * Ritmo de las búsquedas externas: como mucho una petición cada {@link #MIN_INTERVAL_MS}, y tras
 * un 429 ninguna hasta que pase el {@code Retry-After}. Así no se insiste contra el límite (lo que
 * lo alarga); la interfaz espera lo que indique {@link #waitMs()} y avisa al usuario.
 */
public final class SearchThrottle {

    /** Resultados por petición (búsqueda o "Ver más"). */
    public static final int PAGE_SIZE = 10;
    /** Separación mínima entre peticiones. */
    public static final long MIN_INTERVAL_MS = 4_000L;
    /** Espera máxima que la interfaz asume sola antes de rendirse y mostrar el error. */
    public static final long MAX_AUTO_WAIT_MS = 60_000L;

    private static final SearchThrottle INSTANCE = new SearchThrottle();

    private long nextAllowedAt;
    private boolean limited;

    private SearchThrottle() {
    }

    public static SearchThrottle get() {
        return INSTANCE;
    }

    /** Milisegundos hasta poder hacer la siguiente petición (0 = ya). */
    public synchronized long waitMs() {
        return Math.max(0L, nextAllowedAt - SystemClock.elapsedRealtime());
    }

    /** {@code true} si la espera actual viene de un 429 (límite de Spotify), no del ritmo propio. */
    public synchronized boolean isLimited() {
        return limited && waitMs() > 0;
    }

    /** Se va a enviar una petición. */
    public synchronized void onRequest() {
        long now = SystemClock.elapsedRealtime();
        nextAllowedAt = Math.max(nextAllowedAt, now + MIN_INTERVAL_MS);
        if (nextAllowedAt <= now + MIN_INTERVAL_MS) limited = false;
    }

    /** Spotify respondió 429: nada hasta que pasen {@code retryAfterSeconds}. */
    public synchronized void onRateLimited(int retryAfterSeconds) {
        nextAllowedAt = Math.max(nextAllowedAt,
                SystemClock.elapsedRealtime() + Math.max(1, retryAfterSeconds) * 1000L);
        limited = true;
    }
}
