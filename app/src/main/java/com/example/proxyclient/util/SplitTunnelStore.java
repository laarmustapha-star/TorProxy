package com.example.proxyclient.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class SplitTunnelStore {

    private static final String PREFS = "torproxy_split_tunnel";
    private static final String KEY_PREFIX = "allowed_apps_";

    private final SharedPreferences preferences;

    public SplitTunnelStore(@NonNull Context context) {
        this.preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public void saveAllowedApps(@NonNull String profileId, @NonNull List<String> packages) {
        JSONArray array = new JSONArray();
        Set<String> unique = new LinkedHashSet<>(packages);
        for (String item : unique) {
            if (item != null && !item.trim().isEmpty()) {
                array.put(item.trim());
            }
        }
        preferences.edit().putString(KEY_PREFIX + profileId, array.toString()).apply();
    }

    @NonNull
    public ArrayList<String> getAllowedApps(@NonNull String profileId) {
        String raw = preferences.getString(KEY_PREFIX + profileId, null);
        ArrayList<String> result = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "");
                if (!value.isEmpty()) {
                    result.add(value);
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }


    @NonNull
    public ArrayList<String> getAllowedPackages(@NonNull String profileId) {
        return getAllowedApps(profileId);
    }

    public void delete(@NonNull String profileId) {
        preferences.edit().remove(KEY_PREFIX + profileId).apply();
    }
}
