package com.directozfy.desktop;

import com.directozfy.core.online.ExtractedSource;
import com.directozfy.core.online.OnlineTrack;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedReader;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

/** Pruebas JVM de la Fase C: motor ffmpeg, volumen, seek HTTP, cola, repetir y preferDownloaded. */
public class DesktopPhaseCTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Sink en memoria para pruebas deterministas sin depender del hardware de sonido en CI. */
    private static final class MemorySink implements FfmpegAudioEngine.AudioSink {
        final AtomicLong bytesWritten = new AtomicLong();
        volatile boolean paused = false;
        volatile boolean closed = false;
        volatile long delayMsPerWrite = 0;

        @Override public void open(AudioFormat format) {}
        @Override public void start() { paused = false; }
        @Override public void stop() { paused = true; }
        @Override public void flush() {}
        @Override public void drain() {}
        @Override public void close() { closed = true; }

        @Override
        public int write(byte[] data, int offset, int length) {
            if (delayMsPerWrite > 0) {
                try {
                    Thread.sleep(delayMsPerWrite);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            bytesWritten.addAndGet(length);
            return length;
        }
    }

    @Test
    public void applyVolumeScalesPcm16LeCorrectly() {
        // Dos muestras: +20000 y -10000 en little-endian
        byte[] pcm = new byte[]{
                (byte) (20000 & 0xFF), (byte) ((20000 >> 8) & 0xFF),
                (byte) (-10000 & 0xFF), (byte) ((-10000 >> 8) & 0xFF)
        };
        FfmpegAudioEngine.applyVolume(pcm, pcm.length, 0.5f);
        int s0 = (pcm[0] & 0xFF) | (pcm[1] << 8);
        int s1 = (pcm[2] & 0xFF) | (pcm[3] << 8);
        assertEquals(10000, s0);
        assertEquals(-5000, s1);

        FfmpegAudioEngine.applyVolume(pcm, pcm.length, 0.0f);
        assertEquals(0, (pcm[0] & 0xFF) | (pcm[1] << 8));
        assertEquals(0, (pcm[2] & 0xFF) | (pcm[3] << 8));
    }

    @Test
    public void ffmpegEnginePlaysPausesSeeksAndEnds() throws Exception {
        String ffmpeg = FfmpegLocator.find();
        assumeNotNull("ffmpeg no disponible en este entorno", ffmpeg);

        Path ogg = generateToneOgg(ffmpeg, 1.2);

        MemorySink sink = new MemorySink();
        sink.delayMsPerWrite = 4;
        FfmpegAudioEngine engine = new FfmpegAudioEngine(() -> sink);

        CountDownLatch ended = new CountDownLatch(1);
        AtomicReference<String> error = new AtomicReference<>();
        engine.setListener(new FfmpegAudioEngine.Listener() {
            @Override public void onStateChanged(FfmpegAudioEngine.State state) {}
            @Override public void onPositionChanged(long positionMs) {}
            @Override public void onTrackEnded() { ended.countDown(); }
            @Override public void onError(String message) { error.set(message); ended.countDown(); }
        });

        engine.setVolume(0.75f);
        engine.play(ogg.toAbsolutePath().toString(), 0L);
        assertEquals(FfmpegAudioEngine.State.PLAYING, engine.getState());

        Thread.sleep(80);
        engine.pause();
        assertEquals(FfmpegAudioEngine.State.PAUSED, engine.getState());
        engine.resume();
        assertEquals(FfmpegAudioEngine.State.PLAYING, engine.getState());

        // Saltar a 0.6 s y dejar terminar
        engine.seekTo(600L);
        assertTrue("La pista debe terminar en < 5 s", ended.await(5, TimeUnit.SECONDS));
        assertNull("No debe haber error: " + error.get(), error.get());
        assertTrue("Debe haber escrito bytes PCM", sink.bytesWritten.get() > 16_000);
        assertTrue("Posición final debe reflejar el seek >= 600 ms", engine.getPositionMs() >= 600L);
        engine.shutdown();
    }

    @Test
    public void ffmpegEngineSeeksOverHttpRange() throws Exception {
        String ffmpeg = FfmpegLocator.find();
        assumeNotNull("ffmpeg no disponible en este entorno", ffmpeg);

        Path ogg = generateToneOgg(ffmpeg, 1.0);
        byte[] fileBytes = Files.readAllBytes(ogg);

        // Mini servidor HTTP con Range en loopback (simulando SpotifyStreamServer)
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept()) {
                        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                        String line = r.readLine();
                        if (line == null) continue;
                        String range = null;
                        String h;
                        while ((h = r.readLine()) != null && !h.isEmpty()) {
                            if (h.toLowerCase().startsWith("range:")) {
                                range = h.substring(6).trim();
                            }
                        }
                        int start = 0;
                        int end = fileBytes.length - 1;
                        boolean partial = false;
                        if (range != null && range.startsWith("bytes=")) {
                            String[] parts = range.substring(6).split("-", -1);
                            if (!parts[0].isEmpty()) start = Integer.parseInt(parts[0]);
                            if (parts.length > 1 && !parts[1].isEmpty()) end = Math.min(Integer.parseInt(parts[1]), end);
                            partial = true;
                        }
                        int len = Math.max(0, end - start + 1);
                        String resp = (partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n")
                                + "Content-Type: audio/ogg\r\n"
                                + "Accept-Ranges: bytes\r\n"
                                + "Content-Length: " + len + "\r\n"
                                + (partial ? ("Content-Range: bytes " + start + "-" + end + "/" + fileBytes.length + "\r\n") : "")
                                + "Connection: close\r\n\r\n";
                        OutputStream out = s.getOutputStream();
                        out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        out.write(fileBytes, start, len);
                        out.flush();
                    } catch (Exception ignored) {
                    }
                }
            }, "test-range-httpd");
            srv.setDaemon(true);
            srv.start();

            MemorySink sink = new MemorySink();
            FfmpegAudioEngine engine = new FfmpegAudioEngine(() -> sink);
            CountDownLatch ended = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            engine.setListener(new FfmpegAudioEngine.Listener() {
                @Override public void onStateChanged(FfmpegAudioEngine.State state) {}
                @Override public void onPositionChanged(long positionMs) {}
                @Override public void onTrackEnded() { ended.countDown(); }
                @Override public void onError(String message) { error.set(message); ended.countDown(); }
            });

            engine.play("http://127.0.0.1:" + port + "/track/test", 400L);
            assertTrue("Stream HTTP debe terminar en < 5 s", ended.await(5, TimeUnit.SECONDS));
            assertNull("No debe fallar el seek HTTP: " + error.get(), error.get());
            assertTrue("Debe producir PCM tras seek HTTP", sink.bytesWritten.get() > 8_000);
            engine.shutdown();
        }
    }

    @Test
    public void playerControllerPreferDownloadedAndQueueFlow() throws Exception {
        String ffmpeg = FfmpegLocator.find();
        assumeNotNull("ffmpeg no disponible en este entorno", ffmpeg);

        Path dataDir = tmp.newFolder("data").toPath();
        Path musicDir = tmp.newFolder("music").toPath();
        Path downloadedFile = musicDir.resolve("Daft Punk - Harder Better.ogg");
        Files.copy(generateToneOgg(ffmpeg, 0.4), downloadedFile);

        DesktopSettings settings = new DesktopSettings(new JsonKeyValueStore(dataDir.resolve("settings.json")));
        settings.setPreferDownloaded(true);
        LocalLibrary library = new LocalLibrary(dataDir);
        CountDownLatch scanDone = new CountDownLatch(1);
        library.rescanAsync(Collections.singletonList(musicDir), scanDone::countDown);
        assertTrue(scanDone.await(5, TimeUnit.SECONDS));
        assertEquals(1, library.getTracks().size());

        AtomicInteger extractorCalls = new AtomicInteger();
        FfmpegAudioEngine engine = new FfmpegAudioEngine(MemorySink::new);
        PlayerController controller = new PlayerController(engine, library, settings, track -> {
            extractorCalls.incrementAndGet();
            return new ExtractedSource(downloadedFile.toAbsolutePath().toString(), "ogg", 320, "test");
        });

        OnlineTrack online = new OnlineTrack("spotify", "", "Harder Better", "Daft Punk", 400L, null, "spotify:track:abc");
        PlayableTrack resolved = controller.preferDownloaded(PlayableTrack.fromOnline(online));
        assertFalse("Con preferDownloaded=true debe resolver al archivo local", resolved.isOnline());
        assertEquals(downloadedFile.toAbsolutePath(), resolved.localPath.toAbsolutePath());

        // Reproducir cola de 2 pistas y verificar que no llama al extractor para la descargada
        PlayableTrack localTrack = PlayableTrack.fromLocal(library.getTracks().get(0));
        controller.playQueue(Arrays.asList(PlayableTrack.fromOnline(online), localTrack), 0);
        assertEquals(0, extractorCalls.get());
        assertEquals(2, controller.getQueue().size());
        assertEquals(1, library.history().getAll().size());

        // Modos shuffle y repeat
        assertFalse(controller.isShuffle());
        controller.toggleShuffle();
        assertTrue(controller.isShuffle());
        assertEquals(PlayerController.RepeatMode.OFF, controller.getRepeat());
        controller.cycleRepeat();
        assertEquals(PlayerController.RepeatMode.ALL, controller.getRepeat());
        controller.cycleRepeat();
        assertEquals(PlayerController.RepeatMode.ONE, controller.getRepeat());
        controller.cycleRepeat();
        assertEquals(PlayerController.RepeatMode.OFF, controller.getRepeat());

        // Con preferDownloaded=false no sustituye la pista online
        settings.setPreferDownloaded(false);
        PlayableTrack stillOnline = controller.preferDownloaded(PlayableTrack.fromOnline(online));
        assertTrue(stillOnline.isOnline());

        controller.shutdown();
        library.shutdown();
    }

    private Path generateToneOgg(String ffmpeg, double seconds) throws Exception {
        Path out = tmp.newFile("tone_" + System.nanoTime() + ".ogg").toPath();
        Process p = new ProcessBuilder(
                ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=" + seconds,
                "-c:a", "libopus",
                out.toAbsolutePath().toString()
        ).start();
        assertEquals(0, p.waitFor());
        return out;
    }
}
