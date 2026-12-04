package com.directozfy.core.online;

import androidx.annotation.NonNull;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * Proveedor único de {@link OkHttpClient} compartido para descargas, portadas y red.
 */
public final class HttpClientProvider {

    private static volatile String userAgent = "DirectoZfy";

    private static volatile OkHttpClient sharedClient;

    private HttpClientProvider() {
    }

    /** Cada app fija su User-Agent al arrancar (versión y plataforma). */
    public static void setUserAgent(@NonNull String ua) {
        userAgent = ua;
    }

    @NonNull
    public static String userAgent() {
        return userAgent;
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
