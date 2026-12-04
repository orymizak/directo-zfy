package com.directozfy.desktop;

import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Textos de la interfaz. Los .properties se generan con {@code python3 scripts/i18n/strings.py};
 * nunca se escriben a mano ni se hardcodea texto en la interfaz. Base = español; también en y pt.
 */
public final class I18n {

    private static volatile ResourceBundle bundle = load(Locale.getDefault());

    private I18n() {
    }

    private static ResourceBundle load(Locale locale) {
        return ResourceBundle.getBundle("i18n.strings", locale);
    }

    /** Cambia el idioma (es, en, pt); cualquier otro cae al español base. */
    public static void setLocale(Locale locale) {
        bundle = load(locale);
    }

    /** Texto de {@code key}; con argumentos usa el mismo formato que Android ({@code %1$s}, {@code %2$d}). */
    public static String t(String key, Object... args) {
        String raw;
        try {
            raw = bundle.getString(key);
        } catch (MissingResourceException e) {
            return "!" + key + "!";
        }
        return args.length == 0 ? raw : String.format(bundle.getLocale(), raw, args);
    }
}
