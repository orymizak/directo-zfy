package com.directozfy.log;

import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

final class AndroidLoggerFactory implements ILoggerFactory {

    private final ConcurrentMap<String, Logger> loggers = new ConcurrentHashMap<>();

    @Override
    public Logger getLogger(String name) {
        Logger existing = loggers.get(name);
        if (existing != null) {
            return existing;
        }
        Logger created = new AndroidLogger(name);
        Logger prev = loggers.putIfAbsent(name, created);
        return prev != null ? prev : created;
    }
}
