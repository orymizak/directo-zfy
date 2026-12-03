package com.directozfy.ui;

import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;

import com.directozfy.R;

/**
 * Navegación D-pad dentro de una fila de lista: derecha pasa de la fila a sus botones
 * (y no salta a la barra superior); izquierda vuelve; en el último botón, derecha se queda.
 *
 * Colores: los botones (⭐ ⋮) siguen a su fila. Si la fila suena, llevan su mismo relleno
 * (seleccionados); si el cursor está en la fila o en uno de sus botones, todos llevan el relleno
 * de foco (activados). Lo único que distingue al cursor es el borde.
 */
final class RowKeys {

    private RowKeys() {}

    static void bind(@NonNull View row, @NonNull View... buttons) {
        row.setTag(R.id.tag_row_buttons, buttons);
        row.setOnKeyListener((v, keyCode, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                View first = firstVisible(buttons, 0);
                if (first != null) first.requestFocus();
                return true;
            }
            return false;
        });
        for (int i = 0; i < buttons.length; i++) {
            final int index = i;
            buttons[i].setOnFocusChangeListener((v, has) -> sync(row));
            buttons[i].setOnKeyListener((v, keyCode, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    View next = firstVisible(buttons, index + 1);
                    if (next != null) next.requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    View prev = lastVisible(buttons, index - 1);
                    (prev != null ? prev : row).requestFocus();
                    return true;
                }
                return false;
            });
        }
        sync(row);
    }

    /** Fila que suena: sus botones llevan el mismo relleno. */
    static void setRowSelected(@NonNull View row, boolean selected, @NonNull View... buttons) {
        row.setSelected(selected);
        for (View b : buttons) b.setSelected(selected);
        sync(row);
    }

    /**
     * Recalcula los estados tras un cambio de foco en la fila o sus botones (lo llama también
     * {@link TextScroll#bindRow}, que es quien ocupa el oyente de foco de la fila).
     */
    static void sync(@NonNull View row) {
        Object tag = row.getTag(R.id.tag_row_buttons);
        if (!(tag instanceof View[])) return;
        View[] buttons = (View[]) tag;
        boolean anyButton = false;
        for (View b : buttons) anyButton |= b.isFocused();
        // Con foco en un botón la fila conserva su relleno (activada) y el borde pasa al botón.
        row.setActivated(anyButton);
        boolean cursorHere = anyButton || row.isFocused();
        for (View b : buttons) b.setActivated(cursorHere);
    }

    private static View firstVisible(View[] views, int from) {
        for (int i = from; i < views.length; i++) {
            if (views[i].getVisibility() == View.VISIBLE) return views[i];
        }
        return null;
    }

    private static View lastVisible(View[] views, int from) {
        for (int i = from; i >= 0; i--) {
            if (views[i].getVisibility() == View.VISIBLE) return views[i];
        }
        return null;
    }
}
