package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import javafx.animation.AnimationTimer;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/**
 * Componentes de interfaz con el diseño de la versión de Android TV, adaptados a JavaFX:
 * <ul>
 *   <li>Modales de {@code ui/Modals.java}: tarjeta oscura con cuerpo y barra inferior (línea de
 *       acento arriba). Lo que confirma va a la izquierda; Cancelar/Cerrar a la derecha y con el
 *       foco, para que un Intro de más no confirme nada. Esc cierra el de arriba.</li>
 *   <li>Avisos de {@code ui/Notice.java}: tarjeta abajo a la derecha con borde de acento.</li>
 *   <li>Indicador de carga de {@code ui/MetroLoaderView.java}: 5 puntos cuadrados.</li>
 *   <li>Interruptor (SwitchCompat de Configuración).</li>
 * </ul>
 * Los modales y avisos viven en capas propias de la escena ({@link #install}), encima de todo.
 */
public final class Metro {

    private Metro() {
    }

    private static StackPane modalLayer;
    private static StackPane noticeLayer;
    private static Supplier<Double> noticeBottomInset = () -> 0.0;
    private static final List<Frame> OPEN = new ArrayList<>();

    @Nullable private static Label activeNotice;
    @Nullable private static PauseTransition noticeTimer;

    /** Capas de modales y avisos (la de avisos va encima: un aviso se ve sobre un modal). */
    public static void install(@NonNull StackPane modals, @NonNull StackPane notices,
                               @NonNull Supplier<Double> bottomInset) {
        modalLayer = modals;
        noticeLayer = notices;
        noticeBottomInset = bottomInset;
        modals.setPickOnBounds(false);
        notices.setPickOnBounds(false);
        notices.setMouseTransparent(true);
        modals.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE && !OPEN.isEmpty()) {
                e.consume();
                OPEN.get(OPEN.size() - 1).dismiss();
            }
        });
    }

    public static boolean isModalOpen() {
        return !OPEN.isEmpty();
    }

    /** Cierra el modal de arriba (Esc desde fuera de la capa). */
    public static boolean dismissTop() {
        if (OPEN.isEmpty()) return false;
        OPEN.get(OPEN.size() - 1).dismiss();
        return true;
    }

    // ------------------------------------------------------------------ Modales

    /** Confirmación: [Confirmar] a la izquierda · [Cancelar] a la derecha, con el foco. */
    @NonNull
    public static Frame confirm(@NonNull String title, @Nullable String message,
                                @NonNull String confirmLabel, @NonNull Runnable onConfirm) {
        Frame f = new Frame(title);
        if (message != null && !message.isEmpty()) f.body().getChildren().add(f.text(message, 340));
        Button ok = f.addStart(confirmLabel);
        Button cancel = f.addEnd(I18n.t("cancel"));
        ok.setOnAction(e -> {
            f.dismiss();
            onConfirm.run();
        });
        cancel.setOnAction(e -> f.dismiss());
        f.show(0);
        f.focus(cancel);
        return f;
    }

    /** Entrada de texto: [Guardar] a la izquierda · [Cancelar] a la derecha. */
    @NonNull
    public static Frame input(@NonNull String title, @Nullable String text, @Nullable String hint,
                              @NonNull String saveLabel, @NonNull Consumer<String> cb) {
        Frame f = new Frame(title);
        TextField field = new TextField(text == null ? "" : text);
        if (hint != null) field.setPromptText(hint);
        field.getStyleClass().add("modal-field");
        f.body().getChildren().add(field);
        Button save = f.addStart(saveLabel);
        Button cancel = f.addEnd(I18n.t("cancel"));
        Runnable commit = () -> {
            String t = field.getText() == null ? "" : field.getText().trim();
            if (t.isEmpty()) return;
            f.dismiss();
            cb.accept(t);
        };
        save.setOnAction(e -> commit.run());
        field.setOnAction(e -> commit.run());
        cancel.setOnAction(e -> f.dismiss());
        f.show(460);
        f.focus(field);
        field.end();
        return f;
    }

    /** Solo un texto y [Cerrar] a la derecha. */
    @NonNull
    public static Frame message(@Nullable String title, @NonNull String message) {
        Frame f = new Frame(title);
        Label msg = f.text(message, 440);
        ScrollPane sp = new ScrollPane(msg);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("modal-scroll");
        sp.prefViewportHeightProperty().bind(msg.heightProperty());
        sp.setMaxHeight(360);
        f.body().getChildren().add(sp);
        Button close = f.addEnd(I18n.t("close"));
        close.setOnAction(e -> f.dismiss());
        f.show(480);
        f.focus(close);
        return f;
    }

    /** Modal con cuerpo libre ({@link Frame#body()}) y la barra inferior estándar. */
    @NonNull
    public static Frame custom(@Nullable String title) {
        return new Frame(title);
    }

    @NonNull
    public static ListBuilder list(@Nullable String title) {
        return new ListBuilder(title);
    }

    /** Lista de opciones (el ⋮ de las filas, elegir idioma, formato…). */
    public static final class ListBuilder {
        private final String title;
        private List<String> items = new ArrayList<>();
        @Nullable private IntConsumer onPick;
        @Nullable private IntPredicate keepOpen;
        @Nullable private String startLabel;
        @Nullable private Runnable startAction;
        @Nullable private String emptyText;
        private int current = -1;
        private double width = 0;

        ListBuilder(@Nullable String title) {
            this.title = title;
        }

        public ListBuilder items(@NonNull List<String> l) { items = l; return this; }
        public ListBuilder onPick(@NonNull IntConsumer p) { onPick = p; return this; }
        /** Opciones que no cierran el modal al elegirlas (lo cierra quien abra el siguiente). */
        public ListBuilder keepOpen(@NonNull IntPredicate k) { keepOpen = k; return this; }
        /** Botón abajo a la izquierda (p. ej. "Borrar", "Nueva playlist"). */
        public ListBuilder startAction(@NonNull String label, @NonNull Runnable r) {
            startLabel = label;
            startAction = r;
            return this;
        }
        public ListBuilder empty(@NonNull String t) { emptyText = t; return this; }
        /** Opción elegida actualmente: va en acento y con el foco. */
        public ListBuilder current(int i) { current = i; return this; }
        public ListBuilder width(double w) { width = w; return this; }

        @NonNull
        public Frame show() {
            Frame f = new Frame(title);
            VBox col = new VBox(4);
            Button focusTarget = null;
            for (int i = 0; i < items.size(); i++) {
                final int index = i;
                Button b = new Button(items.get(i));
                b.getStyleClass().add("modal-option");
                if (i == current) {
                    b.getStyleClass().add("current");
                    b.setGraphic(Icons.of(Icons.CHECK, 16, Icons.COLOR_ACCENT));
                    b.setContentDisplay(javafx.scene.control.ContentDisplay.RIGHT);
                }
                b.setMaxWidth(Double.MAX_VALUE);
                b.setOnAction(e -> {
                    boolean keep = keepOpen != null && keepOpen.test(index);
                    if (!keep) f.dismiss();
                    if (onPick != null) onPick.accept(index);
                });
                col.getChildren().add(b);
                if (focusTarget == null || i == current) focusTarget = b;
            }
            if (items.isEmpty() && emptyText != null) {
                Label e = f.text(emptyText, 360);
                e.getStyleClass().add("secondary");
                e.setAlignment(Pos.CENTER);
                e.setPadding(new Insets(24, 8, 24, 8));
                col.getChildren().add(e);
            }
            ScrollPane sp = new ScrollPane(col);
            sp.setFitToWidth(true);
            sp.getStyleClass().add("modal-scroll");
            sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            sp.prefViewportHeightProperty().bind(col.heightProperty());
            sp.maxHeightProperty().bind(modalLayer.heightProperty().multiply(0.55));
            f.body().getChildren().add(sp);
            if (startLabel != null && startAction != null) {
                Button s = f.addStart(startLabel);
                Runnable r = startAction;
                s.setOnAction(e -> {
                    f.dismiss();
                    r.run();
                });
            }
            // Lista de opciones = modal neutro: "Cerrar", no "Cancelar".
            Button close = f.addEnd(I18n.t("close"));
            close.setOnAction(e -> f.dismiss());
            f.show(width > 0 ? width : 400);
            f.focus(focusTarget != null ? focusTarget : close);
            return f;
        }
    }

    /** Barra inferior estándar de los modales: más oscura, con línea de acento arriba. */
    @NonNull
    public static HBox bar() {
        HBox bar = new HBox(8);
        bar.getStyleClass().add("modal-bar");
        return bar;
    }

    @NonNull
    public static Button barButton(@NonNull String label) {
        Button b = new Button(label);
        b.getStyleClass().add("modal-btn");
        return b;
    }

    /** Armazón: tarjeta con cuerpo + barra inferior (acciones a la izquierda · cerrar a la derecha). */
    public static final class Frame {
        private final StackPane screen = new StackPane();
        private double fixedWidth = 0;
        private double fixedHeight = 0;
        private final VBox card = new VBox() {
            @Override
            protected double computeMaxWidth(double height) {
                double cap = modalLayer != null && modalLayer.getWidth() > 0
                        ? modalLayer.getWidth() * 0.92 : Double.MAX_VALUE;
                double wanted = fixedWidth > 0 ? fixedWidth : Math.min(prefWidth(height), 640);
                return Math.min(wanted, cap);
            }

            @Override
            protected double computeMaxHeight(double width) {
                double cap = modalLayer != null && modalLayer.getHeight() > 0
                        ? modalLayer.getHeight() * 0.92 : Double.MAX_VALUE;
                double wanted = fixedHeight > 0 ? fixedHeight : prefHeight(width);
                return Math.min(wanted, cap);
            }
        };
        private final VBox body = new VBox(8);
        private final HBox barStart = new HBox(8);
        private final HBox barEnd = new HBox(8);
        private final HBox bar;
        @Nullable private Runnable onDismiss;
        @Nullable private Node previousFocus;
        private boolean closed = false;

        Frame(@Nullable String title) {
            screen.getStyleClass().add("modal-dim");
            card.getStyleClass().add("modal-card");
            card.setMaxWidth(Region.USE_COMPUTED_SIZE);
            card.setMaxHeight(Region.USE_COMPUTED_SIZE);
            body.getStyleClass().add("modal-body");
            if (title != null && !title.isEmpty()) {
                Label t = new Label(title);
                t.getStyleClass().add("modal-title");
                t.setWrapText(true);
                body.getChildren().add(t);
            }
            VBox.setVgrow(body, Priority.ALWAYS);
            card.getChildren().add(body);

            bar = Metro.bar();
            barStart.setAlignment(Pos.CENTER_LEFT);
            barEnd.setAlignment(Pos.CENTER_RIGHT);
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            sp.setMinWidth(24);
            bar.getChildren().addAll(barStart, sp, barEnd);
            card.getChildren().add(bar);

            screen.getChildren().add(card);
            StackPane.setAlignment(card, Pos.CENTER);
            // Clic fuera de la tarjeta = cerrar (como Atrás en la TV).
            screen.setOnMouseClicked(e -> {
                if (e.getTarget() == screen) dismiss();
            });
        }

        @NonNull public VBox body() { return body; }
        @NonNull public VBox card() { return card; }
        @NonNull public HBox bar() { return bar; }

        public void onDismiss(@NonNull Runnable r) { onDismiss = r; }

        @NonNull public Button addStart(@NonNull String label) { return add(barStart, label); }
        @NonNull public Button addEnd(@NonNull String label) { return add(barEnd, label); }

        private Button add(HBox target, String label) {
            Button b = barButton(label);
            target.getChildren().add(b);
            return b;
        }

        @NonNull
        Label text(@NonNull String s, double maxWidth) {
            Label l = new Label(s);
            l.getStyleClass().add("modal-text");
            l.setWrapText(true);
            if (maxWidth > 0) l.setMaxWidth(maxWidth);
            return l;
        }

        /** Muestra el modal; {@code width} 0 = ajustado al contenido. Nunca pasa del 92 %. */
        public Frame show(double width) {
            if (modalLayer == null) return this;
            this.fixedWidth = width;
            if (width > 0) {
                card.prefWidthProperty().bind(javafx.beans.binding.Bindings.min(width,
                        modalLayer.widthProperty().multiply(0.92)));
            }
            if (modalLayer.getScene() != null) previousFocus = modalLayer.getScene().getFocusOwner();
            modalLayer.getChildren().add(screen);
            OPEN.add(this);
            screen.setOpacity(0);
            FadeTransition ft = new FadeTransition(Duration.millis(140), screen);
            ft.setToValue(1);
            ft.play();
            return this;
        }

        /** Tamaño fijo (Configuración, Acerca de). */
        public Frame showSized(double width, double height) {
            this.fixedHeight = height;
            show(width);
            card.prefHeightProperty().bind(javafx.beans.binding.Bindings.min(height,
                    modalLayer.heightProperty().multiply(0.92)));
            return this;
        }

        public void focus(@NonNull Node n) {
            Platform.runLater(n::requestFocus);
        }

        public void dismiss() {
            if (closed) return;
            closed = true;
            OPEN.remove(this);
            if (modalLayer != null) modalLayer.getChildren().remove(screen);
            if (previousFocus != null && previousFocus.getScene() != null) {
                Node pf = previousFocus;
                Platform.runLater(pf::requestFocus);
            }
            if (onDismiss != null) onDismiss.run();
        }

        public boolean isShowing() {
            return !closed && OPEN.contains(this);
        }
    }

    // ------------------------------------------------------------------ Avisos

    /** Aviso abajo a la derecha que se oculta solo (2,2 s; 3,5 s si es largo). */
    public static void notice(@NonNull String text) {
        showNotice(text, text.length() > 60 ? 3500 : 2200);
    }

    /** Aviso persistente: hasta {@link #hideNotice()} o el siguiente aviso (máx. 25 s). */
    public static void stickyNotice(@NonNull String text) {
        showNotice(text, 25_000);
    }

    public static void hideNotice() {
        if (noticeTimer != null) noticeTimer.stop();
        fadeOutNotice();
    }

    private static void showNotice(@NonNull String text, long ms) {
        if (noticeLayer == null) return;
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(() -> showNotice(text, ms));
            return;
        }
        if (noticeTimer != null) noticeTimer.stop();
        if (activeNotice != null) noticeLayer.getChildren().remove(activeNotice);
        Label card = new Label(text) {
            @Override
            protected double computeMaxWidth(double height) {
                double cap = 640;
                if (noticeLayer != null && noticeLayer.getWidth() > 56) {
                    cap = Math.min(cap, noticeLayer.getWidth() - 56);
                }
                return Math.min(computePrefWidth(-1), cap);
            }
        };
        card.getStyleClass().add("notice-card");
        card.setWrapText(true);
        card.setMaxWidth(Region.USE_COMPUTED_SIZE);
        card.setMaxHeight(Region.USE_PREF_SIZE);
        StackPane.setAlignment(card, Pos.BOTTOM_RIGHT);
        double bottom = 28 + Math.max(0, noticeBottomInset.get());
        StackPane.setMargin(card, new Insets(0, 28, bottom, 0));
        card.setOpacity(0);
        noticeLayer.getChildren().add(card);
        activeNotice = card;
        FadeTransition in = new FadeTransition(Duration.millis(160), card);
        in.setToValue(1);
        in.play();
        noticeTimer = new PauseTransition(Duration.millis(ms));
        noticeTimer.setOnFinished(e -> fadeOutNotice());
        noticeTimer.play();
    }

    private static void fadeOutNotice() {
        Label card = activeNotice;
        if (card == null) return;
        activeNotice = null;
        FadeTransition out = new FadeTransition(Duration.millis(220), card);
        out.setToValue(0);
        out.setOnFinished(e -> {
            if (noticeLayer != null) noticeLayer.getChildren().remove(card);
        });
        out.play();
    }

    // ------------------------------------------------------------------ Indicador de carga

    /**
     * Animación de carga de la familia directo-*: 5 puntos cuadrados blancos que cruzan de
     * izquierda a derecha con una curva de Bézier (MetroLoaderView de la TV). Se detiene sola
     * al salir de la escena.
     */
    public static final class Loader extends Canvas {
        private static final long DURATION_MS = 4000L;
        private static final long[] DELAYS_MS = {0L, 150L, 300L, 450L, 600L};
        private static final Interpolator CURVE = Interpolator.SPLINE(0.1, 0.85, 0.9, 0.15);
        private final AnimationTimer timer;
        private final long start = System.nanoTime();

        public Loader(double width) {
            super(width, 8);
            timer = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    draw((now - start) / 1_000_000L);
                }
            };
            sceneProperty().addListener((o, ov, nv) -> {
                if (nv != null) timer.start();
                else timer.stop();
            });
        }

        private void draw(long nowMs) {
            GraphicsContext g = getGraphicsContext2D();
            double w = getWidth();
            double h = getHeight();
            g.clearRect(0, 0, w, h);
            double block = 5.5;
            double top = (h - block) / 2;
            for (long delay : DELAYS_MS) {
                long t = nowMs - delay;
                if (t < 0) continue;
                double phase = (t % DURATION_MS) / (double) DURATION_MS;
                double x = (-0.5 + 2.0 * CURVE.interpolate(0.0, 1.0, phase)) * w;
                double op = phase <= 0.5 ? phase * 2 : (1 - phase) * 2;
                double a = op >= 0.5 ? 1 : op * 2;
                if (x < 0) a *= Math.max(0, 1 + x / (w * 0.25));
                else if (x > w - block) a *= Math.max(0, 1 - (x - (w - block)) / (w * 0.25));
                if (a <= 0) continue;
                g.setFill(Color.color(1, 1, 1, Math.min(1, a)));
                g.fillRect(x, top, block, block);
            }
        }
    }

    /** Estado de carga: texto + los 5 puntos, centrado (status_text de la TV). */
    @NonNull
    public static Node loading(@NonNull String text) {
        Label l = new Label(text);
        l.getStyleClass().add("placeholder");
        VBox box = new VBox(l, new Loader(260));
        box.getStyleClass().add("status-box");
        return box;
    }

    /** Estado vacío o de error, centrado (status_text de la TV). */
    @NonNull
    public static Node status(@NonNull String text) {
        Label l = new Label(text);
        l.getStyleClass().add("placeholder");
        l.setMaxWidth(560);
        VBox box = new VBox(l);
        box.getStyleClass().add("status-box");
        return box;
    }

    // ------------------------------------------------------------------ Interruptor

    /** Interruptor Metro (sin redondeos): no recibe el foco; lo cambia la fila entera. */
    public static final class Switch extends StackPane {
        private final Region knob = new Region();
        private boolean on;

        public Switch(boolean on) {
            getStyleClass().add("metro-switch");
            knob.getStyleClass().add("metro-switch-knob");
            getChildren().add(knob);
            setMouseTransparent(true);
            setOn(on);
        }

        public boolean isOn() {
            return on;
        }

        public void setOn(boolean value) {
            on = value;
            getStyleClass().remove("on");
            if (on) getStyleClass().add("on");
            StackPane.setAlignment(knob, on ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            StackPane.setMargin(knob, new Insets(0, 3, 0, 3));
        }
    }
}
