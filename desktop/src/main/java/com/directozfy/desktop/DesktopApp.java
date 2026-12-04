package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.DownloadQueue;
import com.directozfy.core.data.FavoritesStore;
import com.directozfy.core.data.HistoryStore;
import com.directozfy.core.data.PlaylistStore;
import com.directozfy.core.online.ArtistImages;
import com.directozfy.core.online.OnlineTrack;
import com.directozfy.core.spotify.SpotifyStreamServer;
import com.directozfy.core.util.Log;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ventana principal de Directo Zfy para escritorio, homologada visual y funcionalmente
 * con la versión de Android TV (menú lateral con logotipo y pestañas Local | Remoto,
 * barra superior con Gestor y Configuración + línea verde de acento, filas Metro con
 * índice y carátula, reproductor a pantalla completa) adaptada a escritorio con barra
 * inferior de reproducción, ejecución en segundo plano y bandeja del sistema.
 */
public final class DesktopApp extends Application {

    private static final String TAG = "DesktopApp";

    private final StackPane sceneRoot = new StackPane();
    /** Contenido principal (la ventana con menú o el reproductor a pantalla completa). */
    private final StackPane mainHost = new StackPane();
    /** Modales (Metro.Frame) y, encima, avisos (Metro.notice), como en la TV. */
    private final StackPane modalLayer = new StackPane();
    private final StackPane noticeLayer = new StackPane();
    private final BorderPane shellRoot = new BorderPane();
    private final VBox rightColumn = new VBox();
    private final HBox topBar = new HBox(8);
    private final StackPane contentHost = new StackPane();
    private final List<Button> navButtons = new ArrayList<>();

    private Stage stage;
    private DesktopSettings settings;
    private DesktopSession session;
    private LocalLibrary library;
    private FfmpegAudioEngine audioEngine;
    private PlayerController player;
    private DesktopDownloader downloader;
    private OnlineViews onlineViews;
    @Nullable private BackgroundTray backgroundTray;

    private String currentSection = "songs";
    private String lastLibrarySection = "songs";
    private boolean remoteNavActive = false;
    private String localSongsFilter = "";
    @Nullable private String openPlaylistId = null;
    @Nullable private SettingsView activeSettingsView = null;
    private int settingsTab = 0;
    @Nullable private PlayerView activePlayerView = null;
    @Nullable private DownloadManagerView activeDownloadManager = null;

    private Node playerBarNode;
    @Nullable private Button topManagerBtn = null;
    @Nullable private Button topSettingsBtn = null;

    // Tarjeta 1:1 del reproductor al pie del menú lateral (now_playing_box de la TV)
    @Nullable private StackPane nowCard;
    @Nullable private ImageView nowCardArt;
    @Nullable private Label nowCardTitle;
    @Nullable private Label nowCardArtist;
    @Nullable private Button nowCardPlay;
    @Nullable private Region nowCardProgress;
    @Nullable private String nowCardUri;

    // Controles de la barra inferior
    private StackPane barThumbBox;
    private ImageView barThumbImg;
    @Nullable private String barThumbUri = null;
    private Label barTitleLabel;
    private Label barSubtitleLabel;
    private Label barPosLabel;
    private Label barDurLabel;
    private Slider barProgressSlider;
    private Button barShuffleBtn;
    private Button barPrevBtn;
    private Button barPlayBtn;
    private Button barNextBtn;
    private Button barRepeatBtn;
    private Button barVolumeBtn;
    private Slider barVolumeSlider;
    private boolean barSeeking = false;
    private float volumeBeforeMute = 1.0f;
    private boolean shuttingDown = false;

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        boolean isSnapshotMode = System.getProperty("directozfy.snapshot") != null;
        if (!isSnapshotMode) {
            Platform.setImplicitExit(false);
        }

        ArtistImages.setCallbackExecutor(Platform::runLater);

        Path dataDir = DesktopPaths.dataDir();
        Path cacheDir = DesktopPaths.cacheDir();
        this.settings = new DesktopSettings(new JsonKeyValueStore(dataDir.resolve("settings.json")));
        this.settings.applyLanguage();
        this.session = new DesktopSession(dataDir, cacheDir);
        this.library = new LocalLibrary(dataDir);
        this.audioEngine = new FfmpegAudioEngine();
        this.player = new PlayerController(audioEngine, library, settings, session);
        this.player.setOnSleepStopped(() -> showNotice(I18n.t("sleep_stopped")));
        this.downloader = new DesktopDownloader(settings, session, dataDir, cacheDir);
        this.onlineViews = new OnlineViews(session, settings, library, player, downloader,
                this::showAddToPlaylistModal,
                () -> show(currentSection),
                new OnlineViews.DownloadCallbacks() {
                    @Override
                    public void onDownloadTrack(@NonNull OnlineTrack track) {
                        requestDownloadTrack(track);
                    }

                    @Override
                    public void onDownloadPlaylistTracks(@NonNull String playlistName,
                                                         @NonNull List<OnlineTrack> tracks) {
                        requestDownloadPlaylistTracks(playlistName, tracks);
                    }

                    @Override
                    public void onNotice(@NonNull String message) {
                        showNotice(message);
                    }
                });

        downloader.addListener(new DesktopDownloader.Listener() {
            @Override
            public void onStateChanged() {
                updateDownloadBadges();
                if (activeDownloadManager != null && activeDownloadManager.isShowing()) {
                    activeDownloadManager.refresh();
                }
            }

            @Override
            public void onNotice(@NonNull String message) {
                showNotice(message);
            }

            @Override
            public void onDownloadCompleted(@NonNull Path file) {
                triggerLibraryScan();
                if (currentSection.startsWith("remote:") || "online_search".equals(currentSection)) {
                    show(currentSection);
                }
            }
        });

        Font.loadFont(getClass().getResourceAsStream("/fonts/open_sans_light.ttf"), 15);

        // Estructura derecha: barra superior + línea verde de acento 2px + contenido
        topBar.getStyleClass().add("topbar");
        Region accentLine = new Region();
        accentLine.getStyleClass().add("accent-line");
        VBox.setVgrow(contentHost, Priority.ALWAYS);
        contentHost.getStyleClass().add("content-pane");
        rightColumn.getChildren().addAll(topBar, accentLine, contentHost);
        shellRoot.setCenter(rightColumn);
        mainHost.getChildren().add(shellRoot);
        sceneRoot.getChildren().addAll(mainHost, modalLayer, noticeLayer);
        // Los avisos van abajo a la derecha, por encima de la barra inferior si se ve.
        Metro.install(modalLayer, noticeLayer, () -> mainHost.getChildren().contains(shellRoot)
                && playerBarNode != null ? playerBarNode.getLayoutBounds().getHeight() : 0.0);

        bindPlayerBarListener();
        rebuildShell();

        String initialSection = System.getProperty("directozfy.section", "songs");
        if (initialSection.startsWith("settings")) {
            show("songs");
            int tab = 0;
            if (initialSection.startsWith("settings:")) {
                try {
                    tab = Integer.parseInt(initialSection.substring("settings:".length()));
                } catch (NumberFormatException ignored) {
                }
            }
            final int startTab = tab;
            Platform.runLater(() -> openSettings(startTab));
        } else if ("about".equals(initialSection)) {
            show("songs");
            Platform.runLater(() -> SettingsView.showAbout(settings));
        } else if ("download_manager".equals(initialSection)) {
            show("songs");
            Platform.runLater(this::openDownloadManager);
        } else {
            show(initialSection);
        }

        Scene scene = new Scene(sceneRoot, 1140, 720);
        scene.getStylesheets().add(getClass().getResource("/css/style.css").toExternalForm());
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::handleGlobalKey);

        stage.setTitle(I18n.t("app_name"));
        InputStream iconIn = getClass().getResourceAsStream("/icon.png");
        if (iconIn != null) stage.getIcons().add(new Image(iconIn));
        stage.setMinWidth(860);
        stage.setMinHeight(560);
        stage.setScene(scene);

        // Segundo plano al cerrar ventana (si está activado en Configuración › General)
        stage.setOnCloseRequest(e -> {
            if (!isSnapshotMode && settings.isRunInBackground()) {
                e.consume();
                stage.hide();
            } else {
                quitApplication();
            }
        });

        stage.show();

        if (!isSnapshotMode) {
            backgroundTray = new BackgroundTray(new BackgroundTray.Callbacks() {
                @Override
                public void onShowWindow() {
                    showAndFocusWindow();
                }

                @Override
                public void onTogglePlayPause() {
                    player.togglePlayPause();
                }

                @Override
                public void onPrevious() {
                    player.previous();
                }

                @Override
                public void onNext() {
                    player.next();
                }

                @Override
                public void onQuit() {
                    quitApplication();
                }
            });
            backgroundTray.install();
        }

        // Reconexión en segundo plano solo si lo online está activo y hay credenciales guardadas.
        session.startAutoConnect(settings.isOnlineEnabled());
        // Escaneo inicial de la biblioteca local en segundo plano.
        triggerLibraryScan();

        String snapshot = System.getProperty("directozfy.snapshot");
        if (snapshot != null) {
            // Solo desarrollo: espera opcional (ms) para que termine el escaneo antes de la captura.
            long delayMs = Long.getLong("directozfy.snapshotDelay", 0L);
            javafx.animation.PauseTransition wait =
                    new javafx.animation.PauseTransition(javafx.util.Duration.millis(Math.max(1, delayMs)));
            wait.setOnFinished(ev -> {
                try {
                    saveSnapshot(scene, snapshot);
                } finally {
                    quitApplication();
                }
            });
            wait.play();
        }
    }

    private void handleGlobalKey(@NonNull KeyEvent e) {
        if (e.getCode() == KeyCode.Q && (e.isMetaDown() || e.isControlDown())) {
            e.consume();
            quitApplication();
            return;
        }
        if (e.getCode() == KeyCode.ESCAPE && Metro.isModalOpen()) {
            e.consume();
            Metro.dismissTop();
            return;
        }
        if (Metro.isModalOpen()) return;
        if (e.getCode() == KeyCode.ESCAPE && "player".equals(currentSection)) {
            e.consume();
            show(lastLibrarySection);
            return;
        }
        if (e.getCode() == KeyCode.SPACE && !(stage.getScene().getFocusOwner() instanceof TextInputControl)) {
            if (player.getCurrentTrack() != null) {
                e.consume();
                player.togglePlayPause();
            }
        }
    }

    private void showAndFocusWindow() {
        if (stage == null) return;
        boolean wasHidden = !stage.isShowing() || stage.isIconified();
        if (stage.isIconified()) stage.setIconified(false);
        if (!stage.isShowing()) stage.show();
        stage.toFront();
        stage.requestFocus();
        if (wasHidden && Desktop.isDesktopSupported()) {
            try {
                Desktop.getDesktop().requestForeground(true);
            } catch (UnsupportedOperationException | SecurityException ignored) {
            }
        }
    }

    private void quitApplication() {
        if (shuttingDown) return;
        shuttingDown = true;
        if (backgroundTray != null) backgroundTray.dispose();
        Platform.exit();
    }

    @Override
    public void stop() {
        if (backgroundTray != null) backgroundTray.dispose();
        if (activeSettingsView != null) activeSettingsView.close();
        if (activePlayerView != null) activePlayerView.dispose();
        if (activeDownloadManager != null) activeDownloadManager.close();
        if (player != null) player.shutdown();
        if (onlineViews != null) onlineViews.shutdown();
        if (library != null) library.shutdown();
        if (session != null) {
            SpotifyStreamServer.getInstance(session).clearCache();
            session.shutdown();
        }
    }

    private void rebuildShell() {
        if (!settings.isOnlineEnabled()) {
            remoteNavActive = false;
        }
        navButtons.clear();
        shellRoot.setLeft(buildNav());
        playerBarNode = buildBottomArea();
        shellRoot.setBottom(playerBarNode);
        syncPlayerBar();
        updateDownloadBadges();
        stage.setTitle(I18n.t("app_name"));
        if (backgroundTray != null) backgroundTray.refreshLanguage();
    }

    private void triggerLibraryScan() {
        library.rescanAsync(settings.getAllScanFolders(), () -> {
            shellRoot.setLeft(buildNav());
            markNavSelected(currentSection);
            if ("songs".equals(currentSection) || "favorites".equals(currentSection)
                    || "playlists".equals(currentSection)) {
                show(currentSection);
            }
        });
    }

    // ------------------------------------------------------------------------ Navegación lateral (homologada TV)

    private Node buildNav() {
        navButtons.clear();
        VBox nav = new VBox();
        nav.getStyleClass().add("nav");
        nav.setMinWidth(216);
        nav.setPrefWidth(216);
        nav.setMaxWidth(216);

        // Logotipo oficial de directo-zfy (como en activity_main.xml)
        StackPane logoBox = new StackPane();
        logoBox.getStyleClass().add("nav-logo-box");
        InputStream logoIn = getClass().getResourceAsStream("/images/logo_transparent.png");
        if (logoIn != null) {
            ImageView logoImg = new ImageView(new Image(logoIn));
            logoImg.setPreserveRatio(true);
            logoImg.setFitHeight(36);
            logoImg.setSmooth(true);
            logoBox.getChildren().add(logoImg);
        } else {
            Label fallback = new Label(I18n.t("app_name"));
            fallback.getStyleClass().add("topbar-title");
            logoBox.getChildren().add(fallback);
        }
        nav.getChildren().add(logoBox);

        // Pestañas Local | Remoto si lo online está activo (Widget.Directo.TabButton, 40 px)
        if (settings.isOnlineEnabled()) {
            Button localTab = new Button(I18n.t("nav_local"));
            localTab.getStyleClass().add("tab-btn");
            if (!remoteNavActive) localTab.getStyleClass().add("selected");
            localTab.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(localTab, Priority.ALWAYS);
            localTab.setOnAction(e -> {
                if (remoteNavActive) {
                    remoteNavActive = false;
                    shellRoot.setLeft(buildNav());
                    if (currentSection.startsWith("remote:") || "online_search".equals(currentSection)) {
                        show("songs");
                    } else {
                        markNavSelected(currentSection);
                    }
                }
            });

            Button remoteTab = new Button(I18n.t("nav_remote"));
            remoteTab.getStyleClass().add("tab-btn");
            if (remoteNavActive) remoteTab.getStyleClass().add("selected");
            remoteTab.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(remoteTab, Priority.ALWAYS);
            remoteTab.setOnAction(e -> {
                if (!remoteNavActive) {
                    remoteNavActive = true;
                    shellRoot.setLeft(buildNav());
                    if (!currentSection.startsWith("remote:") && !"online_search".equals(currentSection)) {
                        show("online_search");
                    } else {
                        markNavSelected(currentSection);
                    }
                }
            });

            HBox sideTabs = new HBox(localTab, remoteTab);
            sideTabs.getStyleClass().add("nav-side-tabs");
            nav.getChildren().add(sideTabs);
        } else {
            Label libLabel = new Label(I18n.t("section_library").toUpperCase(Locale.ROOT));
            libLabel.getStyleClass().add("nav-group");
            nav.getChildren().add(libLabel);
        }

        VBox items = new VBox();
        items.getStyleClass().add("nav-items");
        if (!remoteNavActive) {
            addNavItem(items, navItem("songs", "songs", Icons.MUSIC, library.getTracks().size()));
            addNavItem(items, navItem("favorites", "favorites", Icons.STAR, library.favorites().getEntries().size()));
            addNavItem(items, navItem("playlists", "playlists", Icons.PLAYLIST, library.playlists().getAll().size()));
            addNavItem(items, navItem("history", "history", Icons.HISTORY, library.history().getAll().size()));
        } else {
            addNavItem(items, navItem("online_search", "online_search", Icons.SEARCH, -1));
            addNavItem(items, navItem("favorites", "remote:favorites", Icons.STAR, -1));
            addNavItem(items, navItem("playlists", "remote:playlists", Icons.PLAYLIST, -1));
            addNavItem(items, navItem("history", "remote:history", Icons.HISTORY, -1));
        }

        VBox scrollBody = new VBox();
        scrollBody.getStyleClass().add("nav-scroll-body");
        scrollBody.getChildren().add(items);
        ScrollPane navScroll = new ScrollPane(scrollBody);
        navScroll.setFitToWidth(true);
        navScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        navScroll.getStyleClass().add("content-scroll");
        navScroll.setStyle("-fx-background: -surface;");
        VBox.setVgrow(navScroll, Priority.ALWAYS);
        nav.getChildren().add(navScroll);

        nav.getChildren().add(buildNowCard());
        syncNowCard();
        return nav;
    }

    private static void addNavItem(@NonNull VBox items, @NonNull Button b) {
        if (!items.getChildren().isEmpty()) {
            Region div = new Region();
            div.getStyleClass().add("nav-divider");
            items.getChildren().add(div);
        }
        items.getChildren().add(b);
    }

    /** Sección del menú (Widget.Directo.NavButton): icono en bloque 1:1 y número a la derecha. */
    private Button navItem(@NonNull String textKey, @NonNull String id, @NonNull String iconPath, int count) {
        StackPane iconBox = new StackPane(Icons.of(iconPath, 18, Icons.COLOR_TEXT));
        iconBox.getStyleClass().add("nav-icon-box");
        Label text = new Label(I18n.t(textKey));
        text.getStyleClass().add("nav-item-text");
        text.setTextOverrun(OverrunStyle.ELLIPSIS);
        text.setMinWidth(0);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox content = new HBox(12, iconBox, text, sp);
        content.setAlignment(Pos.CENTER_LEFT);
        if (count >= 0) {
            Label badge = new Label(Integer.toString(count));
            badge.getStyleClass().add("nav-count");
            content.getChildren().add(badge);
        }

        Button b = new Button();
        b.setGraphic(content);
        b.getStyleClass().add("nav-item");
        b.setMaxWidth(Double.MAX_VALUE);
        content.prefWidthProperty().bind(b.widthProperty().subtract(18));
        b.setUserData(id);
        b.setOnAction(e -> {
            openPlaylistId = null;
            onlineViews.resetOpenRemotePlaylist();
            show(id);
        });
        navButtons.add(b);
        return b;
    }

    // ------------------------------------------------------------------------ Tarjeta "reproduciendo"

    /**
     * Tarjeta 1:1 al pie del menú (now_playing_box de la TV): carátula a sangre, degradado abajo
     * con título y artista, ▶/⏸ centrado y barra de progreso de 3 px. Solo se ve si hay pista.
     * Clic en la tarjeta = reproductor a pantalla completa.
     */
    private Node buildNowCard() {
        double size = 216;
        nowCardArt = new ImageView();
        nowCardArt.setFitWidth(size);
        nowCardArt.setFitHeight(size);
        nowCardArt.setPreserveRatio(false);
        nowCardArt.setSmooth(true);
        StackPane artBox = new StackPane(Icons.of(Icons.MUSIC, 64, Icons.COLOR_TEXT2), nowCardArt);
        artBox.setStyle("-fx-background-color: -surface2;");

        Region scrim = new Region();
        scrim.getStyleClass().add("now-card-scrim");
        scrim.setMaxHeight(130);
        scrim.setPrefHeight(130);
        StackPane.setAlignment(scrim, Pos.BOTTOM_CENTER);

        nowCardTitle = new Label();
        nowCardTitle.getStyleClass().add("now-card-title");
        nowCardTitle.setTextOverrun(OverrunStyle.ELLIPSIS);
        nowCardTitle.setMaxWidth(size - 24);
        nowCardArtist = new Label();
        nowCardArtist.getStyleClass().add("now-card-artist");
        nowCardArtist.setTextOverrun(OverrunStyle.ELLIPSIS);
        nowCardArtist.setMaxWidth(size - 24);
        VBox texts = new VBox(1, nowCardTitle, nowCardArtist);
        texts.setPadding(new Insets(0, 12, 0, 12));
        texts.setMaxHeight(Region.USE_PREF_SIZE);
        texts.setMouseTransparent(true);
        StackPane.setAlignment(texts, Pos.BOTTOM_LEFT);
        StackPane.setMargin(texts, new Insets(0, 0, 62, 0));

        nowCardPlay = new Button();
        nowCardPlay.getStyleClass().add("now-card-play");
        nowCardPlay.setOnAction(e -> {
            e.consume();
            player.togglePlayPause();
        });
        StackPane.setAlignment(nowCardPlay, Pos.BOTTOM_CENTER);
        StackPane.setMargin(nowCardPlay, new Insets(0, 0, 12, 0));

        Region track = new Region();
        track.getStyleClass().add("now-card-progress-track");
        track.setPrefHeight(3);
        track.setMaxHeight(3);
        nowCardProgress = new Region();
        nowCardProgress.getStyleClass().add("now-card-progress-fill");
        nowCardProgress.setPrefHeight(3);
        nowCardProgress.setMaxHeight(3);
        nowCardProgress.setMaxWidth(0);
        StackPane progress = new StackPane(track, nowCardProgress);
        StackPane.setAlignment(nowCardProgress, Pos.CENTER_LEFT);
        progress.setMaxHeight(3);
        progress.setMouseTransparent(true);
        StackPane.setAlignment(progress, Pos.BOTTOM_CENTER);

        nowCard = new StackPane(artBox, scrim, texts, nowCardPlay, progress);
        nowCard.getStyleClass().add("now-card");
        nowCard.setMinSize(size, size);
        nowCard.setPrefSize(size, size);
        nowCard.setMaxSize(size, size);
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle(size, size);
        nowCard.setClip(clip);
        nowCard.setOnMouseClicked(e -> show("player"));
        Tooltip.install(nowCard, new Tooltip(I18n.t("open_player")));
        nowCardUri = null;
        return nowCard;
    }

    private void syncNowCard() {
        if (nowCard == null || nowCardPlay == null || nowCardTitle == null || nowCardArtist == null
                || nowCardArt == null) {
            return;
        }
        PlayableTrack cur = player.getCurrentTrack();
        boolean visible = cur != null;
        nowCard.setVisible(visible);
        nowCard.setManaged(visible);
        if (cur == null) {
            nowCardUri = null;
            nowCardArt.setImage(null);
            return;
        }
        nowCardTitle.setText(cur.title);
        nowCardArtist.setText(cur.artist.isEmpty() ? I18n.t("desktop_unknown_artist") : cur.artist);
        boolean playing = player.getStatus() == PlayerController.Status.PLAYING;
        nowCardPlay.setGraphic(Icons.of(playing ? Icons.PAUSE : Icons.PLAY, 22, Icons.COLOR_TEXT));
        if (!cur.uri.equals(nowCardUri)) {
            nowCardUri = cur.uri;
            nowCardArt.setImage(null);
            final String expected = cur.uri;
            final ImageView target = nowCardArt;
            CoverArtLoader.loadTrackArt(cur, img -> {
                if (expected.equals(nowCardUri) && target == nowCardArt) target.setImage(img);
            });
        }
    }

    private void updateNowCardProgress(long positionMs, long durationMs) {
        if (nowCardProgress == null) return;
        double frac = durationMs > 0 ? Math.max(0, Math.min(1, positionMs / (double) durationMs)) : 0;
        nowCardProgress.setMaxWidth(216 * frac);
    }

    private void markNavSelected(@NonNull String id) {
        for (Button b : navButtons) {
            b.getStyleClass().remove("selected");
            if (id.equals(b.getUserData())) b.getStyleClass().add("selected");
        }
        if (topManagerBtn != null) {
            topManagerBtn.getStyleClass().remove("selected");
        }
        if (topSettingsBtn != null) {
            topSettingsBtn.getStyleClass().remove("selected");
            if ("settings".equals(id)) topSettingsBtn.getStyleClass().add("selected");
        }
    }

    // ------------------------------------------------------------------------ Barra superior (homologada TV)

    private void rebuildTopBar(@NonNull Node leftNode, @NonNull List<Node> sectionActions) {
        topBar.getChildren().clear();
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        topBar.getChildren().addAll(leftNode, spacer);

        if (!sectionActions.isEmpty()) {
            topBar.getChildren().addAll(sectionActions);
            Region sep = new Region();
            sep.getStyleClass().add("topbar-sep");
            HBox.setMargin(sep, new Insets(0, 4, 0, 4));
            topBar.getChildren().add(sep);
        }

        topManagerBtn = new Button(formatManagerLabel());
        topManagerBtn.setGraphic(Icons.of(Icons.DOWNLOAD, 17));
        topManagerBtn.getStyleClass().add("topbar-btn");
        topManagerBtn.setOnAction(e -> openDownloadManager());
        boolean showMgr = settings.isDownloadsEnabled() || DownloadQueue.activeCount() > 0;
        topManagerBtn.setVisible(showMgr);
        topManagerBtn.setManaged(showMgr);

        topSettingsBtn = new Button(I18n.t("settings"));
        topSettingsBtn.setGraphic(Icons.of(Icons.SETTINGS, 17));
        topSettingsBtn.getStyleClass().add("topbar-btn");
        topSettingsBtn.setOnAction(e -> openSettings(0));

        topBar.getChildren().addAll(topManagerBtn, topSettingsBtn);
        markNavSelected(currentSection);
    }

    private Label topBarTitle(@NonNull String text) {
        Label l = new Label(text);
        l.getStyleClass().add("topbar-title");
        return l;
    }

    // ------------------------------------------------------------------------ Navegación entre secciones

    private void show(@NonNull String id) {
        // Configuración y Gestor son modales encima de la sección actual (como en la TV), no secciones.
        if ("settings".equals(id)) {
            openSettings(settingsTab);
            return;
        }
        if ("download_manager".equals(id)) {
            openDownloadManager();
            return;
        }
        if (activePlayerView != null && !"player".equals(id)) {
            activePlayerView.dispose();
            activePlayerView = null;
            mainHost.getChildren().setAll(shellRoot);
        }
        if (!"player".equals(id)) {
            lastLibrarySection = id;
        }
        currentSection = id;

        // Sincronizar pestaña Local | Remoto si se navega programáticamente
        if (settings.isOnlineEnabled()) {
            boolean wantRemote = id.startsWith("remote:") || "online_search".equals(id);
            boolean isLocalLib = "songs".equals(id) || "favorites".equals(id)
                    || "playlists".equals(id) || "history".equals(id);
            if (wantRemote && !remoteNavActive) {
                remoteNavActive = true;
                shellRoot.setLeft(buildNav());
            } else if (isLocalLib && remoteNavActive) {
                remoteNavActive = false;
                shellRoot.setLeft(buildNav());
            }
        }

        if ("player".equals(id)) {
            activePlayerView = new PlayerView(player, library, settings,
                    () -> show(lastLibrarySection), this::showNotice);
            mainHost.getChildren().setAll(activePlayerView.getNode());
            return;
        }

        List<Node> actions = new ArrayList<>();
        switch (id) {
            case "songs": {
                Button openFolderBtn = new Button(I18n.t("desktop_open_folder"));
                openFolderBtn.setGraphic(Icons.of(Icons.FOLDER, 17));
                openFolderBtn.getStyleClass().add("topbar-btn");
                openFolderBtn.setOnAction(e -> openFolderInOs(settings.getDownloadFolder()));
                actions.add(openFolderBtn);
                rebuildTopBar(topBarTitle(I18n.t("songs")), actions);
                contentHost.getChildren().setAll(buildSongsView());
                break;
            }
            case "favorites":
                rebuildTopBar(topBarTitle(I18n.t("favorites")), actions);
                contentHost.getChildren().setAll(buildFavoritesView());
                break;
            case "playlists":
                contentHost.getChildren().setAll(buildPlaylistsView());
                break;
            case "history":
                rebuildTopBar(topBarTitle(I18n.t("history")), actions);
                contentHost.getChildren().setAll(buildHistoryView());
                break;
            case "online_search":
                rebuildTopBar(topBarTitle(I18n.t("online_search")), actions);
                contentHost.getChildren().setAll(onlineViews.buildSearchView());
                break;
            case "remote:favorites":
                rebuildTopBar(topBarTitle(I18n.t("favorites")), actions);
                contentHost.getChildren().setAll(onlineViews.buildRemoteFavoritesView());
                break;
            case "remote:playlists":
                rebuildTopBar(topBarTitle(I18n.t("playlists")), actions);
                contentHost.getChildren().setAll(onlineViews.buildRemotePlaylistsView());
                break;
            case "remote:history":
                rebuildTopBar(topBarTitle(I18n.t("history")), actions);
                contentHost.getChildren().setAll(onlineViews.buildRemoteHistoryView());
                break;
            default:
                rebuildTopBar(topBarTitle(I18n.t(id)), actions);
                contentHost.getChildren().setAll(buildPlaceholderView(id));
                break;
        }
        markNavSelected(id);
    }

    // ------------------------------------------------------------------------ Gestor de descargas (modal)

    /** Abre el Gestor de descargas como modal (como en la TV). */
    private void openDownloadManager() {
        if (activeDownloadManager != null && activeDownloadManager.isShowing()) {
            activeDownloadManager.refresh();
            return;
        }
        activeDownloadManager = DownloadManagerView.open(settings, downloader, DesktopApp::openFolderInOs);
    }

    // ------------------------------------------------------------------------ Configuración (modal)

    /** Abre Configuración como modal (0 General, 1 Reproductor, 2 Avanzado). */
    private void openSettings(int tab) {
        settingsTab = Math.max(0, Math.min(2, tab));
        if (activeSettingsView != null && activeSettingsView.isShowing()) {
            activeSettingsView.selectTab(settingsTab);
            return;
        }
        activeSettingsView = SettingsView.open(stage, settings, session, new SettingsView.Callbacks() {
            @Override
            public void onLanguageChanged() {
                // Los textos se leen al construir: se rehace todo y se vuelve a abrir el modal.
                if (activeSettingsView != null) activeSettingsView.close();
                activeSettingsView = null;
                rebuildShell();
                refreshCurrentSection();
                openSettings(0);
            }

            @Override
            public void onOnlineChanged(boolean enabled) {
                rebuildShell();
                if (!enabled && (currentSection.startsWith("remote:") || "online_search".equals(currentSection))) {
                    show("songs");
                } else {
                    refreshCurrentSection();
                }
            }

            @Override
            public void onDownloadsChanged(boolean enabled) {
                updateDownloadBadges();
                refreshCurrentSection();
            }

            @Override
            public void onLibraryFoldersChanged() {
                downloader.invalidateDownloadedCache();
                triggerLibraryScan();
            }
        }, settingsTab);
    }

    /** Rehace la sección visible (no el reproductor a pantalla completa). */
    private void refreshCurrentSection() {
        if (!"player".equals(currentSection)) show(currentSection);
    }

    // ------------------------------------------------------------------------ Biblioteca local

    private Node buildSongsView() {
        List<LocalTrack> allTracks = library.getTracks();
        List<LocalTrack> filtered = filterTracks(allTracks, localSongsFilter);

        // Buscador local con la geometría exacta de la TV (campo + limpiar + actualizar)
        TextField filterField = new TextField(localSongsFilter);
        filterField.setPromptText(I18n.t("desktop_filter_songs_hint"));
        filterField.getStyleClass().add("search-field");
        HBox.setHgrow(filterField, Priority.ALWAYS);

        Button clearBtn = new Button();
        clearBtn.setGraphic(Icons.of(Icons.CLOSE, 17));
        clearBtn.getStyleClass().add("search-icon-btn");
        clearBtn.setTooltip(new Tooltip(I18n.t("search_clear")));
        clearBtn.setVisible(!localSongsFilter.isEmpty());
        clearBtn.setManaged(!localSongsFilter.isEmpty());

        Button scanBtn = new Button();
        scanBtn.setGraphic(Icons.of(Icons.REFRESH, 18));
        scanBtn.getStyleClass().add("search-icon-btn");
        scanBtn.setTooltip(new Tooltip(I18n.t("scan_music")));
        scanBtn.setOnAction(e -> {
            triggerLibraryScan();
            show("songs");
        });

        VBox listBox = new VBox();
        listBox.getStyleClass().add("list-container");
        populateSongsList(listBox, allTracks, filtered);

        filterField.textProperty().addListener((obs, oldV, newV) -> {
            localSongsFilter = newV == null ? "" : newV;
            boolean hasText = !localSongsFilter.isEmpty();
            clearBtn.setVisible(hasText);
            clearBtn.setManaged(hasText);
            populateSongsList(listBox, library.getTracks(), filterTracks(library.getTracks(), localSongsFilter));
        });
        clearBtn.setOnAction(e -> filterField.clear());

        HBox searchBar = new HBox(4, filterField, clearBtn, scanBtn);
        searchBar.getStyleClass().add("search-bar");

        return wrapScroll(searchBar, listBox);
    }

    private void populateSongsList(@NonNull VBox listBox,
                                   @NonNull List<LocalTrack> allTracks,
                                   @NonNull List<LocalTrack> filtered) {
        listBox.getChildren().clear();
        if (library.isScanning() && allTracks.isEmpty()) {
            listBox.getChildren().add(Metro.loading(I18n.t("desktop_scanning")));
            return;
        }
        if (allTracks.isEmpty()) {
            listBox.getChildren().add(Metro.status(I18n.t("desktop_empty_local")));
            return;
        }
        if (filtered.isEmpty()) {
            listBox.getChildren().add(Metro.status(I18n.t("online_search_empty", localSongsFilter)));
            return;
        }

        List<PlayableTrack> queueSnapshot = new ArrayList<>(filtered.size());
        for (LocalTrack t : filtered) queueSnapshot.add(PlayableTrack.fromLocal(t));
        for (int i = 0; i < filtered.size(); i++) {
            listBox.getChildren().add(buildTrackRow(filtered.get(i), queueSnapshot, i));
        }
    }

    @NonNull
    private static List<LocalTrack> filterTracks(@NonNull List<LocalTrack> all, @NonNull String query) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return all;
        List<LocalTrack> out = new ArrayList<>();
        for (LocalTrack t : all) {
            if (t.title.toLowerCase(Locale.ROOT).contains(q)
                    || t.artist.toLowerCase(Locale.ROOT).contains(q)
                    || t.album.toLowerCase(Locale.ROOT).contains(q)) {
                out.add(t);
            }
        }
        return out;
    }

    private Node buildTrackRow(@NonNull LocalTrack track,
                               @NonNull List<PlayableTrack> queueSnapshot,
                               int index) {
        PlayableTrack playable = queueSnapshot.get(index);
        FavoritesStore.Entry favEntry = track.toFavoriteEntry();
        Runnable openMore = () -> showTrackOptionsModal(playable, favEntry, null);

        boolean isFav = library.favorites().isFavorite(track.uri);
        Button favBtn = Rows.button(isFav ? Icons.STAR : Icons.STAR_OUTLINE,
                isFav ? Icons.COLOR_FAVORITE : Icons.COLOR_TEXT2,
                I18n.t("favorite_action"), () -> {
                    library.favorites().toggle(favEntry);
                    shellRoot.setLeft(buildNav());
                    markNavSelected(currentSection);
                    show(currentSection);
                });
        Button moreBtn = Rows.button(Icons.MORE, Icons.COLOR_TEXT, I18n.t("menu_more"), openMore);

        return Rows.row(index, track.title, Rows.subtitle(track.artist, track.album),
                        LocalTrack.formatDuration(track.durationMs), Rows.trackThumb(playable),
                        () -> player.playQueue(queueSnapshot, index), openMore)
                .playing(isCurrentlyPlaying(playable))
                .add(favBtn, moreBtn)
                .root;
    }

    private boolean isCurrentlyPlaying(@NonNull PlayableTrack track) {
        PlayableTrack cur = player.getCurrentTrack();
        return cur != null && cur.uri.equals(track.uri);
    }

    private void showTrackOptionsModal(@NonNull PlayableTrack playable,
                                       @Nullable FavoritesStore.Entry favEntry,
                                       @Nullable Runnable onRemoveFromPlaylist) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.t("menu_play_next"));
        actions.add(() -> {
            player.playNext(playable);
            showNotice(I18n.t("menu_play_next"));
        });
        labels.add(I18n.t("menu_add_queue"));
        actions.add(() -> {
            player.addToQueue(playable);
            showNotice(I18n.t("menu_add_queue"));
        });
        if (favEntry != null) {
            PlaylistStore.Playlist last = library.playlists().getLastUsed();
            if (last != null) {
                labels.add(I18n.t("menu_add_to_last", last.name));
                actions.add(() -> addEntryToPlaylist(last, favEntry));
            }
            labels.add(I18n.t("menu_add_playlist"));
            actions.add(() -> showAddToPlaylistModal(favEntry));
        }
        if (onRemoveFromPlaylist != null) {
            labels.add(I18n.t("menu_remove_playlist"));
            actions.add(onRemoveFromPlaylist);
        }
        if (playable.isOnline() && settings.isDownloadsEnabled()) {
            labels.add(I18n.t("menu_download"));
            actions.add(() -> requestDownloadTrack(toOnlineTrack(playable)));
        }
        Metro.list(playable.title)
                .items(labels)
                .onPick(i -> actions.get(i).run())
                .show();
    }

    private void addEntryToPlaylist(@NonNull PlaylistStore.Playlist p, @NonNull FavoritesStore.Entry entry) {
        boolean added = library.playlists().add(p.id, entry);
        library.playlists().setLastUsed(p.id);
        showNotice(I18n.t(added ? "playlist_added" : "playlist_already", p.name));
    }

    private void showAddToPlaylistModal(@NonNull FavoritesStore.Entry entry) {
        List<PlaylistStore.Playlist> pls = library.playlists().getAll();
        List<String> names = new ArrayList<>(pls.size());
        for (PlaylistStore.Playlist p : pls) {
            names.add(p.name + "  (" + p.entries.size() + ")");
        }
        Metro.list(I18n.t("playlist_choose"))
                .items(names)
                .empty(I18n.t("playlist_none_yet"))
                .startAction(I18n.t("playlist_new"), () -> promptNewPlaylist(created -> {
                    addEntryToPlaylist(created, entry);
                    shellRoot.setLeft(buildNav());
                    markNavSelected(currentSection);
                }))
                .onPick(i -> {
                    addEntryToPlaylist(pls.get(i), entry);
                    shellRoot.setLeft(buildNav());
                    markNavSelected(currentSection);
                })
                .show();
    }

    private Node buildFavoritesView() {
        List<FavoritesStore.Entry> favs = library.favorites().getEntries();
        if (favs.isEmpty()) {
            return Metro.status(I18n.t("no_favorites"));
        }
        List<PlayableTrack> queueSnapshot = new ArrayList<>(favs.size());
        for (FavoritesStore.Entry entry : favs) queueSnapshot.add(PlayableTrack.fromFavorite(entry, library));

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        for (int i = 0; i < favs.size(); i++) {
            FavoritesStore.Entry entry = favs.get(i);
            list.getChildren().add(buildEntryRow(entry, queueSnapshot, i, () -> {
                library.favorites().toggle(entry);
                shellRoot.setLeft(buildNav());
                show("favorites");
            }, Icons.STAR, true, null));
        }
        return wrapScrollOnly(list);
    }

    private Node buildPlaylistsView() {
        if (openPlaylistId != null) {
            PlaylistStore.Playlist pl = library.playlists().get(openPlaylistId);
            if (pl != null) return buildPlaylistDetailView(pl);
            openPlaylistId = null;
        }

        List<Node> actions = new ArrayList<>();
        Button newBtn = new Button(I18n.t("playlist_new"));
        newBtn.setGraphic(Icons.of(Icons.PLUS, 17));
        newBtn.getStyleClass().add("topbar-btn");
        newBtn.setOnAction(e -> promptNewPlaylist(p -> {
            shellRoot.setLeft(buildNav());
            show("playlists");
        }));
        actions.add(newBtn);
        rebuildTopBar(topBarTitle(I18n.t("playlists")), actions);

        List<PlaylistStore.Playlist> pls = library.playlists().getAll();
        if (pls.isEmpty()) {
            return Metro.status(I18n.t("playlists_empty"));
        }
        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        for (int i = 0; i < pls.size(); i++) {
            PlaylistStore.Playlist p = pls.get(i);
            Runnable openMenu = () -> showPlaylistOptionsModal(p);
            Rows.Row row = Rows.row(i, p.name, I18n.t("playlist_songs_count", p.entries.size()), null,
                    Rows.urlThumb(p.firstThumbnail(), Icons.PLAYLIST),
                    () -> {
                        openPlaylistId = p.id;
                        show("playlists");
                    }, openMenu);
            if (settings.isDownloadsEnabled() && hasOnlineEntries(p)) {
                row.add(Rows.button(Icons.DOWNLOAD, Icons.COLOR_TEXT,
                        I18n.t("desktop_playlist_download"), () -> downloadLocalPlaylist(p)));
            }
            row.add(Rows.button(Icons.MORE, Icons.COLOR_TEXT, I18n.t("menu_more"), openMenu));
            list.getChildren().add(row.root);
        }
        return wrapScrollOnly(list);
    }

    private void showPlaylistOptionsModal(@NonNull PlaylistStore.Playlist p) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.t("playlist_rename"));
        actions.add(() -> Metro.input(I18n.t("playlist_rename"), p.name, I18n.t("playlist_name_hint"),
                I18n.t("playlist_rename"), newName -> {
                    library.playlists().rename(p.id, newName);
                    show("playlists");
                }));
        labels.add(I18n.t("playlist_delete"));
        actions.add(() -> Metro.confirm(I18n.t("playlist_delete"),
                I18n.t("playlist_delete_confirm", p.name),
                I18n.t("delete_confirm"), () -> {
                    library.playlists().delete(p.id);
                    if (p.id.equals(openPlaylistId)) openPlaylistId = null;
                    shellRoot.setLeft(buildNav());
                    show("playlists");
                }));
        Metro.list(p.name)
                .items(labels)
                .onPick(i -> actions.get(i).run())
                .show();
    }

    private Node buildPlaylistDetailView(@NonNull PlaylistStore.Playlist pl) {
        Button backBtn = new Button(pl.name);
        backBtn.setGraphic(Icons.of(Icons.BACK, 18));
        backBtn.getStyleClass().add("topbar-btn");
        backBtn.setTooltip(new Tooltip(I18n.t("back_to_playlists")));
        backBtn.setOnAction(e -> {
            openPlaylistId = null;
            show("playlists");
        });

        List<Node> actions = new ArrayList<>();
        if (settings.isDownloadsEnabled() && hasOnlineEntries(pl)) {
            Button dlBtn = new Button(I18n.t("desktop_playlist_download"));
            dlBtn.setGraphic(Icons.of(Icons.DOWNLOAD, 17));
            dlBtn.getStyleClass().add("topbar-btn");
            dlBtn.setOnAction(e -> downloadLocalPlaylist(pl));
            actions.add(dlBtn);
        }
        rebuildTopBar(backBtn, actions);

        if (pl.entries.isEmpty()) {
            return Metro.status(I18n.t("playlist_empty"));
        }
        List<PlayableTrack> queueSnapshot = new ArrayList<>(pl.entries.size());
        for (FavoritesStore.Entry entry : pl.entries) queueSnapshot.add(PlayableTrack.fromFavorite(entry, library));

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        for (int i = 0; i < pl.entries.size(); i++) {
            FavoritesStore.Entry entry = pl.entries.get(i);
            Runnable remove = () -> {
                library.playlists().remove(pl.id, entry.key);
                show("playlists");
            };
            list.getChildren().add(buildEntryRow(entry, queueSnapshot, i, remove, Icons.CLOSE, false, remove));
        }
        return wrapScrollOnly(list);
    }

    private Node buildHistoryView() {
        List<HistoryStore.HistoryEntry> entries = library.history().getAll();
        if (entries.isEmpty()) {
            return Metro.status(I18n.t("no_history"));
        }
        List<PlayableTrack> queueSnapshot = new ArrayList<>(entries.size());
        for (HistoryStore.HistoryEntry h : entries) queueSnapshot.add(PlayableTrack.fromHistory(h, library));

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        for (int i = 0; i < entries.size(); i++) {
            HistoryStore.HistoryEntry h = entries.get(i);
            FavoritesStore.Entry fe = new FavoritesStore.Entry(
                    h.uri, h.title, h.artist, h.album, h.provider, h.artworkUrl, h.durationMs);
            list.getChildren().add(buildEntryRow(fe, queueSnapshot, i, null, null, false, null));
        }
        return wrapScrollOnly(list);
    }

    private Node buildEntryRow(@NonNull FavoritesStore.Entry entry,
                               @NonNull List<PlayableTrack> queueSnapshot,
                               int index,
                               @Nullable Runnable action,
                               @Nullable String actionIconPath,
                               boolean favoriteColor,
                               @Nullable Runnable onRemoveFromPlaylist) {
        PlayableTrack playable = queueSnapshot.get(index);
        Runnable openMore = () -> showTrackOptionsModal(playable, entry, onRemoveFromPlaylist);
        Rows.Row row = Rows.row(index,
                        entry.title.isEmpty() ? entry.key : entry.title,
                        Rows.subtitle(entry.artist, entry.album),
                        LocalTrack.formatDuration(entry.durationMs),
                        Rows.trackThumb(playable),
                        () -> player.playQueue(queueSnapshot, index),
                        openMore)
                .playing(isCurrentlyPlaying(playable));
        if (action != null && actionIconPath != null) {
            row.add(Rows.button(actionIconPath,
                    favoriteColor ? Icons.COLOR_FAVORITE : Icons.COLOR_TEXT2,
                    I18n.t(favoriteColor ? "favorite_action" : "menu_remove_playlist"),
                    action));
        }
        row.add(Rows.button(Icons.MORE, Icons.COLOR_TEXT, I18n.t("menu_more"), openMore));
        return row.root;
    }

    private void promptNewPlaylist(@NonNull java.util.function.Consumer<PlaylistStore.Playlist> onCreated) {
        String defName = I18n.t("playlist_default_name", library.playlists().getAll().size() + 1);
        Metro.input(I18n.t("playlist_new"), defName, I18n.t("playlist_name_hint"),
                I18n.t("playlist_create"), name -> {
                    PlaylistStore.Playlist p = library.playlists().create(name);
                    onCreated.accept(p);
                });
    }

    private Node buildPlaceholderView(@NonNull String id) {
        String bodyKey = id.startsWith("remote:") ? "remote_login_required" : "desktop_empty_local";
        return Metro.status(I18n.t(bodyKey));
    }

    private static Node wrapScroll(@NonNull Node header, @NonNull Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("content-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return new VBox(header, scroll);
    }

    private static Node wrapScrollOnly(@NonNull Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("content-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return scroll;
    }

    // ------------------------------------------------------------------------ Barra del reproductor

    private void bindPlayerBarListener() {
        player.addListener(new PlayerController.Listener() {
            @Override
            public void onTrackChanged(@Nullable PlayableTrack track, int index, int queueSize) {
                syncPlayerBar();
                if (backgroundTray != null) {
                    backgroundTray.updatePlayback(track, player.getStatus() == PlayerController.Status.PLAYING);
                }
                if ("history".equals(currentSection)) {
                    show("history");
                }
            }

            @Override
            public void onStatusChanged(@NonNull PlayerController.Status status, @Nullable String message) {
                syncPlayerBar();
                if (backgroundTray != null) {
                    backgroundTray.updatePlayback(player.getCurrentTrack(), status == PlayerController.Status.PLAYING);
                }
            }

            @Override
            public void onPositionChanged(long positionMs, long durationMs) {
                if (barPosLabel != null) barPosLabel.setText(formatTime(positionMs));
                if (barDurLabel != null) barDurLabel.setText(durationMs > 0 ? formatTime(durationMs) : "--:--");
                if (barProgressSlider != null && !barSeeking) {
                    double max = durationMs > 0 ? durationMs : Math.max(1, positionMs);
                    barProgressSlider.setMax(max);
                    barProgressSlider.setValue(Math.min(positionMs, max));
                }
                updateNowCardProgress(positionMs, durationMs);
            }

            @Override
            public void onModesChanged(boolean shuffle, @NonNull PlayerController.RepeatMode repeat) {
                syncPlayerBar();
            }

            @Override
            public void onQueueChanged(@NonNull List<PlayableTrack> queue, int currentIndex) {
            }
        });
    }

    // ------------------------------------------------------------------------ Descargas y avisos

    private Node buildBottomArea() {
        return buildPlayerBar();
    }

    /** Aviso de la TV (ui/Notice.java): tarjeta abajo a la derecha, encima de todo. */
    private void showNotice(@NonNull String message) {
        Metro.notice(message);
    }

    @NonNull
    private String formatManagerLabel() {
        int n = DownloadQueue.activeCount();
        String base = I18n.t("download_manager");
        return n > 0 ? base + " (" + n + ")" : base;
    }

    private void updateDownloadBadges() {
        if (topManagerBtn != null) {
            topManagerBtn.setText(formatManagerLabel());
            boolean showMgr = settings.isDownloadsEnabled() || DownloadQueue.activeCount() > 0;
            topManagerBtn.setVisible(showMgr);
            topManagerBtn.setManaged(showMgr);
        }
    }

    private void withDownloadFolderChosen(@NonNull Runnable onReady) {
        if (settings.hasChosenDownloadFolder()) {
            onReady.run();
            return;
        }
        Path defaultDir = settings.getDownloadFolder();
        Metro.Frame f = Metro.custom(I18n.t("desktop_first_download_title"));
        Label msg = new Label(I18n.t("desktop_first_download_body", defaultDir.toString()));
        msg.getStyleClass().add("modal-text");
        msg.setWrapText(true);
        msg.setMaxWidth(440);
        f.body().getChildren().add(msg);
        Button useDefault = f.addStart(I18n.t("desktop_use_default_folder"));
        Button pickOther = f.addStart(I18n.t("desktop_choose_folder"));
        Button cancel = f.addEnd(I18n.t("cancel"));
        useDefault.setOnAction(e -> {
            f.dismiss();
            settings.setDownloadFolder(defaultDir);
            downloader.invalidateDownloadedCache();
            onReady.run();
        });
        pickOther.setOnAction(e -> {
            f.dismiss();
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle(I18n.t("desktop_download_folder_title"));
            File cur = defaultDir.toFile();
            if (cur.isDirectory()) chooser.setInitialDirectory(cur);
            File picked = chooser.showDialog(stage);
            if (picked != null && picked.isDirectory()) {
                settings.setDownloadFolder(picked.toPath());
                downloader.invalidateDownloadedCache();
                triggerLibraryScan();
                onReady.run();
            }
        });
        cancel.setOnAction(e -> f.dismiss());
        f.show(520);
        f.focus(cancel);
    }

    private void requestDownloadTrack(@NonNull OnlineTrack track) {
        withDownloadFolderChosen(() -> downloader.enqueue(track));
    }

    private void requestDownloadPlaylistTracks(@NonNull String playlistName,
                                               @NonNull List<OnlineTrack> tracks) {
        withDownloadFolderChosen(() -> {
            List<OnlineTrack> pending = new ArrayList<>();
            boolean anyActive = false;
            for (OnlineTrack t : tracks) {
                if (DownloadQueue.isActive(t.pageUrl)) {
                    anyActive = true;
                    continue;
                }
                if (downloader.isDownloaded(t.title, t.artistOrChannel)) continue;
                pending.add(t);
            }
            if (pending.isEmpty()) {
                showNotice(I18n.t(anyActive ? "download_in_progress" : "download_on_device"));
                return;
            }
            int started = 0;
            for (OnlineTrack t : pending) {
                if (downloader.enqueueQuiet(t)) started++;
            }
            if (started > 0) {
                showNotice(I18n.t("desktop_download_playlist_started", started, playlistName));
            }
        });
    }

    private static boolean hasOnlineEntries(@NonNull PlaylistStore.Playlist p) {
        for (FavoritesStore.Entry e : p.entries) {
            if (e.isOnline()) return true;
        }
        return false;
    }

    private void downloadLocalPlaylist(@NonNull PlaylistStore.Playlist p) {
        List<OnlineTrack> online = new ArrayList<>();
        for (FavoritesStore.Entry e : p.entries) {
            if (!e.isOnline()) continue;
            online.add(new OnlineTrack("spotify", e.provider.isEmpty() ? "Spotify" : e.provider,
                    e.title, e.artist, e.durationMs, e.thumbnail, e.key));
        }
        if (online.isEmpty()) {
            showNotice(I18n.t("download_on_device"));
            return;
        }
        requestDownloadPlaylistTracks(p.name, online);
    }

    @NonNull
    private static OnlineTrack toOnlineTrack(@NonNull PlayableTrack t) {
        return new OnlineTrack("spotify", t.provider.isEmpty() ? "Spotify" : t.provider,
                t.title, t.artist, t.durationMs, t.artworkUrl, t.uri);
    }

    private Node buildPlayerBar() {
        barThumbImg = new ImageView();
        barThumbImg.setFitWidth(46);
        barThumbImg.setFitHeight(46);
        barThumbImg.setPreserveRatio(false);
        barThumbImg.setSmooth(true);
        barThumbBox = new StackPane(Icons.of(Icons.MUSIC, 20, Icons.COLOR_TEXT2));
        barThumbBox.getStyleClass().add("bar-thumb");
        barThumbBox.setOnMouseClicked(e -> openOrTogglePlayer());

        barTitleLabel = new Label(I18n.t("no_song_playing"));
        barTitleLabel.getStyleClass().add("track-title");
        barTitleLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        barSubtitleLabel = new Label("");
        barSubtitleLabel.getStyleClass().add("track-meta");
        barSubtitleLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox nowText = new VBox(2, barTitleLabel, barSubtitleLabel);
        nowText.setAlignment(Pos.CENTER_LEFT);
        nowText.setMinWidth(0);

        HBox nowBox = new HBox(10, barThumbBox, nowText);
        nowBox.setAlignment(Pos.CENTER_LEFT);
        nowBox.setPrefWidth(260);
        nowBox.setMinWidth(200);
        nowBox.setMaxWidth(280);
        nowBox.setStyle("-fx-cursor: hand;");
        nowBox.setOnMouseClicked(e -> openOrTogglePlayer());

        barPosLabel = new Label("0:00");
        barPosLabel.getStyleClass().add("track-meta");
        barDurLabel = new Label("0:00");
        barDurLabel.getStyleClass().add("track-meta");
        barProgressSlider = new Slider(0, 1, 0);
        HBox.setHgrow(barProgressSlider, Priority.ALWAYS);
        barProgressSlider.setOnMousePressed(e -> barSeeking = true);
        barProgressSlider.setOnMouseReleased(e -> {
            barSeeking = false;
            player.seekTo((long) barProgressSlider.getValue());
        });

        HBox progressRow = new HBox(8, barPosLabel, barProgressSlider, barDurLabel);
        progressRow.setAlignment(Pos.CENTER);

        barShuffleBtn = new Button();
        barShuffleBtn.getStyleClass().add("transport-btn");
        barShuffleBtn.setTooltip(new Tooltip(I18n.t("hint_shuffle")));
        barShuffleBtn.setOnAction(e -> player.toggleShuffle());

        barPrevBtn = new Button();
        barPrevBtn.setGraphic(Icons.of(Icons.PREV, 18));
        barPrevBtn.getStyleClass().add("transport-btn");
        barPrevBtn.setTooltip(new Tooltip(I18n.t("prev")));
        barPrevBtn.setOnAction(e -> player.previous());

        barPlayBtn = new Button();
        barPlayBtn.setGraphic(Icons.of(Icons.PLAY, 20, Icons.COLOR_TEXT));
        barPlayBtn.getStyleClass().add("transport-btn");
        barPlayBtn.setTooltip(new Tooltip(I18n.t("play")));
        barPlayBtn.setOnAction(e -> player.togglePlayPause());

        barNextBtn = new Button();
        barNextBtn.setGraphic(Icons.of(Icons.NEXT, 18));
        barNextBtn.getStyleClass().add("transport-btn");
        barNextBtn.setTooltip(new Tooltip(I18n.t("next")));
        barNextBtn.setOnAction(e -> player.next());

        barRepeatBtn = new Button();
        barRepeatBtn.getStyleClass().add("transport-btn");
        barRepeatBtn.setTooltip(new Tooltip(I18n.t("hint_repeat")));
        barRepeatBtn.setOnAction(e -> player.cycleRepeat());

        HBox transportRow = new HBox(8, barShuffleBtn, barPrevBtn, barPlayBtn, barNextBtn, barRepeatBtn);
        transportRow.setAlignment(Pos.CENTER);

        VBox centerCol = new VBox(5, transportRow, progressRow);
        HBox.setHgrow(centerCol, Priority.ALWAYS);

        barVolumeBtn = new Button();
        barVolumeBtn.getStyleClass().add("transport-btn");
        barVolumeBtn.setTooltip(new Tooltip(I18n.t("desktop_mute")));
        barVolumeBtn.setGraphic(Icons.volumeFor(player.getVolume(), 18, Icons.COLOR_TEXT2));
        barVolumeSlider = new Slider(0, 1, player.getVolume());
        barVolumeSlider.setPrefWidth(94);
        barVolumeSlider.valueProperty().addListener((o, oldV, newV) -> {
            float v = newV.floatValue();
            player.setVolume(v);
            barVolumeBtn.setGraphic(Icons.volumeFor(v, 18, Icons.COLOR_TEXT2));
        });
        barVolumeBtn.setOnAction(e -> {
            if (barVolumeSlider.getValue() > 0.01) {
                volumeBeforeMute = (float) barVolumeSlider.getValue();
                barVolumeSlider.setValue(0);
            } else {
                barVolumeSlider.setValue(volumeBeforeMute > 0.05f ? volumeBeforeMute : 0.8f);
            }
        });

        Button openPlayerBtn = new Button();
        openPlayerBtn.setGraphic(Icons.of(Icons.EXPAND, 18));
        openPlayerBtn.getStyleClass().add("transport-btn");
        openPlayerBtn.setTooltip(new Tooltip(I18n.t("open_player")));
        openPlayerBtn.setOnAction(e -> openOrTogglePlayer());

        HBox rightBox = new HBox(8, barVolumeBtn, barVolumeSlider, openPlayerBtn);
        rightBox.setAlignment(Pos.CENTER_RIGHT);

        HBox bar = new HBox(16, nowBox, centerCol, rightBox);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("player-bar");
        return bar;
    }

    private void openOrTogglePlayer() {
        if ("player".equals(currentSection)) {
            show(lastLibrarySection);
        } else {
            show("player");
        }
    }

    private void syncPlayerBar() {
        if (barTitleLabel == null) return;
        PlayableTrack cur = player.getCurrentTrack();
        PlayerController.Status st = player.getStatus();
        String msg = player.getStatusMessage();

        if (cur == null) {
            barThumbUri = null;
            barThumbBox.getChildren().setAll(Icons.of(Icons.MUSIC, 20, Icons.COLOR_TEXT2));
            barTitleLabel.setText(I18n.t("no_song_playing"));
            barSubtitleLabel.setText("");
        } else {
            barTitleLabel.setText(cur.title);
            if (st == PlayerController.Status.ERROR && msg != null) {
                barSubtitleLabel.setText(msg);
            } else if (st == PlayerController.Status.LOADING && msg != null) {
                barSubtitleLabel.setText(msg);
            } else {
                barSubtitleLabel.setText(cur.artist.isEmpty() ? I18n.t("desktop_unknown_artist") : cur.artist);
            }
            if (!cur.uri.equals(barThumbUri)) {
                barThumbUri = cur.uri;
                barThumbBox.getChildren().setAll(Icons.of(Icons.MUSIC, 20, Icons.COLOR_TEXT2));
                final String expected = cur.uri;
                CoverArtLoader.loadTrackArt(cur, img -> {
                    if (!expected.equals(barThumbUri)) return;
                    if (img != null) {
                        barThumbImg.setImage(img);
                        barThumbBox.getChildren().setAll(barThumbImg);
                    }
                });
            }
        }

        if (st == PlayerController.Status.PLAYING) {
            barPlayBtn.setGraphic(Icons.of(Icons.PAUSE, 20, Icons.COLOR_TEXT));
            barPlayBtn.setTooltip(new Tooltip(I18n.t("pause")));
        } else {
            barPlayBtn.setGraphic(Icons.of(Icons.PLAY, 20, Icons.COLOR_TEXT));
            barPlayBtn.setTooltip(new Tooltip(I18n.t("play")));
        }

        syncNowCard();

        barShuffleBtn.getStyleClass().remove("mode-active");
        if (player.isShuffle()) {
            barShuffleBtn.getStyleClass().add("mode-active");
            barShuffleBtn.setGraphic(Icons.of(Icons.SHUFFLE, 17, Icons.COLOR_ACCENT));
        } else {
            barShuffleBtn.setGraphic(Icons.of(Icons.SHUFFLE, 17, Icons.COLOR_TEXT2));
        }

        barRepeatBtn.getStyleClass().remove("mode-active");
        switch (player.getRepeat()) {
            case ALL:
                barRepeatBtn.getStyleClass().add("mode-active");
                barRepeatBtn.setGraphic(Icons.of(Icons.REPEAT, 17, Icons.COLOR_ACCENT));
                barRepeatBtn.setTooltip(new Tooltip(I18n.t("repeat_all")));
                break;
            case ONE:
                barRepeatBtn.getStyleClass().add("mode-active");
                barRepeatBtn.setGraphic(Icons.of(Icons.REPEAT_ONE, 17, Icons.COLOR_ACCENT));
                barRepeatBtn.setTooltip(new Tooltip(I18n.t("repeat_one")));
                break;
            case OFF:
            default:
                barRepeatBtn.setGraphic(Icons.of(Icons.REPEAT_OFF, 17, Icons.COLOR_TEXT2));
                barRepeatBtn.setTooltip(new Tooltip(I18n.t("repeat_off")));
                break;
        }
    }

    @NonNull
    private static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        return String.format("%d:%02d", totalSec / 60L, totalSec % 60L);
    }

    // ------------------------------------------------------------------------ Utilidades SO / snapshot

    private static void openFolderInOs(@NonNull Path folder) {
        try {
            Files.createDirectories(folder);
            if (DesktopPaths.os() == DesktopPaths.Os.MAC) {
                new ProcessBuilder("open", folder.toAbsolutePath().toString()).start();
                return;
            }
            if (DesktopPaths.os() == DesktopPaths.Os.LINUX) {
                new ProcessBuilder("xdg-open", folder.toAbsolutePath().toString()).start();
                return;
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(folder.toFile());
            }
        } catch (IOException e) {
            Log.w(TAG, "No se pudo abrir la carpeta " + folder, e);
        }
    }

    private static void saveSnapshot(Scene scene, String path) {
        javafx.scene.image.WritableImage img = scene.snapshot(null);
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        javafx.scene.image.PixelReader pr = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) out.setRGB(x, y, pr.getArgb(x, y));
        }
        try {
            java.io.File file = new java.io.File(path);
            java.io.File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            javax.imageio.ImageIO.write(out, "png", file);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
