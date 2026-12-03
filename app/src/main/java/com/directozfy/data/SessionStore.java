package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.model.Song;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Guarda la última cola local y la posición para retomarla al reabrir la app. */
public final class SessionStore {

    public static final class Session {
        @NonNull public final List<String> uris;
        public final int index;
        public final long positionMs;

        Session(@NonNull List<String> uris, int index, long positionMs) {
            this.uris = uris;
            this.index = index;
            this.positionMs = positionMs;
        }
    }

    private static final String PREFS = "directo-zfy-session";
    private static final String KEY = "session_json";
    private static final int MAX_QUEUE = 500;

    private final SharedPreferences prefs;

    public SessionStore(@NonNull Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Solo se guardan canciones locales/USB: las URL online caducan. */
    public void save(@NonNull List<Song> queue, int currentIndex, long positionMs) {
        if (queue.isEmpty() || currentIndex < 0 || currentIndex >= queue.size()) return;
        if (queue.get(currentIndex).isOnline() || "online".equals(queue.get(currentIndex).source)) return;
        try {
            JSONArray arr = new JSONArray();
            int newIndex = 0;
            for (int i = 0; i < queue.size() && arr.length() < MAX_QUEUE; i++) {
                Song s = queue.get(i);
                if (s.isOnline() || "online".equals(s.source)) continue;
                if (i == currentIndex) newIndex = arr.length();
                arr.put(s.uri.toString());
            }
            JSONObject o = new JSONObject();
            o.put("uris", arr);
            o.put("index", newIndex);
            o.put("pos", Math.max(0L, positionMs));
            prefs.edit().putString(KEY, o.toString()).apply();
        } catch (JSONException ignored) { }
    }

    @Nullable
    public Session load() {
        String json = prefs.getString(KEY, null);
        if (json == null) return null;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray arr = o.getJSONArray("uris");
            List<String> uris = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) uris.add(arr.getString(i));
            return uris.isEmpty() ? null : new Session(uris, o.optInt("index", 0), o.optLong("pos", 0L));
        } catch (JSONException e) {
            return null;
        }
    }

    public void clear() {
        prefs.edit().remove(KEY).apply();
    }
}
