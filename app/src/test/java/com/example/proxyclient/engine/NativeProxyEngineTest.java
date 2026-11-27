package com.example.proxyclient.engine;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/**
 * Unit tests for NativeProxyEngine error handling.
 *
 * These tests verify:
 * - Error codes have human-readable messages
 * - Error code constants are properly defined
 * - Error message mapping covers all defined error codes
 *
 * Note: These tests do not require the native library to be loaded
 * as they only test the Java-side error handling logic.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class NativeProxyEngineTest {

    @Test
    public void errorCodes_areUnique() {
        // Verify all error codes are distinct
        assertNotEquals("ERROR_LIBRARY_NOT_LOADED should be unique",
                NativeProxyEngine.ERROR_LIBRARY_NOT_LOADED, NativeProxyEngine.ERROR_NULL_HANDLE);
        assertNotEquals("ERROR_NULL_HANDLE should be unique",
                NativeProxyEngine.ERROR_NULL_HANDLE, NativeProxyEngine.ERROR_INVALID_CONFIG_JSON);
        assertNotEquals("ERROR_INVALID_CONFIG_JSON should be unique",
                NativeProxyEngine.ERROR_INVALID_CONFIG_JSON, NativeProxyEngine.ERROR_CONFIG_PARSE_FAILED);
        assertNotEquals("ERROR_CONFIG_PARSE_FAILED should be unique",
                NativeProxyEngine.ERROR_CONFIG_PARSE_FAILED, NativeProxyEngine.ERROR_ENGINE_ALREADY_RUNNING);
        assertNotEquals("ERROR_ENGINE_ALREADY_RUNNING should be unique",
                NativeProxyEngine.ERROR_ENGINE_ALREADY_RUNNING, NativeProxyEngine.ERROR_INVALID_PROXY_URL);
        assertNotEquals("ERROR_INVALID_PROXY_URL should be unique",
                NativeProxyEngine.ERROR_INVALID_PROXY_URL, NativeProxyEngine.ERROR_INVALID_DNS_RESOLVER);
    }

    @Test
    public void getErrorMessage_libraryNotLoaded_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_LIBRARY_NOT_LOADED);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention library",
                message.toLowerCase().contains("library"));
    }

    @Test
    public void getErrorMessage_nullHandle_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_NULL_HANDLE);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention handle",
                message.toLowerCase().contains("handle"));
    }

    @Test
    public void getErrorMessage_invalidConfigJson_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_INVALID_CONFIG_JSON);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention configuration",
                message.toLowerCase().contains("configuration") || message.toLowerCase().contains("config"));
    }

    @Test
    public void getErrorMessage_configParseFailed_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_CONFIG_PARSE_FAILED);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention parse or configuration",
                message.toLowerCase().contains("parse") || message.toLowerCase().contains("configuration"));
    }

    @Test
    public void getErrorMessage_engineAlreadyRunning_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_ENGINE_ALREADY_RUNNING);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention running",
                message.toLowerCase().contains("running"));
    }

    @Test
    public void getErrorMessage_invalidProxyUrl_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_INVALID_PROXY_URL);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention proxy URL",
                message.toLowerCase().contains("proxy") && message.toLowerCase().contains("url"));
    }

    @Test
    public void getErrorMessage_invalidDnsResolver_returnsCorrectMessage() {
        String message = NativeProxyEngine.getErrorMessage(NativeProxyEngine.ERROR_INVALID_DNS_RESOLVER);
        assertNotNull("Error message should not be null", message);
        assertTrue("Error message should mention DNS resolver",
                message.toLowerCase().contains("dns") && message.toLowerCase().contains("resolver"));
    }

    @Test
    public void getErrorMessage_successCode_returnsNull() {
        String message = NativeProxyEngine.getErrorMessage(0);
        assertNull("Success code (0) should return null message", message);
    }

    @Test
    public void getErrorMessage_unknownCode_returnsGenericMessage() {
        String message = NativeProxyEngine.getErrorMessage(-999);
        assertNotNull("Unknown error code should return non-null message", message);
        assertTrue("Unknown error message should contain 'unknown' or code",
                message.toLowerCase().contains("unknown") || message.contains("-999"));
    }

    @Test
    public void errorCodes_areNegative() {
        // All error codes should be negative (non-zero) values
        assertTrue("ERROR_LIBRARY_NOT_LOADED should be negative",
                NativeProxyEngine.ERROR_LIBRARY_NOT_LOADED < 0);
        assertTrue("ERROR_NULL_HANDLE should be negative",
                NativeProxyEngine.ERROR_NULL_HANDLE < 0);
        assertTrue("ERROR_INVALID_CONFIG_JSON should be negative",
                NativeProxyEngine.ERROR_INVALID_CONFIG_JSON < 0);
        assertTrue("ERROR_CONFIG_PARSE_FAILED should be negative",
                NativeProxyEngine.ERROR_CONFIG_PARSE_FAILED < 0);
        assertTrue("ERROR_ENGINE_ALREADY_RUNNING should be negative",
                NativeProxyEngine.ERROR_ENGINE_ALREADY_RUNNING < 0);
        assertTrue("ERROR_INVALID_PROXY_URL should be negative",
                NativeProxyEngine.ERROR_INVALID_PROXY_URL < 0);
        assertTrue("ERROR_INVALID_DNS_RESOLVER should be negative",
                NativeProxyEngine.ERROR_INVALID_DNS_RESOLVER < 0);
    }

    @Test
    public void libraryNotLoaded_byDefault() {
        // In unit test environment without native library, this should be false
        // Note: This test behavior depends on test environment setup
        boolean loaded = NativeProxyEngine.isLibraryLoaded();
        // Just verify the method doesn't throw
        assertFalse("Library should not be loaded in unit test environment", loaded);
    }
}
