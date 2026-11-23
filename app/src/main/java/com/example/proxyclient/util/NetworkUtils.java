package com.example.proxyclient.util;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.provider.Settings;

import java.net.Inet4Address;
import java.net.Inet6Address;

public final class NetworkUtils {

    private NetworkUtils() {
    }

    public static boolean hasIpv4Connectivity(Context context) {
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            if (manager == null) {
                return true;
            }
            Network network = manager.getActiveNetwork();
            if (network == null) {
                return false;
            }
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            LinkProperties linkProperties = manager.getLinkProperties(network);
            if (capabilities == null || linkProperties == null) {
                return false;
            }

            boolean hasUsableTransport = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);

            if (!hasUsableTransport) {
                return false;
            }

            for (LinkAddress linkAddress : linkProperties.getLinkAddresses()) {
                if (linkAddress.getAddress() instanceof Inet4Address) {
                    return true;
                }
            }
            return false;
        } catch (SecurityException ignored) {
            return true;
        }
    }


    public static boolean hasUsableUnderlyingNetwork(Context context) {
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            if (manager == null) {
                return true;
            }
            for (Network network : manager.getAllNetworks()) {
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                LinkProperties linkProperties = manager.getLinkProperties(network);
                if (capabilities == null || linkProperties == null) {
                    continue;
                }
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    continue;
                }
                boolean internetCapable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
                boolean transportAllowed = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                if (!internetCapable || !transportAllowed) {
                    continue;
                }
                if (!linkProperties.getLinkAddresses().isEmpty()) {
                    return true;
                }
            }
            return false;
        } catch (SecurityException ignored) {
            return true;
        }
    }

    public static boolean hasIpv6Connectivity(Context context) {
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            if (manager == null) {
                return false;
            }
            Network network = manager.getActiveNetwork();
            if (network == null) {
                return false;
            }
            LinkProperties linkProperties = manager.getLinkProperties(network);
            if (linkProperties == null) {
                return false;
            }
            for (LinkAddress linkAddress : linkProperties.getLinkAddresses()) {
                if (linkAddress.getAddress() instanceof Inet6Address) {
                    return true;
                }
            }
            return false;
        } catch (SecurityException ignored) {
            return false;
        }
    }

    public static boolean isOnWifi(Context context) {
        return hasTransport(context, NetworkCapabilities.TRANSPORT_WIFI);
    }

    public static boolean isOnCellular(Context context) {
        return hasTransport(context, NetworkCapabilities.TRANSPORT_CELLULAR);
    }

    private static boolean hasTransport(Context context, int transport) {
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            if (manager == null) {
                return false;
            }
            Network network = manager.getActiveNetwork();
            if (network == null) {
                return false;
            }
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            return capabilities != null && capabilities.hasTransport(transport);
        } catch (SecurityException ignored) {
            return false;
        }
    }

    public static String getActiveWifiSsid(Context context) {
        try {
            WifiManager wifiManager = context.getApplicationContext().getSystemService(WifiManager.class);
            if (wifiManager == null) {
                return null;
            }
            WifiInfo info = wifiManager.getConnectionInfo();
            if (info == null) {
                return null;
            }
            String ssid = info.getSSID();
            if (ssid == null) {
                return null;
            }
            ssid = ssid.replace("\"", "").trim();
            if (ssid.isEmpty() || "<unknown ssid>".equalsIgnoreCase(ssid)) {
                return null;
            }
            return ssid;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        PowerManager powerManager = context.getSystemService(PowerManager.class);
        return powerManager != null && powerManager.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static Intent buildBatteryOptimisationIntent(Context context) {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        return intent;
    }
}
