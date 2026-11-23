package com.example.proxyclient.util;

import androidx.annotation.NonNull;

public final class SplitTunnelMode {

    public static final String ALL_APPS = "ALL_APPS";
    public static final String INCLUDE_ONLY = "INCLUDE_ONLY";
    public static final String EXCLUDE_SELECTED = "EXCLUDE_SELECTED";

    private SplitTunnelMode() {
    }

    @NonNull
    public static String sanitize(String raw) {
        if (INCLUDE_ONLY.equals(raw) || EXCLUDE_SELECTED.equals(raw)) {
            return raw;
        }
        return ALL_APPS;
    }

    public static boolean usesSelectedApps(String raw) {
        String mode = sanitize(raw);
        return INCLUDE_ONLY.equals(mode) || EXCLUDE_SELECTED.equals(mode);
    }
}
