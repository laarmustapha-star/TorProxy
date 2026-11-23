package com.example.proxyclient.service;

public enum ConnectionState {
    IDLE,
    VALIDATING,
    PREPARING_VPN,
    ESTABLISHING_TUN,
    STARTING_ENGINE,
    VERIFYING_DNS,
    CONNECTED,
    RECONNECTING,
    DEGRADED,
    DISCONNECTING,
    ERROR;

    public boolean isBusy() {
        return this == VALIDATING
                || this == PREPARING_VPN
                || this == ESTABLISHING_TUN
                || this == STARTING_ENGINE
                || this == VERIFYING_DNS
                || this == RECONNECTING
                || this == DISCONNECTING;
    }

    public boolean canDisconnect() { return isActive() && this != DISCONNECTING; }

    public boolean isActive() {
        return this == CONNECTED || this == DEGRADED || isBusy();
    }
}
