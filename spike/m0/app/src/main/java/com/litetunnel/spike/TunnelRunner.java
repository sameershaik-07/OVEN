package com.litetunnel.spike;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.SetupOptions;

/**
 * Owns the libbox command servers used as per-tab tunnels.
 *
 * libbox 1.14.8 has no BoxService class. Its service API is CommandServer:
 * startOrReloadService(config, options), closeService(), close().
 */
final class TunnelRunner {
    private static final String TAG = "M0Tunnel";
    static final int FIRST_PORT = 10001;

    static final class Tunnel {
        final int index;
        final int port;
        final CommandServer server;
        final long startMs;
        final long elapsedMs;

        Tunnel(int index, int port, CommandServer server, long startMs, long elapsedMs) {
            this.index = index;
            this.port = port;
            this.server = server;
            this.startMs = startMs;
            this.elapsedMs = elapsedMs;
        }
    }

    private static boolean setupDone;

    private TunnelRunner() {
    }

    static synchronized void setup(Context context) throws Exception {
        if (setupDone) {
            return;
        }
        File base = new File(context.getFilesDir(), "m0");
        File working = new File(context.getNoBackupFilesDir(), "m0");
        File temp = new File(context.getCacheDir(), "m0");
        if (!base.exists() && !base.mkdirs()) {
            throw new IOException("cannot create " + base);
        }
        if (!working.exists() && !working.mkdirs()) {
            throw new IOException("cannot create " + working);
        }
        if (!temp.exists() && !temp.mkdirs()) {
            throw new IOException("cannot create " + temp);
        }

        // libbox 1.14.8 writes the full config (including credentials) to
        // BasePath/configuration.json, redirects stderr to
        // WorkingPath/CrashReport-<source>.log, and writes platform metadata.
        // Point all three at /dev/null so the spike leaves nothing on disk.
        // This is an M0 finding: the production app needs the same guard or
        // an upstream change.
        linkToNull(new File(base, "configuration.json"));
        linkToNull(new File(working, "CrashReport-m0.log"));
        linkToNull(new File(working, "PlatformMetadata-m0.json"));

        SetupOptions options = new SetupOptions();
        options.setBasePath(base.getAbsolutePath());
        options.setWorkingPath(working.getAbsolutePath());
        options.setTempPath(temp.getAbsolutePath());
        options.setFixAndroidStack(false);
        options.setCommandServerListenPort(0);
        options.setCommandServerSecret("");
        options.setLogMaxLines(200);
        options.setDebug(false);
        options.setCrashReportSource("m0");
        options.setAppVersion("0.1.0-m0");
        options.setAppMarketingVersion("0.1.0");
        options.setOomKillerEnabled(false);
        options.setOomKillerDisabled(true);
        options.setOomMemoryLimit(0);
        options.setPowerReportEnabled(false);
        options.setPlatformMetadata("");
        Libbox.setup(options);
        setupDone = true;
        Log.i(TAG, "Libbox.setup done base=" + base + " working=" + working);
    }

    private static void linkToNull(File target) throws IOException {
        Path path = target.toPath();
        if (Files.isSymbolicLink(path)) {
            return;
        }
        if (Files.exists(path)) {
            Files.delete(path);
        }
        Files.createSymbolicLink(path, new File("/dev/null").toPath());
    }

    static Tunnel start(Context context, int index, int proxyPort) throws Exception {
        setup(context);
        String config = socksConfig(index, proxyPort);
        Libbox.checkConfig(config);
        CommandServer server = Libbox.newCommandServer(new M0CommandHandler(), new M0Platform());
        long start = SystemClock.uptimeMillis();
        // Start() is deliberately not called: it creates a per-process Unix
        // socket, and the M0 spike does not need the gRPC control channel.
        server.startOrReloadService(config, new OverrideOptions());
        long elapsed = SystemClock.uptimeMillis() - start;
        Log.i(TAG, "tunnel " + index + " port " + (FIRST_PORT + index - 1)
                + " started in " + elapsed + " ms");
        return new Tunnel(index, FIRST_PORT + index - 1, server, start, elapsed);
    }

    static void close(Tunnel tunnel) {
        if (tunnel == null) {
            return;
        }
        try {
            tunnel.server.closeService();
        } catch (Throwable error) {
            Log.w(TAG, "closeService " + tunnel.index + ": " + error);
        }
        try {
            tunnel.server.close();
        } catch (Throwable error) {
            Log.w(TAG, "close " + tunnel.index + ": " + error);
        }
    }

    static String socksConfig(int index, int proxyPort) {
        int listenPort = FIRST_PORT + index - 1;
        String inbound = "in-tab-" + index;
        String outbound = "out-tab-" + index;
        return "{"
                + "\"log\":{\"level\":\"warn\"},"
                + "\"experimental\":{\"cache_file\":{\"enabled\":false}},"
                + "\"inbounds\":[{\"type\":\"socks\",\"tag\":\"" + inbound + "\","
                + "\"listen\":\"127.0.0.1\",\"listen_port\":" + listenPort + "}],"
                + "\"outbounds\":["
                + "{\"type\":\"socks\",\"tag\":\"" + outbound + "\","
                + "\"server\":\"127.0.0.1\",\"server_port\":" + proxyPort + ",\"version\":\"5\"},"
                + "{\"type\":\"block\",\"tag\":\"block-all\"}"
                + "],"
                + "\"route\":{\"rules\":[{\"inbound\":[\"" + inbound + "\"],"
                + "\"action\":\"route\",\"outbound\":\"" + outbound + "\"}],"
                + "\"final\":\"block-all\"}"
                + "}";
    }
}
