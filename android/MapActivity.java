package org.local.attendancebridge;

import android.app.Activity;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public final class MapActivity extends Activity {
    private WebView view;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        view = new WebView(this);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setUserAgentString("FeishuAttendanceAssistantMap/2.0 (Android)");
        view.addJavascriptInterface(new Picker(), "PlacePicker");
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
                if (request.isForMainFrame() && request.getUrl().equals(Uri.parse("https://www.openstreetmap.org/copyright"))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); }
                    catch (android.content.ActivityNotFoundException ignored) { }
                }
                return true;
            }
        });
        setContentView(view);
        Location start = recentLocation();
        String anchor = start == null ? "30,105,4" : start.getLatitude() + "," + start.getLongitude() + ",15";
        view.loadUrl("file:///android_asset/map.html#" + anchor);
    }

    private Location recentLocation() {
        if (!PlaceAlerts.hasFineLocation(this)) return null;
        LocationManager manager = getSystemService(LocationManager.class);
        Location best = null;
        for (String provider : manager.getProviders(true)) {
            try {
                Location fix = manager.getLastKnownLocation(provider);
                if (fix != null && System.currentTimeMillis() - fix.getTime() < 300000 && (best == null || fix.getTime() > best.getTime())) best = fix;
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        return best;
    }

    @Override protected void onDestroy() {
        view.destroy();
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

        @JavascriptInterface public void close() { runOnUiThread(MapActivity.this::finish); }
    }
}
