package com.example.proxyclient.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

public class SettingsRepository {

    public static final String PREFS = "torproxy_settings";

    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_KILL_SWITCH = "kill_switch_enabled";
    private static final String KEY_STRICT_KILL_SWITCH = "strict_kill_switch_enabled";
    private static final String KEY_AUTO_BOOT = "auto_connect_on_boot";
    private static final String KEY_AUTO_MOBILE = "auto_connect_on_mobile";
    private static final String KEY_AUTO_TRUSTED_WIFI = "auto_connect_on_trusted_wifi";
    private static final String KEY_TRUSTED_WIFI_CSV = "trusted_wifi_csv";
    private static final String KEY_ANALYTICS = "analytics_opt_in";
    private static final String KEY_CRASH = "crash_reporting_opt_in";
    private static final String KEY_DEBUG = "debug_mode";
    private static final String KEY_PREFER_IPV6 = "prefer_ipv6";
    private static final String KEY_DISCONNECT_MINUTES = "disconnect_after_minutes";
    private static final String KEY_ONBOARDING_COMPLETE = "onboarding_complete";

    private final SharedPreferences preferences;

    public SettingsRepository(@NonNull Context context) {
        this.preferences = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @NonNull
    public AppSettings get() {
        AppSettings settings = new AppSettings();
        settings.themeMode = preferences.getInt(KEY_THEME_MODE, AppSettings.THEME_SYSTEM);
        settings.killSwitchEnabled = preferences.getBoolean(KEY_KILL_SWITCH, true);
        settings.strictKillSwitchEnabled = preferences.getBoolean(KEY_STRICT_KILL_SWITCH, false);
        settings.autoConnectOnBoot = preferences.getBoolean(KEY_AUTO_BOOT, false);
        settings.autoConnectOnMobileData = preferences.getBoolean(KEY_AUTO_MOBILE, false);
        settings.autoConnectOnTrustedWifi = preferences.getBoolean(KEY_AUTO_TRUSTED_WIFI, false);
        settings.trustedWifiCsv = preferences.getString(KEY_TRUSTED_WIFI_CSV, "");
        settings.analyticsOptIn = preferences.getBoolean(KEY_ANALYTICS, false);
        settings.crashReportingOptIn = preferences.getBoolean(KEY_CRASH, false);
        settings.debugMode = preferences.getBoolean(KEY_DEBUG, false);
        settings.preferIpv6 = preferences.getBoolean(KEY_PREFER_IPV6, true);
        settings.disconnectAfterMinutes = preferences.getInt(KEY_DISCONNECT_MINUTES, 0);
        settings.onboardingComplete = preferences.getBoolean(KEY_ONBOARDING_COMPLETE, false);
        return settings;
    }

    public void save(@NonNull AppSettings settings) {
        preferences.edit()
                .putInt(KEY_THEME_MODE, settings.themeMode)
                .putBoolean(KEY_KILL_SWITCH, settings.killSwitchEnabled)
                .putBoolean(KEY_STRICT_KILL_SWITCH, settings.strictKillSwitchEnabled)
                .putBoolean(KEY_AUTO_BOOT, settings.autoConnectOnBoot)
                .putBoolean(KEY_AUTO_MOBILE, settings.autoConnectOnMobileData)
                .putBoolean(KEY_AUTO_TRUSTED_WIFI, settings.autoConnectOnTrustedWifi)
                .putString(KEY_TRUSTED_WIFI_CSV, settings.trustedWifiCsv == null ? "" : settings.trustedWifiCsv.trim())
                .putBoolean(KEY_ANALYTICS, settings.analyticsOptIn)
                .putBoolean(KEY_CRASH, settings.crashReportingOptIn)
                .putBoolean(KEY_DEBUG, settings.debugMode)
                .putBoolean(KEY_PREFER_IPV6, settings.preferIpv6)
                .putInt(KEY_DISCONNECT_MINUTES, settings.disconnectAfterMinutes)
                .putBoolean(KEY_ONBOARDING_COMPLETE, settings.onboardingComplete)
                .apply();
    }

    public void markOnboardingComplete() {
        preferences.edit().putBoolean(KEY_ONBOARDING_COMPLETE, true).apply();
    }
}
