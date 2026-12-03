package com.directozfy.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Animación de carga de la familia directo-* (misma que directo-tv).
 * Animación de carga horizontal con 5 puntos cuadrados pequeños:
 *   - 5 puntos cuadrados blancos que cruzan de -50% a 150% en 4.0s
 *   - Cuando el contenido termina de cargar (hideGracefully), no desaparece de golpe:
 *     deja que cada punto complete su recorrido actual hacia la derecha y no vuelva a entrar.
 */
public class MetroLoaderView extends View {
    private static final long DURATION_MS = 4000L;
    private static final long OPACITY_CYCLE_MS = 4000L;
    private static final long[] DELAYS_MS = { 0L, 150L, 300L, 450L, 600L };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Interpolator bezier = new PathInterpolator(0.1f, 0.85f, 0.9f, 0.15f);
    private final float density;
    private long startTime;
    private boolean finishing;
    private final long[] finishCycle = new long[DELAYS_MS.length];

    public MetroLoaderView(Context c) {
        this(c, null);
    }

    public MetroLoaderView(Context c, AttributeSet attrs) {
        super(c, attrs);
        density = c.getResources().getDisplayMetrics().density;
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.FILL);
        startTime = SystemClock.uptimeMillis();
    }

    /** Inicia o reactiva la animación inmediatamente. */
    public void show() {
        finishing = false;
        if (getVisibility() != VISIBLE) {
            startTime = SystemClock.uptimeMillis();
            setVisibility(VISIBLE);
        }
        postInvalidateOnAnimation();
    }

    /**
     * Solicita que la animación termine de forma natural: los 5 puntos terminan su pasada
     * actual saliendo por la derecha y no inician un nuevo ciclo.
     */
    public void hideGracefully() {
        if (getVisibility() != VISIBLE) return;
        if (finishing) return;
        finishing = true;
        long now = SystemClock.uptimeMillis() - startTime;
        // Siempre 5 puntos: los que aún no habían entrado (retraso escalonado) hacen también
        // su primera pasada completa; antes se saltaban y a veces se veían menos puntos.
        for (int i = 0; i < DELAYS_MS.length; i++) {
            long t = now - DELAYS_MS[i];
            finishCycle[i] = t < 0 ? 0L : (t / DURATION_MS);
        }
        postInvalidateOnAnimation();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && !finishing) {
            startTime = SystemClock.uptimeMillis();
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getVisibility() != VISIBLE) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float block = Math.min(h, Math.max(4f * density, 5.5f * density));
        float top = (h - block) * 0.5f;
        long now = SystemClock.uptimeMillis() - startTime;
        boolean anyActive = false;

        for (int i = 0; i < DELAYS_MS.length; i++) {
            long t = now - DELAYS_MS[i];
            if (t < 0) {
                anyActive = true;
                continue;
            }
            long cycle = t / DURATION_MS;
            if (finishing && cycle > finishCycle[i]) {
                continue;
            }

            float posPhase = (t % DURATION_MS) / (float) DURATION_MS;
            float curved = bezier.getInterpolation(posPhase);
            float x = (-0.5f + 2.0f * curved) * w;
            if (finishing && x > w + block) {
                continue;
            }
            anyActive = true;

            float opCycle = (t % OPACITY_CYCLE_MS) / (float) OPACITY_CYCLE_MS;
            float opPhase = opCycle <= 0.5f ? (opCycle * 2f) : ((1f - opCycle) * 2f);
            float alphaFactor = opPhase >= 0.5f ? 1f : (opPhase * 2f);
            if (x < 0f) alphaFactor *= Math.max(0f, 1f + x / (w * 0.25f));
            else if (x > w - block) alphaFactor *= Math.max(0f, 1f - (x - (w - block)) / (w * 0.25f));

            int alpha = Math.max(0, Math.min(255, (int) (alphaFactor * 255f)));
            if (alpha > 0) {
                paint.setAlpha(alpha);
                canvas.drawRect(x, top, x + block, top + block, paint);
            }
        }

        if (finishing && !anyActive) {
            finishing = false;
            setVisibility(GONE);
            return;
        }
        postInvalidateOnAnimation();
    }
}
