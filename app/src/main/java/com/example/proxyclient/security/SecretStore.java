package com.example.proxyclient.security;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

public class SecretStore {

    private static final String FILE_NAME = "proxyclient_secrets";
    private static final String USERNAME_PREFIX = "secret.username.";
    private static final String PASSWORD_PREFIX = "secret.password.";

    private final SharedPreferences preferences;

    public SecretStore(Context context) {
        try {
            String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
            preferences = EncryptedSharedPreferences.create(
                    FILE_NAME,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            );
        } catch (Exception e) {
            throw new IllegalStateException("Unable to initialise encrypted secret store", e);
        }
    }

    public void saveCredentials(String profileId, @Nullable String username, @Nullable String password) {
        preferences.edit()
                .putString(USERNAME_PREFIX + profileId, username == null ? "" : username)
                .putString(PASSWORD_PREFIX + profileId, password == null ? "" : password)
                .apply();
    }

    @Nullable
    public String getUsername(String profileId) {
        return preferences.getString(USERNAME_PREFIX + profileId, "");
    }

    @Nullable
    public String getPassword(String profileId) {
        return preferences.getString(PASSWORD_PREFIX + profileId, "");
    }

    public void deleteCredentials(String profileId) {
        preferences.edit()
                .remove(USERNAME_PREFIX + profileId)
                .remove(PASSWORD_PREFIX + profileId)
                .apply();
    }
}
