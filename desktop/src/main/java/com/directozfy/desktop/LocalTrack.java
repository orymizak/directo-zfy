package com.directozfy.desktop;

import androidx.annotation.NonNull;

import com.directozfy.core.data.FavoritesStore;

import java.nio.file.Path;

/** Canción local escaneada en disco (equivalente de escritorio a {@code Song} en la TV). */
public final class LocalTrack {

    @NonNull public final Path path;
    @NonNull public final String uri;
    @NonNull public final String title;
    @NonNull public final String artist;
    @NonNull public final String album;
    public final long durationMs;
    public final long lastModifiedMs;

    public LocalTrack(@NonNull Path path, @NonNull String title, @NonNull String artist,
                      @NonNull String album, long durationMs, long lastModifiedMs) {
        this.path = path;
        this.uri = path.toUri().toString();
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.durationMs = Math.max(0L, durationMs);
        this.lastModifiedMs = lastModifiedMs;
    }

    @NonNull
    public FavoritesStore.Entry toFavoriteEntry() {
        return new FavoritesStore.Entry(uri, title, artist, album, "local", null, durationMs);
    }

    @NonNull
    public static String formatDuration(long ms) {
        if (ms <= 0) return "";
        long totalSec = ms / 1000L;
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format("%d:%02d", min, sec);
    }
}
