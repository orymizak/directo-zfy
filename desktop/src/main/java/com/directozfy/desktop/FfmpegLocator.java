package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Localiza el binario {@code ffmpeg}: propiedad/env explícita, binario empaquetado con la
 * aplicación (jpackage) o PATH / rutas habituales del sistema como respaldo en desarrollo.
 */
public final class FfmpegLocator {

    private static volatile String cachedPath;

    private FfmpegLocator() {
    }

    /** Devuelve la ruta ejecutable de {@code ffmpeg}, o {@code null} si no se encuentra. */
    @Nullable
    public static String find() {
        String existing = cachedPath;
        if (existing != null && Files.isExecutable(Paths.get(existing))) {
            return existing;
        }
        String found = resolve();
        if (found != null) cachedPath = found;
        return found;
    }

    @Nullable
    private static String resolve() {
        boolean win = DesktopPaths.os() == DesktopPaths.Os.WINDOWS;
        String exe = win ? "ffmpeg.exe" : "ffmpeg";

        // 1) Propiedad del sistema o variable de entorno explícita
        String prop = System.getProperty("directozfy.ffmpeg");
        if (isExecutable(prop)) return prop;
        String env = System.getenv("DIRECTOZFY_FFMPEG");
        if (isExecutable(env)) return env;

        // 2) Binario empaquetado junto a la app (jpackage en macOS, Windows y Linux)
        String appDir = System.getProperty("jpackage.app-path");
        if (appDir != null) {
            Path exeParent = Paths.get(appDir).getParent();
            if (exeParent != null) {
                Path grandParent = exeParent.getParent();
                List<Path> bundledCandidates = new ArrayList<>();
                // Windows: <App>/app/bin/ffmpeg.exe ; <App>/bin/ffmpeg.exe
                bundledCandidates.add(exeParent.resolve("app").resolve("bin").resolve(exe));
                bundledCandidates.add(exeParent.resolve("bin").resolve(exe));
                if (grandParent != null) {
                    // macOS: <App>.app/Contents/app/bin/ffmpeg
                    bundledCandidates.add(grandParent.resolve("app").resolve("bin").resolve(exe));
                    // Linux: /opt/<app>/lib/app/bin/ffmpeg
                    bundledCandidates.add(grandParent.resolve("lib").resolve("app").resolve("bin").resolve(exe));
                    bundledCandidates.add(grandParent.resolve("bin").resolve(exe));
                }
                for (Path candidate : bundledCandidates) {
                    if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                        return candidate.toAbsolutePath().toString();
                    }
                }
            }
        }

        // 3) PATH del sistema
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isEmpty()) {
            String sep = win ? ";" : ":";
            for (String dir : pathEnv.split(sep)) {
                if (dir.isEmpty()) continue;
                Path candidate = Paths.get(dir.trim(), exe);
                if (Files.isExecutable(candidate)) return candidate.toAbsolutePath().toString();
            }
        }

        // 4) Rutas habituales por SO (macOS GUI apps no heredan /opt/homebrew/bin en PATH)
        List<String> fallbacks = new ArrayList<>();
        if (win) {
            fallbacks.add("C:\\ffmpeg\\bin\\ffmpeg.exe");
            fallbacks.add("C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe");
        } else {
            fallbacks.add("/opt/homebrew/bin/ffmpeg");
            fallbacks.add("/usr/local/bin/ffmpeg");
            fallbacks.add("/usr/bin/ffmpeg");
            fallbacks.add("/snap/bin/ffmpeg");
        }
        for (String c : fallbacks) {
            if (isExecutable(c)) return c;
        }
        return null;
    }

    private static boolean isExecutable(@Nullable String path) {
        if (path == null || path.trim().isEmpty()) return false;
        try {
            Path p = Paths.get(path.trim());
            return Files.isRegularFile(p) && Files.isExecutable(p);
        } catch (Exception e) {
            return false;
        }
    }
}
