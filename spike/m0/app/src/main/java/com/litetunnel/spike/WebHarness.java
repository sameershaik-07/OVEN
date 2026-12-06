package com.litetunnel.spike;

import android.content.Context;
import android.graphics.Color;
import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class WebHarness {
    private static final String TAG = "M0Web";

    interface Sink {
        void result(String key, Object value);
    }

    private final Context context;
    private final FrameLayout stage;
    private final Sink sink;
    private final List<WebView> views = new ArrayList<>();
    private long firstCreateMs = -1;
    private boolean safeBrowsing;

    WebHarness(Context context, FrameLayout stage, Sink sink) {
        this.context = context;
        this.stage = stage;
        this.sink = sink;
    }

    int count() {
        return views.size();
    }

    WebView get(int index) {
        return views.get(index);
    }

    void create(int count, String baseUrl, String mode) {
        String[] urls = new String[count];
        for (int index = 0; index < count; index++) {
            urls[index] = baseUrl + "/test.html?tab=" + (index + 1)
                    + "&t=" + System.currentTimeMillis();
        }
        createInternal(count, mode, urls);
    }

    void createRaw(int count, String url, String mode) {
        String[] urls = new String[count];
        for (int index = 0; index < count; index++) {
            urls[index] = url;
        }
        createInternal(count, mode, urls);
    }

    void setSafeBrowsing(boolean enabled) {
        safeBrowsing = enabled;
        for (WebView view : views) {
            view.getSettings().setSafeBrowsingEnabled(enabled);
        }
    }

    private void createInternal(int count, String mode, String[] urls) {
        destroyAll();
        long firstStart = SystemClock.uptimeMillis();
        for (int index = 1; index <= count; index++) {
            long start = SystemClock.uptimeMillis();
            WebView webView = new WebView(context);
            if (index == 1) {
                firstCreateMs = SystemClock.uptimeMillis() - start;
            }
            configure(webView, index);
            stage.addView(webView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            views.add(webView);
        }
        sink.result("webview.create.first_ms", firstCreateMs);
        sink.result("webview.create.total_ms", SystemClock.uptimeMillis() - firstStart);

        if ("grid".equals(mode)) {
            stage.post(() -> layoutGrid(false));
        } else if ("gridcells".equals(mode)) {
            stage.post(() -> layoutGrid(true));
        } else {
            for (WebView view : views) {
                view.setVisibility(WebView.VISIBLE);
            }
            if (!views.isEmpty()) {
                views.get(views.size() - 1).bringToFront();
            }
        }
        for (int index = 0; index < views.size(); index++) {
            views.get(index).loadUrl(urls[index]);
        }
    }

    private void configure(WebView webView, int index) {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setSafeBrowsingEnabled(safeBrowsing);
        WebView.setWebContentsDebuggingEnabled(true);
        webView.setBackgroundColor(Color.WHITE);
        webView.setWebViewClient(new WebViewClient() {
            private final long start = SystemClock.uptimeMillis();

            @Override
            public void onPageFinished(WebView view, String url) {
                sink.result("webview.load." + index + ".ms",
                        SystemClock.uptimeMillis() - start);
                sink.result("webview.load." + index + ".url", url);
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                sink.result("webview.error." + index,
                        errorCode + " " + description + " " + failingUrl);
            }
        });
    }

    private void layoutGrid(boolean cells) {
        int width = stage.getWidth();
        int height = stage.getHeight();
        if (width == 0 || height == 0) {
            stage.post(() -> layoutGrid(cells));
            return;
        }
        int columns = 2;
        int rows = (views.size() + columns - 1) / columns;
        int cellWidth = width / columns;
        int cellHeight = height / rows;
        for (int index = 0; index < views.size(); index++) {
            WebView view = views.get(index);
            int column = index % columns;
            int row = index / columns;
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    cells ? cellWidth : width,
                    cells ? cellHeight : height);
            view.setLayoutParams(params);
            view.setVisibility(WebView.VISIBLE);
            if (cells) {
                view.setScaleX(1f);
                view.setScaleY(1f);
                view.setTranslationX(column * cellWidth);
                view.setTranslationY(row * cellHeight);
            } else {
                float scaleX = (float) cellWidth / width;
                float scaleY = (float) cellHeight / height;
                view.setPivotX(0f);
                view.setPivotY(0f);
                view.setScaleX(scaleX);
                view.setScaleY(scaleY);
                view.setTranslationX(column * cellWidth);
                view.setTranslationY(row * cellHeight);
            }
        }
        sink.result("grid.cell", cellWidth + "x" + cellHeight);
        sink.result("grid.mode", cells ? "cells" : "scaled");
    }

    void logStats(String tag) {
        for (int index = 0; index < views.size(); index++) {
            final int viewIndex = index;
            views.get(index).evaluateJavascript(
                    "(window.m0stats ? JSON.stringify(window.m0stats()) : '{}')",
                    value -> sink.result(tag + "." + viewIndex, value));
        }
        Debug.MemoryInfo info = new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        sink.result("pss_kb", info.getTotalPss());
        sink.result("java_heap_kb", info.dalvikPrivateDirty + info.dalvikPss);
    }

    void logMemoryOnly() {
        Debug.MemoryInfo info = new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        sink.result("pss_kb", info.getTotalPss());
        sink.result("webviews", views.size());
    }

    void touchGrid() {
        if (views.isEmpty()) {
            sink.result("touch.error", "no webviews");
            return;
        }
        for (WebView view : views) {
            view.evaluateJavascript(
                    "m0.taps=0;m0.lastTap=null;document.getElementById('taps').textContent='0'", null);
        }
        stage.postDelayed(() -> {
            for (int index = 0; index < views.size(); index++) {
                WebView view = views.get(index);
                float x = view.getTranslationX() + view.getWidth() * view.getScaleX() / 2f;
                float y = view.getTranslationY() + view.getHeight() * view.getScaleY() / 2f;
                long downTime = SystemClock.uptimeMillis();
                sendTouch(downTime, downTime, MotionEvent.ACTION_DOWN, x, y);
                sendTouch(downTime, downTime + 60, MotionEvent.ACTION_UP, x, y);
                sink.result("touch." + (index + 1) + ".at", Math.round(x) + "," + Math.round(y));
            }
            stage.postDelayed(this::readTaps, 800);
        }, 500);
    }

    private void sendTouch(long downTime, long eventTime, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        stage.dispatchTouchEvent(event);
        event.recycle();
    }

    private void readTaps() {
        for (int index = 0; index < views.size(); index++) {
            final int cell = index + 1;
            views.get(index).evaluateJavascript(
                    "JSON.stringify({taps:m0.taps,lastTap:m0.lastTap,scrollY:window.scrollY})",
                    value -> sink.result("touch." + cell + ".result", value));
        }
        sink.result("touch.note", "one tap per cell at visual centre; result should show taps=1 in cell N");
    }

    void destroyAll() {
        for (WebView view : views) {
            stage.removeView(view);
            view.stopLoading();
            view.loadUrl("about:blank");
            view.destroy();
        }
        views.clear();
        Log.i(TAG, "destroyed all WebViews");
    }
}
