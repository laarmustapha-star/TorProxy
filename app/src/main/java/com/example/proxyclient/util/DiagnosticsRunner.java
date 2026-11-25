package com.example.proxyclient.util;

import android.content.Context;
import android.net.VpnService;

import androidx.annotation.NonNull;

import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.ui.ProfileDraft;

import java.util.ArrayList;
import java.util.List;

public final class DiagnosticsRunner {

    private DiagnosticsRunner() {
    }

    @NonNull
    public static Report run(@NonNull Context context,
                             @NonNull ProfileDraft draft,
                             @NonNull AppSettings settings) {
        List<Check> checks = new ArrayList<>();

        boolean hasIpv4 = NetworkUtils.hasIpv4Connectivity(context);
        checks.add(new Check("Network", hasIpv4 ? Level.PASS : Level.FAIL,
                hasIpv4 ? "IPv4 connectivity is available." : "No IPv4 connectivity detected. The tunnel cannot start yet.",
                hasIpv4 ? "" : "Join a working Wi‑Fi or mobile network, then retry."));

        String hostValidation = Validators.validateHost(draft.host);
        checks.add(new Check("Host", hostValidation == null ? Level.PASS : Level.FAIL,
                hostValidation == null ? "Proxy host format looks valid." : hostValidation,
                hostValidation == null ? "" : "Check the host spelling or use a reachable IP/domain."));

        String portValidation = Validators.validatePort(draft.port);
        checks.add(new Check("Port", portValidation == null ? Level.PASS : Level.FAIL,
                portValidation == null ? "Proxy port is inside the valid range." : portValidation,
                portValidation == null ? "" : "Use a port between 1 and 65535."));

        boolean dnsValid = "proxy".equals(draft.dnsResolver) || Validators.validateOptionalIpv4(draft.dnsResolver) == null;
        checks.add(new Check("DNS", dnsValid ? Level.PASS : Level.FAIL,
                dnsValid ? "DNS override is acceptable." : "DNS override must be a numeric IPv4 resolver or blank.",
                dnsValid ? "" : "Use a value like 1.1.1.1 or clear the field."));

        boolean vpnPermissionReady = VpnService.prepare(context) == null;
        checks.add(new Check("VPN permission", vpnPermissionReady ? Level.PASS : Level.WARN,
                vpnPermissionReady ? "VPN permission was already granted." : "VPN permission still needs user approval.",
                vpnPermissionReady ? "" : "Tap Connect once to approve the Android VPN dialog."));

        if (hasIpv4 && hostValidation == null && portValidation == null) {
            ProxyConnectionTester.Result result = ProxyConnectionTester.test(draft, 8_000);
            checks.add(new Check("Proxy reachability",
                    result.available ? Level.PASS : Level.FAIL,
                    result.message,
                    result.available ? "" : mapFix(result.message)));
        } else {
            checks.add(new Check("Proxy reachability", Level.WARN,
                    "Skipped until host, port, and network checks pass.",
                    "Correct the profile first, then rerun diagnostics."));
        }

        boolean ignoringBattery = NetworkUtils.isIgnoringBatteryOptimizations(context);
        checks.add(new Check("Battery protection", ignoringBattery ? Level.PASS : Level.WARN,
                ignoringBattery ? "Battery optimisation is already disabled for the app." : "Battery optimisation may interrupt background reconnects.",
                ignoringBattery ? "" : "Open battery settings and exclude the app for longer sessions."));

        boolean lockdownReady = !settings.killSwitchEnabled || settings.strictKillSwitchEnabled;
        checks.add(new Check("Leak protection", settings.killSwitchEnabled ? (lockdownReady ? Level.PASS : Level.WARN) : Level.WARN,
                settings.killSwitchEnabled
                        ? (settings.strictKillSwitchEnabled
                            ? "Strict leak guard is enabled. Pair it with system Always-on VPN for the strongest protection."
                            : "Standard leak guard is enabled."
                        )
                        : "Leak guard is turned off.",
                settings.killSwitchEnabled
                        ? "For true platform-level blocking, enable Always-on VPN and Block connections without VPN in Android VPN settings."
                        : "Turn on leak guard in Settings before production use."));

        int failures = 0;
        int warnings = 0;
        for (Check check : checks) {
            if (check.level == Level.FAIL) {
                failures++;
            } else if (check.level == Level.WARN) {
                warnings++;
            }
        }
        String summary;
        if (failures > 0) {
            summary = failures + " blocking issue(s) found. Fix them before saving or connecting.";
        } else if (warnings > 0) {
            summary = warnings + " warning(s) found. The profile can work, but protection or reliability may be reduced.";
        } else {
            summary = "All core checks passed. This profile is ready for connection testing.";
        }
        return new Report(summary, checks);
    }

    @NonNull
    private static String mapFix(@NonNull String message) {
        String lower = message.toLowerCase();
        if (lower.contains("timed out")) {
            return "Check whether the server is online, the port is open, and the network allows the connection.";
        }
        if (lower.contains("auth") || lower.contains("credential") || lower.contains("password")) {
            return "Review the username and password, then test again.";
        }
        if (lower.contains("refused") || lower.contains("unreachable")) {
            return "Confirm the host and port, then make sure the server is listening.";
        }
        return "Review the host, port, and credentials, then retry the test.";
    }

    public enum Level {
        PASS,
        WARN,
        FAIL
    }

    public static final class Check {
        public final String title;
        public final Level level;
        public final String detail;
        public final String action;

        public Check(String title, Level level, String detail, String action) {
            this.title = title;
            this.level = level;
            this.detail = detail;
            this.action = action;
        }
    }

    public static final class Report {
        public final String summary;
        public final List<Check> checks;

        public Report(String summary, List<Check> checks) {
            this.summary = summary;
            this.checks = checks;
        }
    }
}
