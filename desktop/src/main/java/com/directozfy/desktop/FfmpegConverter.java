package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.AudioTagger;
import com.directozfy.core.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

/**
 * Etiquetado y conversión de descargas con {@code ffmpeg}.
 * <ul>
 *   <li><b>ogg</b> (por defecto): no reconvierte el audio ({@code -c:a copy}); solo incrusta
 *       comentarios Vorbis y carátula ({@code METADATA_BLOCK_PICTURE}). Si {@code ffmpeg} no
 *       está disponible, conserva el archivo Ogg original sin tocar.</li>
 *   <li><b>mp3</b>: {@code libmp3lame -q:a 2} con etiquetas ID3v2.3 y carátula {@code APIC}.</li>
 *   <li><b>flac</b>: {@code flac} con comentarios Vorbis y bloque {@code PICTURE}.</li>
 *   <li><b>m4a</b>: {@code aac -b:a 256k} con {@code -movflags +faststart} y etiquetado final con
 *       {@link AudioTagger} ({@code ©nam}, {@code ©ART}, {@code covr}).</li>
 * </ul>
 */
public final class FfmpegConverter {

    private static final String TAG = "FfmpegConverter";
    private static final long TIMEOUT_SECONDS = 180L;

    private FfmpegConverter() {
    }

    /**
     * Convierte (si {@code targetFormat} no es {@code ogg}) y escribe etiquetas y carátula en
     * {@code output}.
     */
    public static void process(@NonNull Path input,
                               @NonNull Path output,
                               @NonNull String targetFormat,
                               @Nullable String title,
                               @Nullable String artist,
                               @Nullable String album,
                               @Nullable byte[] coverBytes) throws IOException {
        String fmt = normalizeFormat(targetFormat);
        String ffmpeg = FfmpegLocator.find();

        if (DesktopSettings.FORMAT_OGG.equals(fmt)) {
            processOgg(ffmpeg, input, output, title, artist, album, coverBytes);
            return;
        }
        if (ffmpeg == null) {
            throw new IOException("ffmpeg not found");
        }
        switch (fmt) {
            case DesktopSettings.FORMAT_MP3:
                convertWithAttachedCover(ffmpeg, input, output,
                        new String[]{"-c:a", "libmp3lame", "-q:a", "2", "-id3v2_version", "3"},
                        title, artist, album, coverBytes);
                break;
            case DesktopSettings.FORMAT_FLAC:
                convertWithAttachedCover(ffmpeg, input, output,
                        new String[]{"-c:a", "flac"},
                        title, artist, album, coverBytes);
                break;
            case DesktopSettings.FORMAT_M4A:
                convertM4a(ffmpeg, input, output, title, artist, album, coverBytes);
                break;
            default:
                Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
                break;
        }
    }

    @NonNull
    public static String normalizeFormat(@Nullable String format) {
        if (format == null) return DesktopSettings.FORMAT_OGG;
        String lower = format.trim().toLowerCase(Locale.ROOT);
        if (DesktopSettings.FORMAT_MP3.equals(lower)
                || DesktopSettings.FORMAT_FLAC.equals(lower)
                || DesktopSettings.FORMAT_M4A.equals(lower)) {
            return lower;
        }
        return DesktopSettings.FORMAT_OGG;
    }

    private static void processOgg(@Nullable String ffmpeg,
                                   @NonNull Path input,
                                   @NonNull Path output,
                                   @Nullable String title,
                                   @Nullable String artist,
                                   @Nullable String album,
                                   @Nullable byte[] coverBytes) throws IOException {
        boolean hasMeta = notEmpty(title) || notEmpty(artist) || notEmpty(album)
                || (coverBytes != null && coverBytes.length > 16);
        if (ffmpeg == null || !hasMeta) {
            Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
            return;
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpeg);
        cmd.add("-y");
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(input.toAbsolutePath().toString());
        cmd.add("-map");
        cmd.add("0:a");
        cmd.add("-c:a");
        cmd.add("copy");
        addStreamMetadata(cmd, "TITLE", title);
        addStreamMetadata(cmd, "ARTIST", artist);
        addStreamMetadata(cmd, "ALBUM", album);
        if (coverBytes != null && coverBytes.length > 16) {
            String b64 = Base64.getEncoder().encodeToString(buildFlacPictureBlock(coverBytes));
            cmd.add("-metadata:s:a:0");
            cmd.add("METADATA_BLOCK_PICTURE=" + b64);
        }
        cmd.add(output.toAbsolutePath().toString());

        try {
            runFfmpeg(cmd);
        } catch (IOException e) {
            // Ogg sin convertir: si el remux de etiquetas falla, conservar el audio original.
            Log.w(TAG, "No se pudieron incrustar etiquetas en Ogg; se conserva el original", e);
            Files.deleteIfExists(output);
            Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void convertWithAttachedCover(@NonNull String ffmpeg,
                                                 @NonNull Path input,
                                                 @NonNull Path output,
                                                 @NonNull String[] codecArgs,
                                                 @Nullable String title,
                                                 @Nullable String artist,
                                                 @Nullable String album,
                                                 @Nullable byte[] coverBytes) throws IOException {
        Path coverFile = null;
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(ffmpeg);
            cmd.add("-y");
            cmd.add("-v");
            cmd.add("error");
            cmd.add("-i");
            cmd.add(input.toAbsolutePath().toString());
            if (coverBytes != null && coverBytes.length > 16) {
                String ext = isPng(coverBytes) ? ".png" : ".jpg";
                coverFile = Files.createTempFile(output.getParent(), "cover-", ext);
                Files.write(coverFile, coverBytes);
                cmd.add("-i");
                cmd.add(coverFile.toAbsolutePath().toString());
                cmd.add("-map");
                cmd.add("0:a");
                cmd.add("-map");
                cmd.add("1:v");
            } else {
                cmd.add("-map");
                cmd.add("0:a");
            }
            cmd.add("-map_metadata");
            cmd.add("0");
            for (String arg : codecArgs) cmd.add(arg);
            if (coverFile != null) {
                cmd.add("-c:v");
                cmd.add("copy");
                cmd.add("-disposition:v:0");
                cmd.add("attached_pic");
                cmd.add("-metadata:s:v");
                cmd.add("title=Album cover");
                cmd.add("-metadata:s:v");
                cmd.add("comment=Cover (front)");
            }
            addContainerMetadata(cmd, "title", title);
            addContainerMetadata(cmd, "artist", artist);
            addContainerMetadata(cmd, "album", album);
            cmd.add(output.toAbsolutePath().toString());
            runFfmpeg(cmd);
        } finally {
            if (coverFile != null) {
                try {
                    Files.deleteIfExists(coverFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void convertM4a(@NonNull String ffmpeg,
                                   @NonNull Path input,
                                   @NonNull Path output,
                                   @Nullable String title,
                                   @Nullable String artist,
                                   @Nullable String album,
                                   @Nullable byte[] coverBytes) throws IOException {
        Path rawM4a = Files.createTempFile(output.getParent(), "conv-", ".m4a");
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(ffmpeg);
            cmd.add("-y");
            cmd.add("-v");
            cmd.add("error");
            cmd.add("-i");
            cmd.add(input.toAbsolutePath().toString());
            cmd.add("-map");
            cmd.add("0:a");
            cmd.add("-map_metadata");
            cmd.add("0");
            cmd.add("-c:a");
            cmd.add("aac");
            cmd.add("-b:a");
            cmd.add("256k");
            cmd.add("-movflags");
            cmd.add("+faststart");
            addContainerMetadata(cmd, "title", title);
            addContainerMetadata(cmd, "artist", artist);
            addContainerMetadata(cmd, "album", album);
            cmd.add(rawM4a.toAbsolutePath().toString());
            runFfmpeg(cmd);

            boolean tagged = false;
            try {
                tagged = AudioTagger.tag(rawM4a.toFile(), output.toFile(), title, artist, coverBytes);
            } catch (IOException e) {
                Log.w(TAG, "AudioTagger no pudo etiquetar M4A", e);
            }
            if (!tagged) {
                Files.move(rawM4a, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(rawM4a);
            } catch (IOException ignored) {
            }
        }
    }

    private static void runFfmpeg(@NonNull List<String> cmd) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String outputText = readAll(p.getInputStream());
        boolean finished;
        try {
            finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("ffmpeg interrupted", e);
        }
        if (!finished) {
            p.destroyForcibly();
            throw new IOException("ffmpeg timed out");
        }
        if (p.exitValue() != 0) {
            String msg = outputText.trim();
            throw new IOException("ffmpeg exit " + p.exitValue() + (msg.isEmpty() ? "" : ": " + msg));
        }
    }

    @NonNull
    private static String readAll(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) != -1) {
            if (baos.size() < 16 * 1024) {
                baos.write(buf, 0, r);
            }
        }
        return baos.toString(StandardCharsets.UTF_8);
    }

    private static void addContainerMetadata(@NonNull List<String> cmd, @NonNull String key, @Nullable String value) {
        if (notEmpty(value)) {
            cmd.add("-metadata");
            cmd.add(key + "=" + value.trim());
        }
    }

    private static void addStreamMetadata(@NonNull List<String> cmd, @NonNull String key, @Nullable String value) {
        if (notEmpty(value)) {
            cmd.add("-metadata:s:a:0");
            cmd.add(key + "=" + value.trim());
        }
    }

    private static boolean notEmpty(@Nullable String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static boolean isPng(@NonNull byte[] b) {
        return b.length > 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    /** Construye un bloque FLAC PICTURE (RFC 9639) para {@code METADATA_BLOCK_PICTURE} en Vorbis. */
    @NonNull
    static byte[] buildFlacPictureBlock(@NonNull byte[] imageBytes) {
        String mime = isPng(imageBytes) ? "image/png" : "image/jpeg";
        byte[] mimeBytes = mime.getBytes(StandardCharsets.US_ASCII);
        int width = 0;
        int height = 0;
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (img != null) {
                width = img.getWidth();
                height = img.getHeight();
            }
        } catch (Exception ignored) {
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(32 + mimeBytes.length + imageBytes.length);
        writeBe32(out, 3); // Cover (front)
        writeBe32(out, mimeBytes.length);
        out.write(mimeBytes, 0, mimeBytes.length);
        writeBe32(out, 0); // descripción vacía
        writeBe32(out, width);
        writeBe32(out, height);
        writeBe32(out, 24); // color depth
        writeBe32(out, 0); // indexed colors
        writeBe32(out, imageBytes.length);
        out.write(imageBytes, 0, imageBytes.length);
        return out.toByteArray();
    }

    private static void writeBe32(@NonNull ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }
}
