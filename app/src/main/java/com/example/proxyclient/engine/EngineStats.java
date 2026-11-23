package com.example.proxyclient.engine;

public class EngineStats {
    public final long txBytes;
    public final long rxBytes;

    public EngineStats(long txBytes, long rxBytes) {
        this.txBytes = txBytes;
        this.rxBytes = rxBytes;
    }
}
