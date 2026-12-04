package com.directozfy.desktop;

import androidx.annotation.NonNull;

import com.directozfy.core.data.DownloadQueue;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Modal del Gestor de descargas con ancho fijo ({@value #FIXED_WIDTH} px, como en la TV):
 * muestra las descargas en curso con su estado y botones para pausar/reanudar y cancelar.
 */
public final class DownloadManagerView {

    public static final double FIXED_WIDTH = 560.0;

    private final DesktopDownloader downloader;
    private final Metro.Frame frame;
    private final VBox listBox = new VBox(6);
    private final Label emptyLabel;
    private final Timeline refreshTimer;

    private DownloadManagerView(@NonNull DesktopSettings settings,
                                @NonNull DesktopDownloader downloader,
                                @NonNull Consumer<Path> onOpenFolder) {
        this.downloader = downloader;

        String fmt = settings.getDownloadFormat().toUpperCase(Locale.ROOT);
        Label subtitle = new Label(settings.getDownloadFolder() + "  ·  " + fmt);
        subtitle.getStyleClass().add("content-subtitle");
        subtitle.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
        subtitle.setMaxWidth(Double.MAX_VALUE);
        VBox.setMargin(subtitle, new Insets(0, 0, 10, 0));

        emptyLabel = new Label(I18n.t("download_manager_empty"));
        emptyLabel.getStyleClass().add("secondary");
        emptyLabel.setPadding(new Insets(16, 0, 16, 0));

        VBox container = new VBox(6, emptyLabel, listBox);

        ScrollPane scroll = new ScrollPane(container);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("modal-scroll");
        scroll.prefViewportHeightProperty().bind(container.heightProperty());
        scroll.setMaxHeight(360);

        frame = Metro.custom(I18n.t("download_manager_title"));
        frame.body().getChildren().addAll(subtitle, scroll);

        Button openBtn = frame.addStart(I18n.t("desktop_open_folder"));
        openBtn.setGraphic(Icons.of(Icons.FOLDER, 16));
        openBtn.setOnAction(e -> onOpenFolder.accept(settings.getDownloadFolder()));

        Button closeBtn = frame.addEnd(I18n.t("close"));
        closeBtn.setOnAction(e -> frame.dismiss());

        refreshTimer = new Timeline(new KeyFrame(Duration.millis(500), e -> refresh()));
        refreshTimer.setCycleCount(Timeline.INDEFINITE);
        frame.onDismiss(this::dispose);

        refresh();
        frame.show(FIXED_WIDTH);
        frame.focus(closeBtn);
        refreshTimer.play();
    }

    @NonNull
    public static DownloadManagerView open(@NonNull DesktopSettings settings,
                                           @NonNull DesktopDownloader downloader,
                                           @NonNull Consumer<Path> onOpenFolder) {
        return new DownloadManagerView(settings, downloader, onOpenFolder);
    }

    public boolean isShowing() {
        return frame.isShowing();
    }

    public void close() {
        frame.dismiss();
    }

    public void dispose() {
        refreshTimer.stop();
    }

    public void refresh() {
        List<DownloadQueue.Active> active = DownloadQueue.getActive();
        boolean isEmpty = active.isEmpty();
        emptyLabel.setVisible(isEmpty);
        emptyLabel.setManaged(isEmpty);

        listBox.getChildren().clear();
        for (DownloadQueue.Active a : active) {
            listBox.getChildren().add(buildRow(a));
        }
    }

    @NonNull
    private Node buildRow(@NonNull DownloadQueue.Active a) {
        Label title = new Label(a.title);
        title.getStyleClass().add("track-title");
        title.setTextOverrun(OverrunStyle.ELLIPSIS);
        title.setMaxWidth(Double.MAX_VALUE);

        Label state = new Label(formatState(a));
        state.getStyleClass().add("track-meta");

        VBox info = new VBox(2, title, state);
        info.setMinWidth(0);
        HBox.setHgrow(info, Priority.ALWAYS);

        Button pauseBtn = new Button();
        pauseBtn.setGraphic(Icons.of(a.paused ? Icons.PLAY : Icons.PAUSE, 16));
        pauseBtn.getStyleClass().add("icon-btn");
        pauseBtn.setTooltip(new Tooltip(I18n.t(a.paused ? "download_resume" : "download_pause")));
        pauseBtn.setMinWidth(38);
        pauseBtn.setOnAction(e -> {
            DownloadQueue.togglePause(a.key);
            refresh();
        });

        Button cancelBtn = new Button();
        cancelBtn.setGraphic(Icons.of(Icons.CLOSE, 16));
        cancelBtn.getStyleClass().add("icon-btn");
        cancelBtn.setTooltip(new Tooltip(I18n.t("download_cancel")));
        cancelBtn.setMinWidth(38);
        cancelBtn.setOnAction(e -> {
            DownloadQueue.cancel(a.key);
            refresh();
        });

        HBox row = new HBox(8, info, pauseBtn, cancelBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("manager-row");
        return row;
    }

    @NonNull
    private String formatState(@NonNull DownloadQueue.Active a) {
        if (a.cancelled) return I18n.t("download_cancelling");
        if (a.paused) return I18n.t("download_paused");
        if (downloader.isConverting(a.key)) return I18n.t("desktop_download_converting");
        if (a.percent == -2) return I18n.t("download_waiting");
        if (a.percent < 0) return I18n.t("download_preparing");
        return a.percent + " %";
    }
}
