package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.HistoryStore;
import com.directozfy.core.online.ArtistImages;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Vista de reproductor a pantalla completa homologada con {@code dialog_player.xml} de la TV:
 * fondo con carátula desenfocada y portada dinámica, barra superior con Volver + aleatorio,
 * repetir, favorito, temporizador de apagado y ojo para el panel lateral (Cola | Historial),
 * y fila uniforme de controles (−10 s, anterior, reproducir/pausa, siguiente, +10 s + volumen).
 */
public final class PlayerView {

    private final PlayerController controller;
    private final LocalLibrary library;
    private final DesktopSettings settings;
    private final Runnable onBack;
    private final Consumer<String> onNotice;

    private final StackPane root = new StackPane();
    private final ImageView bgCover = new ImageView();
    private final DynamicCoverPane dynamicCover = new DynamicCoverPane();
    private final StackPane artFrame = new StackPane();
    private final ImageView frontCover = new ImageView();
    private final Label titleLabel = new Label();
    private final Label artistLabel = new Label();
    private final Label statusLabel = new Label();
    private final Label timeLabel = new Label("0:00 / 0:00");
    private final Slider progressSlider = new Slider(0, 1, 0);
    private final Button volumeBtn = new Button();
    private final Slider volumeSlider = new Slider(0, 1, 1);

    private final Button shuffleBtn = new Button();
    private final Button repeatBtn = new Button();
    private final Button favBtn = new Button();
    private final Button sleepBtn = new Button();
    private final Label sleepBadge = new Label();
    private final Button eyeBtn = new Button();

    private final Button rewindBtn = new Button();
    private final Button prevBtn = new Button();
    private final Button playBtn = new Button();
    private final Button nextBtn = new Button();
    private final Button forwardBtn = new Button();

    private final VBox sidePanel = new VBox(8);
    private final Button tabQueueBtn = new Button();
    private final Button tabHistoryBtn = new Button();
    private final VBox sideList = new VBox(4);

    private final PlayerController.Listener playerListener;
    private final Timeline sleepBadgeTimer;
    private boolean userSeeking = false;
    private boolean sideVisible = true;
    private boolean showHistoryTab = false;
    private float volumeBeforeMute = 1.0f;
    @Nullable private String loadedTrackUri = null;
    @Nullable private String loadedArtist = null;

    public PlayerView(@NonNull PlayerController controller,
                      @NonNull LocalLibrary library,
                      @NonNull DesktopSettings settings,
                      @NonNull Runnable onBack,
                      @NonNull Consumer<String> onNotice) {
        this.controller = controller;
        this.library = library;
        this.settings = settings;
        this.onBack = onBack;
        this.onNotice = onNotice;

        buildUi();

        this.playerListener = new PlayerController.Listener() {
            @Override
            public void onTrackChanged(@Nullable PlayableTrack track, int index, int queueSize) {
                refreshTrack(track);
                refreshSideList();
            }

            @Override
            public void onStatusChanged(@NonNull PlayerController.Status status, @Nullable String message) {
                refreshStatus(status, message);
            }

            @Override
            public void onPositionChanged(long positionMs, long durationMs) {
                refreshPosition(positionMs, durationMs);
            }

            @Override
            public void onModesChanged(boolean shuffle, @NonNull PlayerController.RepeatMode repeat) {
                refreshModes(shuffle, repeat);
            }

            @Override
            public void onQueueChanged(@NonNull List<PlayableTrack> queue, int currentIndex) {
                refreshSideList();
            }
        };
        controller.addListener(playerListener);

        this.sleepBadgeTimer = new Timeline(new KeyFrame(Duration.seconds(15), e -> refreshSleepBadge()));
        this.sleepBadgeTimer.setCycleCount(Timeline.INDEFINITE);
        this.sleepBadgeTimer.play();

        refreshTrack(controller.getCurrentTrack());
        refreshStatus(controller.getStatus(), controller.getStatusMessage());
        PlayableTrack cur = controller.getCurrentTrack();
        refreshPosition(controller.getPositionMs(), cur != null ? cur.durationMs : 0L);
        refreshModes(controller.isShuffle(), controller.getRepeat());
        refreshSleepBadge();
        refreshSideList();
    }

    @NonNull
    public Node getNode() {
        return root;
    }

    public void dispose() {
        sleepBadgeTimer.stop();
        controller.removeListener(playerListener);
        dynamicCover.clear();
    }

    private void buildUi() {
        root.getStyleClass().add("player-view");
        root.setMinSize(0, 0);

        // Fondo: carátula desenfocada (sin gestionar para que el blur nunca empuje el HUD)
        bgCover.setPreserveRatio(false);
        bgCover.setManaged(false);
        bgCover.setEffect(new GaussianBlur(36));
        bgCover.setOpacity(0.55);

        StackPane bgWrap = new StackPane(bgCover);
        bgWrap.setMinSize(0, 0);
        bgWrap.setPrefSize(0, 0);
        bgWrap.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        bgCover.fitWidthProperty().bind(bgWrap.widthProperty());
        bgCover.fitHeightProperty().bind(bgWrap.heightProperty());
        Rectangle bgClip = new Rectangle();
        bgClip.widthProperty().bind(bgWrap.widthProperty());
        bgClip.heightProperty().bind(bgWrap.heightProperty());
        bgWrap.setClip(bgClip);

        // Portada dinámica encima de la carátula de fondo
        dynamicCover.setPeekUnderlay(settings.isDynamicCoverPeek());
        dynamicCover.setVisible(false);

        // Velo oscuro (#A6000000 como en dialog_player.xml)
        Region scrim = new Region();
        scrim.getStyleClass().add("player-scrim");

        // Columna izquierda: barra superior + carátula + controles
        BorderPane leftCol = new BorderPane();
        HBox.setHgrow(leftCol, Priority.ALWAYS);

        // Barra superior (Volver a la izquierda; aleatorio, repetir, favorito, temporizador y ojo a la derecha)
        Button backBtn = new Button(I18n.t("player_back"));
        backBtn.setGraphic(Icons.of(Icons.BACK, 18));
        backBtn.getStyleClass().add("player-back-btn");
        backBtn.setOnAction(e -> onBack.run());

        Region topSpacer = new Region();
        HBox.setHgrow(topSpacer, Priority.ALWAYS);

        shuffleBtn.getStyleClass().add("player-icon-btn");
        shuffleBtn.setTooltip(new Tooltip(I18n.t("hint_shuffle")));
        shuffleBtn.setOnAction(e -> controller.toggleShuffle());

        repeatBtn.getStyleClass().add("player-icon-btn");
        repeatBtn.setTooltip(new Tooltip(I18n.t("hint_repeat")));
        repeatBtn.setOnAction(e -> controller.cycleRepeat());

        favBtn.getStyleClass().add("player-icon-btn");
        favBtn.setTooltip(new Tooltip(I18n.t("hint_favorite")));
        favBtn.setOnAction(e -> toggleFavorite());

        sleepBtn.setGraphic(Icons.of(Icons.TIMER, 19));
        sleepBtn.getStyleClass().add("player-icon-btn");
        sleepBtn.setTooltip(new Tooltip(I18n.t("hint_sleep")));
        sleepBtn.setOnAction(e -> {
            int mins = controller.cycleSleepTimer();
            refreshSleepBadge();
            onNotice.accept(mins > 0 ? I18n.t("sleep_on", mins) : I18n.t("sleep_off"));
        });
        sleepBadge.getStyleClass().add("sleep-badge");
        sleepBadge.setMouseTransparent(true);
        StackPane.setAlignment(sleepBadge, Pos.BOTTOM_RIGHT);
        StackPane sleepWrap = new StackPane(sleepBtn, sleepBadge);

        eyeBtn.getStyleClass().add("player-icon-btn");
        updateEyeIcon();
        eyeBtn.setOnAction(e -> {
            sideVisible = !sideVisible;
            sidePanel.setVisible(sideVisible);
            sidePanel.setManaged(sideVisible);
            updateEyeIcon();
        });

        HBox topBar = new HBox(8, backBtn, topSpacer, shuffleBtn, repeatBtn, favBtn, sleepWrap, eyeBtn);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(16, 20, 10, 20));
        leftCol.setTop(topBar);

        // Centro: carátula
        frontCover.setFitWidth(280);
        frontCover.setFitHeight(280);
        frontCover.setPreserveRatio(true);
        frontCover.setSmooth(true);
        artFrame.getChildren().setAll(Icons.of(Icons.MUSIC, 72, Icons.COLOR_TEXT2));
        artFrame.getStyleClass().add("player-art-frame");
        artFrame.setMinSize(280, 280);
        artFrame.setMaxSize(280, 280);

        statusLabel.getStyleClass().add("warning-text");
        statusLabel.setWrapText(true);

        VBox centerBox = new VBox(12, artFrame, statusLabel);
        centerBox.setAlignment(Pos.CENTER);
        leftCol.setCenter(centerBox);

        // Inferior: título/artista + tiempo a la derecha, barra de progreso, fila uniforme de controles + volumen
        titleLabel.getStyleClass().add("player-title");
        titleLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        artistLabel.getStyleClass().add("player-artist");
        artistLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox metaBox = new VBox(2, titleLabel, artistLabel);
        metaBox.setMinWidth(0);
        HBox.setHgrow(metaBox, Priority.ALWAYS);

        timeLabel.getStyleClass().add("player-time");
        HBox infoRow = new HBox(16, metaBox, timeLabel);
        infoRow.setAlignment(Pos.BOTTOM_LEFT);

        progressSlider.setOnMousePressed(e -> userSeeking = true);
        progressSlider.setOnMouseReleased(e -> {
            userSeeking = false;
            controller.seekTo((long) progressSlider.getValue());
        });

        rewindBtn.setGraphic(Icons.of(Icons.REWIND, 22));
        rewindBtn.getStyleClass().add("player-control-btn");
        rewindBtn.setTooltip(new Tooltip(I18n.t("hint_seek_back")));
        rewindBtn.setOnAction(e -> controller.seekRelative(-10_000L));

        prevBtn.setGraphic(Icons.of(Icons.PREV, 22));
        prevBtn.getStyleClass().add("player-control-btn");
        prevBtn.setTooltip(new Tooltip(I18n.t("prev")));
        prevBtn.setOnAction(e -> controller.previous());

        playBtn.setGraphic(Icons.of(Icons.PLAY, 24, Icons.COLOR_TEXT));
        playBtn.getStyleClass().add("player-control-btn");
        playBtn.setTooltip(new Tooltip(I18n.t("play")));
        playBtn.setOnAction(e -> controller.togglePlayPause());

        nextBtn.setGraphic(Icons.of(Icons.NEXT, 22));
        nextBtn.getStyleClass().add("player-control-btn");
        nextBtn.setTooltip(new Tooltip(I18n.t("next")));
        nextBtn.setOnAction(e -> controller.next());

        forwardBtn.setGraphic(Icons.of(Icons.FORWARD, 22));
        forwardBtn.getStyleClass().add("player-control-btn");
        forwardBtn.setTooltip(new Tooltip(I18n.t("hint_seek_forward")));
        forwardBtn.setOnAction(e -> controller.seekRelative(10_000L));

        volumeBtn.getStyleClass().add("transport-btn");
        volumeBtn.setTooltip(new Tooltip(I18n.t("desktop_mute")));
        volumeBtn.setGraphic(Icons.volumeFor(controller.getVolume(), 18, Icons.COLOR_TEXT2));
        volumeSlider.setPrefWidth(100);
        volumeSlider.setValue(controller.getVolume());
        volumeSlider.valueProperty().addListener((o, oldV, newV) -> {
            float v = newV.floatValue();
            controller.setVolume(v);
            volumeBtn.setGraphic(Icons.volumeFor(v, 18, Icons.COLOR_TEXT2));
        });
        volumeBtn.setOnAction(e -> {
            if (volumeSlider.getValue() > 0.01) {
                volumeBeforeMute = (float) volumeSlider.getValue();
                volumeSlider.setValue(0);
            } else {
                volumeSlider.setValue(volumeBeforeMute > 0.05f ? volumeBeforeMute : 0.8f);
            }
        });

        Region leftSp = new Region();
        leftSp.setPrefWidth(136);
        Region midLeftSp = new Region();
        HBox.setHgrow(midLeftSp, Priority.ALWAYS);
        Region midRightSp = new Region();
        HBox.setHgrow(midRightSp, Priority.ALWAYS);

        HBox volBox = new HBox(6, volumeBtn, volumeSlider);
        volBox.setAlignment(Pos.CENTER_RIGHT);
        volBox.setPrefWidth(136);

        HBox controlsRow = new HBox(10,
                leftSp, midLeftSp,
                rewindBtn, prevBtn, playBtn, nextBtn, forwardBtn,
                midRightSp, volBox);
        controlsRow.setAlignment(Pos.CENTER);

        VBox bottomBox = new VBox(10, infoRow, progressSlider, controlsRow);
        bottomBox.setPadding(new Insets(10, 24, 20, 24));
        leftCol.setBottom(bottomBox);

        // Panel lateral derecho: pestañas Cola | Historial (como en dialog_player.xml)
        tabQueueBtn.setText(I18n.t("filter_queue"));
        tabQueueBtn.getStyleClass().addAll("tab-btn", "selected");
        tabQueueBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(tabQueueBtn, Priority.ALWAYS);
        tabQueueBtn.setOnAction(e -> {
            showHistoryTab = false;
            updateSideTabs();
            refreshSideList();
        });

        tabHistoryBtn.setText(I18n.t("filter_history"));
        tabHistoryBtn.getStyleClass().add("tab-btn");
        tabHistoryBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(tabHistoryBtn, Priority.ALWAYS);
        tabHistoryBtn.setOnAction(e -> {
            showHistoryTab = true;
            updateSideTabs();
            refreshSideList();
        });

        HBox sideTabs = new HBox(4, tabQueueBtn, tabHistoryBtn);
        sideTabs.getStyleClass().add("player-list-tabs");
        ScrollPane sideScroll = new ScrollPane(sideList);
        sideScroll.setFitToWidth(true);
        sideScroll.getStyleClass().add("content-scroll");
        VBox.setVgrow(sideScroll, Priority.ALWAYS);

        sidePanel.getChildren().addAll(sideTabs, sideScroll);
        sidePanel.setMinWidth(330);
        sidePanel.setPrefWidth(330);
        sidePanel.setMaxWidth(330);
        sidePanel.getStyleClass().add("player-list-panel");

        HBox layout = new HBox(leftCol, sidePanel);
        layout.setMinSize(0, 0);
        root.getChildren().addAll(bgWrap, dynamicCover, scrim, layout);
    }

    private void updateEyeIcon() {
        eyeBtn.setGraphic(Icons.of(sideVisible ? Icons.EYE_OFF : Icons.EYE, 19));
        eyeBtn.setTooltip(new Tooltip(I18n.t(sideVisible ? "hint_list_hide" : "hint_list_show")));
    }

    private void updateSideTabs() {
        tabQueueBtn.getStyleClass().remove("selected");
        tabHistoryBtn.getStyleClass().remove("selected");
        if (showHistoryTab) tabHistoryBtn.getStyleClass().add("selected");
        else tabQueueBtn.getStyleClass().add("selected");
    }

    private void refreshSleepBadge() {
        int rem = controller.getSleepRemainingMinutes();
        if (rem > 0) {
            sleepBadge.setText(Integer.toString(rem));
            sleepBadge.setVisible(true);
            sleepBtn.setGraphic(Icons.of(Icons.TIMER, 19, Icons.COLOR_ACCENT));
        } else {
            sleepBadge.setVisible(false);
            sleepBtn.setGraphic(Icons.of(Icons.TIMER, 19, Icons.COLOR_TEXT));
        }
    }

    private void refreshTrack(@Nullable PlayableTrack track) {
        if (track == null) {
            loadedTrackUri = null;
            loadedArtist = null;
            titleLabel.setText(I18n.t("no_song_playing"));
            artistLabel.setText("");
            frontCover.setImage(null);
            artFrame.getChildren().setAll(Icons.of(Icons.MUSIC, 72, Icons.COLOR_TEXT2));
            bgCover.setImage(null);
            dynamicCover.clear();
            favBtn.setGraphic(Icons.of(Icons.STAR_OUTLINE, 19, Icons.COLOR_TEXT2));
            return;
        }
        titleLabel.setText(track.title);
        String artistText = track.artist.isEmpty() ? I18n.t("desktop_unknown_artist") : track.artist;
        artistLabel.setText(track.album.isEmpty() ? artistText : artistText + " · " + track.album);
        refreshFavoriteButton(track);

        if (!track.uri.equals(loadedTrackUri)) {
            loadedTrackUri = track.uri;
            frontCover.setImage(null);
            artFrame.getChildren().setAll(Icons.of(Icons.MUSIC, 72, Icons.COLOR_TEXT2));
            bgCover.setImage(null);
            final String expectedUri = track.uri;
            CoverArtLoader.loadTrackArt(track, img -> {
                if (!expectedUri.equals(loadedTrackUri)) return;
                if (img != null) {
                    frontCover.setImage(img);
                    artFrame.getChildren().setAll(frontCover);
                    bgCover.setImage(img);
                }
            });
        }

        dynamicCover.setPeekUnderlay(settings.isDynamicCoverPeek());
        boolean allowDynamic = track.isOnline() || settings.isDynamicCoverOffline();
        String cleanArtist = allowDynamic ? ArtistImages.cleanArtist(track.artist) : "";
        if (cleanArtist.isEmpty()) {
            loadedArtist = null;
            dynamicCover.clear();
        } else if (!cleanArtist.equalsIgnoreCase(loadedArtist)) {
            loadedArtist = cleanArtist;
            final String expectedArtist = cleanArtist;
            ArtistImages.fetch(cleanArtist, (artist, imgs) -> {
                if (!expectedArtist.equalsIgnoreCase(loadedArtist)) return;
                dynamicCover.setImages(imgs);
            });
        }
    }

    private void refreshStatus(@NonNull PlayerController.Status status, @Nullable String message) {
        if (status == PlayerController.Status.PLAYING) {
            playBtn.setGraphic(Icons.of(Icons.PAUSE, 24, Icons.COLOR_TEXT));
            playBtn.setTooltip(new Tooltip(I18n.t("pause")));
            statusLabel.setText("");
            dynamicCover.resume();
        } else if (status == PlayerController.Status.LOADING) {
            playBtn.setGraphic(Icons.of(Icons.PLAY, 24, Icons.COLOR_TEXT));
            statusLabel.setText(message != null ? message : I18n.t("player_loading"));
        } else {
            playBtn.setGraphic(Icons.of(Icons.PLAY, 24, Icons.COLOR_TEXT));
            playBtn.setTooltip(new Tooltip(I18n.t("play")));
            statusLabel.setText(status == PlayerController.Status.ERROR && message != null ? message : "");
            dynamicCover.freeze();
        }
    }

    private void refreshPosition(long posMs, long durMs) {
        String durStr = durMs > 0 ? formatTime(durMs) : "--:--";
        timeLabel.setText(formatTime(posMs) + " / " + durStr);
        if (!userSeeking) {
            double max = durMs > 0 ? durMs : Math.max(1, posMs);
            progressSlider.setMax(max);
            progressSlider.setValue(Math.min(posMs, max));
        }
    }

    private void refreshModes(boolean shuffle, @NonNull PlayerController.RepeatMode repeat) {
        shuffleBtn.getStyleClass().remove("mode-active");
        if (shuffle) {
            shuffleBtn.getStyleClass().add("mode-active");
            shuffleBtn.setGraphic(Icons.of(Icons.SHUFFLE, 19, Icons.COLOR_ACCENT));
        } else {
            shuffleBtn.setGraphic(Icons.of(Icons.SHUFFLE, 19, Icons.COLOR_TEXT));
        }

        repeatBtn.getStyleClass().remove("mode-active");
        switch (repeat) {
            case ALL:
                repeatBtn.getStyleClass().add("mode-active");
                repeatBtn.setGraphic(Icons.of(Icons.REPEAT, 19, Icons.COLOR_ACCENT));
                repeatBtn.setTooltip(new Tooltip(I18n.t("repeat_all")));
                break;
            case ONE:
                repeatBtn.getStyleClass().add("mode-active");
                repeatBtn.setGraphic(Icons.of(Icons.REPEAT_ONE, 19, Icons.COLOR_ACCENT));
                repeatBtn.setTooltip(new Tooltip(I18n.t("repeat_one")));
                break;
            case OFF:
            default:
                repeatBtn.setGraphic(Icons.of(Icons.REPEAT_OFF, 19, Icons.COLOR_TEXT));
                repeatBtn.setTooltip(new Tooltip(I18n.t("repeat_off")));
                break;
        }
    }

    private void refreshSideList() {
        sideList.getChildren().clear();
        if (showHistoryTab) {
            List<HistoryStore.HistoryEntry> hist = library.history().getAll();
            if (hist.isEmpty()) {
                Label empty = new Label(I18n.t("no_history"));
                empty.getStyleClass().add("secondary");
                empty.setPadding(new Insets(12));
                sideList.getChildren().add(empty);
                return;
            }
            List<PlayableTrack> snapshot = new ArrayList<>(hist.size());
            for (HistoryStore.HistoryEntry h : hist) snapshot.add(PlayableTrack.fromHistory(h, library));
            for (int i = 0; i < snapshot.size(); i++) {
                final int idx = i;
                PlayableTrack t = snapshot.get(i);
                sideList.getChildren().add(buildSideRow(i, t, false, () -> controller.playQueue(snapshot, idx)));
            }
            return;
        }

        List<PlayableTrack> queue = controller.getQueue();
        int currentIndex = controller.getCurrentIndex();
        if (queue.isEmpty()) {
            sideList.getChildren().add(Metro.status(I18n.t("queue_empty")));
            return;
        }
        for (int i = 0; i < queue.size(); i++) {
            final int idx = i;
            PlayableTrack t = queue.get(i);
            sideList.getChildren().add(buildSideRow(i, t, i == currentIndex, () -> controller.playIndex(idx)));
        }
    }

    @NonNull
    private Node buildSideRow(int index, @NonNull PlayableTrack t, boolean active, @NonNull Runnable onClick) {
        Label idx = new Label(Integer.toString(index + 1));
        idx.getStyleClass().add("queue-index");
        idx.setMaxHeight(Double.MAX_VALUE);

        String artist = t.artist.isEmpty() ? I18n.t("desktop_unknown_artist") : t.artist;
        Label text = new Label(t.title + " · " + artist);
        text.getStyleClass().add("queue-text");
        text.setTextOverrun(OverrunStyle.ELLIPSIS);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);

        HBox row = new HBox(idx, text);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("queue-item");
        if (active) row.getStyleClass().add("playing-row");
        row.setOnMouseClicked(e -> onClick.run());
        return row;
    }

    private void toggleFavorite() {
        PlayableTrack cur = controller.getCurrentTrack();
        if (cur == null) return;
        library.favorites().toggle(cur.toFavoriteEntry());
        refreshFavoriteButton(cur);
    }

    private void refreshFavoriteButton(@NonNull PlayableTrack track) {
        boolean isFav = library.favorites().isFavorite(track.uri);
        favBtn.setGraphic(Icons.of(isFav ? Icons.STAR : Icons.STAR_OUTLINE, 19,
                isFav ? Icons.COLOR_FAVORITE : Icons.COLOR_TEXT));
    }

    @NonNull
    private static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        return String.format("%d:%02d", totalSec / 60L, totalSec % 60L);
    }
}
