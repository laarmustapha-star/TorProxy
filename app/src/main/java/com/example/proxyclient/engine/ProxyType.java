package com.example.proxyclient.engine;

public enum ProxyType {
    SOCKS5,
    HTTP;

    public static ProxyType fromRaw(String raw) {
        if (raw == null) {
            return SOCKS5;
        }
        if ("HTTP".equalsIgnoreCase(raw.trim())) {
            return HTTP;
        }
        return SOCKS5;
    }
}
