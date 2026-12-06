package com.litetunnel.spike;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;

import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public final class MainActivity extends Activity implements WebHarness.Sink {
    private static final String TAG = "M0Activity";
    private static final String RESULT_TAG = "M0RESULT";
    // Only intents that carry this token run a test. The token keeps stray
    // `am start` calls, including stale ones from scripts, out of a run.
    private static final String RUN_TOKEN = "m0-device-2026";

    private FrameLayout stage;
    private TextView logView;
    private TextView statusView;
    private WebHarness harness;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService tunnelExecutor = Executors.newSingleThreadExecutor();
    private final List<TunnelRunner.Tunnel> tunnels = new ArrayList<>();
    private final Object resultLock = new Object();
    private String baseUrl = "http://127.0.0.1:8080";
    private int webViewCount;
    private boolean backgroundRunning;
    private boolean batteryRunning;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        harness = new WebHarness(this, stage, this);
        result("device.model", android.os.Build.MODEL);
        result("device.sdk", android.os.Build.VERSION.SDK_INT);
        result("device.abi", android.os.Build.SUPPORTED_ABIS[0]);
        handler.postDelayed(() -> handleIntent(getIntent()), 500);
        handler.postDelayed(() -> harness.logMemoryOnly(), 1000);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(10));
        root.setBackgroundColor(Color.WHITE);

        statusView = new TextView(this);
        statusView.setText("LiteTunnel M0 — ready");
        statusView.setTextSize(13);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(statusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView buttons = new HorizontalScrollView(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        addButton(row, "Tunnels", v -> runTunnels(10));
        addButton(row, "Config", v -> runConfigCheck());
        addButton(row, "WebViews", v -> runWebViews("stack", 10));
        addButton(row, "Covered", v -> runWebViews("covered", 2));
        addButton(row, "Grid", v -> runWebViews("grid", 10));
        addButton(row, "GridCells", v -> runWebViews("gridcells", 10));
        addButton(row, "Touch", v -> runTouchTest());
        addButton(row, "Background", v -> runWebViews("background", 4));
        addButton(row, "Stats", v -> harness.logStats("manual"));
        addButton(row, "Service", v -> {
            M0Service.start(this);
            result("service.start", "requested");
        });
        addButton(row, "SB on", v -> runSafeBrowsing(true));
        addButton(row, "SB off", v -> runSafeBrowsing(false));
        addButton(row, "Close", v -> closeAll());
        buttons.addView(row);
        root.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.rgb(230, 230, 230));
        LinearLayout.LayoutParams stageParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f);
        root.addView(stage, stageParams);

        ScrollView scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(9);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.rgb(30, 30, 30));
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f));

        setContentView(root);
    }

    private void addButton(LinearLayout row, String text, android.view.View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        params.setMargins(0, 0, dp(6), 0);
        row.addView(button, params);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        if (intent.hasExtra("base")) {
            baseUrl = intent.getStringExtra("base");
        }
        String test = intent.getStringExtra("test");
        if (test == null) {
            return;
        }
        if (!RUN_TOKEN.equals(intent.getStringExtra("token"))) {
            result("intent.blocked", test);
            return;
        }
        int count = intent.getIntExtra("count", 10);
        count = Math.max(1, Math.min(20, count));
        switch (test) {
            case "tunnels":
                runTunnels(count);
                break;
            case "config":
                runConfigCheck();
                break;
            case "webviews":
                runWebViews("stack", count);
                break;
            case "covered":
                runWebViews("covered", 2);
                break;
            case "grid":
                runWebViews("grid", count);
                break;
            case "gridcells":
                runWebViews("gridcells", count);
                break;
            case "touch":
                runTouchTest();
                break;
            case "background":
                runWebViews("background", Math.min(4, count));
                break;
            case "battery":
                runWebViews("grid", count);
                startBatterySampling();
                break;
            case "stats":
                harness.logStats("intent");
                break;
            case "service":
                M0Service.start(this);
                result("service.start", "requested");
                break;
            case "safebrowsing_on":
                runSafeBrowsing(true);
                break;
            case "safebrowsing_off":
                runSafeBrowsing(false);
                break;
            case "close":
                closeAll();
                break;
            default:
                result("intent.unknown", test);
        }
    }

    private void runTunnels(int count) {
        status("Starting " + count + " tunnels");
        tunnelExecutor.execute(() -> {
            closeTunnels();
            for (int index = 1; index <= count; index++) {
                try {
                    TunnelRunner.Tunnel tunnel = TunnelRunner.start(
                            this, index, 11000 + index);
                    synchronized (tunnels) {
                        tunnels.add(tunnel);
                    }
                    result("tunnel." + index + ".ready_ms", tunnel.elapsedMs);
                } catch (Throwable error) {
                    Log.e(TAG, "tunnel " + index + " failed", error);
                    result("tunnel." + index + ".start_error", error.toString());
                }
            }
            result("tunnels.started", tunnels.size());
            for (TunnelRunner.Tunnel tunnel : new ArrayList<>(tunnels)) {
                probe(tunnel);
            }
            result("tunnels.done", tunnels.size());
        });
    }

    private void probe(TunnelRunner.Tunnel tunnel) {
        OkHttpClient client = new OkHttpClient.Builder()
                .proxy(new Proxy(Proxy.Type.SOCKS,
                        new InetSocketAddress("127.0.0.1", tunnel.port)))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build();
        long start = System.currentTimeMillis();
        try (Response response = client.newCall(
                        new Request.Builder().url(baseUrl + "/ip").build())
                .execute()) {
            String body = response.body() == null ? "" : response.body().string();
            result("tunnel." + tunnel.index + ".probe_ms", System.currentTimeMillis() - start);
            result("tunnel." + tunnel.index + ".http", response.code());
            result("tunnel." + tunnel.index + ".exit", body);
        } catch (Throwable error) {
            result("tunnel." + tunnel.index + ".probe_error", error.toString());
        }
    }

    private void runWebViews(String mode, int count) {
        status("WebViews: " + mode + " x" + count);
        M0Service.start(this);
        harness.create(count, baseUrl, mode);
        webViewCount = count;
        handler.postDelayed(() -> harness.logStats(mode + ".3s"), 3000);
        handler.postDelayed(() -> harness.logStats(mode + ".10s"), 10000);
        handler.postDelayed(() -> harness.logStats(mode + ".30s"), 30000);
        if ("covered".equals(mode)) {
            handler.postDelayed(() -> {
                harness.logStats("covered.15s");
                result("covered.note",
                        "bottom index 0 is behind top index 1; rAF/ticks show whether it runs");
            }, 15000);
        }
        if ("background".equals(mode)) {
            backgroundRunning = true;
            scheduleBackgroundStats();
        }
    }

    private void scheduleBackgroundStats() {
        if (!backgroundRunning) {
            return;
        }
        harness.logStats("background." + (System.currentTimeMillis() / 1000));
        harness.logMemoryOnly();
        handler.postDelayed(this::scheduleBackgroundStats, 30000);
    }

    private void startBatterySampling() {
        batteryRunning = true;
        sampleBattery();
    }

    private void sampleBattery() {
        if (!batteryRunning) {
            return;
        }
        BatteryManager manager = getSystemService(BatteryManager.class);
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null) {
            result("battery.level", battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1));
            result("battery.temp_c",
                    battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10.0);
            result("battery.voltage_mv", battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1));
            result("battery.plugged", battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1));
            result("battery.status", battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1));
        }
        result("battery.current_ua",
                manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW));
        result("battery.charge_uah",
                manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER));
        handler.postDelayed(this::sampleBattery, 30000);
    }

    private void runConfigCheck() {
        status("Checking configs on device");
        try {
            TunnelRunner.setup(this);
        } catch (Throwable error) {
            result("config.setup", "error: " + error);
            return;
        }
        ConfigCheck.run(this);
        status("Config check done");
    }

    private void runTouchTest() {
        if (harness.count() == 0) {
            status("Touch: run Grid or GridCells first");
            return;
        }
        status("Touch: " + harness.count() + " cells");
        handler.postDelayed(harness::touchGrid, 2000);
    }

    private void runSafeBrowsing(boolean enabled) {
        status("Safe Browsing " + (enabled ? "on" : "off"));
        try {
            ProxyConfig config = new ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:8888")
                    .build();
            ProxyController.getInstance().setProxyOverride(config, tunnelExecutor, () -> {
                result("safebrowsing.proxy", "set");
                runOnUiThread(() -> {
                    harness.setSafeBrowsing(enabled);
                    harness.createRaw(1, "https://example.com/", "stack");
                    result("safebrowsing.enabled", enabled);
                    handler.postDelayed(() -> harness.logStats("safebrowsing")
                            , 20000);
                });
            });
        } catch (Throwable error) {
            result("safebrowsing.error", error.toString());
        }
    }

    private void closeAll() {
        backgroundRunning = false;
        batteryRunning = false;
        harness.destroyAll();
        closeTunnels();
        M0Service.stop(this);
        try {
            ProxyController.getInstance().clearProxyOverride(tunnelExecutor, () -> {
            });
        } catch (Throwable ignored) {
        }
        status("closed");
        result("close", "done");
    }

    private void closeTunnels() {
        List<TunnelRunner.Tunnel> copy;
        synchronized (tunnels) {
            copy = new ArrayList<>(tunnels);
            tunnels.clear();
        }
        for (TunnelRunner.Tunnel tunnel : copy) {
            TunnelRunner.close(tunnel);
        }
        if (!copy.isEmpty()) {
            result("tunnels.closed", copy.size());
        }
    }

    @Override
    public void result(String key, Object value) {
        try {
            JSONObject object = new JSONObject();
            object.put("key", key);
            object.put("value", value == null ? JSONObject.NULL : value);
            object.put("time", System.currentTimeMillis());
            String line = object.toString();
            Log.i(RESULT_TAG, line);
            synchronized (resultLock) {
                File file = new File(getFilesDir(), "m0-results.jsonl");
                try (FileWriter writer = new FileWriter(file, true)) {
                    writer.write(line);
                    writer.write('\n');
                }
            }
            runOnUiThread(() -> {
                logView.append(line);
                logView.append("\n");
            });
        } catch (IOException | org.json.JSONException error) {
            Log.e(TAG, "result failed", error);
        }
    }

    private void status(String text) {
        runOnUiThread(() -> {
            statusView.setText(text);
            result("status", text);
        });
    }

    @Override
    protected void onDestroy() {
        backgroundRunning = false;
        batteryRunning = false;
        if (harness != null) {
            harness.destroyAll();
        }
        closeTunnels();
        tunnelExecutor.shutdownNow();
        super.onDestroy();
    }
}
