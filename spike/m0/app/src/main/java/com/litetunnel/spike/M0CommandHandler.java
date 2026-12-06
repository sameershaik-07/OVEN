package com.litetunnel.spike;

import android.util.Log;

import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.SystemProxyStatus;

final class M0CommandHandler implements CommandServerHandler {
    private static final String TAG = "M0Command";

    @Override
    public int connectSSHAgent() {
        return -1;
    }

    @Override
    public SystemProxyStatus getSystemProxyStatus() {
        return null;
    }

    @Override
    public void serviceReload() {
        Log.d(TAG, "serviceReload");
    }

    @Override
    public void serviceStop() {
        Log.d(TAG, "serviceStop");
    }

    @Override
    public void setSystemProxyEnabled(boolean enabled) {
    }

    @Override
    public void triggerNativeCrash() {
    }

    @Override
    public void writeDebugMessage(String message) {
        Log.d(TAG, message);
    }
}
