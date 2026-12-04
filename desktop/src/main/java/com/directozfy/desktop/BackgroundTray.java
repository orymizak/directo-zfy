package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.util.Log;

import javafx.application.Platform;

import java.awt.Desktop;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.desktop.AppForegroundEvent;
import java.awt.desktop.AppForegroundListener;
import java.awt.desktop.AppReopenedEvent;
import java.awt.desktop.AppReopenedListener;
import java.io.InputStream;
import java.util.Locale;

import javax.imageio.ImageIO;

/**
 * Integración de segundo plano para escritorio: icono en la bandeja del sistema
 * (barra de menú en macOS, bandeja en Windows/Linux) con controles rápidos y
 * reactivación de la ventana al pulsar el icono del Dock en macOS.
 */
public final class BackgroundTray {

    private static final String TAG = "BackgroundTray";
    private static volatile boolean desktopListenersRegistered = false;
    @Nullable private static volatile Callbacks activeCallbacks;

    /**
     * En macOS, AWT debe inicializarse antes de {@code Application.launch()} para instalar su
     * {@code NSApplicationDelegate}; si JavaFX (Glass) arranca primero, absorbe el delegado y
     * macOS nunca entrega {@code AppReopenedListener} al pulsar el icono del Dock con la ventana oculta.
     */
    public static void primeMacDesktop() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("mac") || GraphicsEnvironment.isHeadless()) return;
        System.setProperty("apple.awt.enableTemplateImages", "true");
        registerDesktopListeners();
    }

    private static synchronized void registerDesktopListeners() {
        if (desktopListenersRegistered || !Desktop.isDesktopSupported()) return;
        Desktop desktop = Desktop.getDesktop();
        try {
            desktop.addAppEventListener((AppReopenedListener) (AppReopenedEvent e) -> {
                Callbacks cb = activeCallbacks;
                if (cb != null) Platform.runLater(cb::onShowWindow);
            });
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
        try {
            desktop.addAppEventListener(new AppForegroundListener() {
                @Override
                public void appRaisedToForeground(AppForegroundEvent e) {
                    Callbacks cb = activeCallbacks;
                    if (cb != null) Platform.runLater(cb::onShowWindow);
                }

                @Override
                public void appMovedToBackground(AppForegroundEvent e) {
                }
            });
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
        try {
            desktop.setQuitHandler((e, response) -> {
                Callbacks cb = activeCallbacks;
                if (cb != null) {
                    response.cancelQuit();
                    Platform.runLater(cb::onQuit);
                } else {
                    response.performQuit();
                }
            });
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
        desktopListenersRegistered = true;
    }

    public interface Callbacks {
        void onShowWindow();
        void onTogglePlayPause();
        void onPrevious();
        void onNext();
        void onQuit();
    }

    private final Callbacks callbacks;
    @Nullable private TrayIcon trayIcon;
    @Nullable private MenuItem trackItem;
    @Nullable private MenuItem showItem;
    @Nullable private MenuItem playPauseItem;
    @Nullable private MenuItem prevItem;
    @Nullable private MenuItem nextItem;
    @Nullable private MenuItem quitItem;
    private boolean playing = false;
    @Nullable private String trackLabel = null;

    public BackgroundTray(@NonNull Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public void install() {
        if (GraphicsEnvironment.isHeadless()) return;

        activeCallbacks = this.callbacks;
        // macOS: reabrir ventana al pulsar el icono del Dock y cerrar limpiamente con Cmd+Q
        registerDesktopListeners();

        if (!SystemTray.isSupported()) return;

        EventQueue.invokeLater(() -> {
            try {
                Image img = loadTrayImage();
                if (img == null) return;

                PopupMenu popup = new PopupMenu();
                trackItem = new MenuItem(I18n.t("no_song_playing"));
                trackItem.setEnabled(false);

                showItem = new MenuItem(I18n.t("desktop_tray_show"));
                showItem.addActionListener(e -> Platform.runLater(callbacks::onShowWindow));

                playPauseItem = new MenuItem(I18n.t("play"));
                playPauseItem.addActionListener(e -> Platform.runLater(callbacks::onTogglePlayPause));

                prevItem = new MenuItem(I18n.t("prev"));
                prevItem.addActionListener(e -> Platform.runLater(callbacks::onPrevious));

                nextItem = new MenuItem(I18n.t("next"));
                nextItem.addActionListener(e -> Platform.runLater(callbacks::onNext));

                quitItem = new MenuItem(I18n.t("desktop_tray_quit"));
                quitItem.addActionListener(e -> Platform.runLater(callbacks::onQuit));

                popup.add(trackItem);
                popup.addSeparator();
                popup.add(showItem);
                popup.addSeparator();
                popup.add(playPauseItem);
                popup.add(prevItem);
                popup.add(nextItem);
                popup.addSeparator();
                popup.add(quitItem);

                TrayIcon icon = new TrayIcon(img, I18n.t("app_name"), popup);
                icon.setImageAutoSize(true);
                icon.addActionListener(e -> Platform.runLater(callbacks::onShowWindow));
                SystemTray.getSystemTray().add(icon);
                this.trayIcon = icon;
                applyState();
            } catch (Exception e) {
                Log.w(TAG, "No se pudo crear el icono de bandeja del sistema", e);
            }
        });
    }

    public void updatePlayback(@Nullable PlayableTrack track, boolean isPlaying) {
        this.playing = isPlaying;
        if (track == null) {
            this.trackLabel = null;
        } else if (track.artist.isEmpty()) {
            this.trackLabel = track.title;
        } else {
            this.trackLabel = track.title + " — " + track.artist;
        }
        EventQueue.invokeLater(this::applyState);
    }

    public void refreshLanguage() {
        EventQueue.invokeLater(this::applyState);
    }

    public void dispose() {
        if (activeCallbacks == this.callbacks) {
            activeCallbacks = null;
        }
        TrayIcon icon = this.trayIcon;
        this.trayIcon = null;
        if (icon != null && SystemTray.isSupported()) {
            EventQueue.invokeLater(() -> {
                try {
                    SystemTray.getSystemTray().remove(icon);
                } catch (Exception ignored) {
                }
            });
        }
    }

    private void applyState() {
        if (trayIcon == null) return;
        String nowText = trackLabel != null ? trackLabel : I18n.t("no_song_playing");
        if (trackItem != null) trackItem.setLabel(nowText);
        if (showItem != null) showItem.setLabel(I18n.t("desktop_tray_show"));
        if (playPauseItem != null) playPauseItem.setLabel(I18n.t(playing ? "pause" : "play"));
        if (prevItem != null) prevItem.setLabel(I18n.t("prev"));
        if (nextItem != null) nextItem.setLabel(I18n.t("next"));
        if (quitItem != null) quitItem.setLabel(I18n.t("desktop_tray_quit"));
        trayIcon.setToolTip(trackLabel != null
                ? I18n.t("app_name") + " — " + trackLabel
                : I18n.t("app_name"));
    }

    @Nullable
    private static Image loadTrayImage() {
        String[] paths = {"/images/tray_icon.png", "/icon.png"};
        for (String p : paths) {
            try (InputStream in = BackgroundTray.class.getResourceAsStream(p)) {
                if (in != null) return ImageIO.read(in);
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
