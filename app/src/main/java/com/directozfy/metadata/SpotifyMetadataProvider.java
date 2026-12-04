package com.directozfy.metadata;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.OnlineTrack;
import com.directozfy.core.spotify.SpotifySearchProvider;
import com.directozfy.spotify.SpotifySessionManager;

import java.util.List;

/**
 * Proveedor de metadatos musicales respaldado por la sesión autenticada de Spotify.
 */
public final class SpotifyMetadataProvider implements MetadataProvider {

    public static final String NAME = "Spotify";

    private final Context appContext;
    private final SpotifySearchProvider searchProvider;

    public SpotifyMetadataProvider(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.searchProvider = new SpotifySearchProvider(com.directozfy.spotify.SpotifySessionManager.getInstance(this.appContext));
    }

    @NonNull
    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public int getPriority() {
        return 10;
    }

    @Override
    public boolean isAvailable() {
        return SpotifySessionManager.getInstance(appContext).isConnected();
    }

    @Nullable
    @Override
    public MetadataResult search(@Nullable String title, @Nullable String artist, @Nullable String album)
            throws Exception {
        return search(title, artist, album, 0L);
    }

    @Nullable
    @Override
    public MetadataResult search(@Nullable String title,
                                 @Nullable String artist,
                                 @Nullable String album,
                                 long durationMs) throws Exception {
        String cleanTitle = MetadataProvider.sanitizeQueryField(title);
        String cleanArtist = MetadataProvider.sanitizeQueryField(artist);
        if (cleanTitle == null && cleanArtist == null) {
            return null;
        }
        String query = (cleanArtist != null ? cleanArtist + " " : "")
                + (cleanTitle != null ? cleanTitle : "");
        // Comparte el ritmo de las búsquedas del usuario: si toca esperar, se reintenta más tarde.
        if (com.directozfy.core.online.SearchThrottle.get().waitMs() > 0) {
            throw new java.io.IOException("search throttled");
        }
        List<OnlineTrack> tracks = searchProvider.search(query.trim(), 0);
        if (tracks.isEmpty()) {
            return null;
        }

        OnlineTrack best = null;
        double bestScore = -1.0;
        for (OnlineTrack candidate : tracks) {
            double score = MetadataProvider.computeMatchConfidence(
                    cleanTitle, cleanArtist, album, durationMs,
                    candidate.title, candidate.artistOrChannel, null, candidate.durationMs
            );
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        if (best == null || bestScore < 0.35) {
            return null;
        }

        return new MetadataResult.Builder()
                .title(best.title)
                .artist(best.artistOrChannel)
                .durationMs(best.durationMs)
                .artworkUrl(best.thumbnailUrl)
                .providerName(NAME)
                .artworkProviderName(best.thumbnailUrl != null ? NAME : null)
                .externalId(best.pageUrl)
                .confidence(bestScore)
                .build();
    }
}
