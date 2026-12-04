package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.util.Log;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Motor de audio de escritorio: decodifica cualquier fuente (archivo local o URL HTTP de
 * {@code SpotifyStreamServer}) con {@code ffmpeg} a PCM 44,1 kHz 16-bit estéreo y lo reproduce
 * mediante {@link SourceDataLine}.
 *
 * <ul>
 *   <li>Pausa: detiene el envío al dispositivo sin perder la posición ni reiniciar el proceso.</li>
 *   <li>Salto (seek): reinicia {@code ffmpeg} con {@code -ss}.</li>
 *   <li>Volumen: escalado PCM por software (0.0 a 1.0) para funcionar igual en macOS, Windows y Linux.</li>
 * </ul>
 */
public final class FfmpegAudioEngine {

    private static final String TAG = "FfmpegAudioEngine";
    public static final int SAMPLE_RATE = 44100;
    public static final int CHANNELS = 2;
    public static final int BYTES_PER_FRAME = 4; // 16-bit * 2 canales
    private static final int BUFFER_BYTES = 4096; // ~23 ms por bloque

    public enum State {
        IDLE,
        PLAYING,
        PAUSED
    }

    public interface Listener {
        void onStateChanged(@NonNull State state);
        void onPositionChanged(long positionMs);
        void onTrackEnded();
        void onError(@NonNull String message);
    }

    /** Salida de audio inyectable (por defecto {@link SourceDataLine}; sustituible en pruebas). */
    public interface AudioSink {
        void open(AudioFormat format) throws LineUnavailableException;
        void start();
        void stop();
        void flush();
        int write(byte[] data, int offset, int length);
        void drain();
        void close();
    }

    public static final class LineAudioSink implements AudioSink {
        private SourceDataLine line;

        @Override
        public void open(AudioFormat format) throws LineUnavailableException {
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
            line = (SourceDataLine) AudioSystem.getLine(info);
            line.open(format, BUFFER_BYTES * 8);
        }

        @Override
        public void start() {
            if (line != null) line.start();
        }

        @Override
        public void stop() {
            if (line != null) line.stop();
        }

        @Override
        public void flush() {
            if (line != null) line.flush();
        }

        @Override
        public int write(byte[] data, int offset, int length) {
            return line != null ? line.write(data, offset, length) : length;
        }

        @Override
        public void drain() {
            if (line != null) line.drain();
        }

        @Override
        public void close() {
            if (line != null) {
                try {
                    line.stop();
                    line.flush();
                    line.close();
                } catch (Exception ignored) {
                }
                line = null;
            }
        }
    }

    public interface SinkFactory {
        @NonNull AudioSink create();
    }

    private final SinkFactory sinkFactory;
    private final Object stateLock = new Object();
    private final Object pauseLock = new Object();
    private final AtomicInteger generation = new AtomicInteger(0);

    @Nullable private volatile Listener listener;
    private volatile State state = State.IDLE;
    private volatile boolean paused = false;
    private volatile float volume = 1.0f;
    private volatile String currentSource = null;
    private volatile long basePositionMs = 0L;
    private volatile long framesWritten = 0L;

    private Process activeProcess;
    private AudioSink activeSink;
    private Thread activeThread;

    public FfmpegAudioEngine() {
        this(LineAudioSink::new);
    }

    public FfmpegAudioEngine(@NonNull SinkFactory sinkFactory) {
        this.sinkFactory = sinkFactory;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    @NonNull
    public State getState() {
        return state;
    }

    public float getVolume() {
        return volume;
    }

    public void setVolume(float volume) {
        this.volume = Math.max(0f, Math.min(1f, volume));
    }

    /** Posición aproximada actual en milisegundos. */
    public long getPositionMs() {
        return basePositionMs + (framesWritten * 1000L) / SAMPLE_RATE;
    }

    /** Inicia la reproducción de {@code source} (ruta local o URL HTTP) desde {@code startMs}. */
    public void play(@NonNull String source, long startMs) {
        String ffmpeg = FfmpegLocator.find();
        if (ffmpeg == null) {
            stop();
            notifyError("ffmpeg no encontrado en el sistema");
            return;
        }
        long clampedStart = Math.max(0L, startMs);
        int gen = generation.incrementAndGet();
        stopCurrentInternal();

        synchronized (stateLock) {
            currentSource = source;
            basePositionMs = clampedStart;
            framesWritten = 0L;
            paused = false;
            setState(State.PLAYING);
        }

        Thread worker = new Thread(() -> runPlayback(ffmpeg, source, clampedStart, gen),
                "directo-zfy-audio-" + gen);
        worker.setDaemon(true);
        synchronized (stateLock) {
            activeThread = worker;
        }
        worker.start();
    }

    public void pause() {
        synchronized (stateLock) {
            if (state != State.PLAYING) return;
            paused = true;
            if (activeSink != null) {
                try {
                    activeSink.stop();
                } catch (Exception ignored) {
                }
            }
            setState(State.PAUSED);
        }
    }

    public void resume() {
        synchronized (stateLock) {
            if (state != State.PAUSED) return;
            paused = false;
            if (activeSink != null) {
                try {
                    activeSink.start();
                } catch (Exception ignored) {
                }
            }
            setState(State.PLAYING);
        }
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
    }

    public void togglePause() {
        if (state == State.PLAYING) pause();
        else if (state == State.PAUSED) resume();
    }

    /** Salta a {@code positionMs} reiniciando {@code ffmpeg} con {@code -ss}. */
    public void seekTo(long positionMs) {
        String src = currentSource;
        if (src == null || state == State.IDLE) return;
        boolean wasPaused = (state == State.PAUSED);
        play(src, Math.max(0L, positionMs));
        if (wasPaused) {
            pause();
        }
    }

    public void stop() {
        generation.incrementAndGet();
        stopCurrentInternal();
        synchronized (stateLock) {
            currentSource = null;
            basePositionMs = 0L;
            framesWritten = 0L;
            paused = false;
            setState(State.IDLE);
        }
    }

    public void shutdown() {
        stop();
    }

    private void stopCurrentInternal() {
        Process p;
        AudioSink s;
        Thread t;
        synchronized (stateLock) {
            paused = false;
            p = activeProcess;
            activeProcess = null;
            s = activeSink;
            activeSink = null;
            t = activeThread;
            activeThread = null;
        }
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
        if (p != null) {
            try {
                p.destroyForcibly();
            } catch (Exception ignored) {
            }
        }
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }
    }

    private void runPlayback(@NonNull String ffmpeg, @NonNull String source, long startMs, int gen) {
        Process proc = null;
        AudioSink sink = null;
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            List<String> cmd = buildCommand(ffmpeg, source, startMs);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            proc = pb.start();
            synchronized (stateLock) {
                if (generation.get() != gen) {
                    proc.destroyForcibly();
                    return;
                }
                activeProcess = proc;
            }

            // Drenar stderr para que ffmpeg no se bloquee si emite avisos
            final InputStream errStream = proc.getErrorStream();
            Thread errDrainer = new Thread(() -> {
                byte[] b = new byte[512];
                try {
                    int n;
                    while ((n = errStream.read(b)) != -1) {
                        if (errBuf.size() < 4096) errBuf.write(b, 0, Math.min(n, 4096 - errBuf.size()));
                    }
                } catch (IOException ignored) {
                }
            }, "directo-zfy-ffmpeg-err-" + gen);
            errDrainer.setDaemon(true);
            errDrainer.start();

            AudioFormat format = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    SAMPLE_RATE, 16, CHANNELS, BYTES_PER_FRAME, SAMPLE_RATE, false);
            sink = sinkFactory.create();
            sink.open(format);
            synchronized (stateLock) {
                if (generation.get() != gen) {
                    sink.close();
                    proc.destroyForcibly();
                    return;
                }
                activeSink = sink;
                if (!paused) sink.start();
            }

            InputStream pcm = proc.getInputStream();
            byte[] buf = new byte[BUFFER_BYTES];
            long lastNotifyMs = 0L;
            boolean anyBytes = false;

            while (generation.get() == gen) {
                if (paused) {
                    synchronized (pauseLock) {
                        while (paused && generation.get() == gen) {
                            try {
                                pauseLock.wait(200);
                            } catch (InterruptedException e) {
                                break;
                            }
                        }
                    }
                    if (generation.get() != gen) break;
                }

                int read = readAligned(pcm, buf);
                if (read <= 0) {
                    break;
                }
                anyBytes = true;

                float vol = this.volume;
                if (vol < 0.999f) {
                    applyVolume(buf, read, vol);
                }

                sink.write(buf, 0, read);
                framesWritten += (read / BYTES_PER_FRAME);

                long now = System.currentTimeMillis();
                if (now - lastNotifyMs >= 200) {
                    lastNotifyMs = now;
                    Listener l = listener;
                    if (l != null && generation.get() == gen) {
                        l.onPositionChanged(getPositionMs());
                    }
                }
            }

            if (generation.get() != gen) {
                return;
            }

            // Fin natural del stream
            sink.drain();
            int exitCode = proc.waitFor();
            try {
                errDrainer.join(250);
            } catch (InterruptedException ignored) {
            }

            if (generation.get() != gen) {
                return;
            }

            if (exitCode != 0 && !anyBytes) {
                String err = new String(errBuf.toByteArray(), StandardCharsets.UTF_8).trim();
                Log.w(TAG, "ffmpeg salió con código " + exitCode + ": " + err);
                synchronized (stateLock) {
                    setState(State.IDLE);
                }
                notifyError(err.isEmpty() ? ("ffmpeg error " + exitCode) : err);
                return;
            }

            Listener l = listener;
            if (l != null) {
                l.onPositionChanged(getPositionMs());
            }
            synchronized (stateLock) {
                if (generation.get() == gen) {
                    setState(State.IDLE);
                }
            }
            if (l != null && generation.get() == gen) {
                l.onTrackEnded();
            }
        } catch (Exception e) {
            if (generation.get() == gen) {
                Log.w(TAG, "Error en reproducción ffmpeg", e);
                synchronized (stateLock) {
                    setState(State.IDLE);
                }
                notifyError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        } finally {
            if (sink != null) sink.close();
            if (proc != null) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored) {
                }
            }
            synchronized (stateLock) {
                if (activeProcess == proc) activeProcess = null;
                if (activeSink == sink) activeSink = null;
            }
        }
    }

    @NonNull
    static List<String> buildCommand(@NonNull String ffmpeg, @NonNull String source, long startMs) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpeg);
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-nostdin");
        if (startMs > 0) {
            cmd.add("-ss");
            cmd.add(String.format(Locale.US, "%.3f", startMs / 1000.0));
        }
        cmd.add("-i");
        cmd.add(source);
        cmd.add("-vn");
        cmd.add("-f");
        cmd.add("s16le");
        cmd.add("-ar");
        cmd.add(Integer.toString(SAMPLE_RATE));
        cmd.add("-ac");
        cmd.add(Integer.toString(CHANNELS));
        cmd.add("-");
        return cmd;
    }

    /** Lee un múltiplo de {@link #BYTES_PER_FRAME} para no partir un frame estéreo 16-bit. */
    private static int readAligned(@NonNull InputStream in, @NonNull byte[] buf) throws IOException {
        int n = in.read(buf, 0, buf.length);
        if (n <= 0) return n;
        int rem = n % BYTES_PER_FRAME;
        if (rem != 0) {
            int need = BYTES_PER_FRAME - rem;
            int offset = n;
            while (need > 0) {
                int extra = in.read(buf, offset, need);
                if (extra <= 0) break;
                offset += extra;
                need -= extra;
            }
            n = offset - (offset % BYTES_PER_FRAME);
        }
        return n;
    }

    /** Escalado PCM 16-bit signed little-endian por software. */
    static void applyVolume(@NonNull byte[] pcm, int length, float volume) {
        float gain = Math.max(0f, Math.min(1f, volume));
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (pcm[i] & 0xFF) | (pcm[i + 1] << 8);
            int scaled = Math.round(sample * gain);
            if (scaled > 32767) scaled = 32767;
            else if (scaled < -32768) scaled = -32768;
            pcm[i] = (byte) (scaled & 0xFF);
            pcm[i + 1] = (byte) ((scaled >> 8) & 0xFF);
        }
    }

    private void setState(@NonNull State next) {
        if (this.state == next) return;
        this.state = next;
        Listener l = listener;
        if (l != null) {
            l.onStateChanged(next);
        }
    }

    private void notifyError(@NonNull String msg) {
        Listener l = listener;
        if (l != null) {
            l.onError(msg);
        }
    }
}
