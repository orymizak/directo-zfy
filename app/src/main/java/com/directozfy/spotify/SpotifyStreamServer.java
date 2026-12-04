package com.directozfy.spotify;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import xyz.gianlu.librespot.audio.AbsChunkedInputStream;
import xyz.gianlu.librespot.audio.PlayableContentFeeder;
import xyz.gianlu.librespot.audio.decoders.AudioQuality;
import xyz.gianlu.librespot.audio.decoders.VorbisOnlyAudioQuality;
import xyz.gianlu.librespot.audio.format.SuperAudioFormat;
import xyz.gianlu.librespot.core.Session;
import xyz.gianlu.librespot.metadata.TrackId;

/**
 * Servidor HTTP local en loopback (127.0.0.1) que expone streams descifrados de librespot
 * con soporte de {@code Range} para Media3/ExoPlayer y {@code DownloadHelper}.
 */
public final class SpotifyStreamServer {

    private static final String TAG = "SpotifyStreamServer";
    private static final int MAX_CACHED_STREAMS = 4;
    private static final int IO_BUFFER_SIZE = 16 * 1024;
    private static final int OGG_PROBE_LIMIT = 512;

    public static final class PreparedStream {
        @NonNull public final String streamUrl;
        @NonNull public final String formatName;
        public final int bitrateKbps;

        PreparedStream(@NonNull String streamUrl, @NonNull String formatName, int bitrateKbps) {
            this.streamUrl = streamUrl;
            this.formatName = formatName;
            this.bitrateKbps = bitrateKbps;
        }
    }

    private static final class StreamEntry {
        @NonNull final String trackUri;
        @NonNull final AbsChunkedInputStream stream;
        @NonNull final SuperAudioFormat codec;
        final int headerOffset;
        final int contentLength;
        final Object readLock = new Object();

        StreamEntry(@NonNull String trackUri,
                    @NonNull AbsChunkedInputStream stream,
                    @NonNull SuperAudioFormat codec,
                    int headerOffset) {
            this.trackUri = trackUri;
            this.stream = stream;
            this.codec = codec;
            this.headerOffset = headerOffset;
            this.contentLength = Math.max(0, stream.size() - headerOffset);
        }

        void closeQuietly() {
            synchronized (readLock) {
                stream.close();
            }
        }
    }

    private static volatile SpotifyStreamServer instance;

    private final Context appContext;
    private final Map<String, StreamEntry> cache = new LinkedHashMap<String, StreamEntry>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, StreamEntry> eldest) {
            if (size() > MAX_CACHED_STREAMS) {
                eldest.getValue().closeQuietly();
                return true;
            }
            return false;
        }
    };
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "directo-zfy-stream");
        t.setDaemon(true);
        return t;
    });

    private ServerSocket serverSocket;
    private int port = -1;

    private SpotifyStreamServer(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    @NonNull
    public static SpotifyStreamServer getInstance(@NonNull Context context) {
        if (instance == null) {
            synchronized (SpotifyStreamServer.class) {
                if (instance == null) {
                    instance = new SpotifyStreamServer(context);
                }
            }
        }
        return instance;
    }

    @NonNull
    public PreparedStream prepare(@NonNull Session session, @NonNull TrackId trackId) throws Exception {
        ensureStarted();
        String uri = trackId.toSpotifyUri();
        StreamEntry entry = getOrLoadEntry(session, uri, trackId);
        String format = formatExtension(entry.codec);
        int bitrate = estimateBitrateKbps(entry.codec);
        String url = String.format(Locale.US, "http://127.0.0.1:%d/track/%s", port, trackId.hexId());
        return new PreparedStream(url, format, bitrate);
    }

    private synchronized void ensureStarted() throws IOException {
        if (serverSocket != null && !serverSocket.isClosed() && port > 0) {
            return;
        }
        ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        this.serverSocket = ss;
        this.port = ss.getLocalPort();
        Thread acceptThread = new Thread(() -> acceptLoop(ss), "directo-zfy-httpd");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Log.i(TAG, "Servidor de streaming local iniciado en 127.0.0.1:" + port);
    }

    private void acceptLoop(@NonNull ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                Socket client = ss.accept();
                clientExecutor.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (!ss.isClosed()) {
                    Log.w(TAG, "Error aceptando conexión local", e);
                }
            }
        }
    }

    private void handleClient(@NonNull Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30_000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendError(s.getOutputStream(), 400, "Bad Request");
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            String rangeHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim();
                    if ("Range".equalsIgnoreCase(name)) {
                        rangeHeader = line.substring(colon + 1).trim();
                    }
                }
            }

            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendError(s.getOutputStream(), 405, "Method Not Allowed");
                return;
            }

            String hexId = extractHexId(path);
            if (hexId == null) {
                sendError(s.getOutputStream(), 404, "Not Found");
                return;
            }

            TrackId trackId = TrackId.fromHex(hexId);
            Session session;
            try {
                session = SpotifySessionManager.getInstance(appContext).requireSession(15_000L);
            } catch (IOException e) {
                sendError(s.getOutputStream(), 503, "Spotify Session Unavailable");
                return;
            }

            StreamEntry entry = getOrLoadEntry(session, trackId.toSpotifyUri(), trackId);
            serveEntry(s.getOutputStream(), entry, "HEAD".equals(method), rangeHeader);
        } catch (Exception e) {
            Log.d(TAG, "Conexión de streaming cerrada: " + e.getMessage());
        }
    }

    private void serveEntry(@NonNull OutputStream out,
                            @NonNull StreamEntry entry,
                            boolean headOnly,
                            @Nullable String rangeHeader) throws IOException {
        int total = entry.contentLength;
        if (total <= 0) {
            sendError(out, 500, "Empty Stream");
            return;
        }

        long start = 0;
        long end = total - 1L;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            String spec = rangeHeader.substring("bytes=".length()).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String startStr = spec.substring(0, dash).trim();
                String endStr = spec.substring(dash + 1).trim();
                try {
                    if (!startStr.isEmpty()) {
                        start = Long.parseLong(startStr);
                        end = endStr.isEmpty() ? (total - 1L) : Math.min(Long.parseLong(endStr), total - 1L);
                    } else if (!endStr.isEmpty()) {
                        long suffix = Long.parseLong(endStr);
                        start = Math.max(0L, total - suffix);
                        end = total - 1L;
                    }
                    partial = true;
                } catch (NumberFormatException ignored) {
                    start = 0;
                    end = total - 1L;
                    partial = false;
                }
            }
        }

        if (start < 0 || start >= total || end < start) {
            String resp = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                    + "Content-Range: bytes */" + total + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return;
        }

        long length = end - start + 1L;
        StringBuilder headers = new StringBuilder();
        headers.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        headers.append("Content-Type: ").append(mimeType(entry.codec)).append("\r\n");
        headers.append("Accept-Ranges: bytes\r\n");
        headers.append("Content-Length: ").append(length).append("\r\n");
        if (partial) {
            headers.append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(total).append("\r\n");
        }
        headers.append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        if (headOnly) {
            return;
        }

        byte[] buf = new byte[IO_BUFFER_SIZE];
        long remaining = length;
        int currentOffset = (int) (entry.headerOffset + start);

        while (remaining > 0) {
            int toRead = (int) Math.min(buf.length, remaining);
            int n;
            synchronized (entry.readLock) {
                if (entry.stream.isClosed()) {
                    throw new IOException("Stream closed");
                }
                if (entry.stream.position() != currentOffset) {
                    entry.stream.seek(currentOffset);
                }
                n = entry.stream.read(buf, 0, toRead);
            }
            if (n <= 0) {
                break;
            }
            out.write(buf, 0, n);
            currentOffset += n;
            remaining -= n;
        }
        out.flush();
    }

    @NonNull
    private StreamEntry getOrLoadEntry(@NonNull Session session,
                                       @NonNull String trackUri,
                                       @NonNull TrackId trackId) throws Exception {
        synchronized (cache) {
            StreamEntry existing = cache.get(trackUri);
            if (existing != null && !existing.stream.isClosed()) {
                return existing;
            }
            if (existing != null) {
                cache.remove(trackUri);
            }
        }

        // Solo Premium: con cuenta gratuita Spotify niega la clave en cualquier calidad
        // (SpotifySourceExtractor avisa antes de llegar aquí).
        PlayableContentFeeder.LoadedStream loaded = session.contentFeeder().load(trackId,
                new VorbisOnlyAudioQuality(AudioQuality.VERY_HIGH), false, null);
        AbsChunkedInputStream rawStream = loaded.in.stream();
        SuperAudioFormat codec = loaded.in.codec();
        int headerOffset = detectOggHeaderOffset(rawStream, codec);
        StreamEntry created = new StreamEntry(trackUri, rawStream, codec, headerOffset);

        synchronized (cache) {
            // Re-verificar por si otro hilo lo cargó en paralelo
            StreamEntry race = cache.get(trackUri);
            if (race != null && !race.stream.isClosed()) {
                created.closeQuietly();
                return race;
            }
            cache.put(trackUri, created);
            return created;
        }
    }

    private static int detectOggHeaderOffset(@NonNull AbsChunkedInputStream stream,
                                             @NonNull SuperAudioFormat codec) throws IOException {
        if (codec != SuperAudioFormat.VORBIS) {
            return 0;
        }
        byte[] probe = new byte[Math.min(OGG_PROBE_LIMIT, Math.max(0, stream.size()))];
        stream.seek(0);
        int readTotal = 0;
        while (readTotal < probe.length) {
            int n = stream.read(probe, readTotal, probe.length - readTotal);
            if (n <= 0) break;
            readTotal += n;
        }
        stream.seek(0);
        // Los Ogg de Spotify empiezan con una página propia (BOS|EOS, 0xa7 bytes, metadatos de
        // normalización) que no es Vorbis: librespot la salta, y ni Media3 ni MediaStore la
        // entienden. El stream real empieza en la página cuyo primer paquete es "\x01vorbis".
        int firstOgg = -1;
        int vorbisAt = -1;
        for (int i = 0; i <= readTotal - 4; i++) {
            if (probe[i] != 'O' || probe[i + 1] != 'g' || probe[i + 2] != 'g' || probe[i + 3] != 'S') {
                continue;
            }
            if (firstOgg < 0) firstOgg = i;
            if (i + 27 > readTotal) break;
            int data = i + 27 + (probe[i + 26] & 0xff);
            if (data + 7 <= readTotal && probe[data] == 0x01 && probe[data + 1] == 'v'
                    && probe[data + 2] == 'o' && probe[data + 3] == 'r' && probe[data + 4] == 'b'
                    && probe[data + 5] == 'i' && probe[data + 6] == 's') {
                vorbisAt = i;
                break;
            }
        }
        Log.i(TAG, "Probe OGG: size=" + stream.size() + " firstOgg=" + firstOgg + " vorbisAt=" + vorbisAt);
        return vorbisAt >= 0 ? vorbisAt : Math.max(firstOgg, 0);
    }

    @Nullable
    private static String extractHexId(@NonNull String path) {
        String clean = path;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        if (!clean.startsWith("/track/")) return null;
        String id = clean.substring("/track/".length()).trim();
        return id.isEmpty() ? null : id;
    }

    @NonNull
    private static String formatExtension(@NonNull SuperAudioFormat codec) {
        switch (codec) {
            case MP3:
                return "mp3";
            case AAC:
                return "m4a";
            case VORBIS:
            default:
                return "ogg";
        }
    }

    private static int estimateBitrateKbps(@NonNull SuperAudioFormat codec) {
        switch (codec) {
            case AAC:
                return 256;
            case MP3:
            case VORBIS:
            default:
                return 320;
        }
    }

    @NonNull
    private static String mimeType(@NonNull SuperAudioFormat codec) {
        switch (codec) {
            case MP3:
                return "audio/mpeg";
            case AAC:
                return "audio/mp4";
            case VORBIS:
            default:
                return "audio/ogg";
        }
    }

    private static void sendError(@NonNull OutputStream out, int code, @NonNull String reason) throws IOException {
        String resp = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    public synchronized void clearCache() {
        Iterator<Map.Entry<String, StreamEntry>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            it.next().getValue().closeQuietly();
            it.remove();
        }
    }
}
