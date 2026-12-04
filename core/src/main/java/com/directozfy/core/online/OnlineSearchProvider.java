package com.directozfy.core.online;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * Contrato de búsqueda musical online (separado de extracción y reproducción).
 */
public interface OnlineSearchProvider {
    @NonNull
    String getId();

    /** Nombre visible junto a cada resultado; vacío = no se muestra. */
    @NonNull
    String getDisplayName();

    /** Una página de {@link SearchThrottle#PAGE_SIZE} resultados desde {@code offset}. */
    @NonNull
    List<OnlineTrack> search(@NonNull String query, int offset) throws Exception;
}
