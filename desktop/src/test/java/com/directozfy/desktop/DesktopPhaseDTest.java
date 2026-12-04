package com.directozfy.desktop;

import com.directozfy.core.data.PlaylistStore;
import com.directozfy.core.online.ExtractedSource;
import com.directozfy.core.online.OnlineTrack;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

/**
 * Pruebas JVM de la Fase D: conversión y etiquetado con ffmpeg (ogg/mp3/flac/m4a),
 * {@link DesktopDownloader} (descarga a carpeta elegida, carátula, detección de ya descargadas),
 * primer uso de carpeta y descarga de playlists remotas vinculadas ({@code sourceUri}).
 */
public class DesktopPhaseDTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void ffmpegConverterProcessesAllFourFormatsWithTagsAndCover() throws Exception {
        String ffmpeg = FfmpegLocator.find();
        assumeNotNull("ffmpeg no disponible en este entorno", ffmpeg);

        Path srcOgg = generateToneOgg(ffmpeg, 0.5);
        byte[] cover = generateTestJpeg(120, 120);

        // 1) OGG (sin convertir audio, con Vorbis comments + METADATA_BLOCK_PICTURE)
        Path outOgg = tmp.getRoot().toPath().resolve("out.ogg");
        FfmpegConverter.process(srcOgg, outOgg, DesktopSettings.FORMAT_OGG,
                "Canción Ogg", "Artista Ogg", "Álbum Ogg", cover);
        assertTrue(Files.size(outOgg) > 1000);
        LocalTrack oggTrack = LocalLibraryScanner.readTrack(outOgg, "ogg");
        assertEquals("Canción Ogg", oggTrack.title);
        assertEquals("Artista Ogg", oggTrack.artist);
        byte[] oggArt = CoverArtLoader.extractEmbeddedArt(outOgg);
        assertNotNull("Carátula incrustada en Ogg", oggArt);
        assertTrue(oggArt.length > 100);

        // 2) MP3 (ID3v2.3 + APIC)
        Path outMp3 = tmp.getRoot().toPath().resolve("out.mp3");
        FfmpegConverter.process(srcOgg, outMp3, DesktopSettings.FORMAT_MP3,
                "Canción Mp3", "Artista Mp3", "Álbum Mp3", cover);
        assertTrue(Files.size(outMp3) > 1000);
        LocalTrack mp3Track = LocalLibraryScanner.readTrack(outMp3, "mp3");
        assertEquals("Canción Mp3", mp3Track.title);
        assertEquals("Artista Mp3", mp3Track.artist);
        byte[] mp3Art = CoverArtLoader.extractEmbeddedArt(outMp3);
        assertNotNull("Carátula incrustada en MP3", mp3Art);
        assertTrue(mp3Art.length > 100);

        // 3) FLAC (Vorbis comments + PICTURE)
        Path outFlac = tmp.getRoot().toPath().resolve("out.flac");
        FfmpegConverter.process(srcOgg, outFlac, DesktopSettings.FORMAT_FLAC,
                "Canción Flac", "Artista Flac", "Álbum Flac", cover);
        assertTrue(Files.size(outFlac) > 1000);
        LocalTrack flacTrack = LocalLibraryScanner.readTrack(outFlac, "flac");
        assertEquals("Canción Flac", flacTrack.title);
        assertEquals("Artista Flac", flacTrack.artist);
        byte[] flacArt = CoverArtLoader.extractEmbeddedArt(outFlac);
        assertNotNull("Carátula incrustada en FLAC", flacArt);
        assertTrue(flacArt.length > 100);

        // 4) M4A (AAC + AudioTagger covr)
        Path outM4a = tmp.getRoot().toPath().resolve("out.m4a");
        FfmpegConverter.process(srcOgg, outM4a, DesktopSettings.FORMAT_M4A,
                "Canción M4a", "Artista M4a", "Álbum M4a", cover);
        assertTrue(Files.size(outM4a) > 1000);
        byte[] m4aArt = CoverArtLoader.extractEmbeddedArt(outM4a);
        assertNotNull("Carátula incrustada en M4A", m4aArt);
        assertTrue(m4aArt.length > 100);
    }

    @Test
    public void settingsTracksFirstUseDownloadFolder() throws Exception {
        Path dataDir = tmp.newFolder("settings-data").toPath();
        DesktopSettings settings = new DesktopSettings(new JsonKeyValueStore(dataDir.resolve("settings.json")));
        assertFalse(settings.hasChosenDownloadFolder());
        assertEquals(DesktopSettings.FORMAT_OGG, settings.getDownloadFormat());

        Path chosen = tmp.newFolder("my-downloads").toPath();
        settings.setDownloadFolder(chosen);
        assertTrue(settings.hasChosenDownloadFolder());
        assertEquals(chosen.toAbsolutePath(), settings.getDownloadFolder().toAbsolutePath());
    }

    @Test
    public void desktopDownloaderDownloadsTagsConvertsAndCachesCover() throws Exception {
        String ffmpeg = FfmpegLocator.find();
        assumeNotNull("ffmpeg no disponible en este entorno", ffmpeg);

        Path srcOgg = generateToneOgg(ffmpeg, 0.4);
        byte[] audioBytes = Files.readAllBytes(srcOgg);
        byte[] coverBytes = generateTestJpeg(160, 100);

        Path dataDir = tmp.newFolder("dl-data").toPath();
        Path cacheDir = tmp.newFolder("dl-cache").toPath();
        Path downloadDir = tmp.newFolder("dl-dest").toPath();

        DesktopSettings settings = new DesktopSettings(new JsonKeyValueStore(dataDir.resolve("settings.json")));
        settings.setDownloadFolder(downloadDir);
        settings.setDownloadFormat(DesktopSettings.FORMAT_MP3);

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread http = new Thread(() -> {
                for (int i = 0; i < 4; i++) {
                    try (Socket s = server.accept()) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                        String reqLine = br.readLine();
                        String line;
                        while ((line = br.readLine()) != null && !line.isEmpty()) { /* headers */ }
                        byte[] payload = (reqLine != null && reqLine.contains("/cover.jpg")) ? coverBytes : audioBytes;
                        String contentType = (reqLine != null && reqLine.contains("/cover.jpg")) ? "image/jpeg" : "audio/ogg";
                        OutputStream out = s.getOutputStream();
                        String header = "HTTP/1.1 200 OK\r\nContent-Type: " + contentType
                                + "\r\nContent-Length: " + payload.length
                                + "\r\nConnection: close\r\n\r\n";
                        out.write(header.getBytes(StandardCharsets.US_ASCII));
                        out.write(payload);
                        out.flush();
                    } catch (Exception ignored) {
                        break;
                    }
                }
            }, "test-dl-http");
            http.setDaemon(true);
            http.start();

            DesktopDownloader downloader = new DesktopDownloader(
                    settings,
                    track -> new ExtractedSource("http://127.0.0.1:" + port + "/audio.ogg", "audio/ogg", 320, "ogg"),
                    dataDir,
                    cacheDir
            );

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Path> downloadedFile = new AtomicReference<>();
            downloader.addListener(new DesktopDownloader.Listener() {
                @Override public void onStateChanged() {}
                @Override public void onNotice(String message) {}
                @Override public void onDownloadCompleted(Path file) {
                    downloadedFile.set(file);
                    done.countDown();
                }
            });

            OnlineTrack track = new OnlineTrack(
                    "spotify",
                    "Spotify",
                    "Brisa de Verano",
                    "Orquesta Test",
                    400L,
                    "http://127.0.0.1:" + port + "/cover.jpg",
                    "spotify:track:test-phase-d");

            assertFalse(downloader.isDownloaded(track.title, track.artistOrChannel));
            assertTrue(downloader.enqueue(track));
            assertTrue("La descarga debe completarse", done.await(15, TimeUnit.SECONDS));

            Path file = downloadedFile.get();
            assertNotNull(file);
            assertEquals("Orquesta Test - Brisa de Verano.mp3", file.getFileName().toString());
            assertTrue(Files.isRegularFile(file));
            assertTrue(downloader.isDownloaded(track.title, track.artistOrChannel));
            assertNotNull(downloader.findExisting(track.title, track.artistOrChannel));

            // Carátula lateral guardada en dataDir/covers/
            Path sidecar = dataDir.resolve("covers").resolve("Orquesta Test - Brisa de Verano.jpg");
            assertTrue(Files.isRegularFile(sidecar));
            assertTrue(Files.size(sidecar) > 100);

            // Etiquetas e imagen incrustadas en el MP3 final
            LocalTrack scanned = LocalLibraryScanner.readTrack(file, "mp3");
            assertEquals("Brisa de Verano", scanned.title);
            assertEquals("Orquesta Test", scanned.artist);
            assertNotNull(CoverArtLoader.extractEmbeddedArt(file));
        }
    }

    @Test
    public void remotePlaylistDownloadCreatesAndUpdatesLinkedLocalCopy() throws Exception {
        Path dataDir = tmp.newFolder("pl-data").toPath();
        PlaylistStore store = new PlaylistStore(new JsonKeyValueStore(dataDir.resolve("playlists.json")));

        List<OnlineTrack> firstTracks = Arrays.asList(
                new OnlineTrack("spotify", "Spotify", "Uno", "Artista A", 180_000L, null, "spotify:track:1"),
                new OnlineTrack("spotify", "Spotify", "Dos", "Artista B", 200_000L, null, "spotify:track:2")
        );

        PlaylistStore.Playlist firstLocal = OnlineViews.saveLinkedLocalPlaylist(
                store, "spotify:playlist:abc123", "Favoritas Viaje", "https://example.com/thumb.jpg", firstTracks);
        assertEquals("spotify:playlist:abc123", firstLocal.sourceUri);
        assertEquals("Favoritas Viaje", firstLocal.name);
        assertEquals(2, firstLocal.entries.size());
        assertEquals(1, store.getAll().size());

        // Volver a descargar la misma playlist remota actualizada: actualiza la misma copia sin duplicar.
        List<OnlineTrack> updatedTracks = Collections.singletonList(
                new OnlineTrack("spotify", "Spotify", "Tres", "Artista C", 210_000L, null, "spotify:track:3")
        );

        PlaylistStore.Playlist secondLocal = OnlineViews.saveLinkedLocalPlaylist(
                store, "spotify:playlist:abc123", "Favoritas Viaje 2026", "https://example.com/thumb.jpg", updatedTracks);
        assertEquals(firstLocal.id, secondLocal.id);
        assertEquals("spotify:playlist:abc123", secondLocal.sourceUri);
        assertEquals("Favoritas Viaje 2026", secondLocal.name);
        assertEquals(1, secondLocal.entries.size());
        assertEquals("spotify:track:3", secondLocal.entries.get(0).key);
        assertEquals(1, store.getAll().size());
    }

    private Path generateToneOgg(String ffmpeg, double seconds) throws Exception {
        Path out = tmp.getRoot().toPath().resolve("tone-" + System.nanoTime() + ".ogg");
        Process p = new ProcessBuilder(
                ffmpeg, "-y", "-v", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=" + seconds,
                "-ac", "2", "-c:a", "vorbis", "-strict", "-2",
                out.toAbsolutePath().toString()
        ).start();
        assertTrue(p.waitFor(15, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue());
        return out;
    }

    private static byte[] generateTestJpeg(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(0x1D, 0xB9, 0x54));
            g.fillRect(0, 0, w, h);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "jpg", baos));
        return baos.toByteArray();
    }
}
