package com.directozfy.core.online;

import androidx.annotation.NonNull;

/**
 * Contrato de extracción de fuente reproducible (separado de la búsqueda y la reproducción).
 */
public interface OnlineSourceExtractor {
    @NonNull
    ExtractedSource extract(@NonNull OnlineTrack track) throws Exception;
}
