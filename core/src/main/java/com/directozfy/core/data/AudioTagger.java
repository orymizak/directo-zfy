package com.directozfy.core.data;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Escribe título, artista y carátula dentro del propio archivo descargado.
 *
 * - MP4/M4A: sustituye moov/udta por udta/meta/ilst (©nam, ©ART, covr). Solo si es seguro:
 *   moov antes de los datos y, o bien fragmentado con desplazamientos relativos al moof
 *   (caso de YouTube/DASH), o bien con tablas stco/co64, que se corrigen.
 * - MP3: antepone una etiqueta ID3v2.3 (TIT2, TPE1, APIC) si no tiene ya una.
 * - Otros formatos (opus, webm…): no se tocan.
 *
 * Java puro (sin Android) para poder probarlo en el ordenador. Devuelve true si escribió.
 */
public final class AudioTagger {

    private AudioTagger() {}

    public static boolean tag(File in, File out, String title, String artist, byte[] cover) throws IOException {
        String name = in.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".m4a") || name.endsWith(".mp4") || name.endsWith(".aac")) {
            return tagMp4(in, out, title, artist, cover);
        }
        if (name.endsWith(".mp3")) {
            return tagMp3(in, out, title, artist, cover);
        }
        return false;
    }

    // ---------------- MP4 ----------------

    private static final class Box {
        final long offset;
        final long size;
        final int header;
        final String type;

        Box(long offset, long size, int header, String type) {
            this.offset = offset;
            this.size = size;
            this.header = header;
            this.type = type;
        }
    }

    private static Box readBox(RandomAccessFile f, long offset, long end) throws IOException {
        if (offset + 8 > end) return null;
        f.seek(offset);
        long size = f.readInt() & 0xFFFFFFFFL;
        byte[] t = new byte[4];
        f.readFully(t);
        int header = 8;
        if (size == 1) {
            size = f.readLong();
            header = 16;
        } else if (size == 0) {
            size = end - offset;
        }
        if (size < header || offset + size > end) return null;
        return new Box(offset, size, header, new String(t, StandardCharsets.ISO_8859_1));
    }

    static boolean tagMp4(File in, File out, String title, String artist, byte[] cover) throws IOException {
        byte[] moov;
        long moovOffset;
        try (RandomAccessFile f = new RandomAccessFile(in, "r")) {
            long len = f.length();
            Box moovBox = null;
            boolean dataBeforeMoov = false;
            long off = 0;
            while (off < len) {
                Box b = readBox(f, off, len);
                if (b == null) return false;
                if ("moov".equals(b.type)) {
                    moovBox = b;
                } else if ("mdat".equals(b.type) || "moof".equals(b.type)) {
                    if (moovBox == null) dataBeforeMoov = true;
                    // Fragmentos con desplazamiento absoluto (base-data-offset) se descuadrarían.
                    if ("moof".equals(b.type) && hasAbsoluteFragmentOffsets(f, b)) return false;
                }
                off += b.size;
            }
            if (moovBox == null || dataBeforeMoov || moovBox.size > 8 * 1024 * 1024 || moovBox.header != 8) {
                return false;
            }
            moov = new byte[(int) moovBox.size];
            f.seek(moovBox.offset);
            f.readFully(moov);
            moovOffset = moovBox.offset;
        }

        byte[] newMoov = rebuildMoov(moov, title, artist, cover);
        long delta = newMoov.length - moov.length;
        if (!patchChunkOffsets(newMoov, 8, newMoov.length, delta)) return false;

        try (InputStream src = new FileInputStream(in); OutputStream dst = new FileOutputStream(out)) {
            copyBytes(src, dst, moovOffset);
            dst.write(newMoov);
            skipFully(src, moov.length);
            copyBytes(src, dst, Long.MAX_VALUE);
        }
        return true;
    }

    private static boolean hasAbsoluteFragmentOffsets(RandomAccessFile f, Box moof) throws IOException {
        long end = moof.offset + moof.size;
        long off = moof.offset + moof.header;
        while (off < end) {
            Box b = readBox(f, off, end);
            if (b == null) return true;
            if ("traf".equals(b.type)) {
                long tEnd = b.offset + b.size;
                long t = b.offset + b.header;
                while (t < tEnd) {
                    Box c = readBox(f, t, tEnd);
                    if (c == null) return true;
                    if ("tfhd".equals(c.type)) {
                        f.seek(c.offset + c.header);
                        int flags = f.readInt() & 0xFFFFFF;
                        if ((flags & 0x1) != 0) return true;
                    }
                    t += c.size;
                }
            }
            off += b.size;
        }
        return false;
    }

    /** moov sin su udta anterior + udta nuevo con las etiquetas. */
    private static byte[] rebuildMoov(byte[] moov, String title, String artist, byte[] cover) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int off = 8;
        while (off + 8 <= moov.length) {
            int size = readInt(moov, off);
            if (size < 8 || off + size > moov.length) throw new IOException("moov corrupto");
            String type = new String(moov, off + 4, 4, StandardCharsets.ISO_8859_1);
            if (!"udta".equals(type)) body.write(moov, off, size);
            off += size;
        }
        body.write(udta(title, artist, cover));
        return box("moov", body.toByteArray());
    }

    private static byte[] udta(String title, String artist, byte[] cover) throws IOException {
        ByteArrayOutputStream ilst = new ByteArrayOutputStream();
        if (title != null && !title.isEmpty()) ilst.write(textItem("©nam", title));
        if (artist != null && !artist.isEmpty()) ilst.write(textItem("©ART", artist));
        if (cover != null && cover.length > 0) {
            int kind = isPng(cover) ? 14 : 13;
            ilst.write(box("covr", dataBox(kind, cover)));
        }
        ByteArrayOutputStream hdlr = new ByteArrayOutputStream();
        hdlr.write(new byte[]{0, 0, 0, 0, 0, 0, 0, 0}); // versión/flags + pre_defined
        hdlr.write("mdir".getBytes(StandardCharsets.ISO_8859_1));
        hdlr.write("appl".getBytes(StandardCharsets.ISO_8859_1));
        hdlr.write(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0}); // reservado + nombre vacío
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(new byte[]{0, 0, 0, 0}); // versión/flags
        meta.write(box("hdlr", hdlr.toByteArray()));
        meta.write(box("ilst", ilst.toByteArray()));
        return box("udta", box("meta", meta.toByteArray()));
    }

    private static byte[] textItem(String type, String value) throws IOException {
        return box(type, dataBox(1, value.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] dataBox(int kind, byte[] payload) throws IOException {
        ByteArrayOutputStream d = new ByteArrayOutputStream();
        d.write(new byte[]{0, 0, 0, (byte) kind, 0, 0, 0, 0});
        d.write(payload);
        return box("data", d.toByteArray());
    }

    /** Corrige stco/co64 (archivos no fragmentados con moov delante de mdat). */
    private static boolean patchChunkOffsets(byte[] buf, int start, int end, long delta) {
        int off = start;
        while (off + 8 <= end) {
            int size = readInt(buf, off);
            if (size < 8 || off + size > end) return false;
            String type = new String(buf, off + 4, 4, StandardCharsets.ISO_8859_1);
            switch (type) {
                case "trak": case "mdia": case "minf": case "stbl":
                    if (!patchChunkOffsets(buf, off + 8, off + size, delta)) return false;
                    break;
                case "stco": {
                    int n = readInt(buf, off + 12);
                    for (int i = 0; i < n; i++) {
                        int p = off + 16 + i * 4;
                        long v = (readInt(buf, p) & 0xFFFFFFFFL) + delta;
                        if (v > 0xFFFFFFFFL) return false;
                        writeInt(buf, p, (int) v);
                    }
                    break;
                }
                case "co64": {
                    int n = readInt(buf, off + 12);
                    for (int i = 0; i < n; i++) {
                        int p = off + 16 + i * 8;
                        long v = (((long) readInt(buf, p)) << 32 | (readInt(buf, p + 4) & 0xFFFFFFFFL)) + delta;
                        writeInt(buf, p, (int) (v >>> 32));
                        writeInt(buf, p + 4, (int) v);
                    }
                    break;
                }
                default:
                    break;
            }
            off += size;
        }
        return true;
    }

    private static byte[] box(String type, byte[] payload) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int size = payload.length + 8;
        b.write(new byte[]{(byte) (size >>> 24), (byte) (size >>> 16), (byte) (size >>> 8), (byte) size});
        b.write(type.getBytes(StandardCharsets.ISO_8859_1));
        b.write(payload);
        return b.toByteArray();
    }

    // ---------------- MP3 (ID3v2.3) ----------------

    static boolean tagMp3(File in, File out, String title, String artist, byte[] cover) throws IOException {
        try (InputStream probe = new FileInputStream(in)) {
            byte[] head = new byte[3];
            if (probe.read(head) == 3 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                return false; // ya trae etiqueta: no se toca
            }
        }
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        if (title != null && !title.isEmpty()) frames.write(id3Text("TIT2", title));
        if (artist != null && !artist.isEmpty()) frames.write(id3Text("TPE1", artist));
        if (cover != null && cover.length > 0) {
            ByteArrayOutputStream apic = new ByteArrayOutputStream();
            apic.write(0); // ISO-8859-1
            apic.write((isPng(cover) ? "image/png" : "image/jpeg").getBytes(StandardCharsets.ISO_8859_1));
            apic.write(0);
            apic.write(3); // portada
            apic.write(0); // descripción vacía
            apic.write(cover);
            frames.write(id3Frame("APIC", apic.toByteArray()));
        }
        byte[] body = frames.toByteArray();
        int size = body.length;
        byte[] header = {'I', 'D', '3', 3, 0, 0,
                (byte) ((size >> 21) & 0x7F), (byte) ((size >> 14) & 0x7F),
                (byte) ((size >> 7) & 0x7F), (byte) (size & 0x7F)};
        try (InputStream src = new FileInputStream(in); OutputStream dst = new FileOutputStream(out)) {
            dst.write(header);
            dst.write(body);
            copyBytes(src, dst, Long.MAX_VALUE);
        }
        return true;
    }

    private static byte[] id3Text(String id, String value) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(1); // UTF-16 con BOM
        p.write(value.getBytes(StandardCharsets.UTF_16)); // Java antepone BOM (BE)
        return id3Frame(id, p.toByteArray());
    }

    private static byte[] id3Frame(String id, byte[] payload) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        f.write(id.getBytes(StandardCharsets.ISO_8859_1));
        int n = payload.length;
        f.write(new byte[]{(byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n, 0, 0});
        f.write(payload);
        return f.toByteArray();
    }

    // ---------------- utilidades ----------------

    private static boolean isPng(byte[] b) {
        return b.length > 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    private static int readInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void writeInt(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }

    private static void copyBytes(InputStream in, OutputStream out, long max) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = max;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r == -1) break;
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long s = in.skip(left);
            if (s <= 0) {
                if (in.read() == -1) throw new IOException("EOF");
                s = 1;
            }
            left -= s;
        }
    }
}
