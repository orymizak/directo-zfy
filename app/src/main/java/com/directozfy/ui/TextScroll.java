package com.directozfy.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.directozfy.R;

/**
 * Desplazamiento suave de ida y vuelta para textos de una línea que no caben: avanza hasta el
 * final, espera, vuelve al principio, espera y repite. Sin desbordamiento no hace nada (el texto
 * queda con "…" si no cabe y la animación está parada).
 *
 * <ul>
 *   <li>{@link #always(TextView)}: siempre activo. Solo en la tarjeta del menú principal y en la
 *       pista del botón enfocado (decisión del autor, 01-12-2026).</li>
 *   <li>{@link #focus(boolean, TextView...)}: activo solo mientras el cursor está encima; al
 *       salir se detiene y vuelve a la posición inicial.</li>
 * </ul>
 */
public final class TextScroll {

    private TextScroll() {}

    private static final long PAUSE_MS = 2200L;
    /** Velocidad en dp por segundo (antes 42: demasiado rápido para leer). */
    private static final float SPEED_DP = 22f;

    /** Siempre activo mientras el texto no quepa. */
    public static void always(@NonNull TextView tv) {
        prepare(tv);
        if (tv.getTag(R.id.tag_text_scroll_always) == null) {
            tv.setTag(R.id.tag_text_scroll_always, Boolean.TRUE);
            tv.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) { start(tv); }
            });
            tv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol) start(tv);
            });
        }
        start(tv);
    }

    /**
     * Activa (con foco) o para (sin foco) el desplazamiento de esos textos. Si ya se desplaza
     * con el mismo texto no se reinicia: reiniciar cambia la elipsis, re-maqueta la lista y en
     * un ListView eso movía el foco y volvía a llamar aquí (parpadeo en filas largas).
     */
    public static void focus(boolean focused, @NonNull TextView... views) {
        for (TextView tv : views) {
            if (tv == null) continue;
            prepare(tv);
            if (!focused) {
                stop(tv);
            } else if (!isRunning(tv)) {
                start(tv);
            }
        }
    }

    private static boolean isRunning(@NonNull TextView tv) {
        Object o = tv.getTag(R.id.tag_text_scroll);
        if (o == null) return false;
        if (!(o instanceof Loop)) return true; // a punto de arrancar
        Loop l = (Loop) o;
        return !l.cancelled && android.text.TextUtils.equals(l.text, tv.getText());
    }

    private static void prepare(@NonNull TextView tv) {
        if (tv.getTag(R.id.tag_text_scroll_ready) != null) return;
        tv.setTag(R.id.tag_text_scroll_ready, Boolean.TRUE);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setHorizontalFadingEdgeEnabled(false);
    }

    public static void start(@NonNull TextView tv) {
        stop(tv);
        // Marca de "pendiente": si se para antes de medir (el cursor ya se fue), no arranca.
        final Object pending = new Object();
        tv.setTag(R.id.tag_text_scroll, pending);
        tv.post(() -> {
            if (tv.getTag(R.id.tag_text_scroll) != pending) return;
            tv.setTag(R.id.tag_text_scroll, null);
            if (!tv.isAttachedToWindow()) return;
            int avail = tv.getWidth() - tv.getTotalPaddingLeft() - tv.getTotalPaddingRight();
            if (avail <= 0) return;
            CharSequence text = tv.getText();
            if (text == null || text.length() == 0) return;
            float textW = tv.getPaint().measureText(text, 0, text.length());
            int over = (int) Math.ceil(textW - avail) + 2;
            if (over <= 4) return;
            tv.setEllipsize(null);
            float d = tv.getResources().getDisplayMetrics().density;
            long dur = Math.max(1200L, (long) (over / (SPEED_DP * d) * 1000f));
            Loop loop = new Loop(tv, over, dur);
            loop.text = text.toString();
            tv.setTag(R.id.tag_text_scroll, loop);
            loop.run(true);
        });
    }

    public static void stop(@NonNull TextView tv) {
        Object o = tv.getTag(R.id.tag_text_scroll);
        if (o instanceof Loop) ((Loop) o).cancel();
        tv.setTag(R.id.tag_text_scroll, null);
        if (tv.getScrollX() != 0) tv.scrollTo(0, 0);
        if (tv.getEllipsize() == null) tv.setEllipsize(TextUtils.TruncateAt.END);
    }

    /** Ida (0 → over), pausa, vuelta (over → 0), pausa… hasta cancelar. */
    private static final class Loop {
        final TextView tv;
        final int over;
        final long dur;
        /** Texto con el que arrancó (si cambia, hay que medir de nuevo). */
        @androidx.annotation.Nullable String text;
        boolean cancelled = false;
        ValueAnimator anim;
        final Runnable next;
        boolean forward = true;

        Loop(TextView tv, int over, long dur) {
            this.tv = tv;
            this.over = over;
            this.dur = dur;
            this.next = () -> run(false);
        }

        void run(boolean first) {
            if (cancelled) return;
            if (first) {
                tv.postDelayed(next, PAUSE_MS);
                return;
            }
            int from = forward ? 0 : over;
            int to = forward ? over : 0;
            anim = ValueAnimator.ofInt(from, to);
            anim.setDuration(dur);
            anim.setInterpolator(new AccelerateDecelerateInterpolator());
            anim.addUpdateListener(a -> {
                if (!cancelled) tv.scrollTo((int) a.getAnimatedValue(), 0);
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (cancelled) return;
                    forward = !forward;
                    tv.postDelayed(next, PAUSE_MS);
                }
            });
            anim.start();
        }

        void cancel() {
            cancelled = true;
            tv.removeCallbacks(next);
            if (anim != null) anim.cancel();
        }
    }

    /** Para que una fila active el desplazamiento de sus textos al ganar o perder el foco. */
    public static void bindRow(@NonNull View row, @NonNull TextView... views) {
        // Reemplaza (no encadena): las filas recicladas se vuelven a enlazar muchas veces.
        row.setOnFocusChangeListener((v, has) -> {
            // Se decide después del cambio, no en él: al re-maquetarse, el ListView se queda un
            // instante el foco y se lo devuelve a la fila (ListView.layoutChildren). Parar ahí y
            // volver a arrancar cambiaba la elipsis, re-maquetaba otra vez y se repetía sin fin:
            // el parpadeo de los títulos largos en la lista del reproductor. Tampoco se desplazan
            // filas que solo tuvieron el foco un instante.
            row.post(() -> focus(row.isFocused(), views));
            RowKeys.sync(row);
        });
        // Fila reciclada: sin foco, quieta y al principio; con foco, sigue (o arranca si cambió el texto).
        focus(row.isFocused(), views);
    }

    /**
     * Como {@link #bindRow}, pero para un texto que no es enfocable y depende de varios botones
     * (p. ej. la fila del gestor de descargas): se desplaza mientras alguno tenga el foco.
     */
    public static void bindGroup(@NonNull View group, @NonNull TextView text, @NonNull View... buttons) {
        for (View b : buttons) {
            View.OnFocusChangeListener prev = b.getOnFocusChangeListener();
            b.setOnFocusChangeListener((v, has) -> {
                if (prev != null) prev.onFocusChange(v, has);
                group.post(() -> focus(group.hasFocus(), text));
            });
        }
        focus(group.hasFocus(), text);
    }
}
