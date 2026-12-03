package com.directozfy.online;

import androidx.annotation.NonNull;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * Proveedor único de {@link OkHttpClient} compartido para descargas, portadas y red.
 */
public final class HttpClientProvider {

    public static final String USER_AGENT = "DirectoZfy/" + com.directozfy.BuildConfig.VERSION_NAME + " (Android TV)";

    private static volatile OkHttpClient sharedClient;

    private HttpClientProvider() {
    }

    @NonNull
    public static OkHttpClient getSharedClient() {
        if (sharedClient == null) {
            synchronized (HttpClientProvider.class) {
                if (sharedClient == null) {
                    sharedClient = new OkHttpClient.Builder()
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(15, TimeUnit.SECONDS)
                            .writeTimeout(15, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .build();
                }
            }
        }
        return sharedClient;
    }
}
