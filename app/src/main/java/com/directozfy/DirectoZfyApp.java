package com.directozfy;

import android.app.Application;

import com.directozfy.core.online.HttpClientProvider;

/** Application de la TV: configura lo común de {@code core} antes de cualquier pantalla. */
public final class DirectoZfyApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        com.directozfy.core.online.ArtistImages.setCallbackExecutor(
                new android.os.Handler(android.os.Looper.getMainLooper())::post);
        com.directozfy.core.data.DownloadQueue.setOnEnd(com.directozfy.data.DownloadHelper::invalidateDownloaded);
        HttpClientProvider.setUserAgent("DirectoZfy/" + BuildConfig.VERSION_NAME + " (Android TV)");
    }
}
