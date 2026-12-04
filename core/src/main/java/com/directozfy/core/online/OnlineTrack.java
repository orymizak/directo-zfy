package com.directozfy.core.online;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * Resultado de búsqueda musical online (independiente de la fuente de reproducción).
 */
public final class OnlineTrack {
    @NonNull
    public final String providerId;
    @NonNull
    public final String providerName;
    @NonNull
    public final String title;
    @NonNull
    public final String artistOrChannel;
    public final long durationMs;
    @Nullable
    public final String thumbnailUrl;
    @NonNull
    public final String pageUrl;

    public OnlineTrack(@NonNull String providerId,
                       @NonNull String providerName,
                       @NonNull String title,
                       @Nullable String artistOrChannel,
                       long durationMs,
                       @Nullable String thumbnailUrl,
                       @NonNull String pageUrl) {
        this.providerId = providerId;
        this.providerName = providerName;
        this.title = title.trim().isEmpty() ? "Sin título" : title.trim();
        this.artistOrChannel = artistOrChannel == null || artistOrChannel.trim().isEmpty()
                ? providerName
                : artistOrChannel.trim();
        this.durationMs = Math.max(0L, durationMs);
        this.thumbnailUrl = thumbnailUrl == null || thumbnailUrl.trim().isEmpty()
                ? null
                : thumbnailUrl.trim();
        this.pageUrl = pageUrl;
    }

    @NonNull
    public String formatDuration() {
        if (durationMs <= 0L) {
            return "--:--";
        }
        long totalSeconds = durationMs / 1000L;
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OnlineTrack)) return false;
        OnlineTrack that = (OnlineTrack) o;
        return Objects.equals(providerId, that.providerId)
                && Objects.equals(pageUrl, that.pageUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(providerId, pageUrl);
    }
}
