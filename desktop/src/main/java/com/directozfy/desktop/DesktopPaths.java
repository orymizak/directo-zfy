package com.directozfy.desktop;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Locale;

/**
 * Carpetas estándar de Directo Zfy en macOS, Windows y Linux.
 * <ul>
 *   <li>Datos: {@code ~/Library/Application Support/Directo Zfy} (macOS),
 *       {@code %APPDATA%\Directo Zfy} (Windows), {@code ~/.local/share/directo-zfy} (Linux).</li>
 *   <li>Descargas por defecto: {@code ~/Music/Directo Zfy}.</li>
 * </ul>
 */
public final class DesktopPaths {

    public enum Os { MAC, WINDOWS, LINUX }

    private static final Os OS = detectOs();

    private DesktopPaths() {
    }

    @NonNull
    public static Os os() {
        return OS;
    }

    private static Os detectOs() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("mac") || name.contains("darwin")) return Os.MAC;
        if (name.contains("win")) return Os.WINDOWS;
        return Os.LINUX;
    }

    @NonNull
    public static Path dataDir() {
        String override = System.getProperty("directozfy.dataDir");
        if (override != null && !override.isEmpty()) {
            return ensurePrivateDir(Paths.get(override));
        }
        String home = System.getProperty("user.home", ".");
        Path dir;
        switch (OS) {
            case MAC:
                dir = Paths.get(home, "Library", "Application Support", "Directo Zfy");
                break;
            case WINDOWS:
                String appData = System.getenv("APPDATA");
                dir = (appData != null && !appData.isEmpty())
                        ? Paths.get(appData, "Directo Zfy")
                        : Paths.get(home, "AppData", "Roaming", "Directo Zfy");
                break;
            default:
                String xdg = System.getenv("XDG_DATA_HOME");
                dir = (xdg != null && !xdg.isEmpty())
                        ? Paths.get(xdg, "directo-zfy")
                        : Paths.get(home, ".local", "share", "directo-zfy");
                break;
        }
        return ensurePrivateDir(dir);
    }

    @NonNull
    public static Path cacheDir() {
        String home = System.getProperty("user.home", ".");
        Path dir;
        switch (OS) {
            case MAC:
                dir = Paths.get(home, "Library", "Caches", "Directo Zfy");
                break;
            case WINDOWS:
                String localAppData = System.getenv("LOCALAPPDATA");
                dir = (localAppData != null && !localAppData.isEmpty())
                        ? Paths.get(localAppData, "Directo Zfy", "Cache")
                        : dataDir().resolve("cache");
                break;
            default:
                String xdg = System.getenv("XDG_CACHE_HOME");
                dir = (xdg != null && !xdg.isEmpty())
                        ? Paths.get(xdg, "directo-zfy")
                        : Paths.get(home, ".cache", "directo-zfy");
                break;
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
        }
        return dir;
    }

    @NonNull
    public static Path defaultDownloadDir() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, "Music", "Directo Zfy");
    }

    @NonNull
    public static Path ensurePrivateDir(@NonNull Path dir) {
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
                if (OS != Os.WINDOWS) {
                    try {
                        Files.setPosixFilePermissions(dir, EnumSet.of(
                                PosixFilePermission.OWNER_READ,
                                PosixFilePermission.OWNER_WRITE,
                                PosixFilePermission.OWNER_EXECUTE));
                    } catch (UnsupportedOperationException | IOException ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return dir;
    }

    public static void restrictToOwner(@NonNull Path file) {
        if (OS == Os.WINDOWS) return;
        try {
            Files.setPosixFilePermissions(file, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }
}
