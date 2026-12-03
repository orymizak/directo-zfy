package com.directozfy.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.directozfy.R;

/**
 * Aviso propio con el estilo de la familia directo-* (fondo oscuro, borde de acento,
 * Open Sans Light). Misma forma de uso que {@link Toast}:
 * {@code Notice.makeText(ctx, texto, Toast.LENGTH_SHORT).show()}.
 *
 * <ul>
 *   <li>Abajo al centro por defecto; {@link #at(int)} cambia la posición.</li>
 *   <li>{@link #sticky()}: se queda hasta {@link #hide()} o hasta que otro aviso lo reemplace
 *       (p. ej. "Obteniendo fuente de audio…").</li>
 *   <li>{@link #corner(Activity, CharSequence)}: aviso independiente abajo a la derecha que se
 *       actualiza en sitio (cuenta atrás de "A continuación").</li>
 * </ul>
 * Fuera de una actividad visible recurre al Toast del sistema.
 */
public final class Notice {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static View active;
    private static Runnable dismissTask;
    private static TextView corner;

    private final Context context;
    private final CharSequence text;
    private final int duration;
    private int gravity = Gravity.BOTTOM | Gravity.END;
    private boolean sticky = false;
    private View shown;

    private Notice(@NonNull Context context, @NonNull CharSequence text, int duration) {
        this.context = context;
        this.text = text;
        this.duration = duration;
    }

    @NonNull
    public static Notice makeText(@NonNull Context context, @NonNull CharSequence text, int duration) {
        return new Notice(context, text, duration);
    }

    @NonNull
    public static Notice makeText(@NonNull Context context, @StringRes int res, int duration) {
        return new Notice(context, context.getString(res), duration);
    }

    @NonNull
    public Notice at(int gravity) {
        this.gravity = gravity;
        return this;
    }

    /** No se oculta solo: hasta {@link #hide()} o el siguiente aviso. */
    @NonNull
    public Notice sticky() {
        this.sticky = true;
        return this;
    }

    public void show() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(this::show);
            return;
        }
        FrameLayout container = container(context);
        if (container != null) {
            showIn(container);
            return;
        }
        Toast.makeText(context.getApplicationContext(), text, duration).show();
    }

    /** Oculta este aviso si sigue en pantalla (no toca otro que lo haya reemplazado). */
    public void dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(this::dismiss);
            return;
        }
        if (shown != null && active == shown && dismissTask != null) {
            UI.removeCallbacks(dismissTask);
            dismissTask.run();
        }
    }

    /** Oculta el aviso actual (con fundido). */
    public static void hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            UI.post(Notice::hide);
            return;
        }
        if (dismissTask != null) {
            UI.removeCallbacks(dismissTask);
            dismissTask.run();
        }
    }

    /**
     * Aviso de esquina (abajo a la derecha), independiente del principal. Con {@code text}
     * nulo se oculta. Llamarlo de nuevo cambia el texto sin parpadeo.
     */
    public static void corner(@NonNull Activity activity, @Nullable CharSequence text) {
        if (text == null) {
            if (corner != null) {
                TextView c = corner;
                corner = null;
                c.animate().alpha(0f).setDuration(220).withEndAction(() -> {
                    ViewGroup p = (ViewGroup) c.getParent();
                    if (p != null) p.removeView(c);
                }).start();
            }
            return;
        }
        FrameLayout container = container(activity);
        if (container == null) return;
        if (corner != null && corner.getParent() == container) {
            corner.setText(text);
            // Que siga por encima de un reproductor abierto después.
            if (container.indexOfChild(corner) != container.getChildCount() - 1) corner.bringToFront();
            return;
        }
        if (corner != null && corner.getParent() != null) {
            ((ViewGroup) corner.getParent()).removeView(corner);
        }
        float d = activity.getResources().getDisplayMetrics().density;
        TextView card = card(activity, text);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        int m = isPlayerHost(container) ? 16 : 28;
        lp.bottomMargin = (int) (m * d);
        lp.rightMargin = (int) (m * d);
        card.setMaxWidth((int) (480 * d));
        card.setAlpha(0f);
        container.addView(card, lp);
        card.animate().alpha(1f).setDuration(160).start();
        corner = card;
    }

    /**
     * Dónde va el aviso: encima de un modal abierto (si lo hay); en el reproductor, en su zona
     * de avisos (columna izquierda, sobre la barra de controles); si no, la pantalla entera.
     */
    @Nullable
    private static FrameLayout container(@NonNull Context context) {
        if (!(context instanceof Activity)) return null;
        Activity act = (Activity) context;
        if (act.isFinishing()) return null;
        FrameLayout modal = Modals.noticeHost(act);
        if (modal != null) return modal;
        View host = act.findViewById(R.id.notice_host);
        if (host instanceof FrameLayout && host.isShown()) return (FrameLayout) host;
        View content = act.findViewById(android.R.id.content);
        return content instanceof FrameLayout ? (FrameLayout) content : null;
    }

    private static boolean isPlayerHost(@NonNull View v) {
        return v.getId() == R.id.notice_host;
    }

    @NonNull
    private static TextView card(@NonNull Context context, @NonNull CharSequence text) {
        float d = context.getResources().getDisplayMetrics().density;
        TextView card = new TextView(context);
        card.setText(text);
        card.setTextColor(0xFFFFFFFF);
        card.setTextSize(15);
        card.setMaxWidth((int) (640 * d));
        card.setMaxLines(2);
        card.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Typeface f = ResourcesCompat.getFont(context, R.font.open_sans_light);
        if (f != null) card.setTypeface(f);
        int padH = (int) (18 * d);
        int padV = (int) (11 * d);
        card.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2131915);
        bg.setStroke(Math.max(1, (int) (1.5f * d)), ContextCompat.getColor(context, R.color.accent));
        card.setBackground(bg);
        card.setFocusable(false);
        card.setClickable(false);
        card.setElevation(12 * d);
        return card;
    }

    private void showIn(@NonNull FrameLayout container) {
        float d = context.getResources().getDisplayMetrics().density;
        dismissNow();

        TextView card = card(context, text);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // Siempre abajo a la derecha; encima de "A continuación" si está en el mismo sitio.
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        int m = isPlayerHost(container) ? 16 : 28;
        lp.rightMargin = (int) (m * d);
        lp.bottomMargin = (int) (m * d)
                + (corner != null && corner.getParent() == container ? corner.getHeight() + (int) (8 * d) : 0);
        card.setAlpha(0f);
        container.addView(card, lp);
        card.animate().alpha(1f).setDuration(160).start();
        active = card;
        shown = card;
        dismissTask = () -> {
            dismissTask = null;
            if (active != card) return;
            active = null;
            card.animate().alpha(0f).setDuration(220).withEndAction(() -> {
                ViewGroup parent = (ViewGroup) card.getParent();
                if (parent != null) parent.removeView(card);
            }).start();
        };
        // Persistente: como mucho 25 s, por si la tarea que lo cierra nunca termina.
        UI.postDelayed(dismissTask, sticky ? 25_000L : duration == Toast.LENGTH_LONG ? 3500L : 2200L);
    }

    private static void dismissNow() {
        if (dismissTask != null) UI.removeCallbacks(dismissTask);
        dismissTask = null;
        if (active != null) {
            ViewGroup parent = (ViewGroup) active.getParent();
            if (parent != null) parent.removeView(active);
            active = null;
        }
    }
}
