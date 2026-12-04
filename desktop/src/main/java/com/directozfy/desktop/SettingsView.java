package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.ArtistImages;
import com.directozfy.core.spotify.SessionKeeper;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Configuración como modal, igual que {@code settings/SettingsActivity.java} de la TV: pestañas
 * General | Reproductor | Avanzado arriba (dentro del área desplazable), filas Metro
 * (selector_card) y barra inferior fija con "Acerca de" a la izquierda y "Volver" a la derecha.
 * En el escritorio la explicación de cada opción va debajo de su título (no en un panel lateral).
 * Las opciones solo de escritorio (carpetas, segundo plano, carpeta y formato de descarga)
 * siguen en sus pestañas.
 */
public final class SettingsView {

    public interface Callbacks {
        void onLanguageChanged();
        void onOnlineChanged(boolean enabled);
        void onDownloadsChanged(boolean enabled);
        void onLibraryFoldersChanged();
    }

    public static final String REPO_URL = "https://github.com/orymizak/directo-zfy";

    private final Window owner;
    private final DesktopSettings settings;
    private final DesktopSession session;
    private final Callbacks callbacks;

    private final VBox content = new VBox();
    private final Button[] tabButtons = new Button[3];
    private final ScrollPane scroll;
    private final Metro.Frame frame;
    private int activeTab = 0;

    @Nullable private Label spotifyStatus;
    @Nullable private Label spotifyValue;
    @Nullable private Label spotifyHint;
    private boolean loggingIn = false;

    private final DesktopSession.StateListener stateListener = (state, user) -> refreshSpotifyStatus();

    private SettingsView(@NonNull Window owner, @NonNull DesktopSettings settings,
                         @NonNull DesktopSession session, @NonNull Callbacks callbacks) {
        this.owner = owner;
        this.settings = settings;
        this.session = session;
        this.callbacks = callbacks;

        HBox tabs = new HBox();
        tabs.getStyleClass().add("settings-tabs");
        String[] tabKeys = {"settings_tab_general", "settings_tab_player", "settings_tab_advanced"};
        for (int i = 0; i < 3; i++) {
            int idx = i;
            Button b = new Button(I18n.t(tabKeys[i]));
            b.getStyleClass().add("tab-btn");
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            b.setOnAction(e -> selectTab(idx));
            tabButtons[i] = b;
            tabs.getChildren().add(b);
        }
        content.getStyleClass().add("settings-content");

        VBox body = new VBox(tabs, content);
        scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().addAll("content-scroll", "modal-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        frame = Metro.custom(null);
        frame.body().setPadding(Insets.EMPTY);
        frame.body().getChildren().add(scroll);
        frame.card().setStyle("-fx-background-color: -bg;");
        Button about = frame.addStart(I18n.t("settings_about_title"));
        Button back = frame.addEnd(I18n.t("settings_back"));
        about.setOnAction(e -> {
            frame.dismiss();
            showAbout(settings);
        });
        back.setOnAction(e -> frame.dismiss());
        frame.onDismiss(this::dispose);

        session.addStateListener(stateListener);
    }

    /** Abre Configuración en la pestaña {@code tab} (0 General, 1 Reproductor, 2 Avanzado). */
    @NonNull
    public static SettingsView open(@NonNull Window owner, @NonNull DesktopSettings settings,
                                    @NonNull DesktopSession session, @NonNull Callbacks callbacks,
                                    int tab) {
        SettingsView v = new SettingsView(owner, settings, session, callbacks);
        v.selectTab(Math.max(0, Math.min(2, tab)));
        v.frame.showSized(750, 560);
        v.frame.focus(v.tabButtons[v.activeTab]);
        return v;
    }

    public boolean isShowing() {
        return frame.isShowing();
    }

    public void close() {
        frame.dismiss();
    }

    private void dispose() {
        session.removeStateListener(stateListener);
        if (loggingIn) session.cancelLogin();
    }

    public void selectTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < tabButtons.length; i++) {
            tabButtons[i].getStyleClass().remove("selected");
            if (i == idx) tabButtons[i].getStyleClass().add("selected");
        }
        content.getChildren().clear();
        spotifyStatus = null;
        spotifyValue = null;
        spotifyHint = null;
        if (idx == 0) buildGeneral();
        else if (idx == 1) buildPlayer();
        else buildAdvanced();
        scroll.setVvalue(0);
    }

    // ------------------------------------------------------------------------ General

    private void buildGeneral() {
        String[] langIds = {"", "es", "en", "pt"};
        List<String> langLabels = Arrays.asList(I18n.t("language_auto"), I18n.t("language_es"),
                I18n.t("language_en"), I18n.t("language_pt"));
        int langIdx = Math.max(0, Arrays.asList(langIds).indexOf(settings.getLanguage()));
        add(valueRow("settings_language_title", "settings_language_desc", langLabels.get(langIdx),
                () -> Metro.list(I18n.t("settings_language_title")).items(langLabels).current(langIdx)
                        .onPick(i -> {
                            settings.setLanguage(langIds[i]);
                            callbacks.onLanguageChanged();
                        }).show()));

        add(toggleRow("desktop_background_title", "desktop_background_desc",
                settings.isRunInBackground(), settings::setRunInBackground));

        add(section("desktop_library_folders_title"));
        Label foldersDesc = new Label(I18n.t("desktop_library_folders_desc"));
        foldersDesc.getStyleClass().add("setting-desc");
        foldersDesc.setWrapText(true);
        add(foldersDesc);
        for (Path folder : settings.getLibraryFolders()) {
            Label path = new Label(folder.toString());
            path.getStyleClass().add("setting-desc");
            path.setMinWidth(0);
            HBox.setHgrow(path, Priority.ALWAYS);
            path.setMaxWidth(Double.MAX_VALUE);
            Button rm = new Button(I18n.t("desktop_remove_folder"));
            rm.setGraphic(Icons.of(Icons.DELETE, 18));
            rm.setOnAction(e -> {
                settings.removeLibraryFolder(folder);
                callbacks.onLibraryFoldersChanged();
                selectTab(0);
            });
            HBox sub = new HBox(path, rm);
            sub.getStyleClass().add("setting-sub");
            add(sub);
        }
        add(clickRow("desktop_add_folder", null, Icons.PLUS, () -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle(I18n.t("desktop_library_folders_title"));
            File picked = chooser.showDialog(owner);
            if (picked != null && picked.isDirectory()) {
                settings.addLibraryFolder(picked.toPath());
                callbacks.onLibraryFoldersChanged();
                selectTab(0);
            }
        }));
    }

    // ------------------------------------------------------------------------ Reproductor

    private void buildPlayer() {
        int[] secs = {0, 5, 10, 15};
        List<String> labels = Arrays.asList(I18n.t("crossfade_off"), I18n.t("crossfade_seconds", 5),
                I18n.t("crossfade_seconds", 10), I18n.t("crossfade_seconds", 15));
        int cur = 0;
        for (int i = 0; i < secs.length; i++) if (secs[i] == settings.getCrossfadeSeconds()) cur = i;
        final int curIdx = cur;
        add(valueRow("settings_crossfade_title", "settings_crossfade_desc", labels.get(curIdx),
                () -> Metro.list(I18n.t("settings_crossfade_title")).items(labels).current(curIdx)
                        .onPick(i -> {
                            settings.setCrossfadeSeconds(secs[i]);
                            selectTab(1);
                        }).show()));
        add(toggleRow("settings_dynamic_cover_title", "settings_dynamic_cover_desc",
                settings.isDynamicCoverOffline(), settings::setDynamicCoverOffline));
        add(toggleRow("settings_dynamic_peek_title", "settings_dynamic_peek_desc",
                settings.isDynamicCoverPeek(), settings::setDynamicCoverPeek));
    }

    // ------------------------------------------------------------------------ Avanzado

    private void buildAdvanced() {
        add(toggleRow("settings_online_enabled_title", "settings_online_enabled_desc",
                settings.isOnlineEnabled(), on -> {
                    settings.setOnlineEnabled(on);
                    callbacks.onOnlineChanged(on);
                    if (on) session.startAutoConnect(true);
                }));

        // Cuenta de Spotify: estado debajo del título; la acción (iniciar / cerrar sesión) a la derecha.
        HBox account = rowShell(true);
        Label t = new Label(I18n.t("settings_spotify_account_title"));
        t.getStyleClass().add("setting-title");
        spotifyStatus = new Label();
        spotifyStatus.getStyleClass().add("setting-desc");
        spotifyStatus.setWrapText(true);
        spotifyHint = new Label();
        spotifyHint.getStyleClass().add("setting-desc");
        spotifyHint.setWrapText(true);
        spotifyHint.setVisible(false);
        spotifyHint.setManaged(false);
        VBox col = new VBox(3, t, spotifyStatus, spotifyHint);
        if (session.isUsingFallbackKey()) {
            Label warn = new Label(I18n.t("desktop_keychain_fallback"));
            warn.getStyleClass().add("warning-text");
            warn.setWrapText(true);
            col.getChildren().add(warn);
        }
        col.setMinWidth(0);
        HBox.setHgrow(col, Priority.ALWAYS);
        spotifyValue = new Label();
        spotifyValue.getStyleClass().add("setting-value");
        spotifyValue.setMinWidth(Region.USE_PREF_SIZE);
        account.getChildren().addAll(col, spotifyValue);
        account.setOnMouseClicked(e -> onSpotifyAction());
        add(account);
        refreshSpotifyStatus();

        add(toggleRow("advanced_downloads_title", "advanced_downloads_desc",
                settings.isDownloadsEnabled(), on -> {
                    settings.setDownloadsEnabled(on);
                    callbacks.onDownloadsChanged(on);
                }));

        add(valueRow("desktop_download_folder_title", "desktop_download_folder_desc",
                settings.getDownloadFolder().toString(), () -> {
                    DirectoryChooser chooser = new DirectoryChooser();
                    chooser.setTitle(I18n.t("desktop_download_folder_title"));
                    File cur = settings.getDownloadFolder().toFile();
                    if (cur.isDirectory()) chooser.setInitialDirectory(cur);
                    File picked = chooser.showDialog(owner);
                    if (picked != null && picked.isDirectory()) {
                        settings.setDownloadFolder(picked.toPath());
                        callbacks.onLibraryFoldersChanged();
                        selectTab(2);
                    }
                }));

        String[] fmtIds = {DesktopSettings.FORMAT_OGG, DesktopSettings.FORMAT_MP3,
                DesktopSettings.FORMAT_FLAC, DesktopSettings.FORMAT_M4A};
        List<String> fmtLabels = Arrays.asList(I18n.t("desktop_format_ogg"), I18n.t("desktop_format_mp3"),
                I18n.t("desktop_format_flac"), I18n.t("desktop_format_m4a"));
        int fmtIdx = Math.max(0, Arrays.asList(fmtIds).indexOf(settings.getDownloadFormat()));
        add(valueRow("desktop_download_format_title", "desktop_download_format_desc", fmtLabels.get(fmtIdx),
                () -> Metro.list(I18n.t("desktop_download_format_title")).items(fmtLabels).current(fmtIdx)
                        .width(460)
                        .onPick(i -> {
                            settings.setDownloadFormat(fmtIds[i]);
                            selectTab(2);
                        }).show()));
    }

    private void onSpotifyAction() {
        if (loggingIn) {
            session.cancelLogin();
            loggingIn = false;
            setSpotifyHint(null);
            refreshSpotifyStatus();
            return;
        }
        if (session.isConnected() || session.hasCredentials()) {
            String user = session.getUsername();
            Metro.confirm(I18n.t("settings_spotify_logout_title"),
                    I18n.t("settings_spotify_logout_confirm", user != null ? user : "Spotify"),
                    I18n.t("settings_spotify_logout_action"), () -> {
                        session.logout();
                        refreshSpotifyStatus();
                    });
            return;
        }
        beginBrowserLogin();
    }

    private void refreshSpotifyStatus() {
        if (activeTab != 2 || spotifyStatus == null || spotifyValue == null) return;
        SessionKeeper.SessionState st = session.getSessionState();
        String user = session.getUsername();
        String text;
        if (st == SessionKeeper.SessionState.CONNECTED && user != null) {
            switch (session.getPlayback()) {
                case CHECKING: text = I18n.t("settings_spotify_checking", user); break;
                case ALLOWED: text = I18n.t("settings_spotify_allowed", user); break;
                case FREE: text = I18n.t("settings_spotify_free_account", user); break;
                case BLOCKED: text = I18n.t("settings_spotify_blocked", user); break;
                default: text = user; break;
            }
        } else if (st == SessionKeeper.SessionState.CONNECTING || st == SessionKeeper.SessionState.RECONNECTING) {
            text = I18n.t("settings_spotify_reconnecting");
        } else {
            text = I18n.t("settings_spotify_disconnected");
        }
        spotifyStatus.setText(text);
        boolean signedIn = session.isConnected() || session.hasCredentials();
        spotifyValue.setText(I18n.t(loggingIn ? "desktop_login_cancel"
                : signedIn ? "settings_spotify_logout_action" : "desktop_login_button"));
    }

    private void setSpotifyHint(@Nullable String text) {
        if (spotifyHint == null) return;
        spotifyHint.setText(text == null ? "" : text);
        spotifyHint.setVisible(text != null);
        spotifyHint.setManaged(text != null);
    }

    private void beginBrowserLogin() {
        loggingIn = true;
        refreshSpotifyStatus();
        session.startBrowserLogin(new DesktopSession.LoginCallback() {
            @Override
            public void onBrowserOpened(@NonNull String authUrl) {
                setSpotifyHint(I18n.t("desktop_login_waiting"));
            }

            @Override
            public void onValidating() {
                setSpotifyHint(I18n.t("login_validating"));
            }

            @Override
            public void onSuccess(@NonNull String username) {
                loggingIn = false;
                setSpotifyHint(null);
                refreshSpotifyStatus();
            }

            @Override
            public void onError(@NonNull String message) {
                loggingIn = false;
                setSpotifyHint(message);
                refreshSpotifyStatus();
            }
        });
    }

    // ------------------------------------------------------------------------ Acerca de (modal)

    /** "Acerca de" de la TV: pestañas Información | Créditos, página de alto fijo y [Cerrar]. */
    public static void showAbout(@NonNull DesktopSettings settings) {
        Metro.Frame f = Metro.custom(null);
        f.body().setPadding(new Insets(18, 28, 12, 28));

        Button tInfo = new Button(I18n.t("about_tab_info"));
        Button tCredits = new Button(I18n.t("about_tab_credits"));
        HBox tabs = new HBox(8, tInfo, tCredits);
        for (Button b : new Button[]{tInfo, tCredits}) {
            b.getStyleClass().add("tab-btn");
            b.setMaxWidth(Double.MAX_VALUE);
            b.setMinHeight(44);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        StackPane page = new StackPane();
        page.setMinHeight(240);
        page.setPrefHeight(240);
        page.setMaxHeight(240);
        VBox.setMargin(page, new Insets(8, 0, 0, 0));
        f.body().getChildren().addAll(tabs, page);

        Consumer<Integer> show = idx -> {
            tInfo.getStyleClass().remove("selected");
            tCredits.getStyleClass().remove("selected");
            (idx == 0 ? tInfo : tCredits).getStyleClass().add("selected");
            page.getChildren().setAll(idx == 0 ? aboutInfo() : aboutCredits());
        };
        tInfo.setOnAction(e -> show.accept(0));
        tCredits.setOnAction(e -> show.accept(1));
        tInfo.focusedProperty().addListener((o, ov, nv) -> { if (nv) show.accept(0); });
        tCredits.focusedProperty().addListener((o, ov, nv) -> { if (nv) show.accept(1); });
        show.accept(0);

        Button close = f.addEnd(I18n.t("about_close"));
        close.setOnAction(e -> f.dismiss());
        f.show(760);
        f.focus(tInfo);
    }

    @NonNull
    private static Node aboutInfo() {
        VBox col = new VBox();
        col.setAlignment(Pos.CENTER);
        InputStream in = SettingsView.class.getResourceAsStream("/images/logo_transparent.png");
        if (in != null) {
            ImageView logo = new ImageView(new Image(in));
            logo.setPreserveRatio(true);
            logo.setFitWidth(320);
            logo.setFitHeight(80);
            logo.setSmooth(true);
            col.getChildren().add(logo);
        }
        String appVersion = System.getProperty("directozfy.version", "1.1.0");
        Label version = new Label(I18n.t("desktop_about_version", appVersion));
        version.getStyleClass().add("about-version");
        VBox.setMargin(version, new Insets(12, 0, 0, 0));
        Label lic = new Label(I18n.t("about_license"));
        lic.getStyleClass().add("about-license");
        lic.setWrapText(true);
        VBox.setMargin(lic, new Insets(4, 0, 0, 0));
        Label disc = new Label(I18n.t("desktop_about_disclaimer"));
        disc.getStyleClass().add("about-disclaimer");
        disc.setWrapText(true);
        VBox.setMargin(disc, new Insets(14, 0, 0, 0));
        col.getChildren().addAll(version, lic, disc);
        HBox.setHgrow(col, Priority.ALWAYS);

        VBox qr = new VBox(4);
        qr.setAlignment(Pos.CENTER);
        Image qrImg = QrCodes.create(REPO_URL, 280);
        if (qrImg != null) {
            ImageView qv = new ImageView(qrImg);
            qv.setFitWidth(140);
            qv.setFitHeight(140);
            qr.getChildren().add(qv);
        }
        Label cap = new Label(I18n.t("about_qr_repo"));
        cap.getStyleClass().add("qr-caption");
        cap.setMinWidth(Region.USE_PREF_SIZE);
        Label url = new Label(REPO_URL.replaceFirst("^https://", ""));
        url.getStyleClass().add("qr-url");
        url.setMinWidth(Region.USE_PREF_SIZE);
        qr.setMinWidth(Region.USE_PREF_SIZE);
        qr.getChildren().addAll(cap, url);

        HBox row = new HBox(28, col, qr);
        row.setAlignment(Pos.CENTER);
        return row;
    }

    @NonNull
    private static Node aboutCredits() {
        VBox col = new VBox();
        col.setPadding(new Insets(8, 4, 8, 0));
        Label h1 = new Label(I18n.t("about_credits_title"));
        h1.getStyleClass().add("about-heading");
        Label b1 = new Label(I18n.t("desktop_about_credits_body"));
        b1.getStyleClass().add("about-body");
        b1.setWrapText(true);
        VBox.setMargin(b1, new Insets(8, 0, 0, 0));
        Label h2 = new Label(I18n.t("about_photos_title"));
        h2.getStyleClass().add("about-heading");
        VBox.setMargin(h2, new Insets(16, 0, 0, 0));
        StringBuilder sb = new StringBuilder(I18n.t("about_photos_body"));
        List<ArtistImages.Image> shown = ArtistImages.shown();
        if (shown.isEmpty()) {
            sb.append("\n\n").append(I18n.t("about_photos_none"));
        } else {
            sb.append("\n");
            for (ArtistImages.Image img : shown) {
                sb.append("\n• ").append(img.author.isEmpty() ? "?" : img.author)
                        .append(" · ").append(img.license.isEmpty() ? "?" : img.license)
                        .append(" · ").append(img.file);
            }
        }
        Label b2 = new Label(sb.toString());
        b2.getStyleClass().add("about-body");
        b2.setStyle("-fx-font-size: 14px;");
        b2.setWrapText(true);
        VBox.setMargin(b2, new Insets(8, 0, 0, 0));
        col.getChildren().addAll(h1, b1, h2, b2);
        ScrollPane sp = new ScrollPane(col);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.getStyleClass().add("modal-scroll");
        return sp;
    }

    // ------------------------------------------------------------------------ Constructores de filas

    private void add(@NonNull Node n) {
        content.getChildren().add(n);
    }

    @NonNull
    private static HBox rowShell(boolean clickable) {
        HBox row = new HBox();
        row.getStyleClass().add("setting-row");
        if (clickable) row.getStyleClass().add("clickable");
        return row;
    }

    @NonNull
    private static VBox titleDesc(@NonNull String titleKey, @Nullable String descKey) {
        Label t = new Label(I18n.t(titleKey));
        t.getStyleClass().add("setting-title");
        t.setWrapText(true);
        VBox col = new VBox(3, t);
        if (descKey != null) {
            Label d = new Label(I18n.t(descKey));
            d.getStyleClass().add("setting-desc");
            d.setWrapText(true);
            col.getChildren().add(d);
        }
        col.setMinWidth(0);
        HBox.setHgrow(col, Priority.ALWAYS);
        return col;
    }

    @NonNull
    private static Node toggleRow(@NonNull String titleKey, @NonNull String descKey, boolean on,
                                  @NonNull Consumer<Boolean> cb) {
        HBox row = rowShell(true);
        Metro.Switch sw = new Metro.Switch(on);
        row.getChildren().addAll(titleDesc(titleKey, descKey), sw);
        row.setOnMouseClicked(e -> {
            sw.setOn(!sw.isOn());
            cb.accept(sw.isOn());
        });
        return row;
    }

    @NonNull
    private static Node valueRow(@NonNull String titleKey, @NonNull String descKey,
                                 @NonNull String value, @NonNull Runnable onClick) {
        HBox row = rowShell(true);
        Label v = new Label(value);
        v.getStyleClass().add("setting-value");
        v.setMinWidth(0);
        v.setMaxWidth(300);
        v.setTextOverrun(javafx.scene.control.OverrunStyle.LEADING_ELLIPSIS);
        row.getChildren().addAll(titleDesc(titleKey, descKey), v);
        row.setOnMouseClicked(e -> onClick.run());
        return row;
    }

    @NonNull
    private static Node clickRow(@NonNull String titleKey, @Nullable String descKey,
                                 @Nullable String iconPath, @NonNull Runnable onClick) {
        HBox row = rowShell(true);
        row.getChildren().add(titleDesc(titleKey, descKey));
        if (iconPath != null) row.getChildren().add(Icons.of(iconPath, 20, Icons.COLOR_ACCENT));
        row.setOnMouseClicked(e -> onClick.run());
        return row;
    }

    @NonNull
    private static Node section(@NonNull String key) {
        Label t = new Label(I18n.t(key));
        t.getStyleClass().add("settings-section");
        return t;
    }
}
