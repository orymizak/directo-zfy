package com.directozfy.ui;

import android.app.Activity;
import android.util.DisplayMetrics;

import androidx.annotation.NonNull;

import com.directozfy.settings.AppSettings;

/**
 * Tamaño de la interfaz (0,8 / 1 / 1,2). Solo cambia el texto (sp): los anchos fijos en dp
 * (menú lateral, logo, tarjeta de reproducción, lista del reproductor) no cambian, y las filas
 * crecen lo justo porque su alto sigue al texto. Llamar en onCreate antes de setContentView.
 */
public final class Hud {

    private Hud() {}

    /** Devuelve la escala aplicada. */
    public static float apply(@NonNull Activity activity) {
        float scale = new AppSettings(activity).getHudScale();
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int baseDpi = DisplayMetrics.DENSITY_DEVICE_STABLE;
        float baseDensity = baseDpi / 160f;
        float fontScale = activity.getResources().getConfiguration().fontScale;
        dm.density = baseDensity;
        dm.densityDpi = baseDpi;
        dm.scaledDensity = baseDensity * fontScale * scale;
        return scale;
    }
}
