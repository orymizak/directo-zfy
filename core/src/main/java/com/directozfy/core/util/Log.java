package com.directozfy.core.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Fachada con la firma de {@code android.util.Log} sobre slf4j (en la TV lo recoge AndroidSlf4jProvider). */
public final class Log {
    private Log() {
    }

    private static Logger l(String tag) {
        return LoggerFactory.getLogger(tag);
    }

    public static void d(String tag, String msg) {
        l(tag).debug(msg);
    }

    public static void i(String tag, String msg) {
        l(tag).info(msg);
    }

    public static void w(String tag, String msg) {
        l(tag).warn(msg);
    }

    public static void w(String tag, String msg, Throwable t) {
        l(tag).warn(msg, t);
    }

    public static void e(String tag, String msg) {
        l(tag).error(msg);
    }

    public static void e(String tag, String msg, Throwable t) {
        l(tag).error(msg, t);
    }
}
