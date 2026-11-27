package com.example.proxyclient.util;

import android.content.Context;
import android.net.VpnService;

import androidx.annotation.NonNull;

import com.example.proxyclient.data.AppDatabase;
import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.security.SecretStore;
import com.example.proxyclient.service.ConnectionController;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.service.ConnectionState;
import com.example.proxyclient.ui.ProfileDraft;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AutoConnectCoordinator {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final String PREFS = "auto_connect_coordinator";
    private static final String KEY_LAST_ATTEMPT_MS = "last_attempt_ms";
    private static final long MIN_ATTEMPT_INTERVAL_MS = 15_000L;

    private AutoConnectCoordinator() {
    }

    public static void maybeAutoConnect(@NonNull Context context, @NonNull String reason) {
        Context appContext = context.getApplicationContext();
        long now = System.currentTimeMillis();
        long lastAttempt = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_ATTEMPT_MS, 0L);
        if (now - lastAttempt < MIN_ATTEMPT_INTERVAL_MS) {
            return;
        }
        AppSettings settings = new SettingsRepository(appContext).get();
        boolean shouldTry = "boot".equals(reason) ? settings.autoConnectOnBoot : (settings.autoConnectOnMobileData || settings.autoConnectOnTrustedWifi);
        if (!shouldTry) {
            return;
        }
        ConnectionSnapshot snapshot = ConnectionController.get().getSnapshot().getValue();
        if (snapshot != null && (snapshot.state == ConnectionState.CONNECTED || snapshot.state.isBusy())) {
            return;
        }
        if (VpnService.prepare(appContext) != null) {
            return;
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_ATTEMPT_MS, now).apply();
        EXECUTOR.execute(() -> {
            if ((!"boot".equals(reason) && !shouldConnectOnCurrentNetwork(appContext, settings))
                    || !NetworkUtils.hasUsableUnderlyingNetwork(appContext)) {
                return;
            }
            ProfileEntity entity = AppDatabase.get(appContext).profileDao().getLastUsedProfileSync();
            if (entity == null) {
                return;
            }
            SecretStore secretStore = new SecretStore(appContext);
            ProfileDraft draft = ProfileDraft.fromEntity(entity, secretStore.getUsername(entity.id), secretStore.getPassword(entity.id));
            draft.allowedApps = new SplitTunnelStore(appContext).getAllowedApps(entity.id);
            ConnectionController.get().requestConnect(appContext, draft);
        });
    }

    private static boolean shouldConnectOnCurrentNetwork(Context context, AppSettings settings) {
        if (settings.autoConnectOnMobileData && NetworkUtils.isOnCellular(context)) {
            return true;
        }
        if (settings.autoConnectOnTrustedWifi && NetworkUtils.isOnWifi(context)) {
            String[] trusted = settings.trustedWifiList();
            if (trusted.length == 0) {
                return true;
            }
            String activeSsid = NetworkUtils.getActiveWifiSsid(context);
            if (activeSsid == null || activeSsid.isEmpty()) {
                return false;
            }
            for (String item : trusted) {
                if (activeSsid.equalsIgnoreCase(item)) {
                    return true;
                }
            }
        }
        return false;
    }
}
