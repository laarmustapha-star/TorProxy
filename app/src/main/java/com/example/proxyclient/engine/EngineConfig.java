package com.example.proxyclient.engine;

import com.example.proxyclient.BuildConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

public class EngineConfig {

    public static final String VPN_VIRTUAL_DNS_IP = "198.18.0.1";
    public static final String COMPAT_GENERIC = "generic";
    public static final String COMPAT_DATAIMPULSE = "dataimpulse";
    public static volatile long traceSession;
    public static void trace(String event) {
        android.util.Log.i("TorProxyTrace", "TPTRACE sid=" + traceSession + " " + event);
    }
    public static final String COMPAT_IPROYAL = "iproyal";

    private final boolean forceIproyal;
    public final ProxyType proxyType;
    public final String host;
    public final String tlsServerName;
    public final String tlsFingerprint;
    public final int port;
    public final boolean authEnabled;
    public final String username;
    public final String password;
    public final String dnsResolver;
    public final String udpGatewayEndpoint;
    public final int mtu;
    public final int connectTimeoutMs;
    public final int tcpTimeoutMs;
    public final String logLevel;
    public final boolean ipv6Enabled;

    public EngineConfig(
            ProxyType proxyType,
            String host,
            int port,
            boolean authEnabled,
            String username,
            String password,
            String dnsResolver,
            String udpGatewayEndpoint,
            int mtu,
            int connectTimeoutMs,
            int tcpTimeoutMs,
            String logLevel
    ) {
        this(proxyType, host, port, authEnabled, username, password, dnsResolver,
                udpGatewayEndpoint, mtu, connectTimeoutMs, tcpTimeoutMs, logLevel, false);
    }

    public EngineConfig(ProxyType proxyType, String host, int port, boolean authEnabled,
                        String username, String password, String dnsResolver,
                        String udpGatewayEndpoint, int mtu, int connectTimeoutMs,
                        int tcpTimeoutMs, String logLevel, boolean ipv6Enabled) {
        this(proxyType, host, port, authEnabled, username, password, dnsResolver, udpGatewayEndpoint,
                mtu, connectTimeoutMs, tcpTimeoutMs, logLevel, ipv6Enabled, false);
    }

    public EngineConfig(ProxyType proxyType, String host, int port, boolean authEnabled,
                        String username, String password, String dnsResolver,
                        String udpGatewayEndpoint, int mtu, int connectTimeoutMs,
                        int tcpTimeoutMs, String logLevel, boolean ipv6Enabled, boolean forceIproyal) {
        this(proxyType, host, port, authEnabled, username, password, dnsResolver, udpGatewayEndpoint,
                mtu, connectTimeoutMs, tcpTimeoutMs, logLevel, ipv6Enabled, forceIproyal, "", "");
    }

    public EngineConfig(ProxyType proxyType, String host, int port, boolean authEnabled,
                        String username, String password, String dnsResolver,
                        String udpGatewayEndpoint, int mtu, int connectTimeoutMs,
                        int tcpTimeoutMs, String logLevel, boolean ipv6Enabled,
                        boolean forceIproyal, String tlsServerName, String tlsFingerprint) {
        this.tlsFingerprint = tlsFingerprint;
        this.tlsServerName = tlsServerName;
        this.forceIproyal = forceIproyal;
        this.proxyType = proxyType;
        this.host = host;
        this.port = port;
        this.authEnabled = authEnabled;
        this.username = username;
        this.password = password;
        this.dnsResolver = dnsResolver;
        this.udpGatewayEndpoint = udpGatewayEndpoint;
        this.mtu = mtu;
        this.connectTimeoutMs = connectTimeoutMs;
        this.tcpTimeoutMs = tcpTimeoutMs;
        this.logLevel = logLevel;
        this.ipv6Enabled = ipv6Enabled && !usesIproyalSocksCompatibility();
    }

    // Restrict compatibility policy to provider-owned DNS names. A port or
    // credential substring must not change another provider's SOCKS behavior.
    public boolean usesIproyalSocksCompatibility() {
        return usesIproyalSocksCompatibility(proxyType, host, forceIproyal);
    }

    public static boolean usesIproyalSocksCompatibility(ProxyType proxyType, String host, boolean forceIproyal) {
        String value = safeLower(host);
        if (value.endsWith(".")) value = value.substring(0, value.length() - 1);
        return proxyType == ProxyType.SOCKS5
                && ((BuildConfig.DEBUG && forceIproyal) || value.equals("iproyal.com") || value.endsWith(".iproyal.com"));
    }

    public String compatibilityProfile() {
        if (usesIproyalSocksCompatibility()) return COMPAT_IPROYAL;
        if (!proxyType.http) {
            return COMPAT_GENERIC;
        }

        String hostValue = safeLower(host);
        String usernameValue = safeLower(username);
        String passwordValue = safeLower(password);

        if (hostValue.contains("iproyal")
                || hostValue.contains("geo.iproyal.com")
                || hostValue.contains("api.iproyal.com")
                || port == 12321
                || passwordValue.contains("_country-")
                || passwordValue.contains("_city-")
                || passwordValue.contains("_session-")
                || passwordValue.contains("_lifetime-")) {
            return COMPAT_IPROYAL;
        }

        if (hostValue.contains("dataimpulse")
                || usernameValue.contains("__")
                || usernameValue.contains("sessttl.")
                || usernameValue.contains("country.")
                || usernameValue.contains("city.")
                || usernameValue.contains("state.")
                || usernameValue.contains("zip.")) {
            return COMPAT_DATAIMPULSE;
        }

        return COMPAT_GENERIC;
    }

    public String resolvedDnsMode() {
        if (proxyType.tls) return "virtual";
        // Answer DNS inside the TUN and pass the hostname to HTTP CONNECT.
        // Direct mode requires a bypass route; OverTcp requires upstream port 53.
        if ("proxy".equals(dnsResolver) || proxyType.http || usesIproyalSocksCompatibility()) {
            return "virtual";
        }
        return "over-tcp";
    }

    public boolean usesVirtualDns() {
        return "virtual".equals(resolvedDnsMode());
    }

    public boolean usesDirectDns() {
        return "direct".equals(resolvedDnsMode());
    }

    public String requestedUdpPolicy() {
        if (proxyType.tls) return "drop";
        if (proxyType.http) {
            return "drop";
        }
        if (!getUdpGatewayServerSafe().isEmpty()) return "udpgw";
        return usesIproyalSocksCompatibility() ? "drop" : "proxy";
    }

    public String vpnDnsServer() {
        // An IPv4 stub avoids implicitly allowing uncaptured IPv6 traffic when
        // the upstream DNS resolver is IPv6. Native maps the stub to that resolver.
        return usesDirectDns() ? getDnsResolverSafe() : VPN_VIRTUAL_DNS_IP;
    }

    public String toJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("traceSession",traceSession);
            json.put("proxyUrl", buildProxyUrl());
            json.put("requireProxyTls", proxyType.tls);
            json.put("proxyScheme", proxyType.http ? "http" : "socks5");
            String endpoint = host == null ? "" : host.trim();
            json.put("proxyHost", endpoint);
            if (proxyType.tls) {
                json.put("proxyTlsFingerprint", com.example.proxyclient.util.ProxyCertificatePin.normalize(tlsFingerprint));
                json.put("proxyTlsServerName",
                        com.example.proxyclient.util.Validators.tlsIdentity(endpoint, tlsServerName));
            }
            json.put("proxyPort", port);
            json.put("authEnabled", authEnabled);
            json.put("proxyUsername", !authEnabled || username == null ? "" : username);
            json.put("proxyPassword", !authEnabled || password == null ? "" : password);
            json.put("compatProfile", compatibilityProfile());
            json.put("udpPolicy", requestedUdpPolicy());
            json.put("udpgwServer", proxyType.tls || proxyType.http ? "" : getUdpGatewayServerSafe());
            json.put("udpgwConnections", 5);
            json.put("udpgwKeepaliveSeconds", 30);
            json.put("dnsMode", resolvedDnsMode());
            json.put("dnsResolver", getDnsResolverSafe());
            json.put("ipv6Enabled", ipv6Enabled);
            json.put("mtu", mtu);
            json.put("connectTimeoutMs", connectTimeoutMs);
            json.put("tcpTimeoutMs", tcpTimeoutMs);
            json.put("logLevel", logLevel);
            return json.toString();
        } catch (JSONException e) {
            throw new IllegalStateException("Unable to build engine config JSON", e);
        }
    }

    public String buildProxyUrl() {
        String scheme = proxyType.http ? "http" : "socks5";
        StringBuilder builder = new StringBuilder();
        builder.append(scheme).append("://");
        // Keep credentials out of every URL. Native receives the original bytes
        // through explicit fields, governed only by authEnabled.
        builder.append(formatHost(host)).append(":").append(port);
        return builder.toString();
    }

    private String getDnsResolverSafe() {
        String value = dnsResolver == null ? "" : dnsResolver.trim();
        if (value.isEmpty() || "proxy".equals(value)) return "1.1.1.1";
        if (value.startsWith("[")) {
            int closing = value.indexOf(']');
            if (closing < 0 || (!value.substring(closing + 1).isEmpty()
                    && !":53".equals(value.substring(closing + 1)))) {
                throw new IllegalArgumentException("DNS resolver must use port 53");
            }
            return value.substring(1, closing);
        }
        if (value.indexOf(':') == value.lastIndexOf(':') && value.contains(":")) {
            if (!value.endsWith(":53")) throw new IllegalArgumentException("DNS resolver must use port 53");
            return value.substring(0, value.length() - 3);
        }
        return value;
    }

    private String getUdpGatewayServerSafe() {
        String value = udpGatewayEndpoint == null ? "" : udpGatewayEndpoint.trim();
        if (value.isEmpty()) {
            return "";
        }
        if (!value.contains(":")) {
            return value + ":7300";
        }
        return value;
    }

    private String formatHost(String rawHost) {
        String value = rawHost == null ? "" : rawHost.trim();
        if (value.contains(":") && !value.startsWith("[") && !value.endsWith("]")) {
            return "[" + value + "]";
        }
        return value;
    }

    private static String safeLower(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.US);
    }
}
