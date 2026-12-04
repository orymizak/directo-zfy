package com.directozfy.core.spotify;

import com.directozfy.core.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Servidor HTTP temporal en la red local (LAN) para que el usuario pueda pegar
 * desde su móvil la URL de redirección {@code http://127.0.0.1:5588/login?code=...}
 * sin tener que escribirla con el control remoto de la TV.
 *
 * <p>Cada {@link #start()} crea una ruta secreta aleatoria ({@code /<token>/}) que solo
 * conoce quien escanea el QR de la TV, y acepta un único envío: así otro equipo de la
 * misma red no puede inyectar un código de su cuenta.</p>
 */
public final class OAuthRelayServer {

    private static final String TAG = "OAuthRelayServer";
    private static final SecureRandom RANDOM = new SecureRandom();

    public interface CodeListener {
        void onCodeReceived(@NonNull String urlOrCode);
    }

    /** Textos (ya traducidos) de las páginas que ve el móvil. */
    public static final class Texts {
        final String formTitle;
        final String formBody;
        final String formButton;
        final String sentTitle;
        final String sentBody;
        final String missingTitle;
        final String missingBody;
        final String usedTitle;
        final String usedBody;
        final String lang;

        public Texts(@NonNull String formTitle, @NonNull String formBody, @NonNull String formButton,
              @NonNull String sentTitle, @NonNull String sentBody,
              @NonNull String missingTitle, @NonNull String missingBody,
              @NonNull String usedTitle, @NonNull String usedBody, @NonNull String lang) {
            this.formTitle = formTitle;
            this.formBody = formBody;
            this.formButton = formButton;
            this.sentTitle = sentTitle;
            this.sentBody = sentBody;
            this.missingTitle = missingTitle;
            this.missingBody = missingBody;
            this.usedTitle = usedTitle;
            this.usedBody = usedBody;
            this.lang = lang;
        }
    }

    private final CodeListener listener;
    private final Texts texts;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "directo-zfy-oauth-relay");
        t.setDaemon(true);
        return t;
    });

    private volatile ServerSocket serverSocket;
    private volatile boolean running;
    private volatile String token;
    private final AtomicBoolean consumed = new AtomicBoolean(false);

    public OAuthRelayServer(@NonNull CodeListener listener, @NonNull Texts texts) {
        this.listener = listener;
        this.texts = texts;
    }

    /**
     * Inicia el servidor (o lo reinicia con una ruta secreta nueva) y devuelve la URL local
     * ({@code http://<ip-tv>:<puerto>/<token>/}), o {@code null} si no hay IP de red local.
     */
    @Nullable
    public synchronized String start() {
        stop();
        String ip = getLocalIpv4Address();
        if (ip == null) {
            return null;
        }
        try {
            ServerSocket ss = new ServerSocket(0);
            token = randomToken();
            consumed.set(false);
            serverSocket = ss;
            running = true;
            executor.execute(() -> acceptLoop(ss));
            return "http://" + ip + ":" + ss.getLocalPort() + "/" + token + "/";
        } catch (IOException e) {
            Log.w(TAG, "No se pudo iniciar OAuthRelayServer", e);
            stop();
            return null;
        }
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void acceptLoop(@NonNull ServerSocket ss) {
        while (running && !ss.isClosed()) {
            try {
                Socket client = ss.accept();
                executor.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (running && serverSocket == ss) {
                    Log.w(TAG, "Error aceptando conexión en relay OAuth", e);
                }
                break;
            }
        }
    }

    private void handleClient(@NonNull Socket socket) {
        String expectedToken = token;
        try (Socket s = socket) {
            s.setSoTimeout(10_000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));

            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.US) : "GET";
            String path = parts.length > 1 ? parts[1] : "/";
            int q = path.indexOf('?');
            if (q >= 0) {
                path = path.substring(0, q);
            }

            int contentLength = 0;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring("content-length:".length()).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }

            OutputStream out = s.getOutputStream();
            String base = expectedToken != null ? "/" + expectedToken : null;
            if (base == null || !(path.equals(base) || path.startsWith(base + "/"))) {
                writeResponse(out, 404, "Not Found", "text/plain; charset=utf-8", "Not Found");
                return;
            }
            String sub = path.substring(base.length());

            if ("POST".equals(method) && sub.equals("/submit")) {
                String body = readBody(reader, Math.min(contentLength, 32 * 1024));
                String value = extractFormParam(body, "code");
                if (value == null || value.trim().isEmpty()) {
                    writeHtml(out, 400, "Bad Request", renderResultPage(texts.missingTitle, texts.missingBody, true));
                    return;
                }
                if (!consumed.compareAndSet(false, true)) {
                    writeHtml(out, 409, "Conflict", renderResultPage(texts.usedTitle, texts.usedBody, false));
                    return;
                }
                writeHtml(out, 200, "OK", renderResultPage(texts.sentTitle, texts.sentBody, false));
                listener.onCodeReceived(value.trim());
                return;
            }

            if (consumed.get()) {
                writeHtml(out, 200, "OK", renderResultPage(texts.usedTitle, texts.usedBody, false));
                return;
            }
            writeHtml(out, 200, "OK", renderFormPage(base + "/submit"));
        } catch (SocketTimeoutException e) {
            // Conexión abierta por adelantado por el navegador y nunca usada: normal.
        } catch (IOException e) {
            Log.d(TAG, "Conexión cerrada en relay OAuth: " + e.getMessage());
        }
    }

    @NonNull
    private static String readBody(@NonNull BufferedReader reader, int contentLength) throws IOException {
        if (contentLength <= 0) {
            return "";
        }
        char[] buf = new char[contentLength];
        int readTotal = 0;
        while (readTotal < contentLength) {
            int n = reader.read(buf, readTotal, contentLength - readTotal);
            if (n < 0) break;
            readTotal += n;
        }
        return new String(buf, 0, readTotal);
    }

    @Nullable
    private static String extractFormParam(@NonNull String formBody, @NonNull String key) {
        String utf8 = StandardCharsets.UTF_8.name();
        for (String pair : formBody.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(pair.substring(0, eq), utf8);
                if (key.equals(k)) {
                    return URLDecoder.decode(pair.substring(eq + 1), utf8);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void writeHtml(@NonNull OutputStream out, int status, @NonNull String reason, @NonNull String html)
            throws IOException {
        writeResponse(out, status, reason, "text/html; charset=utf-8", html);
    }

    private static void writeResponse(@NonNull OutputStream out, int status, @NonNull String reason,
                                      @NonNull String contentType, @NonNull String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    @NonNull
    private String pageHead(@NonNull String title) {
        return "<!doctype html><html lang='" + esc(texts.lang) + "'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>" + esc(title) + "</title>"
                + "<style>body{font-family:system-ui,-apple-system,sans-serif;background:#0D110F;color:#f5f5f5;margin:0;padding:24px}"
                + ".card{max-width:480px;margin:0 auto;background:#151B17;border-radius:14px;padding:22px;box-sizing:border-box}"
                + "h1{font-size:20px;margin:0 0 8px;color:#1DB954}p{font-size:15px;line-height:1.45;color:#ccc}"
                + "textarea{width:100%;min-height:120px;box-sizing:border-box;border-radius:10px;border:1px solid #2C3A31;"
                + "background:#0D110F;color:#fff;padding:12px;font-size:14px;margin:12px 0}"
                + "button{width:100%;padding:14px;border:0;border-radius:10px;background:#1DB954;color:#000;font-weight:700;font-size:16px}"
                + "a{color:#1DB954}</style></head><body><div class='card'>";
    }

    @NonNull
    private String renderFormPage(@NonNull String action) {
        return pageHead(texts.formTitle)
                + "<h1>" + esc(texts.formTitle) + "</h1>"
                + "<p>" + esc(texts.formBody) + "</p>"
                + "<form method='post' action='" + esc(action) + "'>"
                + "<textarea name='code' placeholder='" + esc(SpotifyPkceAuth.REDIRECT_URI) + "?code=…' required autofocus></textarea>"
                + "<button type='submit'>" + esc(texts.formButton) + "</button>"
                + "</form></div></body></html>";
    }

    @NonNull
    private String renderResultPage(@NonNull String title, @NonNull String message, boolean backLink) {
        return pageHead(title)
                + "<h1>" + esc(title) + "</h1><p>" + esc(message) + "</p>"
                + (backLink ? "<p><a href='./'>←</a></p>" : "")
                + "</div></body></html>";
    }

    @NonNull
    private static String esc(@NonNull String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&#39;").replace("\"", "&quot;");
    }

    @NonNull
    private static String randomToken() {
        byte[] buf = new byte[16];
        RANDOM.nextBytes(buf);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    @Nullable
    private static String getLocalIpv4Address() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
