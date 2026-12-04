package com.directozfy.ui;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.R;
import com.directozfy.core.online.HttpClientProvider;

import java.io.InputStream;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Cargador ligero de miniaturas y carátulas con caché LRU acotada para TVs de 2 GB RAM.
 */
public final class ThumbnailLoader {

    private static final int TARGET_SIZE_PX = 160;

    private static volatile ThumbnailLoader instance;

    private final LruCache<String, Bitmap> cache;
    private final Set<String> failedKeys = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "directo-zfy-thumbs");
        t.setDaemon(true);
        return t;
    });

    private ThumbnailLoader() {
        int maxMemBytes = (int) Math.min(8L * 1024L * 1024L, Runtime.getRuntime().maxMemory() / 16L);
        int cacheSize = Math.max(2 * 1024 * 1024, maxMemBytes);
        this.cache = new LruCache<String, Bitmap>(cacheSize) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount();
            }
        };
    }

    @NonNull
    public static ThumbnailLoader getInstance() {
        if (instance == null) {
            synchronized (ThumbnailLoader.class) {
                if (instance == null) {
                    instance = new ThumbnailLoader();
                }
            }
        }
        return instance;
    }

    public void load(@NonNull Context context,
                     @NonNull ImageView target,
                     @Nullable String urlOrUri,
                     @DrawableRes int placeholderRes) {
        load(context, target, urlOrUri, placeholderRes, TARGET_SIZE_PX);
    }

    /** Igual que {@link #load}, pero decodificando al tamaño indicado (carátula grande del reproductor). */
    public void load(@NonNull Context context,
                     @NonNull ImageView target,
                     @Nullable String urlOrUri,
                     @DrawableRes int placeholderRes,
                     int sizePx) {
        String tag = urlOrUri == null ? null : urlOrUri.trim() + "@" + sizePx;
        target.setTag(R.id.tag_thumb_url, tag);

        if (urlOrUri == null || urlOrUri.trim().isEmpty()) {
            target.setImageResource(placeholderRes);
            return;
        }

        String source = urlOrUri.trim();
        String key = tag;
        Bitmap cached = cache.get(key);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }

        target.setImageResource(placeholderRes);
        if (failedKeys.contains(key)) {
            return;
        }

        Context appContext = context.getApplicationContext();
        executor.execute(() -> {
            Bitmap bitmap = decodeBitmap(appContext, source, sizePx);
            if (bitmap != null) {
                cache.put(key, bitmap);
                mainHandler.post(() -> {
                    Object currentTag = target.getTag(R.id.tag_thumb_url);
                    if (key.equals(currentTag)) {
                        target.setImageBitmap(bitmap);
                    }
                });
            } else {
                failedKeys.add(key);
            }
        });
    }

    /**
     * Descarga/decodifica una imagen y la entrega por callback en el hilo principal (null si
     * falla). Usa las cachés de memoria y disco. Para la portada dinámica (fundidos propios).
     */
    public void fetch(@NonNull Context context, @NonNull String url, int sizePx,
                      @NonNull java.util.function.Consumer<Bitmap> cb) {
        String key = url.trim() + "@" + sizePx;
        Bitmap cached = cache.get(key);
        if (cached != null && !cached.isRecycled()) {
            mainHandler.post(() -> cb.accept(cached));
            return;
        }
        Context appContext = context.getApplicationContext();
        try {
            executor.execute(() -> {
                Bitmap b = decodeBitmap(appContext, url.trim(), sizePx);
                if (b != null) cache.put(key, b);
                mainHandler.post(() -> cb.accept(b));
            });
        } catch (Exception e) {
            mainHandler.post(() -> cb.accept(null));
        }
    }

    /**
     * Fondo del reproductor: la misma imagen muy reducida y ampliada con filtrado
     * (desenfoque barato, sin RenderScript), como el relleno de YouTube en videos 4:3.
     */
    public void loadBlurred(@NonNull Context context, @NonNull ImageView target, @Nullable String urlOrUri) {
        String tag = urlOrUri == null ? null : urlOrUri.trim() + "@blur";
        target.setTag(R.id.tag_thumb_url, tag);
        if (tag == null || urlOrUri.trim().isEmpty()) {
            target.setImageDrawable(null);
            return;
        }
        Bitmap cached = cache.get(tag);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);
        Context appContext = context.getApplicationContext();
        String source = urlOrUri.trim();
        executor.execute(() -> {
            Bitmap src = decodeBitmap(appContext, source, 160);
            if (src == null) return;
            Bitmap blurred = blur(src);
            cache.put(tag, blurred);
            mainHandler.post(() -> {
                if (tag.equals(target.getTag(R.id.tag_thumb_url))) target.setImageBitmap(blurred);
            });
        });
    }

    @NonNull
    private static Bitmap blur(@NonNull Bitmap src) {
        // Reducir en pasos y volver a ampliar: cada paso con filtrado bilineal suaviza.
        Bitmap b = src;
        int w = Math.max(1, src.getWidth()), h = Math.max(1, src.getHeight());
        float ratio = h / (float) w;
        for (int target : new int[]{48, 24, 12}) {
            b = Bitmap.createScaledBitmap(b, target, Math.max(1, Math.round(target * ratio)), true);
        }
        for (int target : new int[]{24, 48, 96}) {
            b = Bitmap.createScaledBitmap(b, target, Math.max(1, Math.round(target * ratio)), true);
        }
        return b;
    }

    public void clear() {
        cache.evictAll();
        failedKeys.clear();
    }

    @Nullable
    private static Bitmap decodeBitmap(@NonNull Context context, @NonNull String source, int size) {
        if (source.startsWith("http://") || source.startsWith("https://")) {
            return decodeFromHttp(context, source, size);
        }
        if (source.startsWith("content://") || source.startsWith("file://")) {
            return decodeFromContentUri(context, Uri.parse(source), size);
        }
        return null;
    }

    @Nullable
    private static Bitmap decodeFromContentUri(@NonNull Context context, @NonNull Uri uri, int size) {
        ContentResolver resolver = context.getContentResolver();
        // Carátula grande de un audio local: la imagen incrustada a resolución completa
        // (la miniatura de MediaStore es pequeña y se ve pixelada en pantalla grande).
        if (size >= 400 && "content".equals(uri.getScheme())
                && uri.toString().startsWith("content://media/external/audio/media/")) {
            Bitmap embedded = decodeEmbedded(context, uri, size);
            if (embedded != null) return embedded;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && "content".equals(uri.getScheme())) {
            try {
                return resolver.loadThumbnail(uri, new Size(size, size), null);
            } catch (Exception ignored) {
                // Fallback a InputStream estándar (por ejemplo para content://media/external/audio/albumart/...).
            }
        }
        try (InputStream boundsStream = resolver.openInputStream(uri)) {
            if (boundsStream == null) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(boundsStream, null, bounds);
            int sampleSize = calculateInSampleSize(bounds, size, size);

            try (InputStream decodeStream = resolver.openInputStream(uri)) {
                if (decodeStream == null) return null;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sampleSize;
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                return BitmapFactory.decodeStream(decodeStream, null, opts);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeEmbedded(@NonNull Context context, @NonNull Uri uri, int size) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(context, uri);
            byte[] pic = r.getEmbeddedPicture();
            if (pic == null || pic.length == 0) return null;
            return decodeBytes(pic, size);
        } catch (Exception ignored) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    // ---- Caché en disco de imágenes descargadas: ahorra datos al volver a verlas ----

    private static final long DISK_CACHE_MAX_BYTES = 40L * 1024L * 1024L;
    private static int writesSinceTrim = 0;

    @NonNull
    public static java.io.File diskCacheDir(@NonNull Context context) {
        java.io.File dir = new java.io.File(context.getCacheDir(), "thumbs");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Tamaño ocupado por la caché de imágenes en disco. */
    public static long diskCacheSize(@NonNull Context context) {
        long total = 0;
        java.io.File[] files = diskCacheDir(context).listFiles();
        if (files != null) for (java.io.File f : files) total += f.length();
        return total;
    }

    @NonNull
    private static java.io.File diskFile(@NonNull Context context, @NonNull String url) {
        String name;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(java.util.Locale.ROOT, "%02x", b));
            name = sb.toString();
        } catch (Exception e) {
            name = Integer.toHexString(url.hashCode());
        }
        return new java.io.File(diskCacheDir(context), name);
    }

    @Nullable
    private static byte[] readDisk(@NonNull java.io.File f) {
        if (!f.exists() || f.length() == 0 || f.length() > 3 * 1024 * 1024) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r < 0) return null;
                off += r;
            }
            f.setLastModified(System.currentTimeMillis());
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private static synchronized void writeDisk(@NonNull Context context, @NonNull java.io.File f, @NonNull byte[] data) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(data);
        } catch (Exception ignored) {
            f.delete();
            return;
        }
        if (++writesSinceTrim < 20) return;
        writesSinceTrim = 0;
        java.io.File[] files = diskCacheDir(context).listFiles();
        if (files == null) return;
        long total = 0;
        for (java.io.File x : files) total += x.length();
        if (total <= DISK_CACHE_MAX_BYTES) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (java.io.File x : files) {
            if (total <= DISK_CACHE_MAX_BYTES * 3 / 4) break;
            total -= x.length();
            x.delete();
        }
    }

    @Nullable
    private static Bitmap decodeBytes(@NonNull byte[] bytes, int size) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = calculateInSampleSize(bounds, size, size);
        opts.inPreferredConfig = size >= 400 ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    @Nullable
    private static Bitmap decodeFromHttp(@NonNull Context context, @NonNull String url, int size) {
        java.io.File cached = diskFile(context, url);
        byte[] fromDisk = readDisk(cached);
        if (fromDisk != null) {
            Bitmap b = decodeBytes(fromDisk, size);
            if (b != null) return b;
            cached.delete();
        }
        Request.Builder rb = new Request.Builder().url(url);
        // Wikimedia rechaza (403) el User-Agent genérico de OkHttp: pide uno identificable.
        // Comprobado el 01-12-2026: "okhttp/4.12.0" → 403; el de la app → 200.
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url);
        if (parsed != null && parsed.host().endsWith("wikimedia.org")) {
            rb.header("User-Agent", com.directozfy.core.online.HttpClientProvider.userAgent());
        }
        Request req = rb.build();
        try (Response resp = HttpClientProvider.getSharedClient().newCall(req).execute()) {
            if (!resp.isSuccessful()) return null;
            ResponseBody body = resp.body();
            if (body == null) return null;
            byte[] bytes = body.bytes();
            if (bytes.length == 0 || bytes.length > 3 * 1024 * 1024) {
                return null;
            }
            Bitmap decoded = decodeBytes(bytes, size);
            if (decoded != null) writeDisk(context, cached, bytes);
            return decoded;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int calculateInSampleSize(@NonNull BitmapFactory.Options options,
                                             int reqWidth,
                                             int reqHeight) {
        int height = options.outHeight;
        int width = options.outWidth;
        int inSampleSize = 1;
        if (height > reqHeight || width > reqWidth) {
            int halfHeight = height / 2;
            int halfWidth = width / 2;
            while ((halfHeight / inSampleSize) >= reqHeight
                    && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2;
            }
        }
        return Math.max(1, inSampleSize);
    }
}
