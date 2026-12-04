package com.directozfy.desktop;

import androidx.annotation.NonNull;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Preferencias persistentes de la versión de escritorio (equivalentes a SettingsPrefs de la TV + extras de escritorio). */
public final class DesktopSettings {

    public static final String FORMAT_OGG = "ogg";
    public static final String FORMAT_MP3 = "mp3";
    public static final String FORMAT_FLAC = "flac";
    public static final String FORMAT_M4A = "m4a";

    private static final String KEY_LANGUAGE = "language";
    private static final String KEY_ONLINE_ENABLED = "online_enabled";
    private static final String KEY_DOWNLOADS_ENABLED = "downloads_enabled";
    private static final String KEY_DOWNLOAD_FOLDER = "download_folder";
    private static final String KEY_DOWNLOAD_FORMAT = "download_format";
    private static final String KEY_LIBRARY_FOLDERS = "library_folders";
    private static final String KEY_CROSSFADE_SEC = "crossfade_sec";
    private static final String KEY_DYNAMIC_OFFLINE = "dynamic_cover_offline";
    private static final String KEY_DYNAMIC_PEEK = "dynamic_cover_peek";
    private static final String KEY_PREFER_DOWNLOADED = "prefer_downloaded";
    private static final String KEY_RUN_IN_BACKGROUND = "run_in_background";

    private final JsonKeyValueStore store;

    public DesktopSettings(@NonNull JsonKeyValueStore store) {
        this.store = store;
    }

    @NonNull
    public String getLanguage() {
        String lang = store.getString(KEY_LANGUAGE, "");
        return lang == null ? "" : lang;
    }

    public void setLanguage(@NonNull String code) {
        store.putString(KEY_LANGUAGE, code);
        applyLanguage();
    }

    public void applyLanguage() {
        String code = getLanguage();
        if (code.isEmpty()) {
            I18n.setLocale(Locale.getDefault());
        } else {
            I18n.setLocale(Locale.forLanguageTag(code));
        }
    }

    /** Lo online está desactivado por defecto, igual que en la TV. */
    public boolean isOnlineEnabled() {
        return store.getBoolean(KEY_ONLINE_ENABLED, false);
    }

    public void setOnlineEnabled(boolean enabled) {
        store.putBoolean(KEY_ONLINE_ENABLED, enabled);
    }

    public boolean isDownloadsEnabled() {
        return store.getBoolean(KEY_DOWNLOADS_ENABLED, false);
    }

    public void setDownloadsEnabled(boolean enabled) {
        store.putBoolean(KEY_DOWNLOADS_ENABLED, enabled);
    }

    /** {@code true} si el usuario ya confirmó o eligió su carpeta de descargas (primer uso o Configuración). */
    public boolean hasChosenDownloadFolder() {
        String saved = store.getString(KEY_DOWNLOAD_FOLDER, null);
        return saved != null && !saved.trim().isEmpty();
    }

    @NonNull
    public Path getDownloadFolder() {
        String saved = store.getString(KEY_DOWNLOAD_FOLDER, null);
        if (saved == null || saved.trim().isEmpty()) {
            return DesktopPaths.defaultDownloadDir();
        }
        return Paths.get(saved);
    }

    public void setDownloadFolder(@NonNull Path folder) {
        store.putString(KEY_DOWNLOAD_FOLDER, folder.toAbsolutePath().toString());
    }

    /** Formato preferido de descarga: {@code ogg} (por defecto, sin convertir), {@code mp3}, {@code flac} o {@code m4a}. */
    @NonNull
    public String getDownloadFormat() {
        String f = store.getString(KEY_DOWNLOAD_FORMAT, FORMAT_OGG);
        if (FORMAT_MP3.equals(f) || FORMAT_FLAC.equals(f) || FORMAT_M4A.equals(f)) return f;
        return FORMAT_OGG;
    }

    public void setDownloadFormat(@NonNull String format) {
        store.putString(KEY_DOWNLOAD_FORMAT, format);
    }

    /** Carpetas añadidas por el usuario para escanear la biblioteca local. */
    @NonNull
    public List<Path> getLibraryFolders() {
        List<Path> out = new ArrayList<>();
        for (String s : store.getStringList(KEY_LIBRARY_FOLDERS)) {
            out.add(Paths.get(s));
        }
        return out;
    }

    public void addLibraryFolder(@NonNull Path folder) {
        String abs = folder.toAbsolutePath().normalize().toString();
        List<String> current = store.getStringList(KEY_LIBRARY_FOLDERS);
        if (!current.contains(abs)) {
            current.add(abs);
            store.putStringList(KEY_LIBRARY_FOLDERS, current);
        }
    }

    public void removeLibraryFolder(@NonNull Path folder) {
        String abs = folder.toAbsolutePath().normalize().toString();
        List<String> current = store.getStringList(KEY_LIBRARY_FOLDERS);
        if (current.remove(abs)) {
            store.putStringList(KEY_LIBRARY_FOLDERS, current);
        }
    }

    /** Todas las carpetas a escanear: las elegidas por el usuario más la de descargas (sin duplicados). */
    @NonNull
    public List<Path> getAllScanFolders() {
        Set<Path> unique = new LinkedHashSet<>();
        for (Path p : getLibraryFolders()) unique.add(p.toAbsolutePath().normalize());
        unique.add(getDownloadFolder().toAbsolutePath().normalize());
        return new ArrayList<>(unique);
    }

    public int getCrossfadeSeconds() {
        int s = store.getInt(KEY_CROSSFADE_SEC, 0);
        return (s == 5 || s == 10 || s == 15) ? s : 0;
    }

    public void setCrossfadeSeconds(int seconds) {
        store.putInt(KEY_CROSSFADE_SEC, seconds);
    }

    public boolean isDynamicCoverOffline() {
        return store.getBoolean(KEY_DYNAMIC_OFFLINE, false);
    }

    public void setDynamicCoverOffline(boolean enabled) {
        store.putBoolean(KEY_DYNAMIC_OFFLINE, enabled);
    }

    public boolean isDynamicCoverPeek() {
        return store.getBoolean(KEY_DYNAMIC_PEEK, false);
    }

    public void setDynamicCoverPeek(boolean enabled) {
        store.putBoolean(KEY_DYNAMIC_PEEK, enabled);
    }

    public boolean isPreferDownloaded() {
        return store.getBoolean(KEY_PREFER_DOWNLOADED, true);
    }

    public void setPreferDownloaded(boolean enabled) {
        store.putBoolean(KEY_PREFER_DOWNLOADED, enabled);
    }

    /** Si es {@code true} (por defecto en escritorio), cerrar la ventana oculta la app en segundo plano. */
    public boolean isRunInBackground() {
        return store.getBoolean(KEY_RUN_IN_BACKGROUND, true);
    }

    public void setRunInBackground(boolean enabled) {
        store.putBoolean(KEY_RUN_IN_BACKGROUND, enabled);
    }
}
