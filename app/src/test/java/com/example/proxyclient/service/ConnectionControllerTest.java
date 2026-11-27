package com.example.proxyclient.service;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for ConnectionController state machine.
 *
 * These tests verify:
 * - Singleton pattern works correctly
 * - State transitions behave as expected
 * - Log buffering limits are enforced
 * - State querying methods return correct values
 *
 * Note: Uses Robolectric for Android framework mocking
 */
@RunWith(RobolectricTestRunner.class)
public class ConnectionControllerTest {

    private ConnectionController controller;

    @Before
    public void setUp() {
        // Get fresh instance for testing
        controller = ConnectionController.get();
        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test
    public void singletonReturnsSameInstance() {
        ConnectionController instance1 = ConnectionController.get();
        ConnectionController instance2 = ConnectionController.get();

        assertSame("Singleton should return same instance", instance1, instance2);
    }

    @Test
    public void initialState_isIdle() {
        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();

        assertNotNull("Snapshot should not be null", snapshot);
        assertEquals("Initial state should be IDLE", ConnectionState.IDLE, snapshot.state);
    }

    @Test
    public void updateState_changesStateCorrectly() {
        controller.updateState(ConnectionState.CONNECTED, "TestProfile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("State should be CONNECTED", ConnectionState.CONNECTED, snapshot.state);
        assertEquals("Profile name should match", "TestProfile", snapshot.currentProfileName);
        assertEquals("Detail should match", "Connected", snapshot.detail);
    }

    @Test
    public void canStartConnect_inIdleState_returnsTrue() {
        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        assertTrue("Should be able to start connect from IDLE state", controller.canStartConnect());
    }

    @Test
    public void canStartConnect_inConnectedState_returnsFalse() {
        controller.updateState(ConnectionState.CONNECTED, "Profile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        assertFalse("Should not be able to start connect when already connected", controller.canStartConnect());
    }

    @Test
    public void canStartConnect_inBusyState_returnsFalse() {
        controller.updateState(ConnectionState.PREPARING_VPN, "Profile", "Preparing", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        assertFalse("Should not be able to start connect while busy", controller.canStartConnect());
    }

    @Test
    public void setError_setsErrorState() {
        controller.setError("TestProfile", "Connection failed: timeout");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("State should be ERROR", ConnectionState.ERROR, snapshot.state);
        assertNotNull("Last error should not be null", snapshot.lastError);
        assertTrue("Error message should be preserved", snapshot.lastError.contains("timeout"));
    }

    @Test
    public void appendLog_addsLogLine() throws InterruptedException {
        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        final CountDownLatch latch = new CountDownLatch(1);

        LiveData<List<String>> logs = controller.getLogLines();
        Observer<List<String>> observer = new Observer<List<String>>() {
            @Override
            public void onChanged(List<String> logLines) {
                if (logLines != null && logLines.size() > 0) {
                    latch.countDown();
                }
            }
        };
        logs.observeForever(observer);

        controller.appendLog("Test log message");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        boolean success = latch.await(1, TimeUnit.SECONDS);
        assertTrue("Log should be added within timeout", success);

        List<String> logLines = controller.getLogLines().getValue();
        assertTrue("Log line should be present", logLines.contains("Test log message"));

        logs.removeObserver(observer);
    }

    @Test
    public void appendLog_sanitizesEngineNames() {
        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        controller.clearLogs();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.appendLog("tun2proxy engine started");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.appendLog("TUN2PROXY running");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.appendLog("Native state=2");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        List<String> logs = controller.getLogLines().getValue();
        assertNotNull("Logs should not be null", logs);

        // Verify sanitization occurred
        for (String log : logs) {
            assertFalse("Log should not contain 'tun2proxy'", log.toLowerCase().contains("tun2proxy"));
            assertTrue("Log should contain branded name", log.toLowerCase(java.util.Locale.ROOT).contains("torproxy"));
        }
    }

    @Test
    public void appendLog_emptyString_notAdded() {
        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        int initialSize = controller.getLogLines().getValue().size();

        controller.appendLog("");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.appendLog("   ");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.appendLog(null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        int finalSize = controller.getLogLines().getValue().size();
        assertEquals("Empty/null lines should not be added", initialSize, finalSize);
    }

    @Test
    public void updateStats_updatesByteCounters() {
        controller.updateState(ConnectionState.CONNECTED, "Profile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        controller.updateStats(1024, 2048);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("TX bytes should be updated", 1024, snapshot.txBytes);
        assertEquals("RX bytes should be updated", 2048, snapshot.rxBytes);
    }

    @Test
    public void connectedSinceEpochMs_setOnConnected() {
        long beforeConnect = System.currentTimeMillis();
        controller.updateState(ConnectionState.CONNECTED, "Profile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        long afterConnect = System.currentTimeMillis();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertTrue("Connected timestamp should be set", snapshot.connectedSinceEpochMs > 0);
        assertTrue("Connected timestamp should be after beforeConnect",
                snapshot.connectedSinceEpochMs >= beforeConnect);
        assertTrue("Connected timestamp should be before afterConnect",
                snapshot.connectedSinceEpochMs <= afterConnect);
    }

    @Test
    public void connectedSinceEpochMs_resetOnDisconnect() {
        controller.updateState(ConnectionState.CONNECTED, "Profile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.updateState(ConnectionState.IDLE, null, "Idle", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("Connected timestamp should be reset on disconnect", 0, snapshot.connectedSinceEpochMs);
    }

    @Test
    public void resetToIdle_clearsState() {
        controller.updateState(ConnectionState.CONNECTED, "Profile", "Connected", null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        controller.updateStats(1000, 2000);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        controller.resetToIdle();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("State should be IDLE", ConnectionState.IDLE, snapshot.state);
        assertNull("Profile name should be null", snapshot.currentProfileName);
    }

    @Test
    public void setError_withNullProfileName_works() {
        controller.setError(null, "Generic error");
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        ConnectionSnapshot snapshot = controller.getSnapshot().getValue();
        assertEquals("State should be ERROR", ConnectionState.ERROR, snapshot.state);
        assertNull("Profile name can be null", snapshot.currentProfileName);
    }
}
