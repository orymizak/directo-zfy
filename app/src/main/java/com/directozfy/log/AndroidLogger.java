package com.directozfy.log;

import android.util.Log;

import com.directozfy.BuildConfig;

import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

/**
 * Logger SLF4J → logcat. Etiqueta: {@code LS/<Clase>} (máx. 23 caracteres).
 * Nivel mínimo: DEBUG en builds de depuración, INFO en release (TRACE siempre desactivado).
 * Filtrar en logcat: {@code adb logcat | grep " LS/"}.
 */
final class AndroidLogger extends LegacyAbstractLogger {

    private static final long serialVersionUID = 1L;
    private static final int MAX_TAG = 23;

    private final String tag;

    AndroidLogger(String name) {
        this.name = name;
        this.tag = toTag(name);
    }

    private static String toTag(String name) {
        String simple = name;
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            simple = name.substring(dot + 1);
        }
        String tag = "LS/" + simple;
        return tag.length() > MAX_TAG ? tag.substring(0, MAX_TAG) : tag;
    }

    @Override
    public boolean isTraceEnabled() {
        return false;
    }

    @Override
    public boolean isDebugEnabled() {
        return BuildConfig.DEBUG;
    }

    @Override
    public boolean isInfoEnabled() {
        return true;
    }

    @Override
    public boolean isWarnEnabled() {
        return true;
    }

    @Override
    public boolean isErrorEnabled() {
        return true;
    }

    @Override
    protected String getFullyQualifiedCallerName() {
        return null;
    }

    @Override
    protected void handleNormalizedLoggingCall(Level level, Marker marker, String messagePattern,
                                               Object[] arguments, Throwable throwable) {
        String message = MessageFormatter.basicArrayFormat(messagePattern, arguments);
        if (message == null) {
            message = "";
        }
        if (throwable != null) {
            message = message + '\n' + Log.getStackTraceString(throwable);
        }
        Log.println(priority(level), tag, message);
    }

    private static int priority(Level level) {
        switch (level) {
            case ERROR:
                return Log.ERROR;
            case WARN:
                return Log.WARN;
            case INFO:
                return Log.INFO;
            case DEBUG:
                return Log.DEBUG;
            case TRACE:
            default:
                return Log.VERBOSE;
        }
    }
}
