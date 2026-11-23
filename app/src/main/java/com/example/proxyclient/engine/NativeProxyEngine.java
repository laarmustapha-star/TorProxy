package com.example.proxyclient.engine;

import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native proxy engine JNI wrapper.
 *
 * UPDATES:
 * - Added documented error code constants
 * - Added getErrorMessage() method for human-readable error descriptions
 * - Added logging for library loading failures
 */
public final class NativeProxyEngine {

    private static final String TAG = "NativeProxyEngine";
    public static final String REQUIRED_ENGINE_VERSION =
            "proxyengine/0.4.0 + tun2proxy/0.7.19-torproxy.1";

    /**
     * Error codes returned by native engine operations.
     * These align with the Rust implementation in native/engine-rs/src/lib.rs
     */
    public static final int ERROR_LIBRARY_NOT_LOADED = -100;
    public static final int ERROR_NULL_HANDLE = -101;
    public static final int ERROR_INVALID_CONFIG_JSON = -102;
    public static final int ERROR_CONFIG_PARSE_FAILED = -103;
    public static final int ERROR_ENGINE_ALREADY_RUNNING = -104;
    public static final int ERROR_INVALID_PROXY_URL = -105;
    public static final int ERROR_INVALID_DNS_RESOLVER = -106;
    public static final int ERROR_NATIVE_START_FAILED = -107;

    private static final AtomicBoolean LOAD_ATTEMPTED = new AtomicBoolean(false);
    private static volatile boolean libraryLoaded = false;
    private static volatile String libraryError = null;

    private long handle = 0L;
    private EngineCallback callback;

    public NativeProxyEngine() {
        ensureLibraryLoaded();
    }

    public static boolean isLibraryLoaded() {
        ensureLibraryLoaded();
        return libraryLoaded;
    }

    @Nullable
    public static String getLibraryError() {
        ensureLibraryLoaded();
        return libraryError;
    }

    private static synchronized void ensureLibraryLoaded() {
        if (LOAD_ATTEMPTED.compareAndSet(false, true)) {
            try {
                System.loadLibrary("proxyengine");
                libraryLoaded = true;
                Log.i(TAG, "Native library loaded successfully");
            } catch (UnsatisfiedLinkError error) {
                libraryLoaded = false;
                libraryError = error.getMessage();
                Log.e(TAG, "Failed to load native library: " + error.getMessage(), error);
            }
        }
    }

    /**
     * Returns a human-readable error message for the given error code.
     *
     * @param errorCode The error code returned by nativeStart()
     * @return A descriptive error message suitable for user display or logging
     */
    @Nullable
    public static String getErrorMessage(int errorCode) {
        switch (errorCode) {
            case ERROR_LIBRARY_NOT_LOADED:
                return "Native library not loaded";
            case ERROR_NULL_HANDLE:
                return "Engine handle is null";
            case ERROR_INVALID_CONFIG_JSON:
                return "Invalid configuration JSON";
            case ERROR_CONFIG_PARSE_FAILED:
                return "Failed to parse engine configuration";
            case ERROR_ENGINE_ALREADY_RUNNING:
                return "Engine is already running";
            case ERROR_INVALID_PROXY_URL:
                return "Invalid proxy URL format";
            case ERROR_INVALID_DNS_RESOLVER:
                return "Invalid DNS resolver address";
            case ERROR_NATIVE_START_FAILED:
                return "Native engine failed to start";
            case 0:
                return null; // Success
            default:
                return "Unknown error (code: " + errorCode + ")";
        }
    }

    public synchronized boolean create(EngineCallback callback) {
        this.callback = callback;
        if (!libraryLoaded) {
            Log.e(TAG, "Cannot create engine: library not loaded");
            return false;
        }
        if (handle != 0L) {
            return true;
        }
        handle = nativeCreate(callback);
        if (handle == 0L) {
            Log.e(TAG, "Native engine creation returned null handle");
            return false;
        }
        Log.d(TAG, "Native engine created with handle: " + handle);
        return true;
    }

    public synchronized boolean isCompatible() {
        return REQUIRED_ENGINE_VERSION.equals(getVersion());
    }

    public synchronized int start(int tunFd, EngineConfig config) {
        if (!libraryLoaded) {
            Log.e(TAG, "Cannot start engine: library not loaded");
            return ERROR_LIBRARY_NOT_LOADED;
        }
        if (handle == 0L) {
            Log.e(TAG, "Cannot start engine: handle is null");
            return ERROR_NULL_HANDLE;
        }
        if (config == null) {
            Log.e(TAG, "Cannot start engine: config is null");
            return ERROR_INVALID_CONFIG_JSON;
        }
        String configJson;
        try { configJson = config.toJson(); }
        catch (IllegalArgumentException | IllegalStateException error) {
            Log.e(TAG, "Invalid engine configuration", error);
            return ERROR_INVALID_CONFIG_JSON;
        }
        Log.d(TAG, "Starting native engine with TUN fd: " + tunFd);
        int result = nativeStart(handle, tunFd, configJson);
        if (result != 0) {
            String errorMessage = getErrorMessage(result);
            Log.e(TAG, "Native engine start failed: " + errorMessage + " (code: " + result + ")");
        } else {
            Log.i(TAG, "Native engine started successfully");
        }
        return result;
    }

    public synchronized void stop() {
        if (libraryLoaded && handle != 0L) {
            Log.d(TAG, "Stopping native engine");
            nativeStop(handle);
        }
    }

    public synchronized String getVersion() {
        if (!libraryLoaded || handle == 0L) {
            return "native-unavailable";
        }
        String version = nativeGetVersion(handle);
        return TextUtils.isEmpty(version) ? "unknown" : version;
    }

    public synchronized void destroy() {
        long ownedHandle = handle;
        handle = 0L;
        callback = null;
        if (libraryLoaded && ownedHandle != 0L) {
            Log.d(TAG, "Destroying native engine handle: " + ownedHandle);
            nativeDestroy(ownedHandle);
        }
    }

    public native long nativeCreate(EngineCallback callback);
    public native int nativeStart(long handle, int tunFd, String configJson);
    public native void nativeStop(long handle);
    public native String nativeGetVersion(long handle);
    public native void nativeDestroy(long handle);
}
