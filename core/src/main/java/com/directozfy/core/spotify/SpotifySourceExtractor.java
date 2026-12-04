package com.directozfy.core.spotify;


import androidx.annotation.NonNull;

import com.directozfy.core.online.ExtractedSource;
import com.directozfy.core.online.OnlineSourceExtractor;
import com.directozfy.core.online.OnlineTrack;

import xyz.gianlu.librespot.core.Session;
import xyz.gianlu.librespot.metadata.TrackId;

/**
 * Extractor de fuente reproducible para pistas de Spotify usando {@link SpotifyStreamServer}.
 */
public final class SpotifySourceExtractor implements OnlineSourceExtractor {

    private final SessionProvider sessions;

    public SpotifySourceExtractor(@NonNull SessionProvider sessions) {
        this.sessions = sessions;
    }

    @NonNull
    @Override
    public ExtractedSource extract(@NonNull OnlineTrack track) throws Exception {
        // Si la sesión se cayó, se intenta revivir antes de dar error.
        Session session = sessions.requireSession(15_000L);
        PlaybackUnavailableException.Reason unavailable = sessions.playbackUnavailable();
        if (unavailable != null) {
            throw new PlaybackUnavailableException(unavailable);
        }
        TrackId trackId = parseTrackId(track.pageUrl);
        SpotifyStreamServer.PreparedStream prepared;
        try {
            prepared = SpotifyStreamServer.getInstance(sessions).prepare(session, trackId);
        } catch (xyz.gianlu.librespot.audio.AudioKeyManager.AesKeyException e) {
            // La comprobación al conectar no fue concluyente, pero Spotify negó la clave.
            throw new PlaybackUnavailableException(PlaybackUnavailableException.Reason.BLOCKED);
        }

        return new ExtractedSource(
                prepared.streamUrl,
                prepared.formatName,
                prepared.bitrateKbps,
                "librespot-local-http"
        );
    }

    @NonNull
    private static TrackId parseTrackId(@NonNull String pageUrl) {
        String trimmed = pageUrl.trim();
        if (trimmed.startsWith("spotify:track:")) {
            return TrackId.fromUri(trimmed);
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            String path = java.net.URI.create(trimmed).getPath();
            String last = null;
            if (path != null) {
                String[] seg = path.split("/");
                for (int i = seg.length - 1; i >= 0 && last == null; i--) {
                    if (!seg[i].isEmpty()) last = seg[i];
                }
            }
            if (last != null && !last.isEmpty()) {
                return TrackId.fromBase62(last);
            }
        }
        return TrackId.fromBase62(trimmed);
    }
}
