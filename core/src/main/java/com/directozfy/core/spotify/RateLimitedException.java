package com.directozfy.core.spotify;

import java.io.IOException;

/** Spotify respondió 429; cada app muestra su propio texto. */
public final class RateLimitedException extends IOException {
    public final int retryAfterSeconds;

    public RateLimitedException(int retryAfterSeconds, String detail) {
        super(detail);
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
