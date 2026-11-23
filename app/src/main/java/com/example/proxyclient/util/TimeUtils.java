package com.example.proxyclient.util;

import android.content.Context;
import android.text.format.Formatter;

public final class TimeUtils {

    private TimeUtils() {
    }

    public static String formatBytes(Context context, long bytes) {
        return Formatter.formatFileSize(context, bytes);
    }
}
