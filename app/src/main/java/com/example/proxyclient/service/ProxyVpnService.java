package com.example.proxyclient.service;

import static android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;
import androidx.core.app.ServiceCompat;

import com.example.proxyclient.BuildConfig;
import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.engine.EngineCallback;
import com.example.proxyclient.engine.EngineConfig;
import com.example.proxyclient.engine.NativeProxyEngine;
import com.example.proxyclient.engine.ProxyType;
import com.example.proxyclient.ui.MainActivity;
import com.example.proxyclient.ui.ProfileDraft;
import com.example.proxyclient.util.ProxyConnectionTester;
import com.example.proxyclient.util.NetworkUtils;
import com.example.proxyclient.util.SplitTunnelMode;

import java.util.ArrayList;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class ProxyVpnService extends VpnService implements EngineCallback {

    private static final String ACTION_CONNECT = "com.example.proxyclient.action.CONNECT";
    private static final String ACTION_DISCONNECT = "com.example.proxyclient.action.DISCONNECT";
    private static final String EXTRA_PROFILE = "extra_profile";
    private static final long HEALTH_CHECK_INTERVAL_MS = 10_000L;

    // IPv6 VPN interface address (fd00::/8 is Unique Local, safe for TUN)
    private static final String VPN_IPV6_ADDRESS = "fd00::1";
    private static final int VPN_IPV6_PREFIX = 128;
    private static final String[] INCLUDE_ONLY_HELPER_PACKAGES = new String[] {
            "com.android.networkstack",
            "com.google.android.networkstack",
            "com.android.captiveportallogin",
            "com.google.android.captiveportallogin",
            "com.android.vpndialogs",
            "com.samsung.android.networkstack",
            "com.miui.captiveportallogin",
            "com.huawei.android.internal.app"
    };

    private final ConnectionController controller = ConnectionController.get();
    private final com.example.proxyclient.util.ProxyProbeRunner probeRunner = new com.example.proxyclient.util.ProxyProbeRunner();
    private volatile boolean proxyCheckPending;
    private final AtomicLong probeGeneration = new AtomicLong();
    private Runnable sessionStopTimer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();

    private ForegroundNotificationHelper notificationHelper;
    private ParcelFileDescriptor tunDescriptor;
    private volatile int rawTunFd = -1;
    private NativeProxyEngine nativeProxyEngine;
    private volatile ProfileDraft activeProfile;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean recoveryPending = false;
    private boolean networkCallbackRegistered = false;
    private volatile boolean teardownInProgress = false;
    private volatile boolean cleanupInProgress = false;
    private volatile boolean nativeFailed = false;
    private volatile boolean nativeSessionRunning = false;
    private final AtomicLong sessionGeneration = new AtomicLong();
    private int consecutiveDnsFailures = 0;
    private int reconnectAttempt = 0;
    private EngineConfig activeEngineConfig;
    private final Object networkStatusLock = new Object();
    private final java.util.Map<Network, NetworkStatus> observedNetworks = new java.util.HashMap<>();
    private final AtomicLong networkRevision = new AtomicLong();
    private volatile boolean physicalOffline = false;
    private volatile String lastAvailabilityNotice;

    private static final Object ownerLock = new Object();
    private static ProxyVpnService owner;
    private java.util.Map<Network,Integer> previousNetworkFacts;

    private static final class NetworkStatus {
        boolean capabilitiesKnown, linkKnown, internet, validated, captive, ipv4, blocked;
    }

    // Called from ordered Android network callbacks. Use their supplied data;
    // querying ConnectivityManager from a callback can return stale state.
    private void publishNetworkObservation() {
        final boolean offline;
        final boolean validated;
        final boolean captive;
        synchronized (networkStatusLock) {
            java.util.Map<Network,Integer> facts = new java.util.HashMap<>();
            for (java.util.Map.Entry<Network,NetworkStatus> entry : observedNetworks.entrySet()) {
                NetworkStatus n = entry.getValue();
                facts.put(entry.getKey(), (n.capabilitiesKnown?1:0)|(n.linkKnown?2:0)|(n.internet?4:0)
                        |(n.validated?8:0)|(n.captive?16:0)|(n.ipv4?32:0)|(n.blocked?64:0));
            }
            if (facts.equals(previousNetworkFacts)) return;
            previousNetworkFacts = facts;
            boolean usable = false, pending = false, verified = false, portal = false;
            for (NetworkStatus status : observedNetworks.values()) {
                pending |= !status.capabilitiesKnown || !status.linkKnown;
                boolean candidate = status.internet && status.ipv4 && !status.blocked;
                usable |= candidate;
                verified |= candidate && status.validated;
                portal |= candidate && status.captive;
            }
            offline = !usable && !pending;
            validated = verified;
            captive = portal && !verified;
        }
        physicalOffline = offline;
        final long revision = networkRevision.incrementAndGet();
        cancelProxyCheck();
        final long generation = sessionGeneration.get();
        // UI/notification work must not wait behind a blocking HTTPS probe.
        mainHandler.post(() -> {
            ProfileDraft profile = activeProfile;
            if (profile == null || rawTunFd < 0 || teardownInProgress || nativeFailed
                    || generation != sessionGeneration.get() || revision != networkRevision.get()) return;
            if (offline) {
                recoveryPending = true;
                mainHandler.removeCallbacks(healthCheckRunnable);
                showOffline(profile);
                mainHandler.removeCallbacks(reconnectRunnable);
                mainHandler.postDelayed(reconnectRunnable, 2_000L);
            } else {
                if (captive || !validated) {
                    pushState(ConnectionState.DEGRADED, profile.name,
                            captive ? "Wi-Fi sign-in required" : "Internet not confirmed",
                            captive ? "Sign in to this Wi-Fi network. VPN routing remains active."
                                    : "Android has not confirmed internet access. Checking the proxy; VPN routing remains active.");
                }
                mainHandler.removeCallbacks(reconnectRunnable);
                mainHandler.removeCallbacks(healthCheckRunnable);
                mainHandler.post(recoveryPending ? reconnectRunnable : healthCheckRunnable);
            }
        });
    }

    private void announceAvailability(String message) {
        final long generation = sessionGeneration.get();
        final long revision = networkRevision.get();
        mainHandler.post(() -> {
            if (teardownInProgress || activeProfile == null || rawTunFd < 0 || generation != sessionGeneration.get()
                    || revision != networkRevision.get() || message.equals(lastAvailabilityNotice)) return;
            lastAvailabilityNotice = message;
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
        });
    }

    private void showOffline(ProfileDraft profile) {
        announceAvailability("Internet unavailable. TorProxy VPN remains active.");
        pushState(ConnectionState.DEGRADED, profile.name, "Internet unavailable",
                "No usable Wi-Fi or mobile data connection. VPN routing remains active; reconnecting automatically.");
    }

    // A queued callback may race service destruction. Keep executor rejection
    // and unexpected Java connection failures from terminating the process.
    private void submitBackground(Runnable task) {
        if (backgroundExecutor.isShutdown()) return;
        try {
            backgroundExecutor.execute(() -> {
                try { task.run(); }
                catch (RuntimeException error) {
                    if (!teardownInProgress) failPermanently("VPN operation failed: " + error.getClass().getSimpleName());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // onDestroy already owns final cleanup.
        }
    }

    private final Runnable healthCheckRunnable = new Runnable() {
        @Override public void run() {
            final long generation = sessionGeneration.get();
            if (activeProfile == null || teardownInProgress || recoveryPending || backgroundExecutor.isShutdown()) return;
            submitBackground(() -> {
                ProfileDraft profile = activeProfile;
                if (profile == null || teardownInProgress || generation != sessionGeneration.get()) return;
                if (recoveryPending) return;
                requestProxyCheck(profile);
            });
        }
    };

    private final Runnable reconnectRunnable = new Runnable() {
        @Override
        public void run() {
            final long generation = sessionGeneration.get();
            if (activeProfile == null || teardownInProgress) {
                return;
            }
            submitBackground(() -> {
                ProfileDraft profile = activeProfile;
                if (profile == null || teardownInProgress || generation != sessionGeneration.get()) return;
                if (!hasUnderlyingIpv4Connectivity()) {
                    scheduleReconnect("Waiting for IPv4 connectivity");
                    return;
                }
                if (!proxyCheckPending) connectInternal(profile);
            });
        }
    };

    public static Intent createConnectIntent(Context context, ProfileDraft draft) {
        Intent intent = new Intent(context, ProxyVpnService.class);
        intent.setAction(ACTION_CONNECT);
        intent.putExtra(EXTRA_PROFILE, draft);
        return intent;
    }

    public static Intent createDisconnectIntent(Context context) {
        Intent intent = new Intent(context, ProxyVpnService.class);
        intent.setAction(ACTION_DISCONNECT);
        return intent;
    }

    private OutsideStop outsideStop;

    @Override
    public void onCreate() {
        super.onCreate();
        outsideStop = OutsideStop.obtain(this);
        synchronized (ownerLock) { owner = this; }
        notificationHelper = new ForegroundNotificationHelper(this);
        nativeProxyEngine = new NativeProxyEngine();
        connectivityManager = getSystemService(ConnectivityManager.class);
        registerNetworkCallbackIfNeeded();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_DISCONNECT.equals(action)) {
            com.example.proxyclient.engine.EngineConfig.trace("SERVICE_DISCONNECT");
            teardownInProgress = true;
            cancelProxyCheck();
            long generation = sessionGeneration.incrementAndGet();
            mainHandler.postDelayed(() -> {
                synchronized (controller) {
                if (generation == sessionGeneration.get() && teardownInProgress
                        && controller.getCurrentSnapshot().state == ConnectionState.DISCONNECTING)
                    pushState(ConnectionState.DISCONNECTING, activeProfile == null ? null : activeProfile.name,
                            "Still stopping VPN", "If this persists, disconnect TorProxy in Android VPN settings.");
                }
            }, 5000L);
            submitBackground(() -> {
                if (generation == sessionGeneration.get()) disconnectInternal();
            });
            return START_NOT_STICKY;
        }
        if (ACTION_CONNECT.equals(action)) {
            EngineConfig.traceSession = System.nanoTime(); EngineConfig.trace("SERVICE_CONNECT");
            ProfileDraft draft = intent.getParcelableExtra(EXTRA_PROFILE);
            if (draft == null) {
                failPermanently("Missing profile configuration");
                return START_NOT_STICKY;
            }
            cancelProxyCheck();
            teardownInProgress = false;
            startAsForeground(new ConnectionSnapshot(ConnectionState.PREPARING_VPN, draft.name,
                    "Preparing VPN", null, 0L, 0L, 0L));
            long generation = sessionGeneration.incrementAndGet();
            if (sessionStopTimer != null) mainHandler.removeCallbacks(sessionStopTimer);
            int stopMinutes = new SettingsRepository(this).get().disconnectAfterMinutes;
            sessionStopTimer = () -> {
                if (generation == sessionGeneration.get() && controller.getCurrentSnapshot().state.canDisconnect()) {
                    controller.appendLog("Session time limit reached.");
                    controller.requestDisconnect(this);
                }
            };
            if (stopMinutes > 0) mainHandler.postDelayed(sessionStopTimer, stopMinutes * 60_000L);
            submitBackground(() -> {
                if (generation == sessionGeneration.get() && !teardownInProgress) {
                    // A deliberate new Connect may change the profile/routes.
                    cleanupActiveResources(false);
                    recoveryPending = false;
                    connectInternal(draft);
                }
            });
            return START_NOT_STICKY;
        }
        if (activeProfile == null) stopSelf();
        return START_NOT_STICKY;
    }

    private synchronized void connectInternal(ProfileDraft draft) {
        final long generation = sessionGeneration.get();
        if (teardownInProgress) return;
        activeProfile = draft;
        outsideStop.remember(draft);
        mainHandler.removeCallbacks(healthCheckRunnable);
        mainHandler.removeCallbacks(reconnectRunnable);
        recoveryPending = false;
        if (nativeFailed && rawTunFd >= 0) {
            holdAfterNativeFailure();
            return;
        }
        if (nativeSessionRunning && rawTunFd >= 0) {
            // Keep the live worker: its virtual IP -> hostname map is still
            // referenced by cached DNS answers in Android and applications.
            if (!hasUnderlyingIpv4Connectivity()) {
                scheduleReconnect("Waiting for network; VPN and DNS mappings retained");
            } else {
                verifyAndPublish(draft, generation);
            }
            return;
        }
        cleanupNativeEngine();
        nativeFailed = false;

        controller.appendLog("Starting VPN connection for " + draft.name);
        startAsForeground(new ConnectionSnapshot(ConnectionState.PREPARING_VPN, draft.name, "Preparing VPN", null, 0L, 0L, 0L));
        pushState(ConnectionState.PREPARING_VPN, draft.name, "Preparing VPN", null);

        if (isIncludeOnlyMode(draft) && countSelectedApps(draft) == 0) {
            failConnection(generation, "Select at least one app for Only selected apps mode.");
            return;
        }

        // Reconnect reuses the existing TUN and routes. Closing it here would
        // remove Android's VPN and let routed applications use the real network.
        if (rawTunFd < 0) {
            pushState(ConnectionState.ESTABLISHING_TUN, draft.name, "Establishing TUN", null);
            try {
                EngineConfig engineConfig = buildEngineConfig(draft);
                activeEngineConfig = engineConfig;
                controller.appendLog("Session upstream port: " + draft.getPortOrDefault());

                // Capture IPv4. If IPv6 is enabled, capture it and also enable it
                // in the native engine; otherwise Android blocks that address family.
                Builder builder = new Builder()
                        .setSession(draft.name)
                        .setConfigureIntent(buildConfigureIntent())
                        .addAddress("10.7.0.1", 32)
                        .addRoute("0.0.0.0", 0)
                        .addDnsServer(engineConfig.vpnDnsServer())
                        .setMtu(1500);

                if (engineConfig.ipv6Enabled) {
                    builder.addAddress(VPN_IPV6_ADDRESS, VPN_IPV6_PREFIX)
                            .addRoute("::", 0);
                    controller.appendLog("IPv6 capture is enabled for this session.");
                } else {
                    controller.appendLog("IPv6 capture is disabled for this session.");
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    applyPerAppRouting(builder, draft);
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    builder.setBlocking(true);
                    builder.setMetered(true);
                    controller.appendLog("VPN marked metered so Android can reduce background data usage.");
                }

                tunDescriptor = builder.establish();
                if (tunDescriptor == null) {
                    failConnection(generation, "Failed to establish VPN interface");
                    return;
                }
                rawTunFd = tunDescriptor.detachFd();
                tunDescriptor = null;
            } catch (Exception e) {
                failConnection(generation, "Failed to establish VPN interface: " + e.getMessage());
                return;
            }

        }
        if (!hasUnderlyingIpv4Connectivity()) {
            scheduleReconnect("Waiting for network; VPN remains active");
            return;
        }

        android.util.Log.i("TorProxyStatus", "policy=" + activeEngineConfig.compatibilityProfile()
                + " protocol=" + activeEngineConfig.proxyType + " dns=" + activeEngineConfig.resolvedDnsMode()
                + " ipv6=" + activeEngineConfig.ipv6Enabled + " udp=" + activeEngineConfig.requestedUdpPolicy());
        if (activeEngineConfig.usesIproyalSocksCompatibility()) {
            controller.appendLog("SOCKS5 compatibility: IPv4, virtual DNS, UDP policy " + activeEngineConfig.requestedUdpPolicy());
        }
        pushState(ConnectionState.STARTING_ENGINE, draft.name, "Starting engine", null);
        EngineConfig engineConfig = activeEngineConfig != null ? activeEngineConfig : buildEngineConfig(draft);

        if (!nativeProxyEngine.create(sessionCallback(generation))) {
            String detail = NativeProxyEngine.getLibraryError();
            failConnection(generation, "Native engine unavailable" + (detail == null ? "" : ": " + detail));
            return;
        }

        controller.appendLog("Native engine: " + nativeProxyEngine.getVersion());
        if (!nativeProxyEngine.isCompatible()) {
            failConnection(generation, "Stale native engine. Rebuild TorProxy native libraries before installing.");
            return;
        }
        EngineConfig.trace("NATIVE_START_ENTER");
        int result = nativeProxyEngine.start(rawTunFd, engineConfig);
            com.example.proxyclient.engine.EngineConfig.trace("NATIVE_START_RETURN");
        if (result != 0) {
            // Hostname/relay resolution can fail while Wi-Fi or cellular is
            // changing. Preserve routing while retrying these start failures.
            if (result == NativeProxyEngine.ERROR_INVALID_PROXY_URL
                    || result == NativeProxyEngine.ERROR_NATIVE_START_FAILED) {
                scheduleReconnect("Proxy endpoint unavailable; retrying (code " + result + ")");
            } else {
                failConnection(generation, "Native engine failed to start: code " + result);
            }
            return;
        }

        nativeSessionRunning = true;
        verifyAndPublish(draft, generation);
    }

    private void verifyAndPublish(ProfileDraft draft, long generation) {
        if (generation != sessionGeneration.get() || teardownInProgress) return;
        pushState(ConnectionState.VERIFYING_DNS, draft.name, "Verifying proxy HTTPS", null);
        requestProxyCheck(draft);
    }

    private void failConnection(long generation, String error) {
        if (generation == sessionGeneration.get() && !teardownInProgress) failPermanently(error);
    }

    private EngineConfig buildEngineConfig(ProfileDraft draft) {
        return new EngineConfig(
                ProxyType.fromRaw(draft.proxyType),
                draft.host,
                draft.getPortOrDefault(),
                draft.authEnabled,
                draft.username,
                draft.password,
                draft.getDnsResolverOrDefault(),
                draft.getUdpGatewayEndpointOrDefault(),
                1500,
                8_000,
                240_000,
                BuildConfig.DEBUG ? "info" : "warn",
                new SettingsRepository(this).get().preferIpv6 && NetworkUtils.hasIpv6Connectivity(this),
                draft.forceIproyal, draft.tlsServerName, draft.tlsFingerprint
        );
    }

    private EngineCallback sessionCallback(long generation) {
        return new EngineCallback() {
            private boolean current() {
                return generation == sessionGeneration.get() && !teardownInProgress;
            }
            @Override public boolean protectSocket(int socketFd) {
                return ProxyVpnService.this.protectSocket(socketFd);
            }
            @Override public void onStateChanged(int state, String detail) {
                if (current()) ProxyVpnService.this.onStateChanged(state, detail);
            }
            @Override public void onStats(long txBytes, long rxBytes) {
                if (current()) ProxyVpnService.this.onStats(txBytes, rxBytes);
            }
            @Override public void onLog(int level, String message) {
                if (current()) ProxyVpnService.this.onLog(level, message);
            }
        };
    }

    private boolean hasUnderlyingIpv4Connectivity() {
        if (connectivityManager == null) {
            return false;
        }
        Network[] networks = connectivityManager.getAllNetworks();
        for (Network network : networks) {
            if (network == null) {
                continue;
            }
            android.net.NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
            if (capabilities == null || capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                    || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                continue;
            }
            android.net.LinkProperties linkProperties = connectivityManager.getLinkProperties(network);
            if (linkProperties == null) {
                continue;
            }
            for (android.net.LinkAddress address : linkProperties.getLinkAddresses()) {
                if (address.getAddress() instanceof java.net.Inet4Address) {
                    return true;
                }
            }
        }
        return false;
    }

    private void applyPerAppRouting(Builder builder, ProfileDraft draft) throws Exception {
        ArrayList<String> selectedApps = draft.allowedApps == null ? new ArrayList<>() : draft.allowedApps;
        String mode = SplitTunnelMode.sanitize(draft.splitTunnelMode);
        if (SplitTunnelMode.INCLUDE_ONLY.equals(mode)) {
            int addedCount = 0;
            for (String packageName : selectedApps) {
                if (packageName != null && !packageName.trim().isEmpty() && !getPackageName().equals(packageName)) {
                    builder.addAllowedApplication(packageName);
                    addedCount++;
                }
            }
            if (addedCount == 0) {
                throw new IllegalArgumentException("No usable app selected for Only selected apps mode.");
            }
            addIncludeOnlyHelperPackages(builder);
            // Do NOT allowlist our own package here.
            // The VPN app process must stay outside the VPN so the native engine can
            // open upstream sockets to the proxy without routing itself back into the tunnel.
            controller.appendLog("Split tunneling mode: route only selected apps.");
            return;
        }
        builder.addDisallowedApplication(getPackageName());
        if (SplitTunnelMode.EXCLUDE_SELECTED.equals(mode)) {
            for (String packageName : selectedApps) {
                if (packageName != null && !packageName.trim().isEmpty() && !getPackageName().equals(packageName)) {
                    builder.addDisallowedApplication(packageName);
                }
            }
            controller.appendLog("Split tunneling mode: exclude selected apps.");
        } else {
            controller.appendLog("Split tunneling mode: full-device routing.");
        }
    }

    private int countSelectedApps(@Nullable ProfileDraft draft) {
        if (draft == null || draft.allowedApps == null) {
            return 0;
        }
        int count = 0;
        for (String packageName : draft.allowedApps) {
            if (packageName != null && !packageName.trim().isEmpty() && !getPackageName().equals(packageName)) {
                count++;
            }
        }
        return count;
    }

    private boolean isIncludeOnlyMode(@Nullable ProfileDraft draft) {
        return draft != null && SplitTunnelMode.INCLUDE_ONLY.equals(SplitTunnelMode.sanitize(draft.splitTunnelMode));
    }

    private void addIncludeOnlyHelperPackages(Builder builder) {
        for (String packageName : INCLUDE_ONLY_HELPER_PACKAGES) {
            if (packageName == null || packageName.trim().isEmpty() || getPackageName().equals(packageName)) {
                continue;
            }
            try {
                getPackageManager().getPackageInfo(packageName, 0);
                builder.addAllowedApplication(packageName);
                controller.appendLog("Per-app VPN helper allowed: " + packageName);
            } catch (Exception ignored) {
            }
        }
    }

    public static Boolean observedSystemLockdown() {
        synchronized (ownerLock) {
            if (owner == null || Build.VERSION.SDK_INT < 29) return null;
            try { return owner.isAlwaysOn() && owner.isLockdownEnabled(); }
            catch (RuntimeException e) { return null; }
        }
    }

    private boolean isSystemLockdownActive() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            return false;
        }
        try {
            return isAlwaysOn() && isLockdownEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void pushState(ConnectionState state,
                           @Nullable String profileName,
                           @Nullable String detail,
                           @Nullable String lastError) {
        controller.updateState(state, profileName, detail, lastError);
        ConnectionSnapshot snapshot = controller.getCurrentSnapshot();
        if (snapshot != null) {
            notificationHelper.notifySnapshot(snapshot);
        }
    }

    private PendingIntent buildConfigureIntent() {
        Intent intent = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(
                this,
                300,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private void startAsForeground(ConnectionSnapshot snapshot) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this,
                    ForegroundNotificationHelper.NOTIFICATION_ID,
                    notificationHelper.build(snapshot),
                    FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            ServiceCompat.startForeground(this,
                    ForegroundNotificationHelper.NOTIFICATION_ID,
                    notificationHelper.build(snapshot),
                    0);
        }
    }

    private void cancelProxyCheck() {
        probeGeneration.incrementAndGet();
        proxyCheckPending = false;
        probeRunner.cancel();
    }

    // Network I/O never occupies the service-control executor. Completion is serialized there.
    private void requestProxyCheck(ProfileDraft profile) {
        if (proxyCheckPending || teardownInProgress || nativeFailed) return;
        final long generation = sessionGeneration.get();
        final long revision = networkRevision.get();
        final long probe = probeGeneration.incrementAndGet();
        proxyCheckPending = true;
        Runnable slowNotice = () -> {
            if (proxyCheckPending && probe == probeGeneration.get()
                    && generation == sessionGeneration.get() && revision == networkRevision.get()
                    && !teardownInProgress && !nativeFailed) {
                if (physicalOffline) showOffline(profile);
                else {
                    pushState(ConnectionState.VERIFYING_DNS, profile.name,
                            "VPN active · checking proxy HTTPS", null);
                }
            }
        };
        mainHandler.postDelayed(slowNotice, 5_000L);
        boolean accepted = probeRunner.start(
                cancellation -> ProxyConnectionTester.test(profile, 8_000, cancellation), 8_000L,
                result -> submitBackground(() -> {
                    mainHandler.removeCallbacks(slowNotice);
                    if (probe != probeGeneration.get() || generation != sessionGeneration.get()
                            || revision != networkRevision.get() || teardownInProgress || nativeFailed) return;
                    proxyCheckPending = false;
                    if (recoveryPending) return;
                    controller.appendLog(result.message);
                    if (!result.available) {
                        scheduleReconnect(result.message);
                        return;
                    }
                    consecutiveDnsFailures = 0;
                    reconnectAttempt = 0;
                    publishConnectedState(profile);
                    mainHandler.removeCallbacks(healthCheckRunnable);
                    mainHandler.postDelayed(healthCheckRunnable, HEALTH_CHECK_INTERVAL_MS);
                }));
        if (generation != sessionGeneration.get() || revision != networkRevision.get() || teardownInProgress) {
            mainHandler.removeCallbacks(slowNotice);
            cancelProxyCheck();
            return;
        }
        if (!accepted && probe == probeGeneration.get()) {
            proxyCheckPending = false;
            mainHandler.removeCallbacks(slowNotice);
            scheduleReconnect("Waiting for previous proxy check to finish");
        }
    }

    private void publishConnectedState(ProfileDraft profile) {
        if (physicalOffline) { showOffline(profile); return; }
        lastAvailabilityNotice = null;
        AppSettings settings = new SettingsRepository(this).get();
        boolean strictWarning = settings.killSwitchEnabled && settings.strictKillSwitchEnabled && !isSystemLockdownActive();
        pushState(strictWarning ? ConnectionState.DEGRADED : ConnectionState.CONNECTED,
                profile.name, strictWarning ? "VPN ready with kill-switch warning" : "VPN active · proxy HTTPS verified",
                strictWarning ? "Enable Always-on VPN and Block connections without VPN for strict leak protection." : null);
    }

    private synchronized void scheduleReconnect(String reason) {
        if (teardownInProgress) return;
        if (activeProfile == null) {
            failPermanently(reason);
            return;
        }
        // Network/proxy interruption is always recoverable once Connect was
        // requested. The legacy autoReconnect toggle cannot disable protection.
        if (nativeFailed && rawTunFd >= 0) {
            holdAfterNativeFailure();
            return;
        }
        recoveryPending = true;
        mainHandler.removeCallbacks(healthCheckRunnable);
        // Do not stop, destroy or restart the worker for network/proxy loss.
        // Reusing a TUN with a fresh virtual-DNS map misroutes cached fake IPs.
        if (physicalOffline || !hasUnderlyingIpv4Connectivity()) showOffline(activeProfile);
        else {

            pushState(ConnectionState.DEGRADED, activeProfile.name,
                    "Proxy check unsuccessful", reason + " VPN routing remains active; retrying automatically.");
        }
        controller.appendLog(reason);

        long delayMs;
        switch (reconnectAttempt) {
            case 0:  delayMs = 2_000L;  break;
            case 1:  delayMs = 5_000L;  break;
            case 2:  delayMs = 10_000L; break;
            case 3:  delayMs = 20_000L; break;
            default: delayMs = 30_000L; break;
        }
        reconnectAttempt++;
        mainHandler.removeCallbacks(reconnectRunnable);
        mainHandler.postDelayed(reconnectRunnable, delayMs);
    }

    private void holdAfterNativeFailure() {
        recoveryPending = false;
        mainHandler.removeCallbacks(healthCheckRunnable);
        mainHandler.removeCallbacks(reconnectRunnable);
        // The exited worker's DNS map cannot safely be reconstructed in Java.
        // Keep the TUN closed to forwarding until a deliberate fresh session.
        pushState(ConnectionState.DEGRADED, activeProfile != null ? activeProfile.name : null,
                "VPN routing retained · engine stopped",
                "Proxy engine stopped. Tap Disconnect, then Connect to start a fresh VPN session.");
    }

    private synchronized void failPermanently(String error) {
        teardownInProgress = true;
        mainHandler.removeCallbacks(healthCheckRunnable);
        mainHandler.removeCallbacks(reconnectRunnable);
        controller.setError(activeProfile != null ? activeProfile.name : null, error);
        ConnectionSnapshot snapshot = controller.getCurrentSnapshot();
        if (snapshot != null) {
            notificationHelper.notifySnapshot(snapshot);
        }
        cleanupActiveResources(true);
        activeProfile = null;
        stopSelf();
    }

    private synchronized void disconnectInternal() {
            com.example.proxyclient.engine.EngineConfig.trace("CLEANUP_DEQUEUED");
        teardownInProgress = true;
        mainHandler.removeCallbacks(healthCheckRunnable);
        mainHandler.removeCallbacks(reconnectRunnable);
        controller.appendLog("Disconnect requested.");
        pushState(ConnectionState.DISCONNECTING,
                activeProfile != null ? activeProfile.name : null,
                "Disconnecting",
                null);
        try {
            cleanupActiveResources(true);
        } catch (RuntimeException failure) {
            pushState(ConnectionState.DEGRADED, activeProfile == null ? null : activeProfile.name,
                    "Could not finish disconnecting", "Tap Disconnect to retry.");
            return;
        }
        controller.resetToIdle();
        activeProfile = null;
            com.example.proxyclient.engine.EngineConfig.trace("IDLE_PUBLISHED");
        stopSelf();
    }

    private void cleanupNativeEngine() {
        nativeSessionRunning = false;
        cleanupInProgress = true;
        try {
        if (nativeProxyEngine != null) {
            try {
                EngineConfig.trace("JAVA_NATIVE_STOP_ENTER");
                nativeProxyEngine.stop();
                EngineConfig.trace("JAVA_NATIVE_STOP_RETURN");
            } catch (Exception ignored) {
            }
            nativeProxyEngine.destroy();
            nativeProxyEngine = new NativeProxyEngine();
        }
        } finally {
            cleanupInProgress = false;
        }
    }

    private void cleanupActiveResources(boolean stopForeground) {
        cancelProxyCheck();
        cleanupNativeEngine();
        closeTun();
        activeEngineConfig = null;
        recoveryPending = false;
        if (stopForeground) stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void closeTun() {
        if (tunDescriptor != null) {
            try {
                tunDescriptor.close();
            } catch (IOException ignored) {
            }
            tunDescriptor = null;
        }
        if (rawTunFd >= 0) {
            try {
                ParcelFileDescriptor.adoptFd(rawTunFd).close();
            com.example.proxyclient.engine.EngineConfig.trace("TUN_CLOSED");
            } catch (IOException ignored) {
            }
            rawTunFd = -1;
        }
    }

    private void registerNetworkCallbackIfNeeded() {
        if (connectivityManager == null || networkCallbackRegistered) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                synchronized (networkStatusLock) {
                    observedNetworks.put(network, new NetworkStatus());
                }
                // Android follows this with capabilities and link properties.
            }

            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                synchronized (networkStatusLock) {
                    NetworkStatus status = observedNetworks.computeIfAbsent(network, n -> new NetworkStatus());
                    status.capabilitiesKnown = true;
                    status.internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                    status.validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    status.captive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
                }
                publishNetworkObservation();
            }

            @Override public void onLinkPropertiesChanged(Network network, android.net.LinkProperties properties) {
                synchronized (networkStatusLock) {
                    NetworkStatus status = observedNetworks.computeIfAbsent(network, n -> new NetworkStatus());
                    status.linkKnown = true;
                    status.ipv4 = false;
                    for (android.net.LinkAddress address : properties.getLinkAddresses()) {
                        status.ipv4 |= address.getAddress() instanceof java.net.Inet4Address;
                    }
                }
                publishNetworkObservation();
            }

            @Override public void onBlockedStatusChanged(Network network, boolean blocked) {
                synchronized (networkStatusLock) {
                    NetworkStatus status = observedNetworks.computeIfAbsent(network, n -> new NetworkStatus());
                    status.blocked = blocked;
                }
                publishNetworkObservation();
            }

            @Override public void onLost(Network network) {
                synchronized (networkStatusLock) { observedNetworks.remove(network); }
                publishNetworkObservation();
            }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            connectivityManager.registerNetworkCallback(request, networkCallback);
            networkCallbackRegistered = true;
        } catch (Exception ignored) {
            networkCallbackRegistered = false;
        }
    }

    private void unregisterNetworkCallbackIfNeeded() {
        if (connectivityManager == null || networkCallback == null || !networkCallbackRegistered) {
            return;
        }
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback);
        } catch (Exception ignored) {
        }
        networkCallbackRegistered = false;
    }

    @Override
    public boolean protectSocket(int socketFd) {
        return protect(socketFd);
    }

    @Override
    public void onStateChanged(int state, String detail) {
        controller.appendLog("Native state=" + state + " detail=" + detail);
        if ((state < 0 || (state == 0 && "tun2proxy stopped".equals(detail)))
                && !cleanupInProgress && !teardownInProgress && !backgroundExecutor.isShutdown()) {
            nativeFailed = true;
            nativeSessionRunning = false;
            long generation = sessionGeneration.get();
            submitBackground(() -> {
                if (!teardownInProgress && activeProfile != null && generation == sessionGeneration.get()) {
                    scheduleReconnect("Native engine stopped unexpectedly");
                }
            });
        }
    }

    @Override
    public void onStats(long txBytes, long rxBytes) {
        controller.updateStats(txBytes, rxBytes);
        ConnectionSnapshot snapshot = controller.getCurrentSnapshot();
        if (snapshot != null) {
            notificationHelper.notifySnapshot(snapshot);
        }
    }

    // Native flow IDs are unique for the process. Keep only package names,
    // never the socket tuple, and bound the cache for long-running sessions.
    private final java.util.LinkedHashMap<String, String> flowPackages =
            new java.util.LinkedHashMap<>(64, 0.75f, true);

    private void attributeFlow(String message) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || message == null
                || message.length() > 180) return;
        String[] flow = message.split("[|]", -1);
        if (flow.length != 6 || !flow[0].matches("[0-9]{1,20}")) return;
        try {
            int protocol = Integer.parseInt(flow[1]);
            if (protocol != android.system.OsConstants.IPPROTO_TCP
                    && protocol != android.system.OsConstants.IPPROTO_UDP) return;
            ConnectivityManager manager = getSystemService(ConnectivityManager.class);
            if (manager == null) return;
            int uid = manager.getConnectionOwnerUid(protocol,
                    new java.net.InetSocketAddress(android.net.InetAddresses.parseNumericAddress(flow[2]),
                            Integer.parseInt(flow[3])),
                    new java.net.InetSocketAddress(android.net.InetAddresses.parseNumericAddress(flow[4]),
                            Integer.parseInt(flow[5])));
            if (uid < android.os.Process.FIRST_APPLICATION_UID) return;
            String[] packages = getPackageManager().getPackagesForUid(uid);
            if (packages == null || packages.length != 1
                    || !packages[0].equals(getPackageManager().getNameForUid(uid))) return;
            synchronized (flowPackages) {
                flowPackages.put(flow[0], packages[0]);
                if (flowPackages.size() > 4096)
                    flowPackages.remove(flowPackages.keySet().iterator().next());
            }
        } catch (IllegalArgumentException | SecurityException ignored) {
            // Socket closed, tuple unavailable, or VPN no longer owns the flow.
        }
    }

    @Override
    public void onLog(int level, String message) {
        if (level == 52) {
            attributeFlow(message);
        } else if (level == 51) {
            if (message == null) return;
            int separator = message.indexOf('|');
            if (separator <= 0 || separator > 20) return;
            String appPackage;
            synchronized (flowPackages) {
                appPackage = flowPackages.get(message.substring(0, separator));
            }
            controller.recordTraffic(message.substring(separator + 1), appPackage);
        } else {
            controller.appendLog(message);
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    @Override
    public void onDestroy() {
        if (sessionStopTimer != null) mainHandler.removeCallbacks(sessionStopTimer);

        EngineConfig.trace("SERVICE_DESTROY");
        teardownInProgress = true;
        sessionGeneration.incrementAndGet();
        cancelProxyCheck();
        probeRunner.close();
        unregisterNetworkCallbackIfNeeded();
        mainHandler.removeCallbacks(healthCheckRunnable);
        mainHandler.removeCallbacks(reconnectRunnable);
        // Serialize final cleanup with any in-flight connect/probe. Joining a
        // native worker or waiting on network I/O must not block Android's UI.
        if (!backgroundExecutor.isShutdown()) {
            submitBackground(() -> {
                cleanupActiveResources(true);
                activeProfile = null;
                synchronized (ownerLock) {
                    if (owner == this) {
                        owner = null;
                        if (controller.getCurrentSnapshot().state.isActive()) controller.resetToIdle();
                    }
                }
            });
            backgroundExecutor.shutdown();
        }
        super.onDestroy();
    }
}
