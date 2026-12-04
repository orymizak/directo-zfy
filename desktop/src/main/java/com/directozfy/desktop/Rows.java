package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Paint;

/**
 * Filas de lista con la geometría de {@code item_song.xml} / {@code item_album.xml} de la TV:
 * índice en bloque aparte (56 × 56), cuerpo con la carátula pegada a la izquierda, título (17)
 * y subtítulo (13), duración a la derecha y botones cuadrados de 56 con 4 px de separación.
 * El borde de foco va en primer plano, encima de la carátula (selector_row_border).
 */
public final class Rows {

    public static final double ROW = 56;

    private Rows() {
    }

    /** Partes de una fila, para añadir botones o marcarla como la que suena. */
    public static final class Row {
        public final HBox root;
        public final StackPane thumb;

        Row(HBox root, StackPane thumb) {
            this.root = root;
            this.thumb = thumb;
        }

        public Row playing(boolean playing) {
            root.getStyleClass().remove("playing-row");
            if (playing) root.getStyleClass().add("playing-row");
            return this;
        }

        public Row add(@NonNull Node... buttons) {
            root.getChildren().addAll(buttons);
            return this;
        }
    }

    @NonNull
    public static Row row(int index, @NonNull String title, @Nullable String subtitle,
                          @Nullable String trailing, @NonNull StackPane thumb,
                          @NonNull Runnable onClick, @Nullable Runnable onSecondary) {
        Label idx = new Label(Integer.toString(index + 1));
        idx.getStyleClass().add("row-index");
        idx.setMinWidth(ROW);

        Label t = new Label(title);
        t.getStyleClass().add("track-title");
        t.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox info = new VBox(1, t);
        if (subtitle != null && !subtitle.isEmpty()) {
            Label s = new Label(subtitle);
            s.getStyleClass().add("track-meta");
            s.setTextOverrun(OverrunStyle.ELLIPSIS);
            info.getChildren().add(s);
        }
        info.setMinWidth(0);
        info.setPadding(new Insets(0, 8, 0, 14));
        info.setFillWidth(true);
        HBox.setHgrow(info, Priority.ALWAYS);

        HBox content = new HBox(thumb, info);
        content.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        if (trailing != null && !trailing.isEmpty()) {
            Label d = new Label(trailing);
            d.getStyleClass().add("track-meta");
            d.setMinWidth(Region.USE_PREF_SIZE);
            d.setPadding(new Insets(0, 14, 0, 4));
            content.getChildren().add(d);
        }

        Region border = new Region();
        border.getStyleClass().add("row-border");
        border.setMouseTransparent(true);

        StackPane body = new StackPane(content, border);
        body.getStyleClass().add("row-body");
        body.setMinWidth(0);
        HBox.setHgrow(body, Priority.ALWAYS);
        body.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                if (onSecondary != null) onSecondary.run();
                return;
            }
            if (e.getButton() == MouseButton.PRIMARY) onClick.run();
        });

        HBox root = new HBox(idx, body);
        root.getStyleClass().add("track-row-wrap");
        return new Row(root, thumb);
    }

    /** Botón cuadrado de fila (⭐, ⋮, ⬇, ▶…). */
    @NonNull
    public static Button button(@NonNull String iconPath, @NonNull Paint color,
                                @NonNull String tooltip, @NonNull Runnable action) {
        Button b = new Button();
        b.setGraphic(Icons.of(iconPath, 22, color));
        b.getStyleClass().add("row-action-btn");
        b.setTooltip(new Tooltip(tooltip));
        b.setOnAction(e -> {
            e.consume();
            action.run();
        });
        return b;
    }

    /** Carátula de la pista (o la nota musical sobre {@code surface} mientras carga / si no hay). */
    @NonNull
    public static StackPane trackThumb(@NonNull PlayableTrack track) {
        StackPane box = iconThumb(Icons.MUSIC, Icons.COLOR_TEXT2);
        CoverArtLoader.loadTrackArt(track, img -> {
            if (img == null) return;
            ImageView iv = new ImageView(img);
            iv.setFitWidth(ROW);
            iv.setFitHeight(ROW);
            iv.setPreserveRatio(false);
            iv.setSmooth(true);
            box.getChildren().setAll(iv);
        });
        return box;
    }

    /** Carátula de una URL (portadas de playlists remotas). */
    @NonNull
    public static StackPane urlThumb(@Nullable String url, @NonNull String fallbackIcon) {
        StackPane box = iconThumb(fallbackIcon, Icons.COLOR_TEXT2);
        if (url != null && !url.isEmpty()) {
            CoverArtLoader.loadUrl(url, img -> {
                if (img == null) return;
                ImageView iv = new ImageView(img);
                iv.setFitWidth(ROW);
                iv.setFitHeight(ROW);
                iv.setPreserveRatio(false);
                iv.setSmooth(true);
                box.getChildren().setAll(iv);
            });
        }
        return box;
    }

    @NonNull
    public static StackPane iconThumb(@NonNull String iconPath, @NonNull Paint color) {
        StackPane box = new StackPane(Icons.of(iconPath, 24, color));
        box.getStyleClass().add("row-thumb");
        return box;
    }

    @NonNull
    public static String subtitle(@NonNull String artist, @NonNull String album) {
        String a = artist.isEmpty() ? I18n.t("desktop_unknown_artist") : artist;
        return album.isEmpty() ? a : a + " · " + album;
    }
}
