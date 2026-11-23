package com.example.proxyclient.security;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.security.crypto.EncryptedSharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for SecretStore credential storage.
 *
 * These tests verify:
 * - Credentials are saved and retrieved correctly
 * - Null values are handled appropriately
 * - Delete operations work correctly
 * - Different profiles are isolated
 *
 * Note: Uses Robolectric for Android framework mocking
 */
@RunWith(RobolectricTestRunner.class)
public class SecretStoreTest {

    private SecretStore secretStore;
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        secretStore = new SecretStore(context);
    }

    @Test
    public void saveAndRetrieveCredentials_returnsCorrectValues() {
        String profileId = "test-profile-123";
        String username = "testuser";
        String password = "testpass123!";

        secretStore.saveCredentials(profileId, username, password);

        assertEquals("Username should match", username, secretStore.getUsername(profileId));
        assertEquals("Password should match", password, secretStore.getPassword(profileId));
    }

    @Test
    public void saveNullCredentials_storesEmptyString() {
        String profileId = "test-profile-null";

        secretStore.saveCredentials(profileId, null, null);

        assertEquals("Null username should be stored as empty string", "", secretStore.getUsername(profileId));
        assertEquals("Null password should be stored as empty string", "", secretStore.getPassword(profileId));
    }

    @Test
    public void deleteCredentials_removesStoredValues() {
        String profileId = "test-profile-delete";
        secretStore.saveCredentials(profileId, "user", "pass");

        secretStore.deleteCredentials(profileId);

        assertEquals("Username should be empty after delete", "", secretStore.getUsername(profileId));
        assertEquals("Password should be empty after delete", "", secretStore.getPassword(profileId));
    }

    @Test
    public void differentProfiles_areIsolated() {
        String profile1 = "profile-1";
        String profile2 = "profile-2";

        secretStore.saveCredentials(profile1, "user1", "pass1");
        secretStore.saveCredentials(profile2, "user2", "pass2");

        assertEquals("Profile 1 username should be isolated", "user1", secretStore.getUsername(profile1));
        assertEquals("Profile 2 username should be isolated", "user2", secretStore.getUsername(profile2));
        assertEquals("Profile 1 password should be isolated", "pass1", secretStore.getPassword(profile1));
        assertEquals("Profile 2 password should be isolated", "pass2", secretStore.getPassword(profile2));
    }

    @Test
    public void updateCredentials_overwritesPreviousValues() {
        String profileId = "test-profile-update";

        secretStore.saveCredentials(profileId, "olduser", "oldpass");
        secretStore.saveCredentials(profileId, "newuser", "newpass");

        assertEquals("Username should be updated", "newuser", secretStore.getUsername(profileId));
        assertEquals("Password should be updated", "newpass", secretStore.getPassword(profileId));
    }

    @Test
    public void getCredentialsForNonExistentProfile_returnsEmptyString() {
        String nonExistentProfile = "does-not-exist";

        String username = secretStore.getUsername(nonExistentProfile);
        String password = secretStore.getPassword(nonExistentProfile);

        assertEquals("Non-existent profile username should be empty string", "", username);
        assertEquals("Non-existent profile password should be empty string", "", password);
    }

    @Test
    public void specialCharactersInCredentials_arePreserved() {
        String profileId = "test-special-chars";
        String username = "user@example.com";
        String password = "p@$$w0rd!#$%&'*+/=?^_`{|}~";

        secretStore.saveCredentials(profileId, username, password);

        assertEquals("Special characters in username should be preserved", username, secretStore.getUsername(profileId));
        assertEquals("Special characters in password should be preserved", password, secretStore.getPassword(profileId));
    }

    @Test
    public void longCredentials_arePreserved() {
        String profileId = "test-long-credentials";
        StringBuilder longPassword = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            longPassword.append("verylongpasswordstring");
        }

        secretStore.saveCredentials(profileId, "user", longPassword.toString());

        assertEquals("Long password should be preserved", longPassword.toString(), secretStore.getPassword(profileId));
    }
}
