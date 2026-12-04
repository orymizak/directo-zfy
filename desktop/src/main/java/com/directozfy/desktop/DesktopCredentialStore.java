package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.spotify.CredentialStore;
import com.directozfy.core.util.Log;
import com.spotify.Authentication;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Almacén cifrado de credenciales de Spotify para escritorio (nunca JSON plano).
 * <p>
 * Las credenciales protobuf se cifran con AES-256-GCM en {@code credentials.enc}.
 * La clave maestra se guarda en el llavero del sistema operativo cuando está disponible
 * (macOS Keychain, Linux {@code secret-tool}/libsecret, Windows DPAPI); si no, se guarda
 * en {@code credentials.key} con permisos 0600 y {@link #isUsingFallbackKey()} devuelve {@code true}
 * para avisar al usuario.
 */
public final class DesktopCredentialStore implements CredentialStore {

    private static final String TAG = "DesktopCredStore";
    private static final String SERVICE_NAME = "com.directozfy.desktop";
    private static final String ACCOUNT_NAME = "credentials-key";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Proveedor de la clave AES de 256 bits (llavero del SO o respaldo local). */
    public interface KeyBackend {
        @Nullable byte[] loadKey();
        boolean saveKey(@NonNull byte[] key);
        void deleteKey();
        boolean isFallback();
    }

    private final Path encFile;
    private final KeyBackend keyBackend;
    private volatile String cachedUsername;

    public DesktopCredentialStore(@NonNull Path dataDir) {
        this(dataDir, new OsKeyBackend(dataDir));
    }

    public DesktopCredentialStore(@NonNull Path dataDir, @NonNull KeyBackend keyBackend) {
        this.encFile = dataDir.resolve("credentials.enc");
        this.keyBackend = keyBackend;
        if (Files.isRegularFile(encFile)) {
            Authentication.LoginCredentials creds = loadCredentials();
            if (creds != null && !creds.getUsername().isEmpty()) {
                cachedUsername = creds.getUsername();
            }
        }
    }

    public boolean isUsingFallbackKey() {
        return keyBackend.isFallback();
    }

    @Override
    public synchronized boolean hasCredentials() {
        return Files.isRegularFile(encFile);
    }

    @Nullable
    @Override
    public String getSavedUsername() {
        return cachedUsername;
    }

    @Override
    public synchronized void saveCredentials(@NonNull Authentication.LoginCredentials creds) {
        try {
            byte[] key = keyBackend.loadKey();
            if (key == null || key.length != KEY_BYTES) {
                key = new byte[KEY_BYTES];
                RANDOM.nextBytes(key);
                if (!keyBackend.saveKey(key)) {
                    throw new IOException("No se pudo guardar la clave de cifrado");
                }
            }
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey secretKey = new SecretKeySpec(key, "AES");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(creds.toByteArray());

            byte[] payload = new byte[IV_BYTES + ciphertext.length];
            System.arraycopy(iv, 0, payload, 0, IV_BYTES);
            System.arraycopy(ciphertext, 0, payload, IV_BYTES, ciphertext.length);

            Path parent = encFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(encFile, payload);
            DesktopPaths.restrictToOwner(encFile);
            cachedUsername = creds.getUsername();
        } catch (Exception e) {
            Log.w(TAG, "Error guardando credenciales cifradas", e);
        }
    }

    @Nullable
    @Override
    public synchronized Authentication.LoginCredentials loadCredentials() {
        if (!Files.isRegularFile(encFile)) return null;
        try {
            byte[] key = keyBackend.loadKey();
            if (key == null || key.length != KEY_BYTES) return null;
            byte[] payload = Files.readAllBytes(encFile);
            if (payload.length <= IV_BYTES + 16) return null;

            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(payload, 0, iv, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(payload, IV_BYTES, payload.length - IV_BYTES);
            Authentication.LoginCredentials creds = Authentication.LoginCredentials.parseFrom(plain);
            if (!creds.getUsername().isEmpty()) cachedUsername = creds.getUsername();
            return creds;
        } catch (Exception e) {
            Log.w(TAG, "No se pudieron descifrar las credenciales guardadas", e);
            return null;
        }
    }

    @Override
    public synchronized void clear() {
        cachedUsername = null;
        try {
            Files.deleteIfExists(encFile);
        } catch (IOException ignored) {
        }
        keyBackend.deleteKey();
    }

    // ------------------------------------------------------------------------ llavero del SO + respaldo

    private static final class OsKeyBackend implements KeyBackend {
        private final Path fallbackKeyFile;
        private final Path dpapiKeyFile;
        private volatile boolean fallback;

        OsKeyBackend(@NonNull Path dataDir) {
            this.fallbackKeyFile = dataDir.resolve("credentials.key");
            this.dpapiKeyFile = dataDir.resolve("credentials.key.dpapi");
        }

        @Override
        public boolean isFallback() {
            return fallback;
        }

        @Nullable
        @Override
        public byte[] loadKey() {
            byte[] osKey = loadFromOsKeychain();
            if (osKey != null && osKey.length == KEY_BYTES) {
                fallback = false;
                return osKey;
            }
            if (Files.isRegularFile(fallbackKeyFile)) {
                try {
                    String b64 = Files.readString(fallbackKeyFile, StandardCharsets.UTF_8).trim();
                    byte[] decoded = Base64.getDecoder().decode(b64);
                    if (decoded.length == KEY_BYTES) {
                        fallback = true;
                        return decoded;
                    }
                } catch (Exception ignored) {
                }
            }
            return null;
        }

        @Override
        public boolean saveKey(@NonNull byte[] key) {
            if (saveToOsKeychain(key)) {
                fallback = false;
                try {
                    Files.deleteIfExists(fallbackKeyFile);
                } catch (IOException ignored) {
                }
                return true;
            }
            try {
                Path parent = fallbackKeyFile.getParent();
                if (parent != null) Files.createDirectories(parent);
                Files.writeString(fallbackKeyFile, Base64.getEncoder().encodeToString(key), StandardCharsets.UTF_8);
                DesktopPaths.restrictToOwner(fallbackKeyFile);
                fallback = true;
                return true;
            } catch (IOException e) {
                Log.w(TAG, "No se pudo guardar la clave de respaldo", e);
                return false;
            }
        }

        @Override
        public void deleteKey() {
            deleteFromOsKeychain();
            try {
                Files.deleteIfExists(fallbackKeyFile);
                Files.deleteIfExists(dpapiKeyFile);
            } catch (IOException ignored) {
            }
            fallback = false;
        }

        @Nullable
        private byte[] loadFromOsKeychain() {
            switch (DesktopPaths.os()) {
                case MAC: {
                    String out = runProcess(null, "/usr/bin/security", "find-generic-password",
                            "-s", SERVICE_NAME, "-a", ACCOUNT_NAME, "-w");
                    return decodeKey(out);
                }
                case LINUX: {
                    String out = runProcess(null, "secret-tool", "lookup",
                            "service", SERVICE_NAME, "account", ACCOUNT_NAME);
                    return decodeKey(out);
                }
                case WINDOWS: {
                    if (!Files.isRegularFile(dpapiKeyFile)) return null;
                    try {
                        String protectedB64 = Files.readString(dpapiKeyFile, StandardCharsets.UTF_8).trim();
                        String script = "Add-Type -AssemblyName System.Security; "
                                + "$b=[Convert]::FromBase64String([Console]::In.ReadToEnd().Trim()); "
                                + "$u=[System.Security.Cryptography.ProtectedData]::Unprotect($b,$null,"
                                + "[System.Security.Cryptography.DataProtectionScope]::CurrentUser); "
                                + "[Console]::Out.Write([Convert]::ToBase64String($u))";
                        String out = runProcess(protectedB64, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script);
                        return decodeKey(out);
                    } catch (IOException e) {
                        return null;
                    }
                }
                default:
                    return null;
            }
        }

        private boolean saveToOsKeychain(@NonNull byte[] key) {
            String b64 = Base64.getEncoder().encodeToString(key);
            switch (DesktopPaths.os()) {
                case MAC:
                    return runProcessExitCode(null, "/usr/bin/security", "add-generic-password",
                            "-U", "-s", SERVICE_NAME, "-a", ACCOUNT_NAME, "-w", b64) == 0;
                case LINUX:
                    return runProcessExitCode(b64, "secret-tool", "store",
                            "--label=Directo Zfy", "service", SERVICE_NAME, "account", ACCOUNT_NAME) == 0;
                case WINDOWS: {
                    String script = "Add-Type -AssemblyName System.Security; "
                            + "$b=[Convert]::FromBase64String([Console]::In.ReadToEnd().Trim()); "
                            + "$p=[System.Security.Cryptography.ProtectedData]::Protect($b,$null,"
                            + "[System.Security.Cryptography.DataProtectionScope]::CurrentUser); "
                            + "[Console]::Out.Write([Convert]::ToBase64String($p))";
                    String protectedB64 = runProcess(b64, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script);
                    if (protectedB64 == null || protectedB64.isEmpty()) return false;
                    try {
                        Path parent = dpapiKeyFile.getParent();
                        if (parent != null) Files.createDirectories(parent);
                        Files.writeString(dpapiKeyFile, protectedB64.trim(), StandardCharsets.UTF_8);
                        return true;
                    } catch (IOException e) {
                        return false;
                    }
                }
                default:
                    return false;
            }
        }

        private void deleteFromOsKeychain() {
            switch (DesktopPaths.os()) {
                case MAC:
                    runProcessExitCode(null, "/usr/bin/security", "delete-generic-password",
                            "-s", SERVICE_NAME, "-a", ACCOUNT_NAME);
                    break;
                case LINUX:
                    runProcessExitCode(null, "secret-tool", "clear",
                            "service", SERVICE_NAME, "account", ACCOUNT_NAME);
                    break;
                default:
                    break;
            }
        }

        @Nullable
        private static byte[] decodeKey(@Nullable String b64) {
            if (b64 == null || b64.trim().isEmpty()) return null;
            try {
                byte[] decoded = Base64.getDecoder().decode(b64.trim());
                return decoded.length == KEY_BYTES ? decoded : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        @Nullable
        private static String runProcess(@Nullable String stdin, @NonNull String... cmd) {
            try {
                Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
                if (stdin != null) {
                    try (OutputStream os = p.getOutputStream()) {
                        os.write(stdin.getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    p.getOutputStream().close();
                }
                byte[] out = readAll(p.getInputStream());
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return null;
                }
                return p.exitValue() == 0 ? new String(out, StandardCharsets.UTF_8) : null;
            } catch (Exception e) {
                return null;
            }
        }

        private static int runProcessExitCode(@Nullable String stdin, @NonNull String... cmd) {
            try {
                Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                if (stdin != null) {
                    try (OutputStream os = p.getOutputStream()) {
                        os.write(stdin.getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    p.getOutputStream().close();
                }
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return -1;
                }
                return p.exitValue();
            } catch (Exception e) {
                return -1;
            }
        }

        private static byte[] readAll(InputStream is) throws IOException {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            return baos.toByteArray();
        }
    }
}
