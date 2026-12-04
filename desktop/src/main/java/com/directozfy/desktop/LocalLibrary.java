package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.FavoritesStore;
import com.directozfy.core.data.HistoryStore;
import com.directozfy.core.data.PlaylistStore;

import javafx.application.Platform;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Biblioteca local del escritorio: canciones escaneadas + stores compartidos de {@code :core}
 * ({@link FavoritesStore}, {@link PlaylistStore} y {@link HistoryStore}) persistidos en JSON.
 */
public final class LocalLibrary {

    private final FavoritesStore favorites;
    private final PlaylistStore playlists;
    private final HistoryStore history;
    private final ExecutorService scannerExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-scan");
        t.setDaemon(true);
        return t;
    });

    private volatile List<LocalTrack> tracks = Collections.emptyList();
    private volatile Map<String, LocalTrack> byUri = Collections.emptyMap();
    private volatile boolean scanning;

    public LocalLibrary(@NonNull Path dataDir) {
        this.favorites = new FavoritesStore(new JsonKeyValueStore(dataDir.resolve("favorites.json")));
        this.playlists = new PlaylistStore(new JsonKeyValueStore(dataDir.resolve("playlists.json")));
        this.history = new HistoryStore(new JsonKeyValueStore(dataDir.resolve("history.json")));
    }

    @NonNull
    public FavoritesStore favorites() {
        return favorites;
    }

    @NonNull
    public PlaylistStore playlists() {
        return playlists;
    }

    @NonNull
    public HistoryStore history() {
        return history;
    }

    @NonNull
    public List<LocalTrack> getTracks() {
        return tracks;
    }

    @Nullable
    public LocalTrack findByUri(@Nullable String uri) {
        return uri == null ? null : byUri.get(uri);
    }

    public boolean isScanning() {
        return scanning;
    }

    public void rescanAsync(@NonNull List<Path> folders, @Nullable Runnable onFinished) {
        scanning = true;
        List<Path> snapshot = new ArrayList<>(folders);
        scannerExec.execute(() -> {
            List<LocalTrack> found = LocalLibraryScanner.scan(snapshot);
            Map<String, LocalTrack> map = new HashMap<>(found.size());
            for (LocalTrack t : found) map.put(t.uri, t);
            tracks = Collections.unmodifiableList(found);
            byUri = map;
            scanning = false;
            if (onFinished != null) {
                try {
                    Platform.runLater(onFinished);
                } catch (IllegalStateException ignored) {
                    onFinished.run();
                }
            }
        });
    }

    public void shutdown() {
        scannerExec.shutdownNow();
    }
}
