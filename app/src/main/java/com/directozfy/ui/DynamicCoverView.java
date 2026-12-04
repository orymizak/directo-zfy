package com.directozfy.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.AttributeSet;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.online.ArtistImages;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * "Portada dinámica": fotos del artista a pantalla completa que se suceden con un fundido lento
 * y un movimiento continuo (al estilo de Xbox Music en Windows Phone): desplazamiento lateral,
 * acercamiento o alejamiento, alternados.
 *
 * Sin texto encima (decisión del autor, 01-12-2026): el crédito de cada foto se muestra en
 * Configuración › Acerca de › Créditos ({@link ArtistImages#shown()}).
 */
public class DynamicCoverView extends FrameLayout {

    /**
     * Tiempos (01-12-2026, el doble que antes): cada foto se mueve durante {@link #MOTION_MS}
     * desde que empieza a entrar; al terminar el movimiento se queda fija {@link #HOLD_MS} y
     * entonces empieza el fundido a la siguiente ({@link #FADE_MS}, antes 4,5 s). Una foto nueva
     * cada 20 s (antes 10 s).
     */
    private static final long MOTION_MS = 15000L;
    private static final long HOLD_MS = 5000L;
    private static final long FADE_MS = 9000L;
    /** Tiempo entre el inicio de una foto y el del fundido a la siguiente. */
    private static final long SHOW_MS = MOTION_MS + HOLD_MS;
    private static final int SIZE_PX = 1280;

    private final ImageView[] layers = new ImageView[2];
    private final Random random = new Random();
    private final List<ArtistImages.Image> images = new ArrayList<>();
    private int front = 0;
    private int index = -1;
    /** Movimiento de la última foto (para no repetir el mismo dos veces seguidas). */
    private int lastMotion = -1;
    private boolean running = false;
    /** Detenida en una foto (la música terminó): no avanza ni se mueve hasta {@link #resume()}. */
    private boolean frozen = false;
    /** Cambia con cada lista nueva: descarta descargas que llegan tarde. */
    private int generation = 0;
    @Nullable private Runnable onFirstImage;
    /** {@code true}: ambas fotos se funden a la vez y se entrevé la carátula de debajo. */
    private boolean peekUnderlay = false;

    private final Runnable advance = this::showNext;

    public DynamicCoverView(@NonNull Context context) {
        this(context, null);
    }

    public DynamicCoverView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(true);
        for (int i = 0; i < 2; i++) {
            ImageView iv = new ImageView(context);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setAlpha(0f);
            addView(iv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            layers[i] = iv;
        }
    }

    /** Se llama una vez, al mostrarse la primera foto (p. ej. para aclarar el oscurecido). */
    public void setOnFirstImage(@Nullable Runnable r) {
        onFirstImage = r;
    }

    /**
     * Si durante el fundido entre fotos se deja ver lo de debajo (la carátula). Con
     * {@code false} (por defecto) la foto que sale sigue opaca hasta que la nueva termina de entrar.
     */
    public void setPeekUnderlay(boolean peek) {
        peekUnderlay = peek;
    }

    /** Nuevas fotos (otro artista). Lista vacía = se apaga y deja ver lo de debajo. */
    public void setImages(@NonNull List<ArtistImages.Image> list) {
        generation++;
        frozen = false;
        removeCallbacks(advance);
        images.clear();
        images.addAll(list);
        // Orden distinto cada vez (antes siempre el mismo orden de Wikimedia).
        java.util.Collections.shuffle(images, random);
        index = -1;
        if (images.isEmpty()) {
            for (ImageView iv : layers) iv.animate().alpha(0f).setDuration(FADE_MS).start();
            running = false;
            setVisibility(GONE);
            return;
        }
        running = true;
        showNext();
    }

    public boolean hasImages() {
        return !images.isEmpty();
    }

    /**
     * Se detiene en la foto actual (la música terminó): sin fundidos ni movimiento. Si estaba a
     * mitad de un fundido, termina de mostrarse la foto que entraba.
     */
    public void freeze() {
        if (frozen || images.isEmpty()) return;
        frozen = true;
        running = false;
        generation++;
        removeCallbacks(advance);
        for (ImageView iv : layers) iv.animate().cancel();
        ImageView shown = layers[front];
        ImageView other = layers[1 - front];
        if (shown.getDrawable() != null) {
            shown.animate().alpha(1f).setDuration(600).start();
            other.animate().alpha(0f).setDuration(600).start();
        }
    }

    public boolean isFrozen() {
        return frozen;
    }

    /** Vuelve a avanzar (la música siguió): la siguiente foto entra en un momento. */
    public void resume() {
        if (!frozen) return;
        frozen = false;
        if (images.isEmpty()) return;
        running = true;
        postDelayed(advance, 1500L);
    }

    /** Detiene la animación (al cerrar el reproductor). */
    public void stop() {
        running = false;
        frozen = false;
        generation++;
        removeCallbacks(advance);
        for (ImageView iv : layers) {
            iv.animate().cancel();
            iv.setImageDrawable(null);
        }
    }

    private void showNext() {
        if (!running || images.isEmpty()) return;
        index++;
        if (index >= images.size()) {
            // Vuelta completa: se baraja otra vez, sin repetir la última foto al empezar.
            ArtistImages.Image last = images.get(images.size() - 1);
            java.util.Collections.shuffle(images, random);
            if (images.size() > 1 && images.get(0) == last) {
                java.util.Collections.swap(images, 0, 1 + random.nextInt(images.size() - 1));
            }
            index = 0;
        }
        final ArtistImages.Image img = images.get(index);
        final int gen = generation;
        ThumbnailLoader.getInstance().fetch(getContext(), img.url, SIZE_PX, bitmap -> {
            if (gen != generation || !running) return;
            if (bitmap == null) {
                // Esta no cargó: probar la siguiente en un momento (si hay otra).
                if (images.size() > 1) postDelayed(advance, 400L);
                return;
            }
            crossfadeTo(bitmap);
            ArtistImages.markShown(img);
            if (images.size() > 1) postDelayed(advance, SHOW_MS);
        });
    }

    private static final int MOTIONS = 8;
    private final List<Integer> motionBag = new ArrayList<>();

    /** Siguiente movimiento de la bolsa barajada (sin repetir el anterior). */
    private int nextMotion() {
        if (motionBag.isEmpty()) {
            for (int m = 0; m < MOTIONS; m++) motionBag.add(m);
            java.util.Collections.shuffle(motionBag, random);
            if (motionBag.get(0) == lastMotion) java.util.Collections.swap(motionBag, 0, MOTIONS - 1);
        }
        int m = motionBag.remove(0);
        lastMotion = m;
        return m;
    }

    private void crossfadeTo(@NonNull Bitmap bitmap) {
        boolean first = getVisibility() != VISIBLE || layers[front].getDrawable() == null;
        setVisibility(VISIBLE);
        ImageView out = layers[front];
        ImageView in = layers[1 - front];
        front = 1 - front;
        in.animate().cancel();
        in.setImageBitmap(bitmap);

        // Movimientos (8): paneo a la derecha / izquierda / arriba / abajo, dos diagonales,
        // acercamiento y alejamiento. Salen de una "bolsa" barajada: todos aparecen antes de
        // repetirse y nunca el mismo dos veces seguidas. Amplitud y punto de partida también
        // varían un poco en cada foto.
        int motion = nextMotion();
        float w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        float s0, s1, x0, x1, y0, y1;
        float jitter = (random.nextFloat() - 0.5f) * h * 0.03f;
        if (motion <= 5) {
            float scale = 1.14f + random.nextFloat() * 0.08f;
            float spanX = w * (scale - 1f) / 2f * (0.75f + random.nextFloat() * 0.2f);
            float spanY = h * (scale - 1f) / 2f * (0.75f + random.nextFloat() * 0.2f);
            s0 = scale;
            s1 = scale + (random.nextFloat() - 0.5f) * 0.04f;
            float dx, dy;
            switch (motion) {
                case 0: dx = 1; dy = 0; break;   // derecha
                case 1: dx = -1; dy = 0; break;  // izquierda
                case 2: dx = 0; dy = -1; break;  // arriba
                case 3: dx = 0; dy = 1; break;   // abajo
                case 4: dx = 1; dy = random.nextBoolean() ? 1 : -1; break;
                default: dx = -1; dy = random.nextBoolean() ? 1 : -1; break;
            }
            x0 = dx == 0 ? jitter : -dx * spanX;
            x1 = dx == 0 ? -jitter : dx * spanX;
            y0 = dy == 0 ? jitter : -dy * spanY;
            y1 = dy == 0 ? -jitter : dy * spanY;
        } else {
            float lo = 1.02f + random.nextFloat() * 0.04f;
            float hi = 1.18f + random.nextFloat() * 0.08f;
            float fx = (random.nextFloat() - 0.5f) * w * 0.08f;
            float fy = (random.nextFloat() - 0.5f) * h * 0.08f;
            if (motion == 6) { // acercamiento hacia un punto al azar
                s0 = lo; s1 = hi; x0 = 0f; y0 = 0f; x1 = fx; y1 = fy;
            } else {           // alejamiento desde un punto al azar
                s0 = hi; s1 = lo; x0 = fx; y0 = fy; x1 = 0f; y1 = 0f;
            }
        }
        in.setScaleX(s0);
        in.setScaleY(s0);
        in.setTranslationX(x0);
        in.setTranslationY(y0);
        in.setAlpha(0f);
        in.bringToFront();
        final boolean holdOut = !peekUnderlay && !first;
        in.animate().alpha(1f).setDuration(FADE_MS)
                .setInterpolator(new AccelerateDecelerateInterpolator())
                .withEndAction(() -> {
                    // Sin "carátula entre fotos": la que salió se oculta cuando la nueva ya cubre todo.
                    if (holdOut && layers[1 - front] == out) out.setAlpha(0f);
                })
                .start();
        // Segunda animación (independiente del fundido): movimiento continuo de MOTION_MS desde
        // que la foto empieza a entrar, sin aceleraciones; después queda fija HOLD_MS (y durante
        // su fundido de salida).
        final float fs = s1, fx = x1, fy = y1;
        in.postOnAnimation(() -> in.animate().scaleX(fs).scaleY(fs)
                .translationX(fx).translationY(fy)
                .setDuration(MOTION_MS).setInterpolator(new LinearInterpolator())
                .start());
        if (!holdOut) {
            out.animate().alpha(0f).setDuration(FADE_MS)
                    .setInterpolator(new AccelerateDecelerateInterpolator()).start();
        } else {
            // La nueva entra por encima; la que sale sigue opaca y se oculta al terminar el
            // fundido, así nunca se ve la carátula entre dos fotos.
            out.animate().cancel();
            out.setAlpha(1f);
        }
        if (first && onFirstImage != null) onFirstImage.run();
    }
}
