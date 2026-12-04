package com.directozfy.core.data;

import java.util.HashMap;
import java.util.Map;

/** KeyValueStore en memoria para las pruebas. */
final class MemoryStore implements KeyValueStore {
    final Map<String, String> map = new HashMap<>();

    @Override
    public String getString(String key, String defaultValue) {
        return map.getOrDefault(key, defaultValue);
    }

    @Override
    public void putString(String key, String value) {
        map.put(key, value);
    }
}
