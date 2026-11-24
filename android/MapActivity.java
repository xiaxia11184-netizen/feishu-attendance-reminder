package org.local.attendancebridge;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public final class MapActivity extends Activity {
    private WebView view;
    private CancellationSignal pendingLocation;
    private LocationListener legacyListener;
    private boolean hasPreset;
    private boolean pageReady;
    private boolean askedPermission;
    private int safeTopDp = 24;
    private int safeBottomDp = 16;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        view = new WebView(this);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setDomStorageEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setUserAgentString("FeishuAttendanceAssistantMap/2.6 (Android)");
        view.addJavascriptInterface(new Picker(), "PlacePicker");
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
                if (request.isForMainFrame()) {
                    String url = request.getUrl().toString();
                    if ("https://www.openstreetmap.org/copyright".equals(url) ||
                        url.startsWith("https://map.baidu.com") ||
                        url.startsWith("https://api.map.baidu.com")) {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); }
                        catch (android.content.ActivityNotFoundException ignored) { }
                    }
                }
                return true;
            }

            @Override public void onPageFinished(WebView web, String url) {
                pageReady = true;
                applySafeInsets();
                if (hasPreset) return;
                if (hasLocationPermission()) {
                    requestLocation(false);
                } else if (!askedPermission) {
                    askedPermission = true;
                    requestPermissions(new String[] {
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    }, 1);
                }
            }
        });
        setContentView(view);
        setupEdgeToEdge();

        String anchor;
        if (getIntent().hasExtra("lat") && getIntent().hasExtra("lon")) {
            hasPreset = true;
            double lat = getIntent().getDoubleExtra("lat", 35);
            double lon = getIntent().getDoubleExtra("lon", 105);
            anchor = lat + "," + lon + ",17";
        } else {
            Location start = recentLocation();
            anchor = start == null ? "35,105,4" : start.getLatitude() + "," + start.getLongitude() + ",16";
        }

        int akId = getResources().getIdentifier("baidu_map_ak", "string", getPackageName());
        String ak = akId == 0 ? "" : getString(akId);
        try {
            String html = readAsset("map.html")
                .replace("__BAIDU_AK__", escapeJs(ak))
                .replace("__INITIAL_ANCHOR__", escapeJs(anchor));
            view.loadDataWithBaseURL("https://map.attendance.local/", html, "text/html", "UTF-8", null);
        } catch (IOException error) {
            view.loadUrl("file:///android_asset/map.html#" + anchor);
        }
    }

    private String readAsset(String name) throws IOException {
        try (InputStream stream = getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toString("UTF-8");
        }
    }

    private static String escapeJs(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"")
            .replace("\r", "").replace("\n", "");
    }

    private void setupEdgeToEdge() {
        float density = getResources().getDisplayMetrics().density;
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            view.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                safeTopDp = Math.round(safe.top / density);
                safeBottomDp = Math.round(safe.bottom / density);
                applySafeInsets();
                return insets;
            });
            view.post(() -> {
                WindowInsetsController controller = view.getWindowInsetsController();
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                if (controller != null) controller.setSystemBarsAppearance(light, light);
            });
        } else {
            getWindow().setStatusBarColor(0xffe1e8e3);
            getWindow().setNavigationBarColor(0xffe1e8e3);
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    private void applySafeInsets() {
        if (!pageReady || view == null || isDestroyed()) return;
        view.evaluateJavascript("window.setSafeInsets(" + safeTopDp + "," + safeBottomDp + ")", null);
    }

    private boolean hasLocationPermission() {
        return PlaceAlerts.hasFineLocation(this) ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private Location recentLocation() {
        if (!hasLocationPermission()) return null;
        LocationManager manager = getSystemService(LocationManager.class);
        if (manager == null) return null;
        Location best = null;
        long now = System.currentTimeMillis();
        for (String provider : manager.getProviders(true)) {
            try {
                Location fix = manager.getLastKnownLocation(provider);
                if (fix != null && now - fix.getTime() < 86400000L &&
                    (best == null || fix.getTime() > best.getTime())) best = fix;
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        return best;
    }

    private void requestLocation(boolean manual) {
        if (!hasLocationPermission()) return;
        LocationManager manager = getSystemService(LocationManager.class);
        if (manager == null) return;
        boolean hasGps = manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean hasNetwork = manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        if (!hasGps && !hasNetwork) {
            if (manual) Toast.makeText(this, "请先打开手机系统的定位开关", Toast.LENGTH_SHORT).show();
            setLocateStatus("请开启系统定位");
            return;
        }
        cancelPendingLocation();
        setLocateStatus("正在定位…");
        if (Build.VERSION.SDK_INT >= 30) {
            String provider = manager.getProviders(true).contains("fused") ? "fused"
                : (hasNetwork ? LocationManager.NETWORK_PROVIDER : LocationManager.GPS_PROVIDER);
            CancellationSignal signal = new CancellationSignal();
            pendingLocation = signal;
            try {
                manager.getCurrentLocation(provider, signal, getMainExecutor(), fix -> {
                    if (pendingLocation == signal) pendingLocation = null;
                    if (fix != null) {
                        deliverLocation(fix, manual);
                    } else if (!LocationManager.GPS_PROVIDER.equals(provider) && hasGps) {
                        requestGpsFallback(manager, manual);
                    } else {
                        setLocateStatus("暂未获取到定位，可拖动地图选点");
                    }
                });
            } catch (SecurityException | IllegalArgumentException error) {
                setLocateStatus("无法获取定位，可拖动地图选点");
            }
        } else {
            String provider = hasNetwork ? LocationManager.NETWORK_PROVIDER : LocationManager.GPS_PROVIDER;
            LocationListener listener = new LocationListener() {
                @Override public void onLocationChanged(Location fix) {
                    if (legacyListener == this) legacyListener = null;
                    if (fix != null) deliverLocation(fix, manual);
                }
                @Override public void onStatusChanged(String p, int s, Bundle e) { }
                @Override public void onProviderEnabled(String p) { }
                @Override public void onProviderDisabled(String p) { }
            };
            legacyListener = listener;
            try {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper());
            } catch (SecurityException | IllegalArgumentException error) {
                setLocateStatus("无法获取定位，可拖动地图选点");
            }
        }
    }

    private void requestGpsFallback(LocationManager manager, boolean manual) {
        if (!hasLocationPermission()) return;
        CancellationSignal signal = new CancellationSignal();
        pendingLocation = signal;
        try {
            manager.getCurrentLocation(LocationManager.GPS_PROVIDER, signal, getMainExecutor(), fix -> {
                if (pendingLocation == signal) pendingLocation = null;
                if (fix != null) deliverLocation(fix, manual);
                else setLocateStatus("暂未获取到定位，可拖动地图选点");
            });
        } catch (SecurityException | IllegalArgumentException error) {
            setLocateStatus("无法获取定位，可拖动地图选点");
        }
    }

    private void deliverLocation(Location fix, boolean force) {
        if (isDestroyed() || view == null || !pageReady) return;
        view.evaluateJavascript(
            "window.onLocation(" + fix.getLatitude() + "," + fix.getLongitude() + "," + force + ")", null);
    }

    private void setLocateStatus(String msg) {
        if (isDestroyed() || view == null || !pageReady) return;
        String safe = msg.replace("\\", "\\\\").replace("'", "\\'");
        view.evaluateJavascript("window.setLocateStatus('" + safe + "')", null);
    }

    private void cancelPendingLocation() {
        if (pendingLocation != null) {
            pendingLocation.cancel();
            pendingLocation = null;
        }
        if (legacyListener != null) {
            LocationManager manager = getSystemService(LocationManager.class);
            if (manager != null) {
                try { manager.removeUpdates(legacyListener); } catch (SecurityException ignored) { }
            }
            legacyListener = null;
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 1) {
            if (hasLocationPermission()) requestLocation(true);
            else setLocateStatus("未授权定位，可手动拖动地图选点");
        }
    }

    @Override protected void onDestroy() {
        cancelPendingLocation();
        if (view != null) view.destroy();
        super.onDestroy();
    }

    public final class Picker {
        @JavascriptInterface public void select(double latitude, double longitude) {
            if (!Double.isFinite(latitude) || !Double.isFinite(longitude) || Math.abs(latitude) > 85.051129 || Math.abs(longitude) > 180) return;
            runOnUiThread(() -> {
                setResult(RESULT_OK, new Intent().putExtra("lat", latitude).putExtra("lon", longitude));
                finish();
            });
        }

        @JavascriptInterface public void locate() {
            runOnUiThread(() -> {
                if (hasLocationPermission()) {
                    requestLocation(true);
                } else {
                    requestPermissions(new String[] {
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    }, 1);
                }
            });
        }

        @JavascriptInterface public void close() { runOnUiThread(MapActivity.this::finish); }
    }
}
