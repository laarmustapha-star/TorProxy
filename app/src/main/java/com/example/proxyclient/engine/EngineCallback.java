package com.example.proxyclient.engine;

public interface EngineCallback {
    boolean protectSocket(int socketFd);
    void onStateChanged(int state, String detail);
    void onStats(long txBytes, long rxBytes);
    void onLog(int level, String message);
}
