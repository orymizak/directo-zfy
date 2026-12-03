package com.directozfy.metadata;

import androidx.annotation.NonNull;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Limitador de tasa independiente por proveedor.
 *
 * <p>Combina un intervalo mínimo entre solicitudes consecutivas y una ventana deslizante
 * de máximo {@code maxRequestsPerWindow} en {@code windowMs}, además de soporte para
 * retroceso temporal ({@link #applyBackoff(long)}) cuando un servidor lo solicita.
 */
public class ProviderRateLimiter {

    @NonNull
    private final String providerName;
    private final long minIntervalMs;
    private final int maxRequestsPerWindow;
    private final long windowMs;

    private final Object lock = new Object();
    private final Deque<Long> requestTimestamps = new ArrayDeque<>();
    private long lastRequestTimeMs = 0L;
    private long backoffUntilTimeMs = 0L;

    public ProviderRateLimiter(@NonNull String providerName,
                               long minIntervalMs,
                               int maxRequestsPerWindow,
                               long windowMs) {
        this.providerName = providerName;
        this.minIntervalMs = Math.max(0L, minIntervalMs);
        this.maxRequestsPerWindow = Math.max(1, maxRequestsPerWindow);
        this.windowMs = Math.max(1L, windowMs);
    }

    @NonNull
    public String getProviderName() {
        return providerName;
    }

    public long getMinIntervalMs() {
        return minIntervalMs;
    }

    public int getMaxRequestsPerWindow() {
        return maxRequestsPerWindow;
    }

    public long getWindowMs() {
        return windowMs;
    }

    /**
     * Adquiere un permiso respetando el intervalo mínimo, la ventana y cualquier backoff activo.
     */
    public void acquire() throws InterruptedException {
        acquire(Long.MAX_VALUE);
    }

    /**
     * Intenta adquirir un permiso esperando como máximo {@code maxWaitMs} milisegundos.
     *
     * @return {@code true} si se obtuvo permiso; {@code false} si el tiempo de espera excedería {@code maxWaitMs}.
     */
    public boolean acquire(long maxWaitMs) throws InterruptedException {
        long startMs = System.currentTimeMillis();
        long clampedMaxWait = Math.max(0L, maxWaitMs);
        long deadlineMs = (maxWaitMs == Long.MAX_VALUE || clampedMaxWait > Long.MAX_VALUE - startMs)
                ? Long.MAX_VALUE
                : startMs + clampedMaxWait;

        synchronized (lock) {
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Espera de rate limiter interrumpida para " + providerName);
                }

                long now = System.currentTimeMillis();
                pruneOldTimestamps(now);

                long waitMs = computeRequiredWaitMs(now);
                if (waitMs <= 0L) {
                    lastRequestTimeMs = now;
                    requestTimestamps.addLast(now);
                    return true;
                }

                if (deadlineMs != Long.MAX_VALUE && waitMs > deadlineMs - now) {
                    return false;
                }

                lock.wait(Math.min(waitMs, 60_000L));
            }
        }
    }

    /**
     * Intenta adquirir un permiso sin bloquear el hilo actual.
     */
    public boolean tryAcquire() {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            pruneOldTimestamps(now);
            if (computeRequiredWaitMs(now) > 0L) {
                return false;
            }
            lastRequestTimeMs = now;
            requestTimestamps.addLast(now);
            return true;
        }
    }

    /**
     * Aplica un retraso adicional (por ejemplo ante una cabecera {@code Retry-After} breve).
     */
    public void applyBackoff(long delayMs) {
        if (delayMs <= 0L) {
            return;
        }
        synchronized (lock) {
            long now = System.currentTimeMillis();
            long target = delayMs > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + delayMs;
            if (target > backoffUntilTimeMs) {
                backoffUntilTimeMs = target;
            }
        }
    }

    /** Tiempo estimado (ms) para el próximo permiso disponible. */
    public long getEstimatedWaitMs() {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            pruneOldTimestamps(now);
            return Math.max(0L, computeRequiredWaitMs(now));
        }
    }

    /** Reinicia el estado interno de timestamps y backoff. */
    public void reset() {
        synchronized (lock) {
            requestTimestamps.clear();
            lastRequestTimeMs = 0L;
            backoffUntilTimeMs = 0L;
            lock.notifyAll();
        }
    }

    private void pruneOldTimestamps(long nowMs) {
        long cutoff = nowMs - windowMs;
        while (!requestTimestamps.isEmpty() && requestTimestamps.peekFirst() <= cutoff) {
            requestTimestamps.removeFirst();
        }
    }

    private long computeRequiredWaitMs(long nowMs) {
        long waitForBackoff = backoffUntilTimeMs > nowMs ? backoffUntilTimeMs - nowMs : 0L;

        long waitForInterval = 0L;
        if (minIntervalMs > 0L && lastRequestTimeMs > 0L) {
            long nextAllowed = lastRequestTimeMs + minIntervalMs;
            if (nextAllowed > nowMs) {
                waitForInterval = nextAllowed - nowMs;
            }
        }

        long waitForWindow = 0L;
        if (requestTimestamps.size() >= maxRequestsPerWindow) {
            Long oldest = requestTimestamps.peekFirst();
            if (oldest != null) {
                long windowReady = oldest + windowMs;
                if (windowReady > nowMs) {
                    waitForWindow = windowReady - nowMs;
                }
            }
        }

        return Math.max(waitForBackoff, Math.max(waitForInterval, waitForWindow));
    }
}
