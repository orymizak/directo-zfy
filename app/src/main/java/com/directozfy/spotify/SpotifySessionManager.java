package com.directozfy.spotify;

import com.directozfy.core.spotify.SessionKeeper;
import com.directozfy.core.spotify.SpotifyPkceAuth;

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
public final class SpotifySessionManager implements com.directozfy.core.spotify.SessionProvider {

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
        void onSessionStateChanged(@NonNull SessionKeeper.SessionState state, @Nullable String username);
    }

    private static volatile SpotifySessionManager instance;

    private final Context appContext;
    private final SpotifyCredentialStore credentialStore;
    private final SessionKeeper keeper;
    private final Session.Configuration sessionConfig;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-spotify");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final CopyOnWriteArrayList<StateListener> stateListeners = new CopyOnWriteArrayList<>();

    private volatile ZeroconfServer zeroconfServer;
    private volatile NsdManager.RegistrationListener nsdListener;
    private volatile WifiManager.MulticastLock multicastLock;
    private volatile SpotifyPkceAuth pendingOAuth;
    /** Generación del modo Connect: descarta callbacks de NSD de un intento anterior. */
    private volatile int zeroconfGeneration;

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
        this.keeper = new SessionKeeper(sessionConfig, DEVICE_NAME, Connect.DeviceType.TV, credentialStore,
                executor, this::notifyState);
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
        return keeper.isConnected();
    }

    public boolean isFreeAccount() {
        return keeper.isFreeAccount();
    }

    @NonNull
    public SessionKeeper.Playback getPlayback() {
        return keeper.getPlayback();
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

    @Nullable
    @Override
    public com.directozfy.core.spotify.PlaybackUnavailableException.Reason playbackUnavailable() {
        return keeper.playbackUnavailable();
    }

    @Nullable
    public Session getSession() {
        return keeper.getSession();
    }

    @NonNull
    public SessionKeeper.SessionState getSessionState() {
        return keeper.getSessionState();
    }

    @Nullable
    public String getCurrentUsername() {
        Session s = keeper.getSession();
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

    private void notifyState(@NonNull SessionKeeper.SessionState state, @Nullable String username) {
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
        if (keeper.isReviving()) return;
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
                Session s = keeper.connectStored();
                mainHandler.post(() -> callback.onSuccess(s.username()));
            } catch (Exception e) {
                String msg = SpotifyPkceAuth.describe(e);
                mainHandler.post(() -> callback.onError(msg));
            }
        });
    }

    @NonNull
    @Override
    public Session requireSession(long timeoutMs) throws IOException {
        try {
            return keeper.requireSession(timeoutMs);
        } catch (com.directozfy.core.spotify.SessionUnavailableException e) {
            throw new IOException(appContext.getString(com.directozfy.R.string.online_session_unavailable), e);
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
                keeper.onSessionAuthenticated(session);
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
                    s = keeper.createSession(creds);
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
                keeper.onSessionAuthenticated(s);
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
            keeper.logout();
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        });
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
