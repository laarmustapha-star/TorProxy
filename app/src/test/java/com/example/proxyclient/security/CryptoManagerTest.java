package com.example.proxyclient.security;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/**
 * Unit tests for CryptoManager.
 *
 * These tests verify:
 * - Encryption/decryption roundtrip works correctly
 * - Different passphrases produce different ciphertexts
 * - Wrong passphrase fails decryption appropriately
 * - JSON payloads are handled correctly
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CryptoManagerTest {

    private final CryptoManager cryptoManager = new CryptoManager();

    @Test
    public void encryptDecryptRoundtrip_returnsOriginalPayload() {
        String originalJson = "{\"test\": \"data\", \"number\": 123}";
        String passphrase = "securePassphrase123!";

        String encrypted = cryptoManager.encryptEnvelope(originalJson, passphrase);
        String decrypted = cryptoManager.decryptEnvelope(encrypted, passphrase);

        assertEquals("Decrypted payload should match original", originalJson, decrypted);
    }

    @Test
    public void encryptDecryptWithDifferentPassphrases_producesDifferentCiphertexts() {
        String originalJson = "{\"profile\": \"test\"}";
        String passphrase1 = "firstPassphrase456!";
        String passphrase2 = "secondPassphrase789!";

        String encrypted1 = cryptoManager.encryptEnvelope(originalJson, passphrase1);
        String encrypted2 = cryptoManager.encryptEnvelope(originalJson, passphrase2);

        assertNotEquals("Different passphrases should produce different ciphertexts",
                encrypted1, encrypted2);
    }

    @Test(expected = IllegalStateException.class)
    public void decryptWithWrongPassphrase_throwsException() {
        String originalJson = "{\"sensitive\": \"data\"}";
        String correctPassphrase = "correctPassphrase123!";
        String wrongPassphrase = "wrongPassphrase456!";

        String encrypted = cryptoManager.encryptEnvelope(originalJson, correctPassphrase);
        cryptoManager.decryptEnvelope(encrypted, wrongPassphrase); // Should throw
    }

    @Test
    public void encryptProfilePayload_structureIsValid() {
        String profileJson = "{\"id\": \"123\", \"name\": \"Test Profile\"}";
        String passphrase = "testPass789!";

        String encrypted = cryptoManager.encryptEnvelope(profileJson, passphrase);

        // Verify it's valid JSON with expected fields
        assertTrue("Encrypted output should contain formatVersion",
                encrypted.contains("formatVersion"));
        assertTrue("Encrypted output should contain cipher algorithm",
                encrypted.contains("AES-256-GCM"));
        assertTrue("Encrypted output should contain KDF info",
                encrypted.contains("PBKDF2WithHmacSHA256"));
        assertTrue("Encrypted output should contain salt",
                encrypted.contains("saltB64"));
        assertTrue("Encrypted output should contain IV",
                encrypted.contains("ivB64"));
        assertTrue("Encrypted output should contain payload",
                encrypted.contains("payloadB64"));
    }

    @Test
    public void pbkdf2Iterations_isExpectedValue() {
        // Security requirement: PBKDF2 iterations should be at least 100,000
        assertTrue("PBKDF2 iterations should be 150,000 for security",
                CryptoManager.PBKDF2_ITERATIONS >= 100000);
        assertEquals("PBKDF2 iterations should be exactly 150,000",
                150000, CryptoManager.PBKDF2_ITERATIONS);
    }

    @Test
    public void encryptEmptyPayload_returnsValidEnvelope() {
        String emptyJson = "";
        String passphrase = "emptyTestPass123!";

        String encrypted = cryptoManager.encryptEnvelope(emptyJson, passphrase);
        String decrypted = cryptoManager.decryptEnvelope(encrypted, passphrase);

        assertEquals("Empty payload should encrypt/decrypt correctly", emptyJson, decrypted);
    }

    @Test
    public void encryptLargePayload_succeeds() {
        // Create a payload larger than typical MTU
        StringBuilder largePayload = new StringBuilder();
        largePayload.append("{\n");
        for (int i = 0; i < 100; i++) {
            largePayload.append("  \"key").append(i).append("\": \"value").append(i).append("\",\n");
        }
        largePayload.append("  \"end\": \"true\"\n}");

        String passphrase = "largePayloadTest123!";
        String encrypted = cryptoManager.encryptEnvelope(largePayload.toString(), passphrase);
        String decrypted = cryptoManager.decryptEnvelope(encrypted, passphrase);

        assertEquals("Large payload should encrypt/decrypt correctly",
                largePayload.toString(), decrypted);
    }
}
