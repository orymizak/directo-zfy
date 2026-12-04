package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.HttpClientProvider;

import javafx.application.Platform;
import javafx.scene.image.Image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Carga asíncrona de carátulas en escritorio: URL remota (vía {@link HttpClientProvider}) o
 * imagen incrustada en archivos locales (MP3 ID3v2 APIC, FLAC PICTURE, Ogg METADATA_BLOCK_PICTURE).
 */
public final class CoverArtLoader {

    private static final int MAX_CACHE = 48;
    private static final Map<String, Image> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Image>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
                    return size() > MAX_CACHE;
                }
            });

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "directo-zfy-art");
        t.setDaemon(true);
        return t;
    });

    private CoverArtLoader() {
    }

    public static void loadTrackArt(@NonNull PlayableTrack track, @NonNull Consumer<Image> callback) {
        String key = track.artworkUrl != null ? track.artworkUrl : track.uri;
        Image cached = CACHE.get(key);
        if (cached != null) {
            deliver(callback, cached);
            return;
        }
        EXEC.execute(() -> {
            Image img = null;
            if (track.localPath != null && Files.isRegularFile(track.localPath)) {
                byte[] embedded = extractEmbeddedArt(track.localPath);
                if (embedded != null && embedded.length > 16) {
                    img = decodeImage(embedded);
                }
                if (img == null) {
                    img = loadSidecarCover(track.localPath);
                }
            }
            if (img == null && track.artworkUrl != null) {
                img = fetchRemoteImage(track.artworkUrl);
            }
            if (img != null && !img.isError()) {
                CACHE.put(key, img);
                deliver(callback, img);
            } else {
                deliver(callback, null);
            }
        });
    }

    public static void loadUrl(@NonNull String url, @NonNull Consumer<Image> callback) {
        Image cached = CACHE.get(url);
        if (cached != null) {
            deliver(callback, cached);
            return;
        }
        EXEC.execute(() -> {
            Image img = fetchRemoteImage(url);
            if (img != null && !img.isError()) {
                CACHE.put(url, img);
                deliver(callback, img);
            } else {
                deliver(callback, null);
            }
        });
    }

    @Nullable
    private static Image fetchRemoteImage(@NonNull String url) {
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", HttpClientProvider.userAgent())
                .build();
        try (Response resp = HttpClientProvider.getSharedClient().newCall(req).execute()) {
            ResponseBody body = resp.body();
            if (!resp.isSuccessful() || body == null) return null;
            return decodeImage(body.bytes());
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private static Image decodeImage(@NonNull byte[] bytes) {
        try {
            Image img = new Image(new ByteArrayInputStream(bytes));
            return img.isError() || img.getWidth() <= 0 ? null : img;
        } catch (Exception e) {
            return null;
        }
    }

    private static void deliver(@NonNull Consumer<Image> cb, @Nullable Image img) {
        try {
            if (Platform.isFxApplicationThread()) cb.accept(img);
            else Platform.runLater(() -> cb.accept(img));
        } catch (IllegalStateException ignored) {
            cb.accept(img);
        }
    }

    @Nullable
    private static Image loadSidecarCover(@NonNull Path localPath) {
        Path fileName = localPath.getFileName();
        if (fileName == null) return null;
        String name = fileName.toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        Path coversDir = DesktopPaths.dataDir().resolve("covers");
        for (String ext : new String[]{".jpg", ".png"}) {
            Path p = coversDir.resolve(base + ext);
            if (Files.isRegularFile(p)) {
                try {
                    byte[] bytes = Files.readAllBytes(p);
                    Image img = decodeImage(bytes);
                    if (img != null) return img;
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------ Extracción de carátula local

    @Nullable
    static byte[] extractEmbeddedArt(@NonNull Path path) {
        String name = path.getFileName() != null ? path.getFileName().toString().toLowerCase(Locale.ROOT) : "";
        try {
            if (name.endsWith(".mp3")) return extractMp3Apic(path);
            if (name.endsWith(".flac")) return extractFlacPicture(path);
            if (name.endsWith(".ogg") || name.endsWith(".opus")) return extractOggPicture(path);
            if (name.endsWith(".m4a") || name.endsWith(".mp4")) return extractMp4Cover(path);
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    private static byte[] extractMp4Cover(@NonNull Path path) throws IOException {
        byte[] buf;
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
            int toRead = (int) Math.min(f.length(), 4 * 1024 * 1024);
            buf = new byte[toRead];
            f.readFully(buf);
        }
        byte[] needle = "covr".getBytes(StandardCharsets.ISO_8859_1);
        int idx = indexOf(buf, needle);
        if (idx < 4 || idx + 12 > buf.length) return null;
        int covrSize = readBe32(buf, idx - 4);
        int covrEnd = Math.min(buf.length, idx - 4 + covrSize);
        int pos = idx + 4;
        while (pos + 16 <= covrEnd) {
            int sz = readBe32(buf, pos);
            if (sz < 16 || pos + sz > covrEnd) break;
            if (buf[pos + 4] == 'd' && buf[pos + 5] == 'a' && buf[pos + 6] == 't' && buf[pos + 7] == 'a') {
                int payloadLen = sz - 16;
                if (payloadLen > 16) {
                    byte[] out = new byte[payloadLen];
                    System.arraycopy(buf, pos + 16, out, 0, payloadLen);
                    return out;
                }
            }
            pos += sz;
        }
        return null;
    }

    @Nullable
    private static byte[] extractMp3Apic(@NonNull Path path) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
            byte[] header = new byte[10];
            if (f.read(header) < 10) return null;
            if (header[0] != 'I' || header[1] != 'D' || header[2] != '3') return null;
            int version = header[3] & 0xFF;
            if (version < 3 || version > 4) return null;
            int tagSize = ((header[6] & 0x7F) << 21) | ((header[7] & 0x7F) << 14)
                    | ((header[8] & 0x7F) << 7) | (header[9] & 0x7F);
            int limit = Math.min(tagSize, 4 * 1024 * 1024);
            long endPos = 10L + limit;
            byte[] fh = new byte[10];
            while (f.getFilePointer() + 10 <= endPos) {
                if (f.read(fh) < 10) break;
                if (fh[0] == 0) break;
                String id = new String(fh, 0, 4, StandardCharsets.US_ASCII);
                int size = (version == 4)
                        ? (((fh[4] & 0x7F) << 21) | ((fh[5] & 0x7F) << 14) | ((fh[6] & 0x7F) << 7) | (fh[7] & 0x7F))
                        : (((fh[4] & 0xFF) << 24) | ((fh[5] & 0xFF) << 16) | ((fh[6] & 0xFF) << 8) | (fh[7] & 0xFF));
                if (size <= 0 || f.getFilePointer() + size > endPos) break;
                if ("APIC".equals(id) && size < 4 * 1024 * 1024) {
                    byte[] data = new byte[size];
                    f.readFully(data);
                    return parseApicPayload(data);
                }
                f.seek(f.getFilePointer() + size);
            }
        }
        return null;
    }

    @Nullable
    private static byte[] parseApicPayload(@NonNull byte[] data) {
        if (data.length < 10) return null;
        int enc = data[0] & 0xFF;
        int pos = 1;
        // MIME string terminado en 0x00
        while (pos < data.length && data[pos] != 0) pos++;
        pos++; // saltar NUL
        if (pos >= data.length) return null;
        pos++; // saltar picture type
        // Descripción terminada en NUL (1 o 2 bytes según codificación)
        if (enc == 1 || enc == 2) {
            while (pos + 1 < data.length && (data[pos] != 0 || data[pos + 1] != 0)) pos += 2;
            pos += 2;
        } else {
            while (pos < data.length && data[pos] != 0) pos++;
            pos++;
        }
        if (pos >= data.length) return null;
        byte[] img = new byte[data.length - pos];
        System.arraycopy(data, pos, img, 0, img.length);
        return img;
    }

    @Nullable
    private static byte[] extractFlacPicture(@NonNull Path path) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
            byte[] magic = new byte[4];
            if (f.read(magic) < 4 || magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') {
                return null;
            }
            byte[] bh = new byte[4];
            while (f.read(bh) == 4) {
                boolean last = (bh[0] & 0x80) != 0;
                int type = bh[0] & 0x7F;
                int len = ((bh[1] & 0xFF) << 16) | ((bh[2] & 0xFF) << 8) | (bh[3] & 0xFF);
                if (type == 6 && len > 32 && len < 4 * 1024 * 1024) {
                    byte[] block = new byte[len];
                    f.readFully(block);
                    return parseFlacPictureBlock(block);
                }
                f.seek(f.getFilePointer() + len);
                if (last) break;
            }
        }
        return null;
    }

    @Nullable
    private static byte[] extractOggPicture(@NonNull Path path) throws IOException {
        // Buscar METADATA_BLOCK_PICTURE= en los primeros 512 KB del archivo Ogg
        byte[] buf;
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
            int toRead = (int) Math.min(f.length(), 512 * 1024);
            buf = new byte[toRead];
            f.readFully(buf);
        }
        byte[] needle = "METADATA_BLOCK_PICTURE=".getBytes(StandardCharsets.US_ASCII);
        int idx = indexOf(buf, needle);
        if (idx < 4) return null;
        int commentLen = (buf[idx - 4] & 0xFF) | ((buf[idx - 3] & 0xFF) << 8)
                | ((buf[idx - 2] & 0xFF) << 16) | ((buf[idx - 1] & 0xFF) << 24);
        int b64Start = idx + needle.length;
        int b64Len = commentLen - needle.length;
        if (b64Len <= 0 || b64Start + b64Len > buf.length) return null;
        String b64 = new String(buf, b64Start, b64Len, StandardCharsets.US_ASCII);
        byte[] block = Base64.getDecoder().decode(b64);
        return parseFlacPictureBlock(block);
    }

    @Nullable
    private static byte[] parseFlacPictureBlock(@NonNull byte[] block) {
        if (block.length < 32) return null;
        int pos = 4; // picture type
        int mimeLen = readBe32(block, pos);
        pos += 4 + Math.max(0, mimeLen);
        if (pos + 4 > block.length) return null;
        int descLen = readBe32(block, pos);
        pos += 4 + Math.max(0, descLen);
        pos += 16; // width, height, depth, colors
        if (pos + 4 > block.length) return null;
        int imgLen = readBe32(block, pos);
        pos += 4;
        if (imgLen <= 0 || pos + imgLen > block.length) return null;
        byte[] out = new byte[imgLen];
        System.arraycopy(block, pos, out, 0, imgLen);
        return out;
    }

    private static int readBe32(@NonNull byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static int indexOf(@NonNull byte[] haystack, @NonNull byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
