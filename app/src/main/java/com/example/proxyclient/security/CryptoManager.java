package com.example.proxyclient.security;

import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.spec.KeySpec;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

public class CryptoManager {

    public static final int PBKDF2_ITERATIONS = 150000;
    private static final int KEY_LENGTH_BITS = 256;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int SALT_LENGTH_BYTES = 16;
    private static final int IV_LENGTH_BYTES = 12;

    private final SecureRandom secureRandom = new SecureRandom();

    public String encryptEnvelope(String plaintextJson, String passphrase) {
        try {
            byte[] salt = randomBytes(SALT_LENGTH_BYTES);
            byte[] iv = randomBytes(IV_LENGTH_BYTES);
            SecretKey key = deriveKey(passphrase, salt);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintextJson.getBytes(StandardCharsets.UTF_8));

            JSONObject root = new JSONObject();
            root.put("formatVersion", 1);
            root.put("cipher", "AES-256-GCM");

            JSONObject kdf = new JSONObject();
            kdf.put("name", "PBKDF2WithHmacSHA256");
            kdf.put("iterations", PBKDF2_ITERATIONS);
            kdf.put("saltB64", Base64.encodeToString(salt, Base64.NO_WRAP));
            root.put("kdf", kdf);

            root.put("ivB64", Base64.encodeToString(iv, Base64.NO_WRAP));
            root.put("payloadB64", Base64.encodeToString(ciphertext, Base64.NO_WRAP));
            return root.toString(2);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to encrypt export envelope", e);
        }
    }

    public String decryptEnvelope(String encryptedEnvelope, String passphrase) {
        try {
            JSONObject root = new JSONObject(encryptedEnvelope);
            JSONObject kdf = root.getJSONObject("kdf");

            byte[] salt = Base64.decode(kdf.getString("saltB64"), Base64.NO_WRAP);
            byte[] iv = Base64.decode(root.getString("ivB64"), Base64.NO_WRAP);
            byte[] ciphertext = Base64.decode(root.getString("payloadB64"), Base64.NO_WRAP);

            SecretKey key = deriveKey(passphrase, salt);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] plaintext = cipher.doFinal(ciphertext);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to decrypt import envelope", e);
        }
    }

    private SecretKey deriveKey(String passphrase, byte[] salt) throws Exception {
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        KeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
        byte[] keyBytes = factory.generateSecret(spec).getEncoded();
        return new SecretKeySpec(keyBytes, "AES");
    }

    private byte[] randomBytes(int size) {
        byte[] buffer = new byte[size];
        secureRandom.nextBytes(buffer);
        return buffer;
    }
}
