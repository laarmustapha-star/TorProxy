package com.example.proxyclient.data;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import com.example.proxyclient.util.SplitTunnelMode;

@Entity(tableName = "profiles")
public class ProfileEntity {

    @PrimaryKey
    @NonNull
    public String id;

    @NonNull
    public String name = "";

    @NonNull
    public String proxyType = "SOCKS5";

    @NonNull
    public String host = "";

    @NonNull
    @androidx.room.ColumnInfo(defaultValue = "''")
    public String tlsServerName = "";

    @androidx.annotation.NonNull
    @androidx.room.ColumnInfo(defaultValue = "''")
    public String tlsFingerprint = "";

    public int port = 1080;

    public boolean authEnabled = false;

    @NonNull
    public String dnsResolver = "1.1.1.1";

    @NonNull
    public String udpGatewayEndpoint = "";

    @androidx.room.ColumnInfo(defaultValue = "0")
    public boolean forceIproyal;

    public boolean autoReconnect = false;

    @NonNull
    public String splitTunnelMode = SplitTunnelMode.ALL_APPS;

    public long createdAtEpochMs = 0L;

    public long updatedAtEpochMs = 0L;

    public boolean lastUsed = false;
}
