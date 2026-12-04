package com.directozfy.core.spotify;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.util.Log;
import com.spotify.Authentication;
import com.spotify.connectstate.Connect;
import com.spotify.metadata.Metadata;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import xyz.gianlu.librespot.audio.AudioKeyManager;
import xyz.gianlu.librespot.core.Session;
import xyz.gianlu.librespot.metadata.TrackId;

/**
 * Lo común de la sesión de Spotify en TV y escritorio: crearla con las credenciales guardadas,
 * revivirla cuando se cae ({@link #requireSession}) y comprobar si la cuenta puede reproducir
 * ({@link Playback}). Lo propio de cada plataforma (inicio de sesión, almacén, hilos de UI) queda
 * fuera: el almacén entra por {@link CredentialStore} y los cambios salen por {@link Listener}.
 */
public final class SessionKeeper implements SessionProvider {

    private static final String TAG = "SessionKeeper";

    public enum SessionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        RECONNECTING
    }

    /**
     * Si la cuenta puede reproducir: se comprueba al conectar pidiendo la clave de audio de una
     * canción conocida. Spotify la niega a las cuentas gratuitas y a muchas cuentas recientes
     * aunque sean Premium (librespot #1649; comprobado en la TV el 03-12-2026 con una gratuita).
     */
    public enum Playback {
        /** Sin sesión, o no se pudo comprobar (red, metadatos): no se bloquea a ciegas. */
        UNKNOWN,
        CHECKING,
        ALLOWED,
        /** Cuenta gratuita y Spotify negó la clave. */
        FREE,
        /** Cuenta Premium (u otra) y Spotify negó la clave. */
        BLOCKED
    }

    public interface Listener {
        /** Puede llamarse desde cualquier hilo; cada app lo pasa al suyo de UI. */
        void onSessionStateChanged(@NonNull SessionState state, @Nullable String username);
    }

    /** Canción de prueba (pública y estable) para pedir una clave de audio. */
    private static final String PROBE_TRACK = "4uLU6hMCjMI75M1A2tKUQC";
    /** Margen que se le da a la reconexión interna de librespot antes de crear otra sesión. */
    private static final long LIBRESPOT_RECONNECT_GRACE_MS = 6_000L;

    private final Session.Configuration sessionConfig;
    private final String deviceName;
    private final Connect.DeviceType deviceType;
    private final CredentialStore store;
    private final Executor executor;
    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-session-retry");
        t.setDaemon(true);
        return t;
    });

    private volatile Session activeSession;
    private volatile SessionState sessionState = SessionState.DISCONNECTED;
    private volatile Playback playback = Playback.UNKNOWN;
    /** Hay un intento de revivir la sesión en curso (evita crear varias en paralelo). */
    private final AtomicBoolean reviving = new AtomicBoolean(false);

    /**
     * @param executor ejecuta, en serie, la creación de sesiones (hilo propio de la app)
     */
    public SessionKeeper(@NonNull Session.Configuration sessionConfig, @NonNull String deviceName,
                         @NonNull Connect.DeviceType deviceType, @NonNull CredentialStore store,
                         @NonNull Executor executor, @NonNull Listener listener) {
        this.sessionConfig = sessionConfig;
        this.deviceName = deviceName;
        this.deviceType = deviceType;
        this.store = store;
        this.executor = executor;
        this.listener = listener;
    }

    // ---------------------------------------------------------------------------- estado

    @Nullable
    public Session getSession() {
        return activeSession;
    }

    @NonNull
    public SessionState getSessionState() {
        return sessionState;
    }

    public boolean isConnected() {
        Session s = activeSession;
        return s != null && s.isValid();
    }

    public boolean isReviving() {
        return reviving.get();
    }

    /** Resultado de la comprobación de reproducción de la sesión actual. */
    @NonNull
    public Playback getPlayback() {
        return isConnected() ? playback : Playback.UNKNOWN;
    }

    @Nullable
    @Override
    public PlaybackUnavailableException.Reason playbackUnavailable() {
        switch (getPlayback()) {
            case FREE:
                return PlaybackUnavailableException.Reason.FREE;
            case BLOCKED:
                return PlaybackUnavailableException.Reason.BLOCKED;
            default:
                return null;
        }
    }

    /**
     * {@code true} si la sesión conectada es de una cuenta gratuita (atributo {@code type} =
     * {@code free}). Sin sesión o sin el atributo, {@code false}: no se bloquea a ciegas.
     */
    public boolean isFreeAccount() {
        Session s = activeSession;
        if (s == null || !s.isValid()) return false;
        try {
            return "free".equalsIgnoreCase(s.getUserAttribute("type", ""));
        } catch (Exception e) {
            return false;
        }
    }

    private void notifyState(@NonNull SessionState state, @Nullable String username) {
        sessionState = state;
        listener.onSessionStateChanged(state, username);
    }

    // ---------------------------------------------------------------------------- conexión

    /**
     * Crea una sesión nueva con las credenciales guardadas. Si ya hay una válida, la devuelve. Si
     * falla y la anterior sigue reconectando, se conserva. Bloquea: llamar desde el executor.
     */
    @NonNull
    public Session connectStored() throws Exception {
        Session current = activeSession;
        if (current != null && current.isValid()) return current;
        Authentication.LoginCredentials creds = store.loadCredentials();
        if (creds == null) throw new IOException("No stored credentials");
        try {
            notifyState(current != null ? SessionState.RECONNECTING : SessionState.CONNECTING,
                    store.getSavedUsername());
            Session s = createSession(creds);
            onSessionAuthenticated(s);
            return s;
        } catch (Exception e) {
            Log.w(TAG, "Fallo al conectar con credenciales guardadas", e);
            Session still = activeSession;
            if (still != null && still.reconnecting()) {
                notifyState(SessionState.RECONNECTING, still.username());
            } else {
                notifyState(SessionState.DISCONNECTED, null);
            }
            throw e;
        }
    }

    /**
     * Devuelve una sesión válida y, si se cayó, intenta revivirla: primero espera a que librespot
     * reconecte por su cuenta y, si no lo logra, abre una sesión nueva con las credenciales
     * guardadas. Bloquea: no llamar desde el hilo de UI.
     *
     * @throws SessionUnavailableException si no hay credenciales o no se pudo conectar a tiempo
     */
    @NonNull
    @Override
    public Session requireSession(long timeoutMs) throws IOException {
        long deadline = now() + timeoutMs;
        Session s = activeSession;
        if (s != null && s.isValid()) return s;
        if (!store.hasCredentials() && s == null) throw new SessionUnavailableException();
        // 1) librespot ya está reconectando (red caída, equipo en reposo): se le da un margen.
        if (s != null && s.reconnecting()) {
            Session ok = waitForValid(Math.min(deadline, now() + LIBRESPOT_RECONNECT_GRACE_MS));
            if (ok != null) return ok;
        }
        // 2) Sesión nueva con las credenciales guardadas (una sola a la vez).
        if (store.hasCredentials()) reviveAsync("bajo demanda");
        Session ok = waitForValid(deadline);
        if (ok != null) return ok;
        throw new SessionUnavailableException();
    }

    /** Lanza (si no hay otro en curso) un intento de sesión nueva con las credenciales guardadas. */
    public void reviveAsync(@NonNull String why) {
        if (!reviving.compareAndSet(false, true)) return;
        Log.i(TAG, "Reviviendo la sesión de Spotify (" + why + ")");
        executor.execute(() -> {
            try {
                connectStored();
                Log.i(TAG, "Sesión de Spotify revivida");
            } catch (Exception e) {
                Log.w(TAG, "No se pudo revivir la sesión: " + SpotifyPkceAuth.describe(e));
            } finally {
                reviving.set(false);
            }
        });
    }

    @Nullable
    private Session waitForValid(long deadline) {
        while (true) {
            Session s = activeSession;
            if (s != null && s.isValid()) return s;
            if (now() >= deadline) return null;
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** Sesión nueva con unas credenciales (OAuth, Connect o guardadas). No la activa. */
    @NonNull
    public Session createSession(@NonNull Authentication.LoginCredentials creds) throws Exception {
        return new Session.Builder(sessionConfig)
                .setDeviceName(deviceName)
                .setDeviceType(deviceType)
                .credentials(creds)
                .create();
    }

    /** Activa la sesión: cierra la anterior, vigila caídas, guarda credenciales y comprueba reproducción. */
    public void onSessionAuthenticated(@NonNull Session session) {
        Session prev = activeSession;
        if (prev != null && prev != session) {
            try {
                prev.close();
            } catch (IOException ignored) {
            }
        }
        activeSession = session;
        session.addReconnectionListener(new Session.ReconnectionListener() {
            @Override
            public void onConnectionDropped() {
                if (activeSession == session) {
                    notifyState(SessionState.RECONNECTING, session.username());
                }
            }

            @Override
            public void onConnectionEstablished() {
                if (activeSession == session) {
                    notifyState(SessionState.CONNECTED, session.username());
                }
            }
        });
        session.addCloseListener(() -> {
            if (activeSession == session) {
                // Cierre inesperado (no fue logout: este pone activeSession = null antes).
                activeSession = null;
                notifyState(SessionState.DISCONNECTED, null);
                if (store.hasCredentials()) {
                    scheduler.schedule(() -> {
                        if (!isConnected()) reviveAsync("sesión cerrada");
                    }, 3, TimeUnit.SECONDS);
                }
            }
        });
        Authentication.APWelcome welcome = session.apWelcome();
        if (welcome != null && welcome.hasReusableAuthCredentials()) {
            Authentication.LoginCredentials reusable = Authentication.LoginCredentials.newBuilder()
                    .setUsername(welcome.getCanonicalUsername())
                    .setTyp(welcome.getReusableAuthCredentialsType())
                    .setAuthData(welcome.getReusableAuthCredentials())
                    .build();
            store.saveCredentials(reusable);
        }
        notifyState(SessionState.CONNECTED, session.username());
        checkPlayback(session);
    }

    /** Cierra la sesión y borra las credenciales guardadas. */
    public void logout() {
        Session s = activeSession;
        activeSession = null;
        playback = Playback.UNKNOWN;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        store.clear();
        notifyState(SessionState.DISCONNECTED, null);
    }

    // ---------------------------------------------------------------------------- reproducción

    /** Pide una clave de audio de {@link #PROBE_TRACK} y guarda el resultado en {@link #playback}. */
    private void checkPlayback(@NonNull Session session) {
        playback = Playback.CHECKING;
        Thread t = new Thread(() -> {
            Playback result;
            boolean free = false;
            try {
                free = "free".equalsIgnoreCase(session.getUserAttribute("type", ""));
            } catch (Exception ignored) {
            }
            try {
                Metadata.Track track = session.api().getMetadata4Track(TrackId.fromBase62(PROBE_TRACK));
                Metadata.AudioFile file = pickProbeFile(track);
                if (file == null) {
                    Log.w(TAG, "Comprobación de reproducción: \"" + track.getName() + "\" sin archivo Vorbis");
                    result = Playback.UNKNOWN;
                } else {
                    session.audioKey().getAudioKey(track.getGid(), file.getFileId());
                    result = Playback.ALLOWED;
                }
            } catch (AudioKeyManager.AesKeyException e) {
                result = free ? Playback.FREE : Playback.BLOCKED;
            } catch (Exception e) {
                Log.w(TAG, "Comprobación de reproducción fallida", e);
                result = Playback.UNKNOWN;
            }
            Log.i(TAG, "Comprobación de reproducción: " + result + " (cuenta " + (free ? "free" : "no free") + ")");
            if (activeSession == session) {
                playback = result;
                notifyState(sessionState, session.username());
            }
        }, "directo-zfy-playback-check");
        t.setDaemon(true);
        t.start();
    }

    @Nullable
    private static Metadata.AudioFile pickProbeFile(@NonNull Metadata.Track track) {
        // Como librespot (PlayableContentFeeder): sin archivos propios, los de una alternativa.
        List<Metadata.AudioFile> files = track.getFileList();
        for (int i = 0; files.isEmpty() && i < track.getAlternativeCount(); i++) {
            files = track.getAlternative(i).getFileList();
        }
        Metadata.AudioFile any = null;
        for (Metadata.AudioFile f : files) {
            String format = f.getFormat().name();
            if (!format.startsWith("OGG_VORBIS")) continue;
            if (format.equals("OGG_VORBIS_160")) return f;
            if (any == null) any = f;
        }
        return any;
    }
}
