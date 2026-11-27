package com.example.proxyclient.ui;

import android.os.Parcel;
import android.os.Parcelable;

import androidx.annotation.NonNull;

import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.util.SplitTunnelMode;

import java.util.ArrayList;
import java.util.UUID;

public class ProfileDraft implements Parcelable {

    public String id = UUID.randomUUID().toString();
    public String name = "";
    public String proxyType = "SOCKS5";
    public String host = "";
    public String tlsServerName = "";
    public String tlsFingerprint = "";
    public String port = "";
    public boolean authEnabled = false;
    public String username = "";
    public String password = "";
    public String dnsResolver = "1.1.1.1";
    public boolean forceIproyal;
    public String udpGatewayEndpoint = "";
    public boolean autoReconnect = false;
    public String splitTunnelMode = SplitTunnelMode.ALL_APPS;
    public long createdAtEpochMs = 0L;
    public long updatedAtEpochMs = 0L;
    public boolean lastUsed = true;
    public ArrayList<String> allowedApps = new ArrayList<>();

    public ProfileDraft() {
    }

    protected ProfileDraft(Parcel in) {
        id = in.readString();
        name = in.readString();
        proxyType = in.readString();
        host = in.readString();
        tlsServerName = in.readString();
        tlsFingerprint = in.readString();
        port = in.readString();
        authEnabled = in.readByte() != 0;
        username = in.readString();
        password = in.readString();
        dnsResolver = in.readString();
        udpGatewayEndpoint = in.readString();
        autoReconnect = in.readByte() != 0;
        splitTunnelMode = SplitTunnelMode.sanitize(in.readString());
        createdAtEpochMs = in.readLong();
        updatedAtEpochMs = in.readLong();
        lastUsed = in.readByte() != 0;
        allowedApps = new ArrayList<>();
        in.readStringList(allowedApps);
        forceIproyal = in.readByte() != 0;
    }

    public static final Creator<ProfileDraft> CREATOR = new Creator<ProfileDraft>() {
        @Override
        public ProfileDraft createFromParcel(Parcel in) {
            return new ProfileDraft(in);
        }

        @Override
        public ProfileDraft[] newArray(int size) {
            return new ProfileDraft[size];
        }
    };

    public static ProfileDraft defaults() {
        return new ProfileDraft();
    }

    public static ProfileDraft fromEntity(ProfileEntity entity, String username, String password) {
        ProfileDraft draft = new ProfileDraft();
        draft.id = entity.id;
        draft.name = entity.name;
        draft.proxyType = entity.proxyType;
        draft.host = entity.host;
        draft.tlsServerName = entity.tlsServerName;
        draft.tlsFingerprint = entity.tlsFingerprint;
        draft.port = String.valueOf(entity.port);
        draft.authEnabled = entity.authEnabled;
        draft.username = username == null ? "" : username;
        draft.password = password == null ? "" : password;
        draft.dnsResolver = entity.dnsResolver;
        draft.forceIproyal = entity.forceIproyal;
        draft.udpGatewayEndpoint = entity.udpGatewayEndpoint;
        draft.autoReconnect = entity.autoReconnect;
        draft.splitTunnelMode = SplitTunnelMode.sanitize(entity.splitTunnelMode);
        draft.createdAtEpochMs = entity.createdAtEpochMs;
        draft.updatedAtEpochMs = entity.updatedAtEpochMs;
        draft.lastUsed = entity.lastUsed;
        draft.allowedApps = new ArrayList<>();
        return draft;
    }

    public ProfileEntity toEntity() {
        ProfileEntity entity = new ProfileEntity();
        entity.id = id;
        entity.name = name == null ? "" : name.trim();
        entity.proxyType = proxyType == null ? "SOCKS5" : proxyType;
        entity.host = host == null ? "" : host.trim();
        entity.tlsFingerprint = tlsFingerprint == null ? "" : tlsFingerprint.trim();
        entity.tlsServerName = tlsServerName == null ? "" : tlsServerName.trim();
        entity.port = getPortOrDefault();
        entity.authEnabled = authEnabled;
        entity.dnsResolver = getDnsResolverOrDefault();
        entity.forceIproyal = forceIproyal;
        entity.udpGatewayEndpoint = getUdpGatewayEndpointOrDefault();
        entity.autoReconnect = autoReconnect;
        entity.splitTunnelMode = SplitTunnelMode.sanitize(splitTunnelMode);
        entity.createdAtEpochMs = createdAtEpochMs;
        entity.updatedAtEpochMs = updatedAtEpochMs;
        entity.lastUsed = true;
        return entity;
    }

    public int getPortOrDefault() {
        try {
            return Integer.parseInt(port);
        } catch (Exception ignored) {
            return 1080;
        }
    }

    @NonNull
    public String getDnsResolverOrDefault() {
        return dnsResolver == null || dnsResolver.trim().isEmpty() ? "1.1.1.1" : dnsResolver.trim();
    }

    @NonNull
    public String getUdpGatewayEndpointOrDefault() {
        String value = udpGatewayEndpoint == null ? "" : udpGatewayEndpoint.trim();
        if (value.isEmpty()) {
            return "";
        }
        if (!value.contains(":")) {
            return value + ":7300";
        }
        return value;
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(id);
        dest.writeString(name);
        dest.writeString(proxyType);
        dest.writeString(host);
        dest.writeString(tlsServerName);
        dest.writeString(tlsFingerprint);
        dest.writeString(port);
        dest.writeByte((byte) (authEnabled ? 1 : 0));
        dest.writeString(username);
        dest.writeString(password);
        dest.writeString(dnsResolver);
        dest.writeString(udpGatewayEndpoint);
        dest.writeByte((byte) (autoReconnect ? 1 : 0));
        dest.writeString(splitTunnelMode);
        dest.writeLong(createdAtEpochMs);
        dest.writeLong(updatedAtEpochMs);
        dest.writeByte((byte) (lastUsed ? 1 : 0));
        dest.writeStringList(allowedApps);
        dest.writeByte((byte)(forceIproyal ? 1 : 0));
    }
}
