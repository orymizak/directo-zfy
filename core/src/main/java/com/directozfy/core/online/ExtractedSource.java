package com.directozfy.core.online;

import androidx.annotation.NonNull;

/**
 * Fuente reproducible extraída bajo demanda para un {@link OnlineTrack}.
 */
public final class ExtractedSource {
    @NonNull
    public final String streamUrl;
    @NonNull
    public final String formatName;
    public final int bitrateKbps;
    @NonNull
    public final String deliveryMethod;

    public ExtractedSource(@NonNull String streamUrl,
                           @NonNull String formatName,
                           int bitrateKbps,
                           @NonNull String deliveryMethod) {
        this.streamUrl = streamUrl;
        this.formatName = formatName;
        this.bitrateKbps = bitrateKbps;
        this.deliveryMethod = deliveryMethod;
    }
}
