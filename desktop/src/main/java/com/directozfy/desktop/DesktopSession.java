package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.HttpClientProvider;
import com.directozfy.core.spotify.PlaybackUnavailableException;
import com.directozfy.core.spotify.SessionKeeper;
import com.directozfy.core.spotify.SessionProvider;
import com.directozfy.core.spotify.SpotifyPkceAuth;
import com.directozfy.core.util.Log;
import com.spotify.Authentication;
import com.spotify.connectstate.Connect;

import javafx.application.Platform;

import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import xyz.gianlu.librespot.core.Session;

/**
 * Sesión de Spotify en el escritorio: envuelve {@link SessionKeeper} (de {@code :core}),
 * almacén cifrado {@link DesktopCredentialStore} y flujo OAuth PKCE abriendo el navegador
 * con escucha local en {@code http://127.0.0.1:5588/login}.
 */
public final class DesktopSession implements SessionProvider {

    private static final String TAG = "DesktopSession";
    private static final String DEVICE_NAME = "Directo Zfy";
    private static final int CALLBACK_PORT = 5588;

    public interface StateListener {
        void onSessionStateChanged(@NonNull SessionKeeper.SessionState state, @Nullable String username);
    }

    public interface LoginCallback {
        void onBrowserOpened(@NonNull String authUrl);
        void onValidating();
        void onSuccess(@NonNull String username);
        void onError(@NonNull String message);
    }

    private final DesktopCredentialStore credentialStore;
    private final SessionKeeper keeper;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-spotify");
        t.setDaemon(true);
        return t;
    });
    private final CopyOnWriteArrayList<StateListener> listeners = new CopyOnWriteArrayList<>();

    private volatile ServerSocket callbackServer;
    private volatile SpotifyPkceAuth activeAuth;

    public DesktopSession(@NonNull Path dataDir, @NonNull Path cacheDir) {
        HttpClientProvider.setUserAgent("DirectoZfy-Desktop/1.0");
        this.credentialStore = new DesktopCredentialStore(dataDir);
        File librespotCache = cacheDir.resolve("librespot").toFile();
        //noinspection ResultOfMethodCallIgnored
        librespotCache.mkdirs();
        Session.Configuration config = new Session.Configuration.Builder()
                .setStoreCredentials(false)
                .setCacheEnabled(true)
                .setCacheDir(librespotCache)
                .setDoCacheCleanUp(true)
                .setRetryOnChunkError(true)
                .build();
        this.keeper = new SessionKeeper(config, DEVICE_NAME, Connect.DeviceType.COMPUTER,
                credentialStore, executor, this::dispatchState);
    }

    public void addStateListener(@NonNull StateListener listener) {
        listeners.add(listener);
    }

    public void removeStateListener(@NonNull StateListener listener) {
        listeners.remove(listener);
    }

    private void dispatchState(@NonNull SessionKeeper.SessionState state, @Nullable String username) {
        Runnable r = () -> {
            for (StateListener l : listeners) l.onSessionStateChanged(state, username);
        };
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            try {
                Platform.runLater(r);
            } catch (IllegalStateException ignored) {
                // Toolkit JavaFX no inicializado (p. ej. pruebas unitarias)
                r.run();
            }
        }
    }

    /** Reconecta en segundo plano al arrancar solo si lo online está activo y hay credenciales. */
    public void startAutoConnect(boolean onlineEnabled) {
        if (onlineEnabled && credentialStore.hasCredentials() && !keeper.isConnected()) {
            keeper.reviveAsync("inicio");
        }
    }

    @NonNull
    @Override
    public Session requireSession(long timeoutMs) throws IOException {
        return keeper.requireSession(timeoutMs);
    }

    @Nullable
    @Override
    public PlaybackUnavailableException.Reason playbackUnavailable() {
        return keeper.playbackUnavailable();
    }

    @NonNull
    public SessionKeeper.SessionState getSessionState() {
        return keeper.getSessionState();
    }

    @NonNull
    public SessionKeeper.Playback getPlayback() {
        return keeper.getPlayback();
    }

    public boolean isConnected() {
        return keeper.isConnected();
    }

    public boolean hasCredentials() {
        return credentialStore.hasCredentials();
    }

    public boolean isUsingFallbackKey() {
        return credentialStore.isUsingFallbackKey();
    }

    @Nullable
    public String getUsername() {
        Session s = keeper.getSession();
        if (s != null && s.isValid()) return s.username();
        return credentialStore.getSavedUsername();
    }

    public void logout() {
        cancelLogin();
        executor.execute(keeper::logout);
    }

    public void shutdown() {
        cancelLogin();
        Session s = keeper.getSession();
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------------ OAuth PKCE en navegador

    /**
     * Inicia sesión con Spotify vía OAuth PKCE: abre un servidor temporal en 127.0.0.1:5588
     * y lanza el navegador del sistema con la URL de autorización.
     */
    public synchronized void startBrowserLogin(@NonNull LoginCallback callback) {
        cancelLogin();
        SpotifyPkceAuth auth = new SpotifyPkceAuth();
        activeAuth = auth;

        ServerSocket ss;
        try {
            ss = new ServerSocket(CALLBACK_PORT, 4, InetAddress.getByName("127.0.0.1"));
            callbackServer = ss;
        } catch (IOException e) {
            Log.w(TAG, "Puerto " + CALLBACK_PORT + " ocupado", e);
            runOnUi(() -> callback.onError(I18n.t("desktop_login_port_busy")));
            return;
        }

        String authUrl = auth.getAuthUrl();
        openInBrowser(authUrl);
        runOnUi(() -> callback.onBrowserOpened(authUrl));

        Thread acceptThread = new Thread(() -> waitForCallback(ss, auth, callback), "directo-zfy-oauth-cb");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void cancelLogin() {
        ServerSocket ss = callbackServer;
        callbackServer = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void waitForCallback(@NonNull ServerSocket ss, @NonNull SpotifyPkceAuth auth,
                                 @NonNull LoginCallback callback) {
        try {
            while (!ss.isClosed() && callbackServer == ss) {
                try (Socket client = ss.accept()) {
                    client.setSoTimeout(5_000);
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                    String reqLine = reader.readLine();
                    if (reqLine == null || reqLine.isEmpty()) continue;
                    String[] parts = reqLine.split(" ");
                    String target = parts.length > 1 ? parts[1] : "/";
                    // Consumir cabeceras HTTP
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        // noop
                    }
                    if (!target.startsWith("/login")) {
                        writeHttp(client.getOutputStream(), 404, "Not Found", "Not Found");
                        continue;
                    }
                    String html = "<!doctype html><html><head><meta charset='utf-8'><title>"
                            + esc(I18n.t("desktop_login_browser_done_title")) + "</title>"
                            + "<style>body{font-family:system-ui,sans-serif;background:#0D110F;color:#fff;"
                            + "display:flex;align-items:center;justify-content:center;height:100vh;margin:0}"
                            + ".box{background:#151B17;border-left:4px solid #1DB954;padding:28px 32px;max-width:460px}"
                            + "h1{margin:0 0 10px;font-weight:300;color:#1DB954}p{margin:0;color:#93A39A;line-height:1.5}</style>"
                            + "</head><body><div class='box'><h1>" + esc(I18n.t("desktop_login_browser_done_title"))
                            + "</h1><p>" + esc(I18n.t("desktop_login_browser_done_body")) + "</p></div></body></html>";
                    writeHttp(client.getOutputStream(), 200, "OK", html);
                    cancelLogin();
                    completeAuth(auth, "http://127.0.0.1:" + CALLBACK_PORT + target, callback);
                    return;
                }
            }
        } catch (IOException e) {
            if (callbackServer == ss) {
                Log.w(TAG, "Error esperando redirección OAuth", e);
                runOnUi(() -> callback.onError(SpotifyPkceAuth.describe(e)));
            }
        }
    }

    private void completeAuth(@NonNull SpotifyPkceAuth auth, @NonNull String redirectUrl,
                              @NonNull LoginCallback callback) {
        runOnUi(callback::onValidating);
        executor.execute(() -> {
            try {
                String code = auth.extractCode(redirectUrl);
                Authentication.LoginCredentials creds = auth.exchange(code);
                Session session = keeper.createSession(creds);
                keeper.onSessionAuthenticated(session);
                String user = session.username();
                runOnUi(() -> callback.onSuccess(user));
            } catch (SpotifyPkceAuth.AuthException e) {
                runOnUi(() -> callback.onError(describeAuthError(e)));
            } catch (Exception e) {
                Log.w(TAG, "No se pudo abrir sesión tras OAuth", e);
                runOnUi(() -> callback.onError(I18n.t("login_error_session", SpotifyPkceAuth.describe(e))));
            }
        });
    }

    @NonNull
    private static String describeAuthError(@NonNull SpotifyPkceAuth.AuthException e) {
        switch (e.reason) {
            case AUTH_DENIED:
                return I18n.t("login_error_denied", e.getMessage());
            case STATE_MISMATCH:
                return I18n.t("login_error_state");
            case ALREADY_USED:
                return I18n.t("login_error_used");
            case TOKEN_REJECTED:
                return I18n.t("login_error_token", e.getMessage());
            case NETWORK:
                return I18n.t("login_error_network", e.getMessage());
            case PREMIUM_REQUIRED:
                return I18n.t("login_error_premium");
            default:
                return I18n.t("login_error_session", e.getMessage());
        }
    }

    private static void writeHttp(@NonNull OutputStream out, int code, @NonNull String reason,
                                  @NonNull String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static void openInBrowser(@NonNull String url) {
        try {
            if (DesktopPaths.os() == DesktopPaths.Os.MAC) {
                new ProcessBuilder("open", url).start();
                return;
            }
            if (DesktopPaths.os() == DesktopPaths.Os.LINUX) {
                new ProcessBuilder("xdg-open", url).start();
                return;
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
            new ProcessBuilder("cmd", "/c", "start", "", url).start();
        } catch (Exception e) {
            Log.w(TAG, "No se pudo abrir el navegador automáticamente", e);
        }
    }

    private static void runOnUi(@NonNull Runnable r) {
        if (Platform.isFxApplicationThread()) r.run();
        else Platform.runLater(r);
    }

    private static String esc(@NonNull String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
