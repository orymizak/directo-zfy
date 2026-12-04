package com.directozfy.core.spotify;

import androidx.annotation.Nullable;

import java.io.IOException;

import xyz.gianlu.librespot.core.Session;

/** Origen de la sesión de Spotify: cada app (TV, escritorio) la implementa a su manera. */
public interface SessionProvider {

    /** Sesión viva; si se cayó intenta revivirla durante {@code timeoutMs}. */
    Session requireSession(long timeoutMs) throws IOException;

    /** Motivo por el que la cuenta no puede reproducir ni descargar; {@code null} si puede o no se sabe. */
    @Nullable
    PlaybackUnavailableException.Reason playbackUnavailable();
}
