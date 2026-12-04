package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.DownloadNames;
import com.directozfy.core.online.ExtractedSource;
import com.directozfy.core.online.OnlineSourceExtractor;
import com.directozfy.core.spotify.PlaybackUnavailableException;
import com.directozfy.core.spotify.SessionUnavailableException;
import com.directozfy.core.spotify.SpotifySourceExtractor;
import com.directozfy.core.util.Log;

import javafx.application.Platform;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Controlador de reproducción del escritorio: gestiona la cola, siguiente/anterior, aleatorio,
 * repetir, historial, preferencia de descargas locales ({@code preferDownloaded}) y extracción
 * asíncrona de pistas de Spotify sobre {@link FfmpegAudioEngine}.
 */
public final class PlayerController {

    private static final String TAG = "PlayerController";
    private static final long PREV_RESTART_THRESHOLD_MS = 3_000L;
    private static final int[] SLEEP_PRESETS_MIN = {0, 15, 30, 45, 60, 90};

    private final ScheduledExecutorService sleepExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-sleep");
        t.setDaemon(true);
        return t;
    });
    @Nullable private ScheduledFuture<?> sleepFuture = null;
    private volatile long sleepEndAtMs = 0L;
    private int sleepPresetIdx = 0;
    @Nullable private Runnable onSleepStopped = null;

    public enum RepeatMode {
        OFF,
        ALL,
        ONE
    }

    public enum Status {
        IDLE,
        LOADING,
        PLAYING,
        PAUSED,
        ERROR
    }

    public interface Listener {
        void onTrackChanged(@Nullable PlayableTrack track, int index, int queueSize);
        void onStatusChanged(@NonNull Status status, @Nullable String message);
        void onPositionChanged(long positionMs, long durationMs);
        void onModesChanged(boolean shuffle, @NonNull RepeatMode repeat);
        void onQueueChanged(@NonNull List<PlayableTrack> queue, int currentIndex);
    }

    private final FfmpegAudioEngine engine;
    private final LocalLibrary library;
    private final DesktopSettings settings;
    private final OnlineSourceExtractor onlineExtractor;
    private final ExecutorService extractExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-extract");
        t.setDaemon(true);
        return t;
    });
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Random random = new Random();
    private final AtomicInteger loadGeneration = new AtomicInteger(0);

    private final List<PlayableTrack> queue = new ArrayList<>();
    private int currentIndex = -1;
    private boolean shuffle = false;
    private RepeatMode repeat = RepeatMode.OFF;
    private Status status = Status.IDLE;
    @Nullable private String statusMessage = null;
    private long lastPositionMs = 0L;

    public PlayerController(@NonNull FfmpegAudioEngine engine,
                            @NonNull LocalLibrary library,
                            @NonNull DesktopSettings settings,
                            @NonNull DesktopSession session) {
        this(engine, library, settings, new SpotifySourceExtractor(session));
    }

    PlayerController(@NonNull FfmpegAudioEngine engine,
                     @NonNull LocalLibrary library,
                     @NonNull DesktopSettings settings,
                     @NonNull OnlineSourceExtractor onlineExtractor) {
        this.engine = engine;
        this.library = library;
        this.settings = settings;
        this.onlineExtractor = onlineExtractor;
        this.engine.setListener(new FfmpegAudioEngine.Listener() {
            @Override
            public void onStateChanged(@NonNull FfmpegAudioEngine.State state) {
                if (state == FfmpegAudioEngine.State.PLAYING) {
                    setStatus(Status.PLAYING, null);
                } else if (state == FfmpegAudioEngine.State.PAUSED) {
                    setStatus(Status.PAUSED, null);
                }
            }

            @Override
            public void onPositionChanged(long positionMs) {
                lastPositionMs = positionMs;
                PlayableTrack cur = getCurrentTrack();
                long dur = cur != null ? cur.durationMs : 0L;
                dispatch(() -> {
                    for (Listener l : listeners) l.onPositionChanged(positionMs, dur);
                });
            }

            @Override
            public void onTrackEnded() {
                handleTrackEnded();
            }

            @Override
            public void onError(@NonNull String message) {
                setStatus(Status.ERROR, message);
            }
        });
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    // ------------------------------------------------------------------------ Estado

    @Nullable
    public synchronized PlayableTrack getCurrentTrack() {
        if (currentIndex < 0 || currentIndex >= queue.size()) return null;
        return queue.get(currentIndex);
    }

    public synchronized int getCurrentIndex() {
        return currentIndex;
    }

    @NonNull
    public synchronized List<PlayableTrack> getQueue() {
        return Collections.unmodifiableList(new ArrayList<>(queue));
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    @Nullable
    public String getStatusMessage() {
        return statusMessage;
    }

    public boolean isShuffle() {
        return shuffle;
    }

    @NonNull
    public RepeatMode getRepeat() {
        return repeat;
    }

    public long getPositionMs() {
        return lastPositionMs;
    }

    public float getVolume() {
        return engine.getVolume();
    }

    public void setVolume(float volume) {
        engine.setVolume(volume);
    }

    // ------------------------------------------------------------------------ Cola y control

    public void playQueue(@NonNull List<PlayableTrack> items, int startIndex) {
        if (items.isEmpty()) return;
        int idx = Math.max(0, Math.min(startIndex, items.size() - 1));
        synchronized (this) {
            queue.clear();
            for (PlayableTrack t : items) {
                queue.add(preferDownloaded(t));
            }
            currentIndex = idx;
        }
        notifyQueueChanged();
        startCurrentTrack();
    }

    public void playIndex(int index) {
        synchronized (this) {
            if (index < 0 || index >= queue.size()) return;
            currentIndex = index;
        }
        startCurrentTrack();
    }

    public void playNext(@NonNull PlayableTrack track) {
        PlayableTrack resolved = preferDownloaded(track);
        boolean startNow = false;
        synchronized (this) {
            if (queue.isEmpty()) {
                queue.add(resolved);
                currentIndex = 0;
                startNow = true;
            } else {
                int insertAt = Math.min(queue.size(), currentIndex + 1);
                queue.add(insertAt, resolved);
            }
        }
        notifyQueueChanged();
        if (startNow) startCurrentTrack();
    }

    public void addToQueue(@NonNull PlayableTrack track) {
        PlayableTrack resolved = preferDownloaded(track);
        boolean startNow = false;
        synchronized (this) {
            queue.add(resolved);
            if (currentIndex < 0) {
                currentIndex = 0;
                startNow = true;
            }
        }
        notifyQueueChanged();
        if (startNow) startCurrentTrack();
    }

    public void togglePlayPause() {
        if (status == Status.PLAYING) {
            engine.pause();
        } else if (status == Status.PAUSED) {
            engine.resume();
        } else if (getCurrentTrack() != null && status != Status.LOADING) {
            startCurrentTrack();
        }
    }

    public void seekTo(long positionMs) {
        PlayableTrack cur = getCurrentTrack();
        if (cur == null) return;
        long target = Math.max(0L, positionMs);
        if (cur.durationMs > 0) target = Math.min(target, cur.durationMs);
        lastPositionMs = target;
        engine.seekTo(target);
        long finalTarget = target;
        long dur = cur.durationMs;
        dispatch(() -> {
            for (Listener l : listeners) l.onPositionChanged(finalTarget, dur);
        });
    }

    public void next() {
        int nextIdx = computeNextIndex(true);
        if (nextIdx < 0) {
            stop();
            return;
        }
        synchronized (this) {
            currentIndex = nextIdx;
        }
        startCurrentTrack();
    }

    public void previous() {
        if (lastPositionMs > PREV_RESTART_THRESHOLD_MS) {
            seekTo(0L);
            return;
        }
        int prevIdx;
        synchronized (this) {
            if (queue.isEmpty()) return;
            if (currentIndex > 0) {
                prevIdx = currentIndex - 1;
            } else if (repeat == RepeatMode.ALL) {
                prevIdx = queue.size() - 1;
            } else {
                prevIdx = 0;
            }
            currentIndex = prevIdx;
        }
        startCurrentTrack();
    }

    public void toggleShuffle() {
        shuffle = !shuffle;
        notifyModesChanged();
    }

    public void cycleRepeat() {
        switch (repeat) {
            case OFF:
                repeat = RepeatMode.ALL;
                break;
            case ALL:
                repeat = RepeatMode.ONE;
                break;
            case ONE:
            default:
                repeat = RepeatMode.OFF;
                break;
        }
        notifyModesChanged();
    }

    public void stop() {
        loadGeneration.incrementAndGet();
        engine.stop();
        lastPositionMs = 0L;
        setStatus(Status.IDLE, null);
    }

    public void seekRelative(long deltaMs) {
        seekTo(lastPositionMs + deltaMs);
    }

    public void setOnSleepStopped(@Nullable Runnable callback) {
        this.onSleepStopped = callback;
    }

    /** Cicla el temporizador de apagado (0 → 15 → 30 → 45 → 60 → 90 → 0 min, igual que en la TV). */
    public synchronized int cycleSleepTimer() {
        sleepPresetIdx = (sleepPresetIdx + 1) % SLEEP_PRESETS_MIN.length;
        int minutes = SLEEP_PRESETS_MIN[sleepPresetIdx];
        if (sleepFuture != null) {
            sleepFuture.cancel(false);
            sleepFuture = null;
        }
        if (minutes <= 0) {
            sleepEndAtMs = 0L;
            return 0;
        }
        sleepEndAtMs = System.currentTimeMillis() + minutes * 60_000L;
        sleepFuture = sleepExec.schedule(() -> {
            sleepEndAtMs = 0L;
            sleepPresetIdx = 0;
            if (status == Status.PLAYING) {
                engine.pause();
            }
            Runnable cb = onSleepStopped;
            if (cb != null) dispatch(cb);
        }, minutes, TimeUnit.MINUTES);
        return minutes;
    }

    public int getSleepRemainingMinutes() {
        long end = sleepEndAtMs;
        if (end <= 0L) return 0;
        long remMs = end - System.currentTimeMillis();
        if (remMs <= 0L) return 0;
        return (int) Math.max(1L, (remMs + 59_999L) / 60_000L);
    }

    public void shutdown() {
        loadGeneration.incrementAndGet();
        if (sleepFuture != null) sleepFuture.cancel(false);
        sleepExec.shutdownNow();
        engine.shutdown();
        extractExec.shutdownNow();
    }

    // ------------------------------------------------------------------------ Resolución y preferDownloaded

    /**
     * Si la pista es online y {@code preferDownloaded} está activado, busca una copia ya
     * descargada en la biblioteca local para reproducirla desde disco sin pedir stream.
     */
    @NonNull
    public PlayableTrack preferDownloaded(@NonNull PlayableTrack track) {
        if (!track.isOnline() || !settings.isPreferDownloaded()) {
            return track;
        }
        LocalTrack local = findDownloadedCopy(track.title, track.artist);
        if (local == null) return track;
        return new PlayableTrack(local.uri,
                local.title.isEmpty() ? track.title : local.title,
                local.artist.isEmpty() ? track.artist : local.artist,
                local.album.isEmpty() ? track.album : local.album,
                local.durationMs > 0 ? local.durationMs : track.durationMs,
                "local",
                track.artworkUrl,
                local.path);
    }

    @Nullable
    LocalTrack findDownloadedCopy(@NonNull String title, @NonNull String artist) {
        String expectedBase = DownloadNames.sanitizeFileName(
                artist.isEmpty() ? title : (artist + " - " + title)).toLowerCase(Locale.ROOT);
        String normTitle = title.trim().toLowerCase(Locale.ROOT);
        String normArtist = artist.trim().toLowerCase(Locale.ROOT);
        for (LocalTrack t : library.getTracks()) {
            if (!Files.isRegularFile(t.path)) continue;
            String fileName = t.path.getFileName() != null ? t.path.getFileName().toString() : "";
            int dot = fileName.lastIndexOf('.');
            String base = (dot > 0 ? fileName.substring(0, dot) : fileName).toLowerCase(Locale.ROOT);
            if (base.equals(expectedBase)) {
                return t;
            }
            if (!normTitle.isEmpty() && t.title.trim().equalsIgnoreCase(normTitle)
                    && (normArtist.isEmpty() || t.artist.trim().equalsIgnoreCase(normArtist))) {
                return t;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------ Carga y avance

    private void startCurrentTrack() {
        PlayableTrack track = getCurrentTrack();
        int idx;
        int size;
        synchronized (this) {
            idx = currentIndex;
            size = queue.size();
        }
        if (track == null) return;

        int gen = loadGeneration.incrementAndGet();
        lastPositionMs = 0L;
        engine.stop();

        // Registrar en historial local
        library.history().recordPlay(track.title, track.artist, track.album,
                track.uri, track.uri, track.provider, track.artworkUrl, track.durationMs);

        dispatch(() -> {
            for (Listener l : listeners) {
                l.onTrackChanged(track, idx, size);
                l.onPositionChanged(0L, track.durationMs);
            }
        });

        if (track.localPath != null) {
            if (!Files.isRegularFile(track.localPath)) {
                setStatus(Status.ERROR, I18n.t("song_not_found"));
                return;
            }
            engine.play(track.localPath.toAbsolutePath().toString(), 0L);
            return;
        }

        // Pista online: extraer fuente con SpotifySourceExtractor en segundo plano
        setStatus(Status.LOADING, I18n.t("extracting_audio"));
        extractExec.execute(() -> {
            try {
                ExtractedSource src = onlineExtractor.extract(track.toOnlineTrack());
                if (loadGeneration.get() != gen) return;
                engine.play(src.streamUrl, 0L);
            } catch (PlaybackUnavailableException e) {
                if (loadGeneration.get() != gen) return;
                String msg = e.reason == PlaybackUnavailableException.Reason.FREE
                        ? I18n.t("online_playback_free")
                        : I18n.t("online_playback_blocked");
                setStatus(Status.ERROR, msg);
            } catch (SessionUnavailableException e) {
                if (loadGeneration.get() != gen) return;
                setStatus(Status.ERROR, I18n.t("online_session_unavailable"));
            } catch (Exception e) {
                if (loadGeneration.get() != gen) return;
                Log.w(TAG, "Error extrayendo fuente online para " + track.uri, e);
                String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                setStatus(Status.ERROR, I18n.t("online_extract_error", detail));
            }
        });
    }

    private void handleTrackEnded() {
        int nextIdx = computeNextIndex(false);
        if (nextIdx < 0) {
            setStatus(Status.IDLE, null);
            return;
        }
        synchronized (this) {
            currentIndex = nextIdx;
        }
        startCurrentTrack();
    }

    private synchronized int computeNextIndex(boolean manualNext) {
        if (queue.isEmpty()) return -1;
        if (!manualNext && repeat == RepeatMode.ONE) {
            return currentIndex;
        }
        if (shuffle && queue.size() > 1) {
            int candidate;
            do {
                candidate = random.nextInt(queue.size());
            } while (candidate == currentIndex);
            return candidate;
        }
        if (currentIndex + 1 < queue.size()) {
            return currentIndex + 1;
        }
        if (repeat == RepeatMode.ALL) {
            return 0;
        }
        return -1;
    }

    private void setStatus(@NonNull Status next, @Nullable String message) {
        this.status = next;
        this.statusMessage = message;
        dispatch(() -> {
            for (Listener l : listeners) l.onStatusChanged(next, message);
        });
    }

    private void notifyModesChanged() {
        boolean sh = this.shuffle;
        RepeatMode rp = this.repeat;
        dispatch(() -> {
            for (Listener l : listeners) l.onModesChanged(sh, rp);
        });
    }

    private void notifyQueueChanged() {
        List<PlayableTrack> snap = getQueue();
        int idx = getCurrentIndex();
        dispatch(() -> {
            for (Listener l : listeners) l.onQueueChanged(snap, idx);
        });
    }

    private static void dispatch(@NonNull Runnable r) {
        try {
            if (Platform.isFxApplicationThread()) r.run();
            else Platform.runLater(r);
        } catch (IllegalStateException ignored) {
            // Toolkit JavaFX no inicializado (pruebas unitarias)
            r.run();
        }
    }
}
