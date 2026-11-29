package com.example.proxyclient.service;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.example.proxyclient.ui.ProfileDraft;
import com.example.proxyclient.util.ProxyErrorMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class ConnectionController {

    private static volatile ConnectionController INSTANCE;
    private static final int MAX_LOG_LINES = 20;
    private static final int MAX_TRAFFIC_EVENTS = 120;
    private static final int MAX_TRAFFIC_PER_APP = 20;
    private static final long CONNECT_REQUEST_DEBOUNCE_MS = 3_000L;
    private static final long DUPLICATE_LOG_SUPPRESS_MS = 1_500L;

    private ConnectionSnapshot currentSnapshot = ConnectionSnapshot.idle();
    private final MutableLiveData<ConnectionSnapshot> snapshotLiveData = new MutableLiveData<>(ConnectionSnapshot.idle());
    private final MutableLiveData<List<String>> logLinesLiveData = new MutableLiveData<>(new ArrayList<>());
    public static final class LogEvent {
        public final long timestamp;
        public final ConnectionState state;
        public final String trafficKind;
        public final String target;
        public final String appPackage;
        public final int dnsType;
        private LogEvent(ConnectionState state) {
            this(state, null, null, null, 0);
        }
        private LogEvent(ConnectionState state, String trafficKind, String target,
                         String appPackage, int dnsType) {
            this.trafficKind = trafficKind;
            this.target = target;
            this.appPackage = appPackage;
            this.dnsType = dnsType;
            this.timestamp = System.currentTimeMillis();
            this.state = state;
        }
    }

    private final MutableLiveData<List<LogEvent>> events = new MutableLiveData<>(new ArrayList<>());
    private final ArrayDeque<LogEvent> eventBuffer = new ArrayDeque<>();

    private static final java.util.regex.Pattern TRAFFIC =
            java.util.regex.Pattern.compile("(DNS_LOCAL|DNS_UPSTREAM|PROXY_UNREACHABLE|HANDSHAKE_FAILED|TUNNEL_ACCEPTED)[|]([A-Za-z0-9._:\\[\\]-]{1,260})[|]([0-9]{1,5})");

    public synchronized void recordTraffic(String value, String appPackage) {
        if (value == null || value.length() > 300) return;
        java.util.regex.Matcher event = TRAFFIC.matcher(value);
        if (!event.matches()) return;
        int dnsType = Integer.parseInt(event.group(3));
        if (dnsType > 65535) return;
        int trafficCount = 0;
        int appCount = 0;
        LogEvent oldestTraffic = null;
        LogEvent oldestApp = null;
        for (LogEvent previous : eventBuffer) {
            if (previous.trafficKind == null) continue;
            if (trafficCount++ == 0) oldestTraffic = previous;
            if (java.util.Objects.equals(appPackage, previous.appPackage)) {
                if (appCount++ == 0) oldestApp = previous;
            }
        }
        if (appCount >= MAX_TRAFFIC_PER_APP) eventBuffer.remove(oldestApp);
        else if (trafficCount >= MAX_TRAFFIC_EVENTS) eventBuffer.remove(oldestTraffic);
        eventBuffer.addLast(new LogEvent(null, event.group(1), event.group(2), appPackage, dnsType));
        events.postValue(new ArrayList<>(eventBuffer));
    }

    public LiveData<List<LogEvent>> getEvents() {
        return events;
    }

    private final ArrayDeque<String> logBuffer = new ArrayDeque<>();
    private long lastConnectRequestElapsedMs = 0L;
    private long lastLogElapsedMs = 0L;
    private String lastLogLine = null;

    private ConnectionController() {
    }

    public static ConnectionController get() {
        if (INSTANCE == null) {
            synchronized (ConnectionController.class) {
                if (INSTANCE == null) {
                    INSTANCE = new ConnectionController();
                }
            }
        }
        return INSTANCE;
    }

    public synchronized ConnectionSnapshot getCurrentSnapshot() {
        return currentSnapshot;
    }

    private static boolean isStartupState(ConnectionState state) {
        switch (state) {
            case VALIDATING:
            case PREPARING_VPN:
            case ESTABLISHING_TUN:
            case STARTING_ENGINE:
            case VERIFYING_DNS:
                return true;
            default:
                return false;
        }
    }

    private void publishSnapshot(ConnectionSnapshot snapshot) {
        // LiveData.postValue is asynchronous. Stats must not copy an older
        // delivered CONNECTED state over a pending offline/error update.
        if (currentSnapshot.state != snapshot.state
                && !(isStartupState(currentSnapshot.state) && isStartupState(snapshot.state))) {
            int sessionCount = 0;
            LogEvent oldestSession = null;
            for (LogEvent event : eventBuffer) {
                if (event.trafficKind == null && sessionCount++ == 0) oldestSession = event;
            }
            if (sessionCount >= MAX_LOG_LINES) eventBuffer.remove(oldestSession);
            eventBuffer.addLast(new LogEvent(snapshot.state));
            events.postValue(new ArrayList<>(eventBuffer));
        }
        currentSnapshot = snapshot;
        snapshotLiveData.postValue(snapshot);
    }

    public LiveData<ConnectionSnapshot> getSnapshot() {
        return snapshotLiveData;
    }

    public LiveData<List<String>> getLogLines() {
        return logLinesLiveData;
    }

    public synchronized boolean canStartConnect() {
        ConnectionSnapshot snapshot = currentSnapshot;
        return snapshot == null || !snapshot.state.isActive();
    }

    public synchronized void requestConnect(Context context, ProfileDraft draft) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastConnectRequestElapsedMs < CONNECT_REQUEST_DEBOUNCE_MS) {
            appendLog("Ignored rapid repeated connect request.");
            return;
        }
        if (!canStartConnect()) {
            appendLog("Ignored duplicate connect request.");
            return;
        }
        lastConnectRequestElapsedMs = now;
        updateState(ConnectionState.VALIDATING, draft.name, "Validating profile", null);
        Intent intent = ProxyVpnService.createConnectIntent(context, draft);
        ContextCompat.startForegroundService(context, intent);
    }

    public synchronized void requestDisconnect(Context context) {
        ConnectionSnapshot snapshot = currentSnapshot;
        if (snapshot != null && snapshot.state == ConnectionState.DISCONNECTING) {
            return;
        }
        com.example.proxyclient.engine.EngineConfig.trace("CONTROLLER_DISCONNECT");
        updateState(ConnectionState.DISCONNECTING,
                snapshot != null ? snapshot.currentProfileName : null,
                "Disconnecting",
                null);
        try {
            if (context.startService(ProxyVpnService.createDisconnectIntent(context)) == null)
                throw new IllegalStateException("Service unavailable");
        } catch (RuntimeException failure) {
            updateState(ConnectionState.DEGRADED, snapshot == null ? null : snapshot.currentProfileName,
                    "Disconnect request was not delivered", "Tap Disconnect to retry.");
        }
    }

    public synchronized void updateState(ConnectionState state,
                                         @Nullable String profileName,
                                         @Nullable String detail,
                                         @Nullable String lastError) {
        ConnectionSnapshot previous = currentSnapshot;
        long tx = previous != null ? previous.txBytes : 0L;
        long rx = previous != null ? previous.rxBytes : 0L;
        long connectedSince = previous != null ? previous.connectedSinceEpochMs : 0L;
        if (state == ConnectionState.CONNECTED && connectedSince == 0L) {
            connectedSince = System.currentTimeMillis();
        } else if (state == ConnectionState.IDLE || state == ConnectionState.ERROR || state == ConnectionState.DISCONNECTING) {
            connectedSince = 0L;
        }
        publishSnapshot(new ConnectionSnapshot(state, profileName, detail, lastError, tx, rx, connectedSince));
    }

    public synchronized void updateStats(long txBytes, long rxBytes) {
        ConnectionSnapshot previous = currentSnapshot;
        if (previous == null) {
            publishSnapshot(new ConnectionSnapshot(ConnectionState.IDLE, null, "Idle", null, txBytes, rxBytes, 0L));
            return;
        }
        publishSnapshot(new ConnectionSnapshot(
                previous.state,
                previous.currentProfileName,
                previous.detail,
                previous.lastError,
                txBytes,
                rxBytes,
                previous.connectedSinceEpochMs
        ));
    }

    public synchronized void setConnected(@Nullable String profileName) {
        ConnectionSnapshot previous = currentSnapshot;
        long now = System.currentTimeMillis();
        publishSnapshot(new ConnectionSnapshot(
                ConnectionState.CONNECTED,
                profileName,
                "Connected",
                null,
                previous != null ? previous.txBytes : 0L,
                previous != null ? previous.rxBytes : 0L,
                now
        ));
    }

    public synchronized void setError(@Nullable String profileName, String error) {
        String mapped = ProxyErrorMapper.toUserMessage(error);
        ConnectionSnapshot previous = currentSnapshot;
        publishSnapshot(new ConnectionSnapshot(
                ConnectionState.ERROR,
                profileName,
                "Connection failed",
                mapped,
                previous != null ? previous.txBytes : 0L,
                previous != null ? previous.rxBytes : 0L,
                0L
        ));
        appendLog(mapped);
    }

    public synchronized void resetToIdle() {
        publishSnapshot(ConnectionSnapshot.idle());
    }

    public synchronized void clearLogs() {
        logBuffer.clear(); eventBuffer.clear(); lastLogLine = null;
        events.postValue(new ArrayList<>());
        logLinesLiveData.postValue(new ArrayList<>());
    }

    public synchronized void appendLog(String line) {
        if (line == null || line.trim().isEmpty()) {
            return;
        }
        String brandedLine = sanitizeLogLine(line);
        long now = SystemClock.elapsedRealtime();
        if (brandedLine.equals(lastLogLine) && ((now - lastLogElapsedMs) < DUPLICATE_LOG_SUPPRESS_MS
                || brandedLine.startsWith("Proxy CONNECT and verified HTTPS passed."))) {
            return;
        }
        lastLogLine = brandedLine;
        lastLogElapsedMs = now;
        if (logBuffer.size() >= MAX_LOG_LINES) {
            logBuffer.removeFirst();
        }
        logBuffer.addLast(brandedLine);
        logLinesLiveData.postValue(new ArrayList<>(logBuffer));
    }

    private String sanitizeLogLine(String line) {
        String value = line.trim();
        value = value.replace("tun2socks", "TorProxy engine");
        value = value.replace("Tun2Socks", "TorProxy engine");
        value = value.replace("TUN2SOCKS", "TORPROXY ENGINE");
        value = value.replace("tun2proxy", "TorProxy engine");
        value = value.replace("Tun2Proxy", "TorProxy engine");
        value = value.replace("TUN2PROXY", "TORPROXY ENGINE");
        value = value.replace("proxyengine", "TorProxy engine");
        value = value.replace("Native state=", "TorProxy engine state=");
        return value;
    }
}
