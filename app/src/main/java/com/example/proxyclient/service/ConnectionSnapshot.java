package com.example.proxyclient.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class ConnectionSnapshot {

    @NonNull
    public final ConnectionState state;
    @Nullable
    public final String currentProfileName;
    @Nullable
    public final String detail;
    @Nullable
    public final String lastError;
    public final long txBytes;
    public final long rxBytes;
    public final long connectedSinceEpochMs;

    public ConnectionSnapshot(
            @NonNull ConnectionState state,
            @Nullable String currentProfileName,
            @Nullable String detail,
            @Nullable String lastError,
            long txBytes,
            long rxBytes,
            long connectedSinceEpochMs
    ) {
        this.state = state;
        this.currentProfileName = currentProfileName;
        this.detail = detail;
        this.lastError = lastError;
        this.txBytes = txBytes;
        this.rxBytes = rxBytes;
        this.connectedSinceEpochMs = connectedSinceEpochMs;
    }

    public static ConnectionSnapshot idle() {
        return new ConnectionSnapshot(ConnectionState.IDLE, null, "Idle", null, 0L, 0L, 0L);
    }
}
