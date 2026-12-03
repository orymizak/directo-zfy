package com.directozfy.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Búsquedas recientes, una lista independiente por sección (máx. 10, la más reciente primero). */
public final class SearchHistoryStore {

    private static final String PREFS_NAME = "directo-zfy-search-history";
    private static final int MAX = 10;

    private final SharedPreferences prefs;

    public SearchHistoryStore(@NonNull Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @NonNull
    public List<String> get(@NonNull String section) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(section, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
        } catch (JSONException ignored) { }
        return out;
    }

    public void add(@NonNull String section, @NonNull String query) {
        String q = query.trim();
        if (q.isEmpty()) return;
        List<String> list = get(section);
        String lower = q.toLowerCase(Locale.ROOT);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).toLowerCase(Locale.ROOT).equals(lower)) list.remove(i);
        }
        list.add(0, q);
        while (list.size() > MAX) list.remove(list.size() - 1);
        prefs.edit().putString(section, new JSONArray(list).toString()).apply();
    }

    public void clear(@NonNull String section) {
        prefs.edit().remove(section).apply();
    }
}
