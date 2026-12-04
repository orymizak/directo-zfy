package com.directozfy.core.spotify;

import java.io.IOException;

/** No hay sesión de Spotify ni se pudo crear a tiempo; cada app pone el texto para el usuario. */
public final class SessionUnavailableException extends IOException {
    public SessionUnavailableException() {
        super("Spotify session unavailable");
    }
}
