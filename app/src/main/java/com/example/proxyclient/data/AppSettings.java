package com.example.proxyclient.data;

public class AppSettings {

    public static final int THEME_SYSTEM = 0;
    public static final int THEME_DARK = 1;
    public static final int THEME_LIGHT = 2;

    public int themeMode = THEME_SYSTEM;
    public boolean killSwitchEnabled = true;
    public boolean strictKillSwitchEnabled = false;
    public boolean autoConnectOnBoot = false;
    public boolean autoConnectOnMobileData = false;
    public boolean autoConnectOnTrustedWifi = false;
    public String trustedWifiCsv = "";
    public boolean analyticsOptIn = false;
    public boolean crashReportingOptIn = false;
    public boolean debugMode = false;
    public boolean preferIpv6 = true;
    public int disconnectAfterMinutes = 0;
    public boolean onboardingComplete = false;

    public String[] trustedWifiList() {
        if (trustedWifiCsv == null || trustedWifiCsv.trim().isEmpty()) {
            return new String[0];
        }
        String[] raw = trustedWifiCsv.split(",");
        java.util.ArrayList<String> cleaned = new java.util.ArrayList<>();
        for (String item : raw) {
            if (item != null && !item.trim().isEmpty()) {
                cleaned.add(item.trim());
            }
        }
        return cleaned.toArray(new String[0]);
    }
}
