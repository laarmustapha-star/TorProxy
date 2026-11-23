package com.example.proxyclient.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public final class ProxyErrorMapper {

    private ProxyErrorMapper() {
    }

    @NonNull
    public static String toUserMessage(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "Connection failed. Check the profile and try again.";
        }
        String branded = raw.replace("tun2socks", "TorProxy engine").replace("tun2proxy", "TorProxy engine");
        String lower = branded.toLowerCase();
        if (lower.contains("ipv4")) {
            return "No usable IPv4 connection is available right now.";
        }
        if (lower.contains("dns")) {
            return "DNS verification failed. Check the DNS field or the network path.";
        }
        if (lower.contains("credential") || lower.contains("password") || lower.contains("auth")) {
            return "The server rejected the supplied credentials.";
        }
        if (lower.contains("timed out")) {
            return "The connection timed out before the proxy responded.";
        }
        if (lower.contains("unreachable") || lower.contains("refused")) {
            return "The proxy server could not be reached on this network.";
        }
        if (lower.contains("vpn interface")) {
            return "Android could not establish the VPN interface.";
        }
        if (lower.contains("native engine") || lower.contains("torproxy engine") || lower.contains("proxyengine")) {
            return "The TorProxy engine is unavailable on this build.";
        }
        return branded;
    }
}
