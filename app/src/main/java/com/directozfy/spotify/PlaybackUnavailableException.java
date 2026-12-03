package com.directozfy.spotify;

import androidx.annotation.NonNull;

/**
 * Spotify no entrega la clave del audio a la cuenta conectada: cuentas gratuitas (comprobado en la
 * TV el 03-12-2026 a 320, 160 y 96 kbps: "Audio key error, code: 1") y muchas cuentas recientes,
 * aun Premium (librespot #1649). El mensaje ya es el texto para el usuario.
 */
public final class PlaybackUnavailableException extends Exception {
    public PlaybackUnavailableException(@NonNull String userMessage) {
        super(userMessage);
    }
}
