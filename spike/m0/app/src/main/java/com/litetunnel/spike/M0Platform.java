package com.litetunnel.spike;

import android.util.Log;

import io.nekohasekai.libbox.BridgeOptions;
import io.nekohasekai.libbox.BridgeSession;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.LocalDNSTransport;
import io.nekohasekai.libbox.NeighborUpdateListener;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.Notification;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.PlatformUser;
import io.nekohasekai.libbox.ShellSession;
import io.nekohasekai.libbox.StringIterator;
import io.nekohasekai.libbox.TunOptions;
import io.nekohasekai.libbox.WIFIState;

/**
 * Minimal no-TUN platform for the M0 spike. Each tab uses a SOCKS inbound and
 * a SOCKS outbound, so openTun must never be called.
 */
final class M0Platform implements PlatformInterface {
    private static final String TAG = "M0Platform";

    @Override
    public void autoDetectInterfaceControl(int fd) {
        Log.d(TAG, "autoDetectInterfaceControl(" + fd + ")");
    }

    @Override
    public void cancelNotification(String identifier, int typeId) {
    }

    @Override
    public void checkPlatformShell() {
    }

    @Override
    public void clearDNSCache() {
    }

    @Override
    public void closeDefaultInterfaceMonitor(InterfaceUpdateListener listener) {
    }

    @Override
    public void closeNeighborMonitor(NeighborUpdateListener listener) {
    }

    @Override
    public BridgeSession createBridge(BridgeOptions options) {
        throw new UnsupportedOperationException("bridge is not used in M0");
    }

    @Override
    public ConnectionOwner findConnectionOwner(int ipProtocol, String sourceAddress, int sourcePort,
                                               String destinationAddress, int destinationPort) {
        // libbox 1.14.8 dereferences this result without a nil check
        // (experimental/libbox/service.go FindConnectionOwner). Returning null
        // aborts the process on the first SOCKS connection. M0 does not use
        // process-based routing, so a placeholder owner is enough.
        ConnectionOwner owner = new ConnectionOwner();
        owner.setUserId(0);
        owner.setUserName("");
        owner.setProcessPath("");
        owner.setAndroidPackageNames(new StringIterator() {
            @Override
            public boolean hasNext() {
                return false;
            }

            @Override
            public int len() {
                return 0;
            }

            @Override
            public String next() {
                return null;
            }
        });
        return owner;
    }

    @Override
    public NetworkInterfaceIterator getInterfaces() {
        return null;
    }

    @Override
    public boolean includeAllNetworks() {
        return false;
    }

    @Override
    public LocalDNSTransport localDNSTransport() {
        return null;
    }

    @Override
    public String lookupSFTPServer() {
        return "";
    }

    @Override
    public PlatformUser lookupUser(String username) {
        return null;
    }

    @Override
    public ShellSession openShellSession(PlatformUser user, String command, StringIterator args,
                                         String workingDirectory, int columns, int rows) {
        throw new UnsupportedOperationException("shell is not used in M0");
    }

    @Override
    public int openTun(TunOptions options) {
        throw new UnsupportedOperationException("M0 tabs use SOCKS, not TUN");
    }

    @Override
    public String readSystemSSHHostKey() {
        return "";
    }

    @Override
    public WIFIState readWIFIState() {
        return null;
    }

    @Override
    public void registerMyInterface(String name) {
    }

    @Override
    public void sendNotification(Notification notification) {
    }

    @Override
    public void startDefaultInterfaceMonitor(InterfaceUpdateListener listener) {
    }

    @Override
    public void startNeighborMonitor(NeighborUpdateListener listener) {
    }

    @Override
    public String tailscaleHostname() {
        return "litetunnel-m0";
    }

    @Override
    public boolean underNetworkExtension() {
        return false;
    }

    @Override
    public boolean usePlatformAutoDetectInterfaceControl() {
        return false;
    }

    @Override
    public boolean usePlatformBridge() {
        return false;
    }

    @Override
    public boolean usePlatformShell() {
        return false;
    }
}
