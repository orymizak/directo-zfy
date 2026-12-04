package com.directozfy.desktop;

import androidx.annotation.NonNull;

import com.directozfy.core.online.ArtistImages;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.TranslateTransition;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Portada dinámica de escritorio (equivalente a {@code DynamicCoverView} de la TV):
 * fotos del artista de Wikimedia Commons con movimiento continuo y fundido lento.
 * Soporta la opción "Carátula entre fotos" ({@link #setPeekUnderlay(boolean)}).
 */
public final class DynamicCoverPane extends StackPane {

    private static final long MOTION_MS = 15_000L;
    private static final long HOLD_MS = 5_000L;
    private static final long FADE_MS = 9_000L;
    private static final long SHOW_MS = MOTION_MS + HOLD_MS;

    private final ImageView[] layers = new ImageView[2];
    private final Random random = new Random();
    private final List<ArtistImages.Image> images = new ArrayList<>();

    private int front = 0;
    private int index = -1;
    private int lastMotion = -1;
    private int generation = 0;
    private boolean peekUnderlay = false;
    private boolean frozen = false;

    private PauseTransition advanceTimer;
    private ParallelTransition activeMotion;
    private FadeTransition activeFadeIn;
    private FadeTransition activeFadeOut;

    public DynamicCoverPane() {
        setMinSize(0, 0);
        setPrefSize(0, 0);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);

        for (int i = 0; i < 2; i++) {
            ImageView iv = new ImageView();
            iv.setPreserveRatio(true);
            iv.setSmooth(true);
            iv.setOpacity(0.0);
            iv.setManaged(false);
            layers[i] = iv;
            getChildren().add(iv);
        }
    }

    @Override
    protected void layoutChildren() {
        fitLayers();
    }

    /** Si durante el fundido entre fotos se deja entrever la carátula de debajo. */
    public void setPeekUnderlay(boolean peek) {
        this.peekUnderlay = peek;
    }

    public void setImages(@NonNull List<ArtistImages.Image> list) {
        generation++;
        frozen = false;
        stopAnimations();
        images.clear();
        images.addAll(list);
        Collections.shuffle(images, random);
        index = -1;

        if (images.isEmpty()) {
            for (ImageView iv : layers) {
                iv.setOpacity(0.0);
                iv.setImage(null);
            }
            setVisible(false);
            return;
        }
        setVisible(true);
        showNext();
    }

    public void freeze() {
        if (frozen || images.isEmpty()) return;
        frozen = true;
        if (advanceTimer != null) advanceTimer.stop();
        if (activeMotion != null) activeMotion.pause();
    }

    public void resume() {
        if (!frozen || images.isEmpty()) return;
        frozen = false;
        if (activeMotion != null) activeMotion.play();
        scheduleNext(HOLD_MS);
    }

    public void clear() {
        setImages(Collections.emptyList());
    }

    private void showNext() {
        if (images.isEmpty() || frozen) return;
        final int gen = generation;
        index = (index + 1) % images.size();
        final ArtistImages.Image item = images.get(index);

        CoverArtLoader.loadUrl(item.url, img -> {
            if (gen != generation || frozen) return;
            if (img == null) {
                if (images.size() > 1) {
                    scheduleNext(1000L);
                }
                return;
            }
            ArtistImages.markShown(item);
            presentImage(img);
        });
    }

    private void presentImage(@NonNull Image img) {
        int nextFront = 1 - front;
        ImageView inView = layers[nextFront];
        ImageView outView = layers[front];
        front = nextFront;

        inView.setImage(img);
        fitLayer(inView);
        inView.toFront();
        inView.setOpacity(0.0);

        if (activeFadeIn != null) activeFadeIn.stop();
        if (activeFadeOut != null) activeFadeOut.stop();
        if (activeMotion != null) activeMotion.stop();

        // Movimiento Ken Burns distinto al anterior
        int motion;
        do {
            motion = random.nextInt(4);
        } while (motion == lastMotion);
        lastMotion = motion;

        ScaleTransition scale = new ScaleTransition(Duration.millis(MOTION_MS), inView);
        TranslateTransition move = new TranslateTransition(Duration.millis(MOTION_MS), inView);
        scale.setInterpolator(Interpolator.LINEAR);
        move.setInterpolator(Interpolator.LINEAR);

        double panX = Math.max(24, getWidth() * 0.04);
        switch (motion) {
            case 0: // acercar
                inView.setScaleX(1.06);
                inView.setScaleY(1.06);
                inView.setTranslateX(0);
                inView.setTranslateY(0);
                scale.setToX(1.16);
                scale.setToY(1.16);
                break;
            case 1: // alejar
                inView.setScaleX(1.16);
                inView.setScaleY(1.16);
                inView.setTranslateX(0);
                inView.setTranslateY(0);
                scale.setToX(1.06);
                scale.setToY(1.06);
                break;
            case 2: // desplazar izquierda → derecha
                inView.setScaleX(1.12);
                inView.setScaleY(1.12);
                inView.setTranslateX(-panX);
                inView.setTranslateY(0);
                move.setToX(panX);
                break;
            default: // desplazar derecha → izquierda
                inView.setScaleX(1.12);
                inView.setScaleY(1.12);
                inView.setTranslateX(panX);
                inView.setTranslateY(0);
                move.setToX(-panX);
                break;
        }
        activeMotion = new ParallelTransition(scale, move);
        activeMotion.play();

        activeFadeIn = new FadeTransition(Duration.millis(FADE_MS), inView);
        activeFadeIn.setFromValue(0.0);
        activeFadeIn.setToValue(1.0);
        activeFadeIn.setInterpolator(Interpolator.EASE_BOTH);

        if (outView.getImage() != null && outView.getOpacity() > 0.01) {
            if (peekUnderlay) {
                // Ambas fotos se funden a la vez y dejan entrever la carátula de debajo
                activeFadeOut = new FadeTransition(Duration.millis(FADE_MS), outView);
                activeFadeOut.setToValue(0.0);
                activeFadeOut.play();
            } else {
                // La foto saliente permanece opaca hasta que la nueva termina de entrar
                activeFadeIn.setOnFinished(e -> outView.setOpacity(0.0));
            }
        }
        activeFadeIn.play();

        if (images.size() > 1) {
            scheduleNext(SHOW_MS);
        }
    }

    private void scheduleNext(long delayMs) {
        if (advanceTimer != null) advanceTimer.stop();
        advanceTimer = new PauseTransition(Duration.millis(delayMs));
        advanceTimer.setOnFinished(e -> showNext());
        advanceTimer.play();
    }

    private void stopAnimations() {
        if (advanceTimer != null) {
            advanceTimer.stop();
            advanceTimer = null;
        }
        if (activeMotion != null) {
            activeMotion.stop();
            activeMotion = null;
        }
        if (activeFadeIn != null) {
            activeFadeIn.stop();
            activeFadeIn = null;
        }
        if (activeFadeOut != null) {
            activeFadeOut.stop();
            activeFadeOut = null;
        }
    }

    private void fitLayers() {
        for (ImageView iv : layers) fitLayer(iv);
    }

    private void fitLayer(@NonNull ImageView iv) {
        Image img = iv.getImage();
        double pw = getWidth();
        double ph = getHeight();
        if (img == null || pw <= 0 || ph <= 0 || img.getWidth() <= 0 || img.getHeight() <= 0) return;
        double scale = Math.max(pw / img.getWidth(), ph / img.getHeight());
        double w = img.getWidth() * scale;
        double h = img.getHeight() * scale;
        iv.setFitWidth(w);
        iv.setFitHeight(h);
        iv.relocate((pw - w) / 2.0, (ph - h) / 2.0);
    }
}
