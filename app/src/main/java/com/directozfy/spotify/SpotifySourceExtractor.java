package com.directozfy.spotify;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;

import com.directozfy.online.ExtractedSource;
import com.directozfy.online.OnlineSourceExtractor;
import com.directozfy.online.OnlineTrack;

import xyz.gianlu.librespot.core.Session;
import xyz.gianlu.librespot.metadata.TrackId;

/**
 * Extractor de fuente reproducible para pistas de Spotify usando {@link SpotifyStreamServer}.
 */
public final class SpotifySourceExtractor implements OnlineSourceExtractor {

    private final Context appContext;

    public SpotifySourceExtractor(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    @NonNull
    @Override
    public ExtractedSource extract(@NonNull OnlineTrack track) throws Exception {
        Session session = SpotifySessionManager.getInstance(appContext).getSession();
        if (session == null || !session.isValid()) {
            throw new IllegalStateException("Sesión de Spotify no conectada");
        }

        SpotifySessionManager mgr = SpotifySessionManager.getInstance(appContext);
        String unavailable = mgr.playbackUnavailableMessage();
        if (unavailable != null) {
            throw new PlaybackUnavailableException(unavailable);
        }
        TrackId trackId = parseTrackId(track.pageUrl);
        SpotifyStreamServer.PreparedStream prepared;
        try {
            prepared = SpotifyStreamServer.getInstance(appContext).prepare(session, trackId);
        } catch (xyz.gianlu.librespot.audio.AudioKeyManager.AesKeyException e) {
            // La comprobación al conectar no fue concluyente, pero Spotify negó la clave.
            throw new PlaybackUnavailableException(
                    appContext.getString(com.directozfy.R.string.online_playback_blocked));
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
            Uri uri = Uri.parse(trimmed);
            String last = uri.getLastPathSegment();
            if (last != null && !last.isEmpty()) {
                return TrackId.fromBase62(last);
            }
        }
        return TrackId.fromBase62(trimmed);
    }
}
