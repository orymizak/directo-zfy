package com.directozfy.metadata;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * Resultado normalizado e inmutable de metadatos musicales obtenidos desde
 * proveedores públicos externos.
 */
public final class MetadataResult {

    @Nullable
    private final String title;
    @Nullable
    private final String artist;
    @Nullable
    private final String album;
    @Nullable
    private final String albumArtist;
    @Nullable
    private final String genre;
    private final int releaseYear;
    private final int trackNumber;
    private final long durationMs;
    @Nullable
    private final String artworkUrl;
    @Nullable
    private final String providerName;
    @Nullable
    private final String artworkProviderName;
    @Nullable
    private final String externalId;
    @Nullable
    private final String releaseId;
    private final double confidence;

    private MetadataResult(Builder builder) {
        this.title = trimToNull(builder.title);
        this.artist = trimToNull(builder.artist);
        this.album = trimToNull(builder.album);
        this.albumArtist = trimToNull(builder.albumArtist);
        this.genre = trimToNull(builder.genre);
        this.releaseYear = Math.max(0, builder.releaseYear);
        this.trackNumber = Math.max(0, builder.trackNumber);
        this.durationMs = Math.max(0L, builder.durationMs);
        this.artworkUrl = trimToNull(builder.artworkUrl);
        this.providerName = trimToNull(builder.providerName);
        this.artworkProviderName = trimToNull(builder.artworkProviderName);
        this.externalId = trimToNull(builder.externalId);
        this.releaseId = trimToNull(builder.releaseId);
        this.confidence = Math.max(0.0, Math.min(1.0, builder.confidence));
    }

    @Nullable
    public String getTitle() {
        return title;
    }

    @Nullable
    public String getArtist() {
        return artist;
    }

    @Nullable
    public String getAlbum() {
        return album;
    }

    @Nullable
    public String getAlbumArtist() {
        return albumArtist;
    }

    @Nullable
    public String getGenre() {
        return genre;
    }

    public int getReleaseYear() {
        return releaseYear;
    }

    public int getTrackNumber() {
        return trackNumber;
    }

    public long getDurationMs() {
        return durationMs;
    }

    @Nullable
    public String getArtworkUrl() {
        return artworkUrl;
    }

    @Nullable
    public String getProviderName() {
        return providerName;
    }

    @Nullable
    public String getArtworkProviderName() {
        return artworkProviderName;
    }

    @Nullable
    public String getExternalId() {
        return externalId;
    }

    @Nullable
    public String getReleaseId() {
        return releaseId;
    }

    public double getConfidence() {
        return confidence;
    }

    /** Indica si contiene al menos un metadato útil de identificación o portada. */
    public boolean hasUsefulMetadata() {
        return title != null || artist != null || album != null || artworkUrl != null;
    }

    /** Indica si tiene completos los campos principales (título, artista, álbum y portada). */
    public boolean isComplete() {
        return title != null && artist != null && album != null && artworkUrl != null;
    }

    /**
     * Combina este resultado con uno secundario para completar campos ausentes
     * sin sobrescribir la información ya encontrada por el proveedor principal.
     */
    @NonNull
    public MetadataResult mergeWith(@Nullable MetadataResult fallback) {
        if (fallback == null) {
            return this;
        }
        String mergedArtwork = firstNonNull(this.artworkUrl, fallback.artworkUrl);
        String mergedArtworkProvider = this.artworkUrl != null
                ? firstNonNull(this.artworkProviderName, this.providerName)
                : firstNonNull(fallback.artworkProviderName, fallback.providerName);

        return toBuilder()
                .title(firstNonNull(this.title, fallback.title))
                .artist(firstNonNull(this.artist, fallback.artist))
                .album(firstNonNull(this.album, fallback.album))
                .albumArtist(firstNonNull(this.albumArtist, fallback.albumArtist))
                .genre(firstNonNull(this.genre, fallback.genre))
                .releaseYear(this.releaseYear > 0 ? this.releaseYear : fallback.releaseYear)
                .trackNumber(this.trackNumber > 0 ? this.trackNumber : fallback.trackNumber)
                .durationMs(this.durationMs > 0 ? this.durationMs : fallback.durationMs)
                .artworkUrl(mergedArtwork)
                .providerName(firstNonNull(this.providerName, fallback.providerName))
                .artworkProviderName(mergedArtwork != null ? mergedArtworkProvider : null)
                .externalId(firstNonNull(this.externalId, fallback.externalId))
                .releaseId(firstNonNull(this.releaseId, fallback.releaseId))
                .confidence(Math.max(this.confidence, fallback.confidence))
                .build();
    }

    @NonNull
    public Builder toBuilder() {
        return new Builder()
                .title(title)
                .artist(artist)
                .album(album)
                .albumArtist(albumArtist)
                .genre(genre)
                .releaseYear(releaseYear)
                .trackNumber(trackNumber)
                .durationMs(durationMs)
                .artworkUrl(artworkUrl)
                .providerName(providerName)
                .artworkProviderName(artworkProviderName)
                .externalId(externalId)
                .releaseId(releaseId)
                .confidence(confidence);
    }

    @Nullable
    private static String firstNonNull(@Nullable String primary, @Nullable String fallback) {
        return primary != null ? primary : fallback;
    }

    @Nullable
    private static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MetadataResult)) return false;
        MetadataResult that = (MetadataResult) o;
        return releaseYear == that.releaseYear
                && trackNumber == that.trackNumber
                && durationMs == that.durationMs
                && Double.compare(that.confidence, confidence) == 0
                && Objects.equals(title, that.title)
                && Objects.equals(artist, that.artist)
                && Objects.equals(album, that.album)
                && Objects.equals(albumArtist, that.albumArtist)
                && Objects.equals(genre, that.genre)
                && Objects.equals(artworkUrl, that.artworkUrl)
                && Objects.equals(providerName, that.providerName)
                && Objects.equals(artworkProviderName, that.artworkProviderName)
                && Objects.equals(externalId, that.externalId)
                && Objects.equals(releaseId, that.releaseId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(title, artist, album, albumArtist, genre, releaseYear,
                trackNumber, durationMs, artworkUrl, providerName, artworkProviderName,
                externalId, releaseId, confidence);
    }

    @NonNull
    @Override
    public String toString() {
        return "MetadataResult{"
                + "title='" + title + '\''
                + ", artist='" + artist + '\''
                + ", album='" + album + '\''
                + ", releaseYear=" + releaseYear
                + ", durationMs=" + durationMs
                + ", artworkUrl='" + artworkUrl + '\''
                + ", providerName='" + providerName + '\''
                + ", confidence=" + String.format(Locale.US, "%.2f", confidence)
                + '}';
    }

    public static final class Builder {
        private String title;
        private String artist;
        private String album;
        private String albumArtist;
        private String genre;
        private int releaseYear;
        private int trackNumber;
        private long durationMs;
        private String artworkUrl;
        private String providerName;
        private String artworkProviderName;
        private String externalId;
        private String releaseId;
        private double confidence;

        public Builder() {
        }

        public Builder title(@Nullable String title) {
            this.title = title;
            return this;
        }

        public Builder artist(@Nullable String artist) {
            this.artist = artist;
            return this;
        }

        public Builder album(@Nullable String album) {
            this.album = album;
            return this;
        }

        public Builder albumArtist(@Nullable String albumArtist) {
            this.albumArtist = albumArtist;
            return this;
        }

        public Builder genre(@Nullable String genre) {
            this.genre = genre;
            return this;
        }

        public Builder releaseYear(int releaseYear) {
            this.releaseYear = releaseYear;
            return this;
        }

        public Builder trackNumber(int trackNumber) {
            this.trackNumber = trackNumber;
            return this;
        }

        public Builder durationMs(long durationMs) {
            this.durationMs = durationMs;
            return this;
        }

        public Builder artworkUrl(@Nullable String artworkUrl) {
            this.artworkUrl = artworkUrl;
            return this;
        }

        public Builder providerName(@Nullable String providerName) {
            this.providerName = providerName;
            return this;
        }

        public Builder artworkProviderName(@Nullable String artworkProviderName) {
            this.artworkProviderName = artworkProviderName;
            return this;
        }

        public Builder externalId(@Nullable String externalId) {
            this.externalId = externalId;
            return this;
        }

        public Builder releaseId(@Nullable String releaseId) {
            this.releaseId = releaseId;
            return this;
        }

        public Builder confidence(double confidence) {
            this.confidence = confidence;
            return this;
        }

        @NonNull
        public MetadataResult build() {
            return new MetadataResult(this);
        }
    }
}
