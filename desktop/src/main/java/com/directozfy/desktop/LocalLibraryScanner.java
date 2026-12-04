package com.directozfy.desktop;

import androidx.annotation.NonNull;

import com.directozfy.core.data.DownloadNames;
import com.directozfy.core.util.Log;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Escáner de biblioteca local en Java puro (sin dependencias externas).
 * <p>
 * Lee etiquetas de:
 * <ul>
 *   <li><b>Ogg Vorbis (.ogg)</b>: comentarios Vorbis + duración aproximada desde la última página Ogg.</li>
 *   <li><b>FLAC (.flac)</b>: bloque STREAMINFO (duración) y VORBIS_COMMENT (etiquetas).</li>
 *   <li><b>MP3 (.mp3)</b>: ID3v2.3/v2.4 (TIT2, TPE1, TALB) y respaldo ID3v1.</li>
 * </ul>
 * Para formatos restantes o archivos sin etiquetas, extrae artista y título del nombre
 * usando {@link DownloadNames#parseDownloadName(String)}.
 */
public final class LocalLibraryScanner {

    private static final String TAG = "LocalLibraryScanner";
    private static final Set<String> EXTENSIONS = new HashSet<>();

    static {
        for (String ext : DownloadNames.AUDIO_EXTS) {
            EXTENSIONS.add(ext.toLowerCase(Locale.ROOT));
        }
    }

    private LocalLibraryScanner() {
    }

    @NonNull
    public static List<LocalTrack> scan(@NonNull List<Path> folders) {
        List<LocalTrack> tracks = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        for (Path folder : folders) {
            if (folder == null || !Files.isDirectory(folder)) continue;
            try (Stream<Path> stream = Files.walk(folder, FileVisitOption.FOLLOW_LINKS)) {
                stream.filter(Files::isRegularFile).forEach(p -> {
                    Path norm = p.toAbsolutePath().normalize();
                    if (!seen.add(norm)) return;
                    String ext = extensionOf(norm);
                    if (!EXTENSIONS.contains(ext)) return;
                    tracks.add(readTrack(norm, ext));
                });
            } catch (IOException e) {
                Log.w(TAG, "Error escaneando carpeta " + folder, e);
            }
        }
        tracks.sort(Comparator.comparing(t -> t.title.toLowerCase(Locale.ROOT)));
        return tracks;
    }

    @NonNull
    static LocalTrack readTrack(@NonNull Path file, @NonNull String ext) {
        String title = "";
        String artist = "";
        String album = "";
        long durationMs = 0L;
        long mtime = 0L;
        try {
            mtime = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException ignored) {
        }

        try {
            TagInfo info = null;
            if ("ogg".equals(ext)) {
                info = readOggVorbis(file);
            } else if ("flac".equals(ext)) {
                info = readFlac(file);
            } else if ("mp3".equals(ext)) {
                info = readMp3(file);
            }
            if (info != null) {
                if (info.title != null) title = info.title.trim();
                if (info.artist != null) artist = info.artist.trim();
                if (info.album != null) album = info.album.trim();
                durationMs = info.durationMs;
            }
        } catch (Exception e) {
            Log.d(TAG, "Etiquetas no legibles en " + file.getFileName() + ": " + e.getMessage());
        }

        String baseName = stripExtension(file.getFileName().toString());
        if (title.isEmpty() || artist.isEmpty()) {
            String[] parsed = DownloadNames.parseDownloadName(baseName);
            if (title.isEmpty()) title = parsed[0].isEmpty() ? baseName : parsed[0];
            if (artist.isEmpty()) artist = parsed[1];
        }
        return new LocalTrack(file, title, artist, album, durationMs, mtime);
    }

    // ------------------------------------------------------------------------ Ogg Vorbis

    private static final class TagInfo {
        String title;
        String artist;
        String album;
        long durationMs;
    }

    private static TagInfo readOggVorbis(@NonNull Path file) throws IOException {
        TagInfo info = new TagInfo();
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            int readLen = (int) Math.min(len, 128 * 1024);
            byte[] head = new byte[readLen];
            raf.readFully(head);

            int sampleRate = 0;
            // Buscar cabecera de identificación "\x01vorbis"
            int idPos = indexOf(head, new byte[]{1, 'v', 'o', 'r', 'b', 'i', 's'}, 0);
            if (idPos >= 0 && idPos + 16 <= head.length) {
                sampleRate = ByteBuffer.wrap(head, idPos + 12, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            }

            // Buscar cabecera de comentarios "\x03vorbis"
            int cPos = indexOf(head, new byte[]{3, 'v', 'o', 'r', 'b', 'i', 's'}, 0);
            if (cPos >= 0) {
                parseVorbisComments(head, cPos + 7, head.length, info);
            }

            // Duración: buscar la última página "OggS" al final del archivo y leer granule position (offset +6, 8 bytes LE)
            if (sampleRate > 0 && len > 28) {
                int tailLen = (int) Math.min(len, 64 * 1024);
                byte[] tail = new byte[tailLen];
                raf.seek(len - tailLen);
                raf.readFully(tail);
                int lastOgg = lastIndexOf(tail, new byte[]{'O', 'g', 'g', 'S'});
                if (lastOgg >= 0 && lastOgg + 14 <= tail.length) {
                    long granule = ByteBuffer.wrap(tail, lastOgg + 6, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
                    if (granule > 0) {
                        info.durationMs = (granule * 1000L) / sampleRate;
                    }
                }
            }
        }
        return info;
    }

    private static void parseVorbisComments(byte[] data, int offset, int limit, TagInfo info) {
        if (offset + 4 > limit) return;
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int vendorLen = bb.getInt(offset);
        int pos = offset + 4;
        if (vendorLen < 0 || pos + vendorLen + 4 > limit) return;
        pos += vendorLen;
        int count = bb.getInt(pos);
        pos += 4;
        if (count < 0 || count > 256) return;
        for (int i = 0; i < count && pos + 4 <= limit; i++) {
            int entryLen = bb.getInt(pos);
            pos += 4;
            if (entryLen < 0 || pos + entryLen > limit) break;
            String entry = new String(data, pos, entryLen, StandardCharsets.UTF_8);
            pos += entryLen;
            int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            String k = entry.substring(0, eq).toUpperCase(Locale.ROOT);
            String v = entry.substring(eq + 1).trim();
            if ("TITLE".equals(k) && info.title == null) info.title = v;
            else if ("ARTIST".equals(k) && info.artist == null) info.artist = v;
            else if ("ALBUM".equals(k) && info.album == null) info.album = v;
        }
    }

    // ------------------------------------------------------------------------ FLAC

    private static TagInfo readFlac(@NonNull Path file) throws IOException {
        TagInfo info = new TagInfo();
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            byte[] magic = new byte[4];
            if (raf.read(magic) != 4 || magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') {
                return info;
            }
            boolean last = false;
            while (!last) {
                int header = raf.read();
                if (header < 0) break;
                last = (header & 0x80) != 0;
                int type = header & 0x7F;
                int b1 = raf.read(), b2 = raf.read(), b3 = raf.read();
                if (b3 < 0) break;
                int blockLen = ((b1 & 0xFF) << 16) | ((b2 & 0xFF) << 8) | (b3 & 0xFF);
                if (type == 0 && blockLen >= 18) {
                    // STREAMINFO: bytes 10..17 contienen sampleRate (20 bits), channels (3), bps (5), totalSamples (36)
                    byte[] si = new byte[blockLen];
                    raf.readFully(si);
                    int sampleRate = ((si[10] & 0xFF) << 12) | ((si[11] & 0xFF) << 4) | ((si[12] & 0xF0) >>> 4);
                    long totalSamples = ((long) (si[13] & 0x0F) << 32)
                            | ((long) (si[14] & 0xFF) << 24)
                            | ((long) (si[15] & 0xFF) << 16)
                            | ((long) (si[16] & 0xFF) << 8)
                            | ((long) (si[17] & 0xFF));
                    if (sampleRate > 0 && totalSamples > 0) {
                        info.durationMs = (totalSamples * 1000L) / sampleRate;
                    }
                } else if (type == 4 && blockLen > 0 && blockLen <= 256 * 1024) {
                    byte[] vc = new byte[blockLen];
                    raf.readFully(vc);
                    parseVorbisComments(vc, 0, vc.length, info);
                } else {
                    raf.skipBytes(blockLen);
                }
            }
        }
        return info;
    }

    // ------------------------------------------------------------------------ MP3 (ID3v2 + ID3v1)

    private static TagInfo readMp3(@NonNull Path file) throws IOException {
        TagInfo info = new TagInfo();
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            if (len >= 10) {
                byte[] hdr = new byte[10];
                raf.readFully(hdr);
                if (hdr[0] == 'I' && hdr[1] == 'D' && hdr[2] == '3') {
                    int version = hdr[3] & 0xFF;
                    int tagSize = ((hdr[6] & 0x7F) << 21) | ((hdr[7] & 0x7F) << 14)
                            | ((hdr[8] & 0x7F) << 7) | (hdr[9] & 0x7F);
                    int toRead = Math.min(tagSize, 256 * 1024);
                    if (toRead > 0 && (version == 3 || version == 4)) {
                        byte[] data = new byte[toRead];
                        raf.readFully(data);
                        parseId3v2Frames(data, version, info);
                    }
                }
            }
            if ((info.title == null || info.artist == null) && len >= 128) {
                raf.seek(len - 128);
                byte[] tail = new byte[128];
                raf.readFully(tail);
                if (tail[0] == 'T' && tail[1] == 'A' && tail[2] == 'G') {
                    if (info.title == null) info.title = trimNulls(new String(tail, 3, 30, StandardCharsets.ISO_8859_1));
                    if (info.artist == null) info.artist = trimNulls(new String(tail, 33, 30, StandardCharsets.ISO_8859_1));
                    if (info.album == null) info.album = trimNulls(new String(tail, 63, 30, StandardCharsets.ISO_8859_1));
                }
            }
        }
        return info;
    }

    private static void parseId3v2Frames(byte[] data, int version, TagInfo info) {
        int pos = 0;
        Map<String, String> frames = new HashMap<>();
        while (pos + 10 <= data.length) {
            if (data[pos] == 0) break;
            String id = new String(data, pos, 4, StandardCharsets.US_ASCII);
            int size;
            if (version == 4) {
                size = ((data[pos + 4] & 0x7F) << 21) | ((data[pos + 5] & 0x7F) << 14)
                        | ((data[pos + 6] & 0x7F) << 7) | (data[pos + 7] & 0x7F);
            } else {
                size = ((data[pos + 4] & 0xFF) << 24) | ((data[pos + 5] & 0xFF) << 16)
                        | ((data[pos + 6] & 0xFF) << 8) | (data[pos + 7] & 0xFF);
            }
            pos += 10;
            if (size <= 0 || pos + size > data.length) break;
            if ("TIT2".equals(id) || "TPE1".equals(id) || "TALB".equals(id)) {
                String text = decodeId3Text(data, pos, size);
                if (!text.isEmpty()) frames.putIfAbsent(id, text);
            }
            pos += size;
        }
        info.title = frames.get("TIT2");
        info.artist = frames.get("TPE1");
        info.album = frames.get("TALB");
    }

    private static String decodeId3Text(byte[] data, int offset, int length) {
        if (length <= 1) return "";
        int enc = data[offset] & 0xFF;
        int start = offset + 1;
        int len = length - 1;
        String s;
        switch (enc) {
            case 0:
                s = new String(data, start, len, StandardCharsets.ISO_8859_1);
                break;
            case 1:
                s = new String(data, start, len, StandardCharsets.UTF_16);
                break;
            case 2:
                s = new String(data, start, len, StandardCharsets.UTF_16BE);
                break;
            default:
                s = new String(data, start, len, StandardCharsets.UTF_8);
                break;
        }
        return trimNulls(s);
    }

    // ------------------------------------------------------------------------ Helpers

    private static String trimNulls(String s) {
        int end = s.indexOf('\0');
        if (end >= 0) s = s.substring(0, end);
        return s.trim();
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = haystack.length - needle.length; i >= 0; i--) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    @NonNull
    private static String extensionOf(@NonNull Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    @NonNull
    private static String stripExtension(@NonNull String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
