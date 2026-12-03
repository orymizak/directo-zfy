package com.directozfy.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.directozfy.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Modales con el diseño de directo-tv adaptado a directo-zfy: tarjeta oscura con cuerpo y una
 * barra inferior (línea de acento arriba). Convención de botones: lo que confirma va a la
 * izquierda; Cancelar/Cerrar a la derecha y con el foco, para que un OK de más no confirme nada.
 * Opcionalmente, un panel lateral explica la opción enfocada.
 *
 * La ventana ocupa toda la pantalla (fondo oscurecido propio): así los avisos ({@link Notice})
 * pueden mostrarse encima del modal.
 */
public final class Modals {

    private Modals() {}

    /** Ancho máximo del texto en los modales ajustados al contenido (angostos). */
    static final int NARROW_DP = 340;

    /** Modales abiertos (el último es el de arriba). */
    private static final List<Frame> OPEN = new ArrayList<>();

    /** Contenedor para avisos encima del modal abierto de esa actividad, o null. */
    @Nullable
    static FrameLayout noticeHost(@NonNull Activity activity) {
        for (int i = OPEN.size() - 1; i >= 0; i--) {
            Frame f = OPEN.get(i);
            if (f.activity == activity && f.dialog.isShowing()) return f.screen;
        }
        return null;
    }

    public interface OnPick { void onPick(int index); }
    public interface OnText { void onText(@NonNull String text); }

    // ------------------------------------------------------------------ Confirmación

    /** Confirmación: [Confirmar] a la izquierda · [Cancelar] a la derecha, con el foco. */
    @NonNull
    public static Frame confirm(@NonNull Activity activity, @NonNull CharSequence title,
                                @Nullable CharSequence message, @NonNull CharSequence confirmLabel,
                                @NonNull Runnable onConfirm) {
        Frame f = new Frame(activity, title);
        if (message != null && message.length() > 0) {
            TextView msg = f.text(message, 15, R.color.text);
            msg.setLineSpacing(f.dp(3), 1f);
            msg.setMaxWidth(f.dp(NARROW_DP));
            f.body.addView(msg);
        }
        Button ok = f.addStart(confirmLabel);
        Button cancel = f.addEnd(activity.getString(R.string.cancel));
        ok.setOnClickListener(v -> {
            f.dismiss();
            onConfirm.run();
        });
        cancel.setOnClickListener(v -> f.dismiss());
        f.show(0);
        f.focus(cancel);
        return f;
    }

    // ------------------------------------------------------------------ Entrada de texto

    @NonNull
    public static Frame input(@NonNull Activity activity, @NonNull CharSequence title,
                              @Nullable String text, @Nullable CharSequence hint,
                              @NonNull CharSequence saveLabel, @NonNull OnText cb) {
        return input(activity, title, text, hint, saveLabel, null, cb);
    }

    /**
     * Entrada de texto. Si {@code emptyDefault} no es null, guardar con el campo vacío usa ese
     * valor (se muestra como sugerencia). La tarjeta va centrada y sube con el teclado: la
     * ventana se desplaza (no se redimensiona), así el fondo oscurecido sigue cubriendo todo.
     */
    @NonNull
    public static Frame input(@NonNull Activity activity, @NonNull CharSequence title,
                              @Nullable String text, @Nullable CharSequence hint,
                              @NonNull CharSequence saveLabel, @Nullable String emptyDefault,
                              @NonNull OnText cb) {
        Frame f = new Frame(activity, title);
        f.keyboard = true;
        EditText field = new EditText(activity);
        field.setId(View.generateViewId());
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        if (text != null) {
            field.setText(text);
            field.setSelection(text.length());
        }
        if (emptyDefault != null) field.setHint(emptyDefault);
        else if (hint != null) field.setHint(hint);
        field.setTextColor(ContextCompat.getColor(activity, R.color.text));
        field.setHintTextColor(ContextCompat.getColor(activity, R.color.text2));
        field.setTextSize(16);
        field.setBackgroundResource(R.drawable.selector_field);
        int p = f.dp(12);
        field.setPadding(p, p, p, p);
        Typeface tf = ResourcesCompat.getFont(activity, R.font.open_sans_light);
        if (tf != null) field.setTypeface(tf);
        f.body.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Button save = f.addStart(saveLabel);
        Button cancel = f.addEnd(activity.getString(R.string.cancel));
        Runnable commit = () -> {
            String t = field.getText() == null ? "" : field.getText().toString().trim();
            if (t.isEmpty() && emptyDefault != null) t = emptyDefault;
            if (t.isEmpty()) return;
            f.dismiss();
            cb.onText(t);
        };
        save.setOnClickListener(v -> commit.run());
        cancel.setOnClickListener(v -> f.dismiss());
        field.setOnEditorActionListener((v, id, ev) -> {
            commit.run();
            return true;
        });
        field.setNextFocusDownId(save.getId());
        save.setNextFocusUpId(field.getId());
        cancel.setNextFocusUpId(field.getId());
        f.show(460);
        f.focus(field);
        return f;
    }

    // ------------------------------------------------------------------ Libre y mensaje

    /** Modal con cuerpo libre ({@link Frame#body()}) y la barra inferior estándar. */
    @NonNull
    public static Frame custom(@NonNull Activity activity, @Nullable CharSequence title) {
        return new Frame(activity, title);
    }

    /** Solo un texto y [Cerrar] a la derecha. */
    @NonNull
    public static Frame message(@NonNull Activity activity, @Nullable CharSequence title,
                                @NonNull CharSequence message) {
        Frame f = new Frame(activity, title);
        TextView msg = f.text(message, 15, R.color.text);
        msg.setLineSpacing(f.dp(3), 1f);
        ScrollView sv = new ScrollView(activity);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(msg);
        f.body.addView(sv);
        int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.55f);
        sv.post(() -> {
            if (sv.getHeight() > maxH) {
                sv.getLayoutParams().height = maxH;
                sv.requestLayout();
            }
        });
        Button close = f.addEnd(activity.getString(R.string.close));
        close.setOnClickListener(v -> f.dismiss());
        f.show(480);
        f.focus(close);
        return f;
    }

    /**
     * Barra inferior estándar de los modales: algo más oscura, con línea de acento arriba.
     * Para modales que no usan {@link Frame} (p. ej. "Acerca de").
     */
    @NonNull
    public static LinearLayout bar(@NonNull android.content.Context context) {
        float d = context.getResources().getDisplayMetrics().density;
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable accent = new GradientDrawable();
        accent.setColor(ContextCompat.getColor(context, R.color.accent));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(ContextCompat.getColor(context, R.color.modal_bar));
        LayerDrawable ld = new LayerDrawable(new Drawable[]{accent, fill});
        ld.setLayerInset(1, 0, Math.max(2, Math.round(2 * d)), 0, 0);
        bar.setBackground(ld);
        bar.setPadding(Math.round(16 * d), Math.round(12 * d), Math.round(16 * d), Math.round(12 * d));
        return bar;
    }

    // ------------------------------------------------------------------ Lista de opciones

    /** Constructor de un modal de lista. */
    @NonNull
    public static ListBuilder list(@NonNull Activity activity, @Nullable CharSequence title) {
        return new ListBuilder(activity, title);
    }

    /** Atajo: lista simple que se cierra al elegir. */
    @NonNull
    public static Frame options(@NonNull Activity activity, @Nullable CharSequence title,
                                @NonNull List<? extends CharSequence> labels, @NonNull OnPick onPick) {
        return list(activity, title).items(labels).onPick(onPick).show();
    }

    public static final class ListBuilder {
        private final Activity activity;
        private final CharSequence title;
        private List<? extends CharSequence> items = new ArrayList<>();
        @Nullable private List<? extends CharSequence> hints;
        @Nullable private OnPick onPick;
        @Nullable private java.util.function.IntPredicate keepOpen;
        @Nullable private CharSequence startLabel;
        @Nullable private Runnable startAction;
        @Nullable private CharSequence emptyText;
        private boolean downToClose = false;
        private boolean focusCancel = false;
        private boolean focusStart = false;
        private int focusIndex = 0;
        private int widthDp = 0;

        ListBuilder(Activity activity, @Nullable CharSequence title) {
            this.activity = activity;
            this.title = title;
        }

        public ListBuilder items(@NonNull List<? extends CharSequence> l) { items = l; return this; }
        /** Una explicación por opción: se muestra en un panel lateral al enfocarla. */
        public ListBuilder hints(@Nullable List<? extends CharSequence> h) { hints = h; return this; }
        public ListBuilder onPick(@NonNull OnPick p) { onPick = p; return this; }
        /** Opciones que no cierran el modal al elegirlas (lo cierra quien abra el siguiente). */
        public ListBuilder keepOpen(@NonNull java.util.function.IntPredicate k) { keepOpen = k; return this; }
        /** Botón abajo a la izquierda (p. ej. "Borrar", "Nueva playlist"). */
        public ListBuilder startAction(@NonNull CharSequence label, @NonNull Runnable r) {
            startLabel = label;
            startAction = r;
            return this;
        }
        /** Texto si la lista está vacía. */
        public ListBuilder empty(@NonNull CharSequence t) { emptyText = t; return this; }
        public ListBuilder focusCancel() { focusCancel = true; return this; }
        /**
         * Abajo desde la última opción va a Cerrar (no al botón de la izquierda). Para listas
         * cuyo botón de la izquierda borra algo (p. ej. "Búsquedas recientes" › Borrar).
         */
        public ListBuilder downToClose() { downToClose = true; return this; }
        /** Foco inicial en la opción {@code i} (p. ej. la elegida actualmente). */
        public ListBuilder focusIndex(int i) { focusIndex = i; return this; }
        /** Foco inicial en el botón de abajo a la izquierda ({@link #startAction}). */
        public ListBuilder focusStart() { focusStart = true; return this; }
        /** Ancho ajustado al contenido (por defecto): modal angosto. */
        public ListBuilder wrap() { widthDp = 0; return this; }
        public ListBuilder width(int dp) { widthDp = dp; return this; }

        @NonNull
        public Frame show() {
            Frame f = new Frame(activity, title);
            HintCard hint = hints != null ? f.withHintCard() : null;
            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            Button first = null;
            Button focusTarget = null;
            for (int i = 0; i < items.size(); i++) {
                final int index = i;
                Button b = f.button(items.get(i));
                b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                b.setMaxWidth(f.dp(NARROW_DP + 40));
                b.setMaxLines(2);
                b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                b.setOnClickListener(v -> {
                    boolean keep = keepOpen != null && keepOpen.test(index);
                    if (!keep) f.dismiss();
                    if (onPick != null) onPick.onPick(index);
                });
                if (hint != null && hints != null && i < hints.size()) {
                    final CharSequence h = hints.get(i);
                    final CharSequence t = items.get(i);
                    b.setOnFocusChangeListener((v, has) -> { if (has) hint.show(t, h); });
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) lp.topMargin = f.dp(4);
                col.addView(b, lp);
                if (first == null) first = b;
                if (i == focusIndex) focusTarget = b;
            }
            if (items.isEmpty() && emptyText != null) {
                TextView e = f.text(emptyText, 15, R.color.text2);
                e.setGravity(Gravity.CENTER);
                e.setPadding(f.dp(8), f.dp(24), f.dp(8), f.dp(24));
                col.addView(e);
            }
            ScrollView sv = new ScrollView(activity);
            sv.setFadingEdgeLength(0);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(col);
            int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.55f);
            f.body.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            sv.post(() -> {
                if (sv.getHeight() > maxH) {
                    ViewGroup.LayoutParams lp = sv.getLayoutParams();
                    lp.height = maxH;
                    sv.setLayoutParams(lp);
                }
            });
            Button startButton = null;
            if (startLabel != null && startAction != null) {
                Button s = f.addStart(startLabel);
                startButton = s;
                Runnable r = startAction;
                s.setOnClickListener(v -> {
                    f.dismiss();
                    r.run();
                });
                // Abajo desde la última opción: al botón de abajo a la izquierda (p. ej.
                // "Ninguno"), no a Cerrar.
                if (col.getChildCount() > 0 && !items.isEmpty()) {
                    col.getChildAt(items.size() - 1).setNextFocusDownId(s.getId());
                    s.setNextFocusUpId(col.getChildAt(items.size() - 1).getId());
                }
            }
            // Lista de opciones = modal neutro: "Cerrar", no "Cancelar".
            Button cancel = f.addEnd(activity.getString(R.string.close));
            cancel.setOnClickListener(v -> f.dismiss());
            if (downToClose && !items.isEmpty() && col.getChildCount() >= items.size()) {
                View last = col.getChildAt(items.size() - 1);
                last.setNextFocusDownId(cancel.getId());
                cancel.setNextFocusUpId(last.getId());
            }
            if (hint != null && hints != null && !items.isEmpty()) {
                int hi = Math.max(0, Math.min(focusIndex, items.size() - 1));
                hint.show(items.get(hi), hints.get(hi));
            }
            f.show(widthDp == 0 ? 0 : hint != null ? widthDp + 220 : widthDp);
            if (focusStart && startButton != null) f.focus(startButton);
            else f.focus(focusCancel || first == null ? cancel : focusTarget != null ? focusTarget : first);
            return f;
        }
    }

    /** Panel lateral con el título y la explicación de la opción enfocada. */
    static final class HintCard {
        final TextView title;
        final TextView body;

        HintCard(TextView title, TextView body) {
            this.title = title;
            this.body = body;
        }

        void show(@NonNull CharSequence t, @Nullable CharSequence b) {
            title.setText(t);
            body.setText(b == null ? "" : b);
        }
    }

    /**
     * Como en directo-tv: ◀ ▶ solo se mueven a una vista de la misma franja vertical (si no hay,
     * el foco se queda donde está en lugar de perderse).
     */
    static boolean guardHorizontal(Dialog dlg, int code, android.view.KeyEvent ev) {
        if (code != android.view.KeyEvent.KEYCODE_DPAD_LEFT && code != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
        View cur = dlg.getCurrentFocus();
        if (cur == null) return false;
        // Filas de una lista (p. ej. "Añadir canciones"): ◀ ▶ los maneja la propia fila (cambiar
        // de sección). Este filtro va antes que la vista y se los comía.
        if (cur.getParent() instanceof android.widget.AbsListView) return false;
        boolean left = code == android.view.KeyEvent.KEYCODE_DPAD_LEFT;
        if (cur instanceof EditText) {
            EditText et = (EditText) cur;
            int len = et.getText() != null ? et.getText().length() : 0;
            if (left && et.getSelectionStart() > 0) return false;
            if (!left && et.getSelectionEnd() < len) return false;
        }
        View next = cur.focusSearch(left ? View.FOCUS_LEFT : View.FOCUS_RIGHT);
        if (next == null) return true;
        int[] a = new int[2];
        int[] b = new int[2];
        cur.getLocationOnScreen(a);
        next.getLocationOnScreen(b);
        int curTop = a[1], curBot = a[1] + cur.getHeight();
        int nTop = b[1], nBot = b[1] + next.getHeight();
        int curMid = (curTop + curBot) / 2, nMid = (nTop + nBot) / 2;
        boolean sameRow = (nMid >= curTop && nMid <= curBot) || (curMid >= nTop && curMid <= nBot);
        return !sameRow;
    }

    // ------------------------------------------------------------------ Armazón

    /** Tarjeta: cuerpo + barra inferior (acciones a la izquierda · Cancelar a la derecha). */
    public static final class Frame {
        final Activity activity;
        final Dialog dialog;
        /** Pantalla completa (fondo oscurecido); también aloja los avisos. */
        final FrameLayout screen;
        final LinearLayout row;
        final LinearLayout card;
        final LinearLayout body;
        final LinearLayout barStart;
        final LinearLayout barEnd;
        private final float density;
        @Nullable private LinearLayout hintCard;
        @Nullable private TextView titleView;
        /** Modal con teclado: centrado, y la ventana se desplaza para dejar el campo a la vista. */
        boolean keyboard = false;

        Frame(@NonNull Activity activity, @Nullable CharSequence title) {
            this.activity = activity;
            this.density = activity.getResources().getDisplayMetrics().density;
            dialog = new Dialog(activity, R.style.Theme_DirectoZfy_ConfirmDialog);

            screen = new FrameLayout(activity);
            screen.setBackgroundColor(0xB3000000);
            row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            screen.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

            card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(ContextCompat.getColor(activity, R.color.surface));
            row.addView(card, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(20), dp(18), dp(20), dp(16));
            if (title != null && title.length() > 0) {
                TextView t = text(title, 19, R.color.text);
                t.setMaxLines(2);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(0, 0, 0, dp(12));
                body.addView(t);
                titleView = t;
            }
            card.addView(body);

            LinearLayout bar = bar(activity);
            barStart = new LinearLayout(activity);
            barStart.setGravity(Gravity.CENTER_VERTICAL);
            bar.addView(barStart);
            // Space (no View): en un modal ajustado al contenido, un View con peso se mide con
            // todo el ancho disponible y ensanchaba el modal al 90 % de la pantalla.
            bar.addView(new android.widget.Space(activity), new LinearLayout.LayoutParams(0, 1, 1f));
            barEnd = new LinearLayout(activity);
            barEnd.setGravity(Gravity.CENTER_VERTICAL);
            // Separación mínima entre los botones de la izquierda y los de la derecha (en un modal
            // angosto el Space mide 0 y quedaban pegados).
            LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            endLp.setMarginStart(dp(24));
            bar.addView(barEnd, endLp);
            card.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            dialog.setContentView(screen);
            dialog.setOnDismissListener(d -> OPEN.remove(this));
            dialog.setOnKeyListener((d, code, ev) -> guardHorizontal(dialog, code, ev));
        }

        /** Cuerpo del modal (bajo el título), para modales libres. */
        @NonNull
        public LinearLayout body() { return body; }

        /** Se ejecuta al cerrarse el modal (además de lo propio del armazón). */
        public void onDismiss(@NonNull Runnable r) {
            dialog.setOnDismissListener(d -> {
                OPEN.remove(this);
                r.run();
            });
        }

        HintCard withHintCard() {
            LinearLayout hc = new LinearLayout(activity);
            hc.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ContextCompat.getColor(activity, R.color.surface));
            bg.setStroke(Math.max(1, dp(1)), ContextCompat.getColor(activity, R.color.line));
            hc.setBackground(bg);
            hc.setPadding(dp(16), dp(16), dp(16), dp(16));
            TextView t = text("", 15, R.color.accent);
            t.setPadding(0, 0, 0, dp(8));
            // Título de la pista activa: una línea que se desplaza sola si no cabe.
            TextScroll.always(t);
            TextView b = text("", 13, R.color.text2);
            b.setLineSpacing(dp(3), 1f);
            hc.addView(t);
            hc.addView(b);
            // A la derecha y a todo el alto del modal; la barra con los botones queda en la
            // tarjeta de la izquierda (no pasa por debajo de la pista).
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(220),
                    ViewGroup.LayoutParams.MATCH_PARENT);
            // Pegada a la tarjeta, sin separación.
            row.addView(hc, lp);
            hintCard = hc;
            return new HintCard(t, b);
        }

        public Button addStart(@NonNull CharSequence label) { return addTo(barStart, label); }
        public Button addEnd(@NonNull CharSequence label) { return addTo(barEnd, label); }

        private Button addTo(LinearLayout target, CharSequence label) {
            Button b = button(label);
            b.setGravity(Gravity.CENTER);
            b.setMinWidth(dp(110));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            if (target.getChildCount() > 0) lp.setMarginStart(dp(8));
            target.addView(b, lp);
            return b;
        }

        Button button(@NonNull CharSequence label) {
            Button b = new Button(new ContextThemeWrapper(activity, R.style.Widget_Directo_Button), null, 0);
            b.setId(View.generateViewId());
            b.setText(label);
            b.setFocusable(true);
            b.setTextSize(15);
            b.setMinHeight(dp(42));
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            return b;
        }

        public TextView text(@NonNull CharSequence s, int sp, int colorRes) {
            TextView t = new TextView(activity);
            t.setText(s);
            t.setTextSize(sp);
            t.setTextColor(ContextCompat.getColor(activity, colorRes));
            Typeface f = ResourcesCompat.getFont(activity, R.font.open_sans_light);
            if (f != null) t.setTypeface(f);
            return t;
        }

        /**
         * {@code widthDp} 0 = ancho ajustado al contenido: modal angosto (el título largo se
         * corta en dos líneas en lugar de ensanchar el modal).
         */
        public void show(int widthDp) {
            int max = Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.9f);
            if (widthDp <= 0) {
                row.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
                card.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
                ((LinearLayout.LayoutParams) card.getLayoutParams()).weight = 0;
                if (titleView != null) titleView.setMaxWidth(dp(NARROW_DP));
                int side = Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.05f);
                ((FrameLayout.LayoutParams) row.getLayoutParams()).leftMargin = side;
                ((FrameLayout.LayoutParams) row.getLayoutParams()).rightMargin = side;
            } else {
                row.getLayoutParams().width = Math.min(dp(widthDp), max);
            }
            dialog.show();
            OPEN.add(this);
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(0));
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                // Igual que la actividad (pantalla completa). Con teclado: ADJUST_PAN (la ventana
                // sube lo justo para ver el campo; con FLAG_FULLSCREEN, ADJUST_RESIZE no hace nada
                // y antes la tarjeta tenía que ir arriba para no quedar bajo el teclado).
                w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                w.setSoftInputMode(keyboard ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                        : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        }

        public void focus(@NonNull View v) {
            v.requestFocus();
            v.post(v::requestFocus);
        }

        public void dismiss() {
            if (dialog.isShowing()) {
                try { dialog.dismiss(); } catch (Exception ignored) { }
            }
        }

        public boolean isShowing() {
            return dialog.isShowing();
        }

        public int dp(int v) {
            return Math.round(v * density);
        }
    }
}
