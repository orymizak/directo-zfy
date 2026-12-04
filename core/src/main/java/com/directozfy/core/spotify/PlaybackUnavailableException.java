package com.directozfy.core.spotify;

import androidx.annotation.NonNull;

/**
 * Spotify no entrega la clave del audio a la cuenta conectada: cuentas gratuitas (comprobado en la
 * TV el 03-12-2026 a 320, 160 y 96 kbps: "Audio key error, code: 1") y muchas cuentas recientes,
 * aun Premium (librespot #1649). Cada app traduce {@link #reason} a su texto.
 */
public final class PlaybackUnavailableException extends Exception {

    public enum Reason {
        /** Cuenta gratuita y Spotify negó la clave. */
        FREE,
        /** Cuenta Premium (u otra) y Spotify negó la clave. */
        BLOCKED
    }

    public final Reason reason;

    public PlaybackUnavailableException(@NonNull Reason reason) {
        super(reason.name());
        this.reason = reason;
    }
}
