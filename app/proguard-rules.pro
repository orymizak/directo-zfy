# DirectoZfy — reglas R8 (release).

# librespot-java: OAuth.runCallbackServer() referencia HttpServer de JDK escritorio (no usado en Android).
-dontwarn com.sun.net.httpserver.**
-dontwarn org.slf4j.**
-dontwarn java.beans.**

# Mantener modelos protobuf de Spotify y clases librespot usadas por reflexión/serialización.
-keep class com.spotify.** { *; }
-keep class xyz.gianlu.librespot.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# OkHttp / Okio
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Mantener nombres en trazas de error
-keepattributes SourceFile,LineNumberTable

# SLF4J → logcat: el provider se carga por ServiceLoader (META-INF/services), no por referencia directa.
-keep class com.directozfy.log.AndroidSlf4jProvider { <init>(); *; }
-keep interface org.slf4j.spi.SLF4JServiceProvider { *; }
