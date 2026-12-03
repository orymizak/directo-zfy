package com.directozfy.metadata;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Instantánea inmutable del estado de salud y métricas de un {@link MetadataProvider}.
 */
public final class ProviderHealth {

    public enum Status {
        /** Operativo y sin fallos activos. */
        HEALTHY,
        /** En estado HALF_OPEN (pendiente o ejecutando solicitud de prueba) o con fallos previos. */
        DEGRADED,
        /** Suspendido temporalmente por el circuit breaker (circuito OPEN). */
        UNHEALTHY
    }

    @NonNull
    private final String providerName;
    @NonNull
    private final Status status;
    @NonNull
    private final ProviderCircuitBreaker.State circuitState;
    private final long totalRequests;
    private final long successCount;
    private final long failureCount;
    private final int consecutiveFailures;
    private final long averageLatencyMs;
    private final long lastSuccessTimeMs;
    private final long lastFailureTimeMs;
    private final long openUntilTimeMs;
    private final int lastHttpStatus;
    @Nullable
    private final String lastError;

    public ProviderHealth(@NonNull String providerName,
                          @NonNull Status status,
                          @NonNull ProviderCircuitBreaker.State circuitState,
                          long totalRequests,
                          long successCount,
                          long failureCount,
                          int consecutiveFailures,
                          long averageLatencyMs,
                          long lastSuccessTimeMs,
                          long lastFailureTimeMs,
                          long openUntilTimeMs,
                          int lastHttpStatus,
                          @Nullable String lastError) {
        this.providerName = providerName;
        this.status = status;
        this.circuitState = circuitState;
        this.totalRequests = totalRequests;
        this.successCount = successCount;
        this.failureCount = failureCount;
        this.consecutiveFailures = consecutiveFailures;
        this.averageLatencyMs = averageLatencyMs;
        this.lastSuccessTimeMs = lastSuccessTimeMs;
        this.lastFailureTimeMs = lastFailureTimeMs;
        this.openUntilTimeMs = openUntilTimeMs;
        this.lastHttpStatus = lastHttpStatus;
        this.lastError = lastError;
    }

    @NonNull
    public String getProviderName() {
        return providerName;
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    @NonNull
    public ProviderCircuitBreaker.State getCircuitState() {
        return circuitState;
    }

    public long getTotalRequests() {
        return totalRequests;
    }

    public long getSuccessCount() {
        return successCount;
    }

    public long getFailureCount() {
        return failureCount;
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures;
    }

    public long getAverageLatencyMs() {
        return averageLatencyMs;
    }

    public long getLastSuccessTimeMs() {
        return lastSuccessTimeMs;
    }

    public long getLastFailureTimeMs() {
        return lastFailureTimeMs;
    }

    public long getOpenUntilTimeMs() {
        return openUntilTimeMs;
    }

    public int getLastHttpStatus() {
        return lastHttpStatus;
    }

    @Nullable
    public String getLastError() {
        return lastError;
    }

    /** Indica si el proveedor acepta tráfico (incluye solicitud de prueba en HALF_OPEN). */
    public boolean isAvailable() {
        return circuitState != ProviderCircuitBreaker.State.OPEN;
    }

    /** Tasa de éxito acumulada en [0.0, 1.0]. */
    public double getSuccessRate() {
        if (totalRequests <= 0) {
            return 1.0;
        }
        return (double) successCount / (double) totalRequests;
    }

    /** Milisegundos restantes de suspensión si el circuito está OPEN. */
    public long getCooldownRemainingMs(long nowMs) {
        if (circuitState != ProviderCircuitBreaker.State.OPEN) {
            return 0L;
        }
        return Math.max(0L, openUntilTimeMs - nowMs);
    }

    @NonNull
    @Override
    public String toString() {
        return "ProviderHealth{"
                + "providerName='" + providerName + '\''
                + ", status=" + status
                + ", circuitState=" + circuitState
                + ", totalRequests=" + totalRequests
                + ", successCount=" + successCount
                + ", failureCount=" + failureCount
                + ", consecutiveFailures=" + consecutiveFailures
                + ", averageLatencyMs=" + averageLatencyMs
                + ", lastHttpStatus=" + lastHttpStatus
                + ", lastError='" + lastError + '\''
                + '}';
    }
}
