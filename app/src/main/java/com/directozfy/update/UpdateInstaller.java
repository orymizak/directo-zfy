package com.directozfy.update;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.HttpClientProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Descarga el APK de una versión, lo verifica y lo entrega al instalador del sistema
 * ({@link PackageInstaller}; Android pide confirmación al usuario).
 *
 * <p>Verificaciones antes de instalar: SHA-256 igual al de {@code SHA256SUMS} del release,
 * mismo nombre de paquete y mismo certificado de firma que la app instalada.</p>
 */
public final class UpdateInstaller {

    static final String ACTION_STATUS = "com.directozfy.update.INSTALL_STATUS";

    public enum Failure { DOWNLOAD, CHECKSUM, SIGNATURE, INSTALL }

    public static final class UpdateException extends Exception {
        @NonNull public final Failure failure;

        UpdateException(@NonNull Failure failure, @NonNull String detail) {
            super(detail);
            this.failure = failure;
        }

        UpdateException(@NonNull Failure failure, @NonNull String detail, @NonNull Throwable cause) {
            super(detail, cause);
            this.failure = failure;
        }
    }

    public interface Progress {
        /** Porcentaje 0–100, o -1 si el tamaño es desconocido. */
        void onDownload(int percent);

        void onVerifying();
    }

    /** Resultado final del instalador (lo notifica {@link UpdateInstallReceiver}). */
    public interface StatusListener {
        void onInstallFailed(@NonNull String message);
    }

    @Nullable
    private static volatile StatusListener statusListener;

    private UpdateInstaller() {
    }

    public static void setStatusListener(@Nullable StatusListener l) {
        statusListener = l;
    }

    static void notifyFailure(@NonNull String message) {
        StatusListener l = statusListener;
        if (l != null) l.onInstallFailed(message);
    }

    /** Carpeta de trabajo; se vacía antes de cada descarga. */
    @NonNull
    private static File workDir(@NonNull Context context) {
        return new File(context.getCacheDir(), "updates");
    }

    /** Borra descargas de actualizaciones anteriores. */
    public static void cleanup(@NonNull Context context) {
        File[] files = workDir(context).listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    /**
     * Descarga y verifica el APK. Bloqueante: llamar fuera del hilo principal.
     * Devuelve el archivo listo para {@link #install}.
     */
    @NonNull
    public static File downloadAndVerify(@NonNull Context context, @NonNull UpdateChecker.Release release,
                                         @NonNull Progress progress) throws UpdateException {
        if (!release.isInstallable() || release.apkUrl == null || release.apkName == null || release.sumsUrl == null) {
            throw new UpdateException(Failure.DOWNLOAD, "release without APK or SHA256SUMS");
        }
        cleanup(context);
        File dir = workDir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new UpdateException(Failure.DOWNLOAD, "cache dir");
        }
        String expected;
        try {
            expected = expectedHash(fetchText(release.sumsUrl), release.apkName);
        } catch (IOException e) {
            throw new UpdateException(Failure.DOWNLOAD, describe(e), e);
        }
        if (expected == null) {
            throw new UpdateException(Failure.CHECKSUM, "SHA256SUMS has no entry for " + release.apkName);
        }

        File apk = new File(dir, "update.apk");
        String actual;
        try {
            actual = download(release.apkUrl, apk, release.apkSize, progress);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            throw new UpdateException(Failure.DOWNLOAD, describe(e), e);
        }
        progress.onVerifying();
        if (!expected.equalsIgnoreCase(actual)) {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            throw new UpdateException(Failure.CHECKSUM, "sha256 mismatch");
        }
        verifyPackage(context, apk);
        return apk;
    }

    /** Abre una sesión del instalador del sistema con el APK verificado. */
    public static void install(@NonNull Context context, @NonNull File apk) throws UpdateException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        int sessionId;
        try {
            sessionId = installer.createSession(params);
        } catch (IOException e) {
            throw new UpdateException(Failure.INSTALL, describe(e), e);
        }
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            Intent intent = new Intent(context, UpdateInstallReceiver.class).setAction(ACTION_STATUS);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // El instalador añade extras (estado, intent de confirmación): debe ser mutable.
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pending = PendingIntent.getBroadcast(context, sessionId, intent, flags);
            session.commit(pending.getIntentSender());
        } catch (IOException | RuntimeException e) {
            try {
                installer.abandonSession(sessionId);
            } catch (Exception ignored) {
            }
            throw new UpdateException(Failure.INSTALL, describe(e), e);
        }
    }

    // ------------------------------------------------------------------ Descarga

    @NonNull
    private static String fetchText(@NonNull String url) throws IOException {
        Request request = new Request.Builder().url(url)
                .header("User-Agent", HttpClientProvider.userAgent()).get().build();
        try (Response response = HttpClientProvider.getSharedClient().newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            ResponseBody rb = response.body();
            if (rb == null) throw new IOException("empty body");
            return rb.string();
        }
    }

    /** Descarga a {@code target} y devuelve su SHA-256 en hexadecimal. */
    @NonNull
    private static String download(@NonNull String url, @NonNull File target, long expectedSize,
                                   @NonNull Progress progress) throws IOException {
        Request request = new Request.Builder().url(url)
                .header("User-Agent", HttpClientProvider.userAgent()).get().build();
        try (Response response = HttpClientProvider.getSharedClient().newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            ResponseBody rb = response.body();
            if (rb == null) throw new IOException("empty body");
            long total = rb.contentLength() > 0 ? rb.contentLength() : expectedSize;
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (InputStream in = rb.byteStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int lastPercent = -2;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    sha.update(buf, 0, n);
                    done += n;
                    int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        progress.onDownload(percent);
                    }
                }
            }
            return hex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /**
     * Busca el hash de {@code fileName} en un {@code SHA256SUMS} (formato de {@code sha256sum}:
     * {@code <hex>  <nombre>} o {@code <hex> *<nombre>}).
     */
    @Nullable
    static String expectedHash(@NonNull String sums, @NonNull String fileName) {
        for (String raw : sums.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\\s+", 2);
            if (parts.length < 2) continue;
            String name = parts[1].trim();
            if (name.startsWith("*")) name = name.substring(1);
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            if (name.equals(fileName) && parts[0].matches("[0-9a-fA-F]{64}")) {
                return parts[0].toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ Paquete y firma

    private static void verifyPackage(@NonNull Context context, @NonNull File apk) throws UpdateException {
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (archive == null) {
            throw new UpdateException(Failure.INSTALL, "invalid APK");
        }
        if (!context.getPackageName().equals(archive.packageName)) {
            throw new UpdateException(Failure.SIGNATURE, "package " + archive.packageName);
        }
        Set<String> installed;
        try {
            installed = signers(pm.getPackageInfo(context.getPackageName(), flags));
        } catch (PackageManager.NameNotFoundException e) {
            throw new UpdateException(Failure.INSTALL, describe(e), e);
        }
        Set<String> update = signers(archive);
        // Si el sistema no expone las firmas del archivo, decide el instalador (rechaza otra clave).
        if (!update.isEmpty() && !installed.isEmpty() && !installed.equals(update)) {
            throw new UpdateException(Failure.SIGNATURE, "signer mismatch");
        }
    }

    @NonNull
    @SuppressWarnings("deprecation")
    private static Set<String> signers(@NonNull PackageInfo info) {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (info.signingInfo != null) {
                sigs = info.signingInfo.hasMultipleSigners()
                        ? info.signingInfo.getApkContentsSigners()
                        : info.signingInfo.getSigningCertificateHistory();
                if (sigs != null && !info.signingInfo.hasMultipleSigners() && sigs.length > 0) {
                    // Firma vigente: la última del historial de rotación.
                    sigs = new Signature[]{sigs[sigs.length - 1]};
                }
            }
        } else {
            sigs = info.signatures;
        }
        Set<String> out = new HashSet<>();
        if (sigs == null) return out;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Signature s : sigs) {
                out.add(hex(sha.digest(s.toByteArray())));
            }
        } catch (java.security.NoSuchAlgorithmException ignored) {
        }
        return out;
    }

    @NonNull
    private static String hex(@NonNull byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }

    @NonNull
    static String describe(@NonNull Throwable e) {
        String msg = e.getMessage();
        return msg != null && !msg.isEmpty() ? msg : e.getClass().getSimpleName();
    }
}
