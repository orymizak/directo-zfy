package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.FavoritesStore;
import com.directozfy.core.data.HistoryStore;
import com.directozfy.core.online.OnlineTrack;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pista reproducible en el escritorio: unifica pistas locales ({@link LocalTrack}),
 * resultados online ({@link OnlineTrack}) y entradas guardadas en favoritos/playlists/historial.
 */
public final class PlayableTrack {

    @NonNull public final String uri;
    @NonNull public final String title;
    @NonNull public final String artist;
    @NonNull public final String album;
    public final long durationMs;
    @NonNull public final String provider;
    @Nullable public final String artworkUrl;
    @Nullable public final Path localPath;

    public PlayableTrack(@NonNull String uri,
                         @NonNull String title,
                         @NonNull String artist,
                         @NonNull String album,
                         long durationMs,
                         @NonNull String provider,
                         @Nullable String artworkUrl,
                         @Nullable Path localPath) {
        this.uri = uri;
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.durationMs = Math.max(0L, durationMs);
        this.provider = provider;
        this.artworkUrl = artworkUrl;
        this.localPath = localPath;
    }

    public boolean isOnline() {
        return !"local".equals(provider) && localPath == null;
    }

    @NonNull
    public FavoritesStore.Entry toFavoriteEntry() {
        return new FavoritesStore.Entry(uri, title, artist, album, provider, artworkUrl, durationMs);
    }

    @NonNull
    public OnlineTrack toOnlineTrack() {
        return new OnlineTrack(provider, "", title, artist, durationMs, artworkUrl, uri);
    }

    @NonNull
    public static PlayableTrack fromLocal(@NonNull LocalTrack t) {
        return new PlayableTrack(t.uri, t.title, t.artist, t.album, t.durationMs, "local", null, t.path);
    }

    @NonNull
    public static PlayableTrack fromOnline(@NonNull OnlineTrack t) {
        return new PlayableTrack(t.pageUrl, t.title, t.artistOrChannel, "",
                t.durationMs, t.providerId, t.thumbnailUrl, null);
    }

    @NonNull
    public static PlayableTrack fromFavorite(@NonNull FavoritesStore.Entry e, @NonNull LocalLibrary library) {
        Path local = resolveLocalPath(e.key, e.provider, library);
        String prov = local != null ? "local" : (e.provider.isEmpty() ? "local" : e.provider);
        return new PlayableTrack(e.key, e.title.isEmpty() ? e.key : e.title, e.artist, e.album,
                e.durationMs, prov, e.thumbnail, local);
    }

    @NonNull
    public static PlayableTrack fromHistory(@NonNull HistoryStore.HistoryEntry h, @NonNull LocalLibrary library) {
        Path local = resolveLocalPath(h.uri, h.provider, library);
        String prov = local != null ? "local" : (h.provider.isEmpty() ? "local" : h.provider);
        return new PlayableTrack(h.uri, h.title.isEmpty() ? h.uri : h.title, h.artist, h.album,
                h.durationMs, prov, h.artworkUrl, local);
    }

    @Nullable
    private static Path resolveLocalPath(@NonNull String uri, @NonNull String provider, @NonNull LocalLibrary library) {
        LocalTrack found = library.findByUri(uri);
        if (found != null) return found.path;
        if ("local".equals(provider) || uri.startsWith("file:")) {
            try {
                Path p = uri.startsWith("file:") ? Paths.get(URI.create(uri)) : Paths.get(uri);
                if (Files.isRegularFile(p)) return p;
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
