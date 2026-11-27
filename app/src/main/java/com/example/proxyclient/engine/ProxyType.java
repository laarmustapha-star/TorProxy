package com.example.proxyclient.engine;

public enum ProxyType {
    SOCKS5("SOCKS5", false, false),
    HTTP("HTTP", true, false),
    SOCKS5_TLS("SOCKS5 + TLS", false, true),
    HTTP_TLS("HTTP + TLS", true, true);

    public final String label;
    public final boolean http;
    public final boolean tls;

    ProxyType(String label, boolean http, boolean tls) {
        this.label = label;
        this.http = http;
        this.tls = tls;
    }

    public static ProxyType fromRaw(String raw) {
        if (raw != null) {
            String value = raw.trim();
            for (ProxyType type : values()) {
                if (type.name().equalsIgnoreCase(value) || type.label.equalsIgnoreCase(value)) return type;
            }
        }
        return SOCKS5;
    }
}
