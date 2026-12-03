package com.directozfy.metadata;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Circuit Breaker persistente (vía {@link SharedPreferences}) por proveedor de metadatos.
 *
 * <p>Política de suspensión:
 * <ul>
 *   <li>3 fallos consecutivos: suspensión de 24 horas.</li>
 *   <li>Fallos anteriores (1 o 2 consecutivos): suspensión de 1 hora.</li>
 *   <li>HTTP 403: suspensión preventiva inmediata de 24 horas.</li>
 *   <li>HTTP 429: respeta la cabecera {@code Retry-After} si está disponible; de lo contrario aplica la regla estándar.</li>
 *   <li>HTTP 503: suspensión temporal ({@code Retry-After} si viene informado o 15 minutos; 24 horas al alcanzar 3 fallos consecutivos).</li>
 *   <li>Recuperación: al expirar la suspensión pasa a {@link State#HALF_OPEN} y permite una única solicitud de prueba.</li>
 * </ul>
 */
public class ProviderCircuitBreaker {

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public interface Clock {
        long currentTimeMillis();
    }

    public static final String DEFAULT_PREFS_NAME = "directo_zfy_metadata_cb";

    public static final long SUSPENSION_ONE_HOUR_MS = 60L * 60L * 1000L;
    public static final long SUSPENSION_24_HOURS_MS = 24L * 60L * 60L * 1000L;
    public static final long SUSPENSION_503_TEMPORARY_MS = 15L * 60L * 1000L;
    public static final int CONSECUTIVE_FAILURES_FOR_24H = 3;

    private static final String KEY_STATE = "state";
    private static final String KEY_CONSECUTIVE_FAILURES = "consecutive_failures";
    private static final String KEY_TOTAL_REQUESTS = "total_requests";
    private static final String KEY_SUCCESS_COUNT = "success_count";
    private static final String KEY_FAILURE_COUNT = "failure_count";
    private static final String KEY_AVG_LATENCY_MS = "avg_latency_ms";
    private static final String KEY_LAST_SUCCESS_MS = "last_success_ms";
    private static final String KEY_LAST_FAILURE_MS = "last_failure_ms";
    private static final String KEY_OPEN_UNTIL_MS = "open_until_ms";
    private static final String KEY_LAST_HTTP_STATUS = "last_http_status";
    private static final String KEY_LAST_ERROR = "last_error";

    @NonNull
    private final String providerName;
    @NonNull
    private final String keyPrefix;
    @Nullable
    private final SharedPreferences prefs;
    @NonNull
    private final Clock clock;
    private final Object lock = new Object();

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private long totalRequests = 0L;
    private long successCount = 0L;
    private long failureCount = 0L;
    private long averageLatencyMs = 0L;
    private long lastSuccessTimeMs = 0L;
    private long lastFailureTimeMs = 0L;
    private long openUntilTimeMs = 0L;
    private int lastHttpStatus = 0;
    @Nullable
    private String lastError = null;
    private boolean probeInFlight = false;

    public ProviderCircuitBreaker(@NonNull Context context, @NonNull String providerName) {
        this(context.getApplicationContext().getSharedPreferences(DEFAULT_PREFS_NAME, Context.MODE_PRIVATE),
                providerName,
                System::currentTimeMillis);
    }

    public ProviderCircuitBreaker(@Nullable SharedPreferences prefs, @NonNull String providerName) {
        this(prefs, providerName, System::currentTimeMillis);
    }

    public ProviderCircuitBreaker(@Nullable SharedPreferences prefs,
                                  @NonNull String providerName,
                                  @NonNull Clock clock) {
        this.prefs = prefs;
        this.providerName = providerName;
        this.keyPrefix = "cb_" + sanitizeKey(providerName) + "_";
        this.clock = clock;
        loadState();
    }

    @NonNull
    public String getProviderName() {
        return providerName;
    }

    /**
     * Indica sin mutar estado si el circuito bloquea solicitudes actualmente
     * (circuito abierto vigente o prueba HALF_OPEN ya en curso).
     */
    boolean isCurrentlyBlocked() {
        synchronized (lock) {
            long now = clock.currentTimeMillis();
            if (state == State.OPEN) {
                return now < openUntilTimeMs;
            }
            return state == State.HALF_OPEN && probeInFlight;
        }
    }

    /**
     * Evalúa si el circuito permite ejecutar una solicitud en este momento.
     * Si el periodo de suspensión expiró, transiciona a {@link State#HALF_OPEN}
     * y autoriza una única solicitud de prueba.
     */
    public boolean allowRequest() {
        synchronized (lock) {
            long now = clock.currentTimeMillis();
            if (state == State.CLOSED) {
                return true;
            }
            if (state == State.OPEN) {
                if (now >= openUntilTimeMs) {
                    state = State.HALF_OPEN;
                    probeInFlight = true;
                    saveState();
                    return true;
                }
                return false;
            }
            // HALF_OPEN: solo una solicitud de prueba simultánea.
            if (!probeInFlight) {
                probeInFlight = true;
                return true;
            }
            return false;
        }
    }

    /**
     * Libera el permiso de solicitud de prueba si se abortó antes de ejecutarse
     * (por ejemplo, por interrupción del hilo en el rate limiter).
     */
    public void cancelPendingProbe() {
        synchronized (lock) {
            if (state == State.HALF_OPEN) {
                probeInFlight = false;
            }
        }
    }

    /**
     * Registra una respuesta válida del proveedor y cierra el circuito si estaba en prueba.
     */
    public void recordSuccess(long latencyMs) {
        synchronized (lock) {
            long now = clock.currentTimeMillis();
            totalRequests++;
            successCount++;
            consecutiveFailures = 0;
            lastSuccessTimeMs = now;
            lastHttpStatus = 200;
            lastError = null;
            openUntilTimeMs = 0L;
            probeInFlight = false;
            state = State.CLOSED;
            updateAverageLatencyLocked(latencyMs);
            saveState();
        }
    }

    /**
     * Registra un fallo del proveedor y aplica la duración de suspensión correspondiente.
     */
    public void recordFailure(@Nullable Throwable error, long latencyMs) {
        synchronized (lock) {
            long now = clock.currentTimeMillis();
            totalRequests++;
            failureCount++;
            consecutiveFailures++;
            lastFailureTimeMs = now;
            probeInFlight = false;
            updateAverageLatencyLocked(latencyMs);

            int httpStatus = 0;
            long retryAfterMs = -1L;
            if (error instanceof MetadataProvider.HttpStatusException) {
                MetadataProvider.HttpStatusException httpEx =
                        (MetadataProvider.HttpStatusException) error;
                httpStatus = httpEx.getStatusCode();
                retryAfterMs = httpEx.parseRetryAfterMs(now);
            }

            lastHttpStatus = httpStatus;
            lastError = error != null && error.getMessage() != null
                    ? error.getMessage()
                    : (error != null ? error.getClass().getSimpleName() : "Error desconocido");

            long suspensionMs = computeSuspensionMs(httpStatus, retryAfterMs, consecutiveFailures);
            state = State.OPEN;
            openUntilTimeMs = suspensionMs > Long.MAX_VALUE - now
                    ? Long.MAX_VALUE
                    : now + suspensionMs;
            saveState();
        }
    }

    /** Reinicia manualmente el circuit breaker a estado {@link State#CLOSED}. */
    public void reset() {
        synchronized (lock) {
            state = State.CLOSED;
            consecutiveFailures = 0;
            openUntilTimeMs = 0L;
            lastHttpStatus = 0;
            lastError = null;
            probeInFlight = false;
            saveState();
        }
    }

    @NonNull
    public State getState() {
        synchronized (lock) {
            refreshTransitionIfExpiredLocked(clock.currentTimeMillis());
            return state;
        }
    }

    @NonNull
    public ProviderHealth getHealth() {
        synchronized (lock) {
            long now = clock.currentTimeMillis();
            refreshTransitionIfExpiredLocked(now);

            ProviderHealth.Status status;
            if (state == State.OPEN) {
                status = ProviderHealth.Status.UNHEALTHY;
            } else if (state == State.HALF_OPEN || consecutiveFailures > 0) {
                status = ProviderHealth.Status.DEGRADED;
            } else {
                status = ProviderHealth.Status.HEALTHY;
            }

            return new ProviderHealth(
                    providerName,
                    status,
                    state,
                    totalRequests,
                    successCount,
                    failureCount,
                    consecutiveFailures,
                    averageLatencyMs,
                    lastSuccessTimeMs,
                    lastFailureTimeMs,
                    openUntilTimeMs,
                    lastHttpStatus,
                    lastError
            );
        }
    }

    static long computeSuspensionMs(int httpStatus, long retryAfterMs, int consecutiveFailures) {
        if (httpStatus == 403) {
            return SUSPENSION_24_HOURS_MS;
        }
        if (httpStatus == 429) {
            long base = retryAfterMs > 0L ? retryAfterMs : SUSPENSION_ONE_HOUR_MS;
            if (consecutiveFailures >= CONSECUTIVE_FAILURES_FOR_24H) {
                return Math.max(SUSPENSION_24_HOURS_MS, base);
            }
            return base;
        }
        if (consecutiveFailures >= CONSECUTIVE_FAILURES_FOR_24H) {
            if (httpStatus == 503 && retryAfterMs > SUSPENSION_24_HOURS_MS) {
                return retryAfterMs;
            }
            return SUSPENSION_24_HOURS_MS;
        }
        if (httpStatus == 503) {
            return retryAfterMs > 0L ? retryAfterMs : SUSPENSION_503_TEMPORARY_MS;
        }
        return SUSPENSION_ONE_HOUR_MS;
    }

    private void refreshTransitionIfExpiredLocked(long nowMs) {
        if (state == State.OPEN && nowMs >= openUntilTimeMs) {
            state = State.HALF_OPEN;
            probeInFlight = false;
            saveState();
        }
    }

    private void updateAverageLatencyLocked(long latencyMs) {
        if (latencyMs < 0L) {
            return;
        }
        if (totalRequests <= 1L) {
            averageLatencyMs = latencyMs;
        } else {
            averageLatencyMs = ((averageLatencyMs * (totalRequests - 1L)) + latencyMs) / totalRequests;
        }
    }

    private void loadState() {
        if (prefs == null) {
            return;
        }
        synchronized (lock) {
            String savedState = prefs.getString(keyPrefix + KEY_STATE, State.CLOSED.name());
            try {
                state = State.valueOf(savedState);
            } catch (IllegalArgumentException ignored) {
                state = State.CLOSED;
            }
            consecutiveFailures = prefs.getInt(keyPrefix + KEY_CONSECUTIVE_FAILURES, 0);
            totalRequests = prefs.getLong(keyPrefix + KEY_TOTAL_REQUESTS, 0L);
            successCount = prefs.getLong(keyPrefix + KEY_SUCCESS_COUNT, 0L);
            failureCount = prefs.getLong(keyPrefix + KEY_FAILURE_COUNT, 0L);
            averageLatencyMs = prefs.getLong(keyPrefix + KEY_AVG_LATENCY_MS, 0L);
            lastSuccessTimeMs = prefs.getLong(keyPrefix + KEY_LAST_SUCCESS_MS, 0L);
            lastFailureTimeMs = prefs.getLong(keyPrefix + KEY_LAST_FAILURE_MS, 0L);
            openUntilTimeMs = prefs.getLong(keyPrefix + KEY_OPEN_UNTIL_MS, 0L);
            lastHttpStatus = prefs.getInt(keyPrefix + KEY_LAST_HTTP_STATUS, 0);
            lastError = prefs.getString(keyPrefix + KEY_LAST_ERROR, null);
            probeInFlight = false;

            long now = clock.currentTimeMillis();
            if (state == State.OPEN && now >= openUntilTimeMs) {
                state = State.HALF_OPEN;
            }
        }
    }

    private void saveState() {
        if (prefs == null) {
            return;
        }
        prefs.edit()
                .putString(keyPrefix + KEY_STATE, state.name())
                .putInt(keyPrefix + KEY_CONSECUTIVE_FAILURES, consecutiveFailures)
                .putLong(keyPrefix + KEY_TOTAL_REQUESTS, totalRequests)
                .putLong(keyPrefix + KEY_SUCCESS_COUNT, successCount)
                .putLong(keyPrefix + KEY_FAILURE_COUNT, failureCount)
                .putLong(keyPrefix + KEY_AVG_LATENCY_MS, averageLatencyMs)
                .putLong(keyPrefix + KEY_LAST_SUCCESS_MS, lastSuccessTimeMs)
                .putLong(keyPrefix + KEY_LAST_FAILURE_MS, lastFailureTimeMs)
                .putLong(keyPrefix + KEY_OPEN_UNTIL_MS, openUntilTimeMs)
                .putInt(keyPrefix + KEY_LAST_HTTP_STATUS, lastHttpStatus)
                .putString(keyPrefix + KEY_LAST_ERROR, lastError)
                .apply();
    }

    @NonNull
    private static String sanitizeKey(@NonNull String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }
}
