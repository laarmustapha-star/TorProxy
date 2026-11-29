package com.example.proxyclient.security;

import androidx.annotation.Nullable;

import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.util.SplitTunnelStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ProfileExportManager {

    private final CryptoManager cryptoManager;
    private final SecretStore secretStore;
    private final SplitTunnelStore splitTunnelStore;

    public ProfileExportManager(CryptoManager cryptoManager, SecretStore secretStore, SplitTunnelStore splitTunnelStore) {
        this.cryptoManager = cryptoManager;
        this.secretStore = secretStore;
        this.splitTunnelStore = splitTunnelStore;
    }

    public void exportProfiles(List<ProfileEntity> profiles, OutputStream outputStream, String passphrase) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("exportedAtEpochMs", System.currentTimeMillis());

            JSONArray array = new JSONArray();
            for (ProfileEntity entity : profiles) {
                JSONObject profile = new JSONObject();
                profile.put("id", entity.id);
                profile.put("name", entity.name);
                profile.put("proxyType", entity.proxyType);
                profile.put("host", entity.host);
                profile.put("tlsServerName", entity.tlsServerName);
                profile.put("port", entity.port);
                profile.put("authEnabled", entity.authEnabled);
                profile.put("dnsResolver", entity.dnsResolver);
                profile.put("forceIproyal", entity.forceIproyal);
                profile.put("udpGatewayEndpoint", entity.udpGatewayEndpoint);
                profile.put("autoReconnect", entity.autoReconnect);
                profile.put("splitTunnelMode", entity.splitTunnelMode);
                profile.put("createdAtEpochMs", entity.createdAtEpochMs);
                profile.put("updatedAtEpochMs", entity.updatedAtEpochMs);
                profile.put("lastUsed", entity.lastUsed);
                profile.put("username", nullable(secretStore.getUsername(entity.id)));
                profile.put("password", nullable(secretStore.getPassword(entity.id)));
                JSONArray allowed = new JSONArray();
                for (String value : splitTunnelStore.getAllowedPackages(entity.id)) {
                    allowed.put(value);
                }
                profile.put("allowedPackages", allowed);
                array.put(profile);
            }

            payload.put("profiles", array);
            String encrypted = cryptoManager.encryptEnvelope(payload.toString(), passphrase);
            outputStream.write(encrypted.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to export profiles", e);
        }
    }

    public List<ImportedProfile> importProfiles(InputStream inputStream, String passphrase) {
        try {
            StringBuilder builder = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line).append('\n');
            }

            String decryptedJson = cryptoManager.decryptEnvelope(builder.toString(), passphrase);
            JSONObject payload = new JSONObject(decryptedJson);
            JSONArray profiles = payload.getJSONArray("profiles");

            List<ImportedProfile> results = new ArrayList<>();
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject item = profiles.getJSONObject(i);
                ProfileEntity entity = new ProfileEntity();
                entity.id = item.optString("id");
                entity.name = item.optString("name");
                entity.proxyType = item.optString("proxyType", "SOCKS5");
                entity.host = item.optString("host");
                entity.tlsServerName = item.optString("tlsServerName", "");
                entity.port = item.optInt("port", 1080);
                entity.authEnabled = item.optBoolean("authEnabled", false);
                entity.dnsResolver = item.optString("dnsResolver", "1.1.1.1");
                entity.forceIproyal = item.optBoolean("forceIproyal", false);
                entity.udpGatewayEndpoint = item.optString("udpGatewayEndpoint", "");
                entity.autoReconnect = item.optBoolean("autoReconnect", false);
                entity.splitTunnelMode = item.optString("splitTunnelMode", entity.splitTunnelMode);
                entity.createdAtEpochMs = item.optLong("createdAtEpochMs", 0L);
                entity.updatedAtEpochMs = item.optLong("updatedAtEpochMs", 0L);
                entity.lastUsed = false;
                List<String> allowedPackages = new ArrayList<>();
                JSONArray allowed = item.optJSONArray("allowedPackages");
                if (allowed != null) {
                    for (int j = 0; j < allowed.length(); j++) {
                        String value = allowed.optString(j);
                        if (value != null && !value.trim().isEmpty()) {
                            allowedPackages.add(value);
                        }
                    }
                }
                results.add(new ImportedProfile(
                        entity,
                        item.optString("username", ""),
                        item.optString("password", ""),
                        allowedPackages
                ));
            }
            return results;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to import profiles", e);
        }
    }

    @Nullable
    private Object nullable(@Nullable String raw) {
        return raw == null ? "" : raw;
    }

    public static class ImportedProfile {
        public final ProfileEntity entity;
        public final String username;
        public final String password;
        public final List<String> allowedPackages;
        public final List<String> allowedApps;

        public ImportedProfile(ProfileEntity entity, String username, String password, List<String> allowedPackages) {
            this.entity = entity;
            this.username = username;
            this.password = password;
            List<String> packages = allowedPackages == null ? new ArrayList<>() : new ArrayList<>(allowedPackages);
            this.allowedPackages = packages;
            this.allowedApps = packages;
        }
    }
}
