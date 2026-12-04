package com.directozfy.spotify;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.spotify.Authentication;
import com.spotify.connectstate.Connect;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import xyz.gianlu.librespot.ZeroconfServer;
import xyz.gianlu.librespot.audio.AudioKeyManager;
import xyz.gianlu.librespot.metadata.TrackId;
import com.spotify.metadata.Metadata;
import xyz.gianlu.librespot.core.Session;

/**
 * Gestiona la sesión autenticada de Spotify (librespot) y su reconexión/login seguro.
 */
public final class SpotifySessionManager {

    private static final String TAG = "SpotifySessionMgr";
    public static final String DEVICE_NAME = "Directo Zfy TV";

    /** Tipo de servicio mDNS de Spotify Connect (el móvil lo busca en Dispositivos). */
    private static final String NSD_SERVICE_TYPE = "_spotify-connect._tcp";
    /**
     * Nombre de interfaz inexistente: hace que el mDNS Java propio de librespot no se anuncie en
     * ninguna red (en Android compite con el mdnsd del sistema por el puerto 5353). El anuncio lo
     * hace {@link NsdManager}; el servidor HTTP de librespot (getInfo/addUser) sigue igual.
     */
    private static final String NO_MDNS_INTERFACE = "directo-zfy-nsd-only";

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

    /** Canción de prueba (pública y estable) para pedir una clave de audio. */
    private static final String PROBE_TRACK = "4uLU6hMCjMI75M1A2tKUQC";

    public interface AuthCallback {
        void onSuccess(@NonNull String username);
        void onError(@NonNull String message);
    }

    /** Resultado del login OAuth con el motivo del fallo para mostrarlo traducido en la UI. */
    public interface OAuthCallback {
        void onSuccess(@NonNull String username);

        /**
         * @param reason     motivo (nombre de {@code SpotifyPkceAuth.Reason})
         * @param detail     detalle técnico (para el log / la pantalla)
         * @param needsNewQr {@code true} si el QR actual ya no sirve y hay que generar otro
         */
        void onError(@NonNull String reason, @NonNull String detail, boolean needsNewQr);
    }

    /** Estado del anuncio de la TV como dispositivo Spotify Connect. */
    public interface ConnectCallback extends AuthCallback {
        /** La TV ya es visible en Spotify › Dispositivos (anunciada por NSD o por librespot). */
        void onAdvertised();
    }

    public interface StateListener {
        void onSessionStateChanged(@NonNull SessionState state, @Nullable String username);
    }

    private static volatile SpotifySessionManager instance;

    private final Context appContext;
    private final SpotifyCredentialStore credentialStore;
    private final Session.Configuration sessionConfig;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-spotify");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final CopyOnWriteArrayList<StateListener> stateListeners = new CopyOnWriteArrayList<>();

    private volatile Session activeSession;
    private volatile SessionState sessionState = SessionState.DISCONNECTED;
    private volatile ZeroconfServer zeroconfServer;
    private volatile NsdManager.RegistrationListener nsdListener;
    private volatile WifiManager.MulticastLock multicastLock;
    private volatile SpotifyPkceAuth pendingOAuth;
    /** Generación del modo Connect: descarta callbacks de NSD de un intento anterior. */
    private volatile int zeroconfGeneration;
    private volatile Playback playback = Playback.UNKNOWN;
    /** Hay un intento de revivir la sesión en curso (evita crear varias en paralelo). */
    private final AtomicBoolean reviving = new AtomicBoolean(false);
    /** Margen que se le da a la reconexión interna de librespot antes de crear otra sesión. */
    private static final long LIBRESPOT_RECONNECT_GRACE_MS = 6_000L;

    private SpotifySessionManager(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.credentialStore = new SpotifyCredentialStore(this.appContext);
        File cacheDir = new File(this.appContext.getCacheDir(), "librespot");
        if (!cacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cacheDir.mkdirs();
        }
        this.sessionConfig = new Session.Configuration.Builder()
                .setStoreCredentials(false)
                .setCacheEnabled(true)
                .setCacheDir(cacheDir)
                .setDoCacheCleanUp(true)
                .setRetryOnChunkError(true)
                .build();
    }

    @NonNull
    public static SpotifySessionManager getInstance(@NonNull Context context) {
        if (instance == null) {
            synchronized (SpotifySessionManager.class) {
                if (instance == null) {
                    instance = new SpotifySessionManager(context);
                }
            }
        }
        return instance;
    }

    public boolean hasStoredCredentials() {
        return credentialStore.hasCredentials();
    }

    @Nullable
    public String getSavedUsername() {
        return credentialStore.getSavedUsername();
    }

    public boolean isConnected() {
        Session s = activeSession;
        return s != null && s.isValid();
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

    /** Resultado de la comprobación de reproducción de la sesión actual. */
    @NonNull
    public Playback getPlayback() {
        return isConnected() ? playback : Playback.UNKNOWN;
    }

    /**
     * Texto para el usuario si la cuenta conectada no puede reproducir ni descargar; {@code null}
     * si puede o aún no se sabe.
     */
    @Nullable
    public String playbackUnavailableMessage() {
        switch (getPlayback()) {
            case FREE:
                return appContext.getString(com.directozfy.R.string.online_playback_free);
            case BLOCKED:
                return appContext.getString(com.directozfy.R.string.online_playback_blocked);
            default:
                return null;
        }
    }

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
        java.util.List<Metadata.AudioFile> files = track.getFileList();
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

    @Nullable
    public Session getSession() {
        return activeSession;
    }

    @NonNull
    public SessionState getSessionState() {
        return sessionState;
    }

    @Nullable
    public String getCurrentUsername() {
        Session s = activeSession;
        if (s != null) {
            return s.username();
        }
        return credentialStore.getSavedUsername();
    }

    public void addStateListener(@NonNull StateListener listener) {
        stateListeners.addIfAbsent(listener);
    }

    public void removeStateListener(@NonNull StateListener listener) {
        stateListeners.remove(listener);
    }

    private void notifyState(@NonNull SessionState state, @Nullable String username) {
        sessionState = state;
        for (StateListener listener : stateListeners) {
            mainHandler.post(() -> listener.onSessionStateChanged(state, username));
        }
    }

    /**
     * Reconecta en segundo plano con las credenciales guardadas, sin interfaz (al abrir la app o
     * al activar lo online). No hace nada si no hay credenciales o ya está conectada.
     */
    public void reconnectQuietly(@Nullable Runnable onDone) {
        if (isConnected() || !hasStoredCredentials()) return;
        if (reviving.get()) return;
        connectWithStoredCredentials(new AuthCallback() {
            @Override
            public void onSuccess(@NonNull String username) {
                if (onDone != null) onDone.run();
            }

            @Override
            public void onError(@NonNull String message) {
                Log.i(TAG, "Reconexión en segundo plano fallida: " + message);
                if (onDone != null) onDone.run();
            }
        });
    }

    public void connectWithStoredCredentials(@NonNull AuthCallback callback) {
        executor.execute(() -> {
            try {
                Session s = connectStoredInternal();
                mainHandler.post(() -> callback.onSuccess(s.username()));
            } catch (Exception e) {
                String msg = SpotifyPkceAuth.describe(e);
                mainHandler.post(() -> callback.onError(msg));
            }
        });
    }

    /**
     * Crea una sesión nueva con las credenciales guardadas (en {@link #executor}). Si ya hay una
     * válida, la devuelve. Si falla y la anterior sigue reconectando, se conserva.
     */
    @NonNull
    private Session connectStoredInternal() throws Exception {
        Session current = activeSession;
        if (current != null && current.isValid()) return current;
        Authentication.LoginCredentials creds = credentialStore.loadCredentials();
        if (creds == null) throw new IOException("No stored credentials");
        try {
            notifyState(current != null ? SessionState.RECONNECTING : SessionState.CONNECTING,
                    credentialStore.getSavedUsername());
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
     * guardadas. Bloquea: no llamar desde el hilo principal.
     *
     * @throws IOException si no hay credenciales o no se pudo conectar dentro de {@code timeoutMs}
     */
    @NonNull
    public Session requireSession(long timeoutMs) throws IOException {
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        Session s = activeSession;
        if (s != null && s.isValid()) return s;
        if (!hasStoredCredentials() && s == null) {
            throw new IOException(appContext.getString(com.directozfy.R.string.online_session_unavailable));
        }
        // 1) librespot ya está reconectando (red caída, TV en reposo): se le da un margen.
        if (s != null && s.reconnecting()) {
            Session ok = waitForValid(Math.min(deadline,
                    android.os.SystemClock.elapsedRealtime() + LIBRESPOT_RECONNECT_GRACE_MS));
            if (ok != null) return ok;
        }
        // 2) Sesión nueva con las credenciales guardadas (una sola a la vez).
        if (hasStoredCredentials()) reviveAsync("bajo demanda");
        Session ok = waitForValid(deadline);
        if (ok != null) return ok;
        throw new IOException(appContext.getString(com.directozfy.R.string.online_session_unavailable));
    }

    /** Lanza (si no hay otro en curso) un intento de sesión nueva con las credenciales guardadas. */
    private void reviveAsync(@NonNull String why) {
        if (!reviving.compareAndSet(false, true)) return;
        Log.i(TAG, "Reviviendo la sesión de Spotify (" + why + ")");
        executor.execute(() -> {
            try {
                connectStoredInternal();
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
            if (android.os.SystemClock.elapsedRealtime() >= deadline) return null;
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Spotify Connect (Zeroconf): la TV aparece en Spotify › Dispositivos del móvil.
    // ---------------------------------------------------------------------------------------

    public void startZeroconfLogin(@NonNull ConnectCallback callback) {
        executor.execute(() -> {
            stopZeroconfInternal();
            int generation = ++zeroconfGeneration;
            try {
                acquireMulticastLock();
                int port = findFreePort();
                ZeroconfServer server = buildZeroconfServer(port, false, callback);
                zeroconfServer = server;
                registerNsd(port, generation, callback);
            } catch (Exception e) {
                Log.e(TAG, "Error iniciando ZeroconfServer", e);
                stopZeroconfInternal();
                String msg = SpotifyPkceAuth.describe(e);
                mainHandler.post(() -> callback.onError(msg));
            }
        });
    }

    @NonNull
    private ZeroconfServer buildZeroconfServer(int port, boolean ownMdns, @NonNull AuthCallback callback)
            throws IOException {
        ZeroconfServer.Builder builder = new ZeroconfServer.Builder(sessionConfig)
                .setDeviceName(DEVICE_NAME)
                .setDeviceType(Connect.DeviceType.TV)
                .setListenPort(port);
        if (ownMdns) {
            builder.setListenAll(true);
        } else {
            builder.setListenAll(false).setListenInterfaces(new String[]{NO_MDNS_INTERFACE});
        }
        ZeroconfServer server = builder.create();
        server.addSessionListener(new ZeroconfServer.SessionListener() {
            @Override
            public void sessionClosing(Session session) {
                // Sin acción especial al cerrar.
            }

            @Override
            public void sessionChanged(Session session) {
                if (session == null) return;
                onSessionAuthenticated(session);
                executor.execute(SpotifySessionManager.this::stopZeroconfInternal);
                mainHandler.post(() -> callback.onSuccess(session.username()));
            }
        });
        return server;
    }

    private void registerNsd(int port, int generation, @NonNull ConnectCallback callback) {
        NsdManager nsd = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            fallbackToLibrespotMdns(port, generation, callback, "NsdManager no disponible");
            return;
        }
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(DEVICE_NAME);
        info.setServiceType(NSD_SERVICE_TYPE);
        info.setPort(port);
        // Mismos TXT que anuncia ZeroconfServer de librespot.
        info.setAttribute("VERSION", "1.0");
        info.setAttribute("CPath", "/");
        info.setAttribute("Stack", "SP");
        NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                Log.i(TAG, "Spotify Connect anunciado por NSD como '" + serviceInfo.getServiceName()
                        + "' en el puerto " + port);
                if (generation == zeroconfGeneration) {
                    mainHandler.post(callback::onAdvertised);
                }
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                Log.w(TAG, "NSD falló (" + errorCode + "); se usa el mDNS propio de librespot");
                if (nsdListener == this) {
                    nsdListener = null;
                }
                fallbackToLibrespotMdns(port, generation, callback, "NSD error " + errorCode);
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
            }
        };
        nsdListener = listener;
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception e) {
            nsdListener = null;
            fallbackToLibrespotMdns(port, generation, callback, SpotifyPkceAuth.describe(e));
        }
    }

    /** Si NSD falla, se reabre ZeroconfServer con su propio mDNS (comportamiento original). */
    private void fallbackToLibrespotMdns(int port, int generation, @NonNull ConnectCallback callback,
                                         @NonNull String why) {
        executor.execute(() -> {
            if (generation != zeroconfGeneration || isConnected()) {
                return;
            }
            ZeroconfServer old = zeroconfServer;
            zeroconfServer = null;
            if (old != null) {
                try {
                    old.close();
                } catch (IOException ignored) {
                }
            }
            try {
                zeroconfServer = buildZeroconfServer(port, true, callback);
                mainHandler.post(callback::onAdvertised);
            } catch (Exception e) {
                Log.e(TAG, "Tampoco funcionó el mDNS de librespot (" + why + ")", e);
                stopZeroconfInternal();
                String msg = why + " / " + SpotifyPkceAuth.describe(e);
                mainHandler.post(() -> callback.onError(msg));
            }
        });
    }

    public void stopZeroconf() {
        executor.execute(this::stopZeroconfInternal);
    }

    // ---------------------------------------------------------------------------------------
    // OAuth PKCE (QR): el móvil inicia sesión y la URL de retorno vuelve a la TV.
    // ---------------------------------------------------------------------------------------

    /** Genera un flujo OAuth nuevo (invalida el anterior) y devuelve la URL para el QR. */
    @NonNull
    public String prepareOAuthUrl() {
        SpotifyPkceAuth oauth = new SpotifyPkceAuth();
        pendingOAuth = oauth;
        return oauth.getAuthUrl();
    }

    public void completeOAuthWithInput(@NonNull String urlOrCode, @NonNull OAuthCallback callback) {
        SpotifyPkceAuth oauth = pendingOAuth;
        if (oauth == null || oauth.isUsed()) {
            postOAuthError(callback, new SpotifyPkceAuth.AuthException(
                    SpotifyPkceAuth.Reason.ALREADY_USED, "no pending flow", true));
            return;
        }
        executor.execute(() -> {
            try {
                String code = oauth.extractCode(urlOrCode);
                // A partir de aquí el código queda consumido aunque algo falle.
                Authentication.LoginCredentials creds = oauth.exchange(code);
                if (pendingOAuth == oauth) {
                    pendingOAuth = null;
                }
                Session s;
                try {
                    s = createSession(creds);
                } catch (Session.SpotifyAuthenticationException e) {
                    String detail = SpotifyPkceAuth.describe(e);
                    // Mensaje = Keyexchange.ErrorCode.name(), p. ej. PremiumAccountRequired / BadCredentials.
                    boolean premium = "PremiumAccountRequired".equals(detail);
                    throw new SpotifyPkceAuth.AuthException(premium
                            ? SpotifyPkceAuth.Reason.PREMIUM_REQUIRED
                            : SpotifyPkceAuth.Reason.SESSION, detail, true, e);
                } catch (Exception e) {
                    throw new SpotifyPkceAuth.AuthException(SpotifyPkceAuth.Reason.SESSION,
                            e.getClass().getSimpleName() + ": " + SpotifyPkceAuth.describe(e), true, e);
                }
                onSessionAuthenticated(s);
                mainHandler.post(() -> callback.onSuccess(s.username()));
            } catch (SpotifyPkceAuth.AuthException e) {
                Log.e(TAG, "Error completando OAuth: " + e.reason + " — " + e.getMessage(), e);
                if (e.needsNewQr && pendingOAuth == oauth) {
                    pendingOAuth = null;
                }
                postOAuthError(callback, e);
            }
        });
    }

    private void postOAuthError(@NonNull OAuthCallback callback, @NonNull SpotifyPkceAuth.AuthException e) {
        String reason = e.reason.name();
        String detail = SpotifyPkceAuth.describe(e);
        boolean needsNewQr = e.needsNewQr;
        mainHandler.post(() -> callback.onError(reason, detail, needsNewQr));
    }

    public void cancelOAuth() {
        pendingOAuth = null;
    }

    // ---------------------------------------------------------------------------------------

    public void logout() {
        logout(null);
    }

    public void logout(@Nullable Runnable onComplete) {
        executor.execute(() -> {
            stopZeroconfInternal();
            pendingOAuth = null;
            Session s = activeSession;
            activeSession = null;
            playback = Playback.UNKNOWN;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
            credentialStore.clear();
            notifyState(SessionState.DISCONNECTED, null);
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        });
    }

    @NonNull
    private Session createSession(@NonNull Authentication.LoginCredentials creds) throws Exception {
        return new Session.Builder(sessionConfig)
                .setDeviceName(DEVICE_NAME)
                .setDeviceType(Connect.DeviceType.TV)
                .credentials(creds)
                .create();
    }

    private void onSessionAuthenticated(@NonNull Session session) {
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
                if (hasStoredCredentials()) {
                    mainHandler.postDelayed(() -> {
                        if (!isConnected()) reviveAsync("sesión cerrada");
                    }, 3_000L);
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
            credentialStore.saveCredentials(reusable);
        }
        notifyState(SessionState.CONNECTED, session.username());
        checkPlayback(session);
    }

    private void stopZeroconfInternal() {
        zeroconfGeneration++;
        NsdManager.RegistrationListener listener = nsdListener;
        nsdListener = null;
        if (listener != null) {
            try {
                NsdManager nsd = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
                if (nsd != null) {
                    nsd.unregisterService(listener);
                }
            } catch (Exception ignored) {
            }
        }
        ZeroconfServer server = zeroconfServer;
        zeroconfServer = null;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }
        releaseMulticastLock();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wm != null && multicastLock == null) {
                WifiManager.MulticastLock lock = wm.createMulticastLock("directo-zfy-mdns");
                lock.setReferenceCounted(false);
                lock.acquire();
                multicastLock = lock;
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo adquirir MulticastLock", e);
        }
    }

    private void releaseMulticastLock() {
        WifiManager.MulticastLock lock = multicastLock;
        multicastLock = null;
        if (lock != null && lock.isHeld()) {
            try {
                lock.release();
            } catch (Exception ignored) {
            }
        }
    }
}
