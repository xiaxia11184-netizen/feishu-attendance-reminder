package org.local.attendancebridge;

import android.Manifest;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class PlaceAlerts extends BroadcastReceiver {
    private static final String TRANSITION = "org.local.attendancebridge.PLACE_TRANSITION";
    private static final long STATE_LIFETIME = 12 * 60 * 60 * 1000L;
    private static final Set<String> registered = new HashSet<>();

    static final class Place {
        final String id;
        final String name;
        final double latitude;
        final double longitude;
        final int radius;
        final boolean departure;
        final boolean arrival;

        Place(String id, String name, double latitude, double longitude, int radius, boolean departure, boolean arrival) {
            this.id = id == null ? UUID.randomUUID().toString() : id;
            this.name = name;
            this.latitude = latitude;
            this.longitude = longitude;
            this.radius = radius;
            this.departure = departure;
            this.arrival = arrival;
        }
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("places", Context.MODE_PRIVATE);
    }

    static List<Place> load(Context context) {
        List<Place> places = new ArrayList<>();
        try {
            JSONArray list = new JSONArray(preferences(context).getString("items", "[]"));
            for (int i = 0; i < list.length(); ++i) {
                JSONObject item = list.getJSONObject(i);
                places.add(new Place(item.getString("id"), item.getString("name"), item.getDouble("lat"),
                    item.getDouble("lon"), item.getInt("meters"), item.getBoolean("enabled"), item.optBoolean("arrival", false)));
            }
        } catch (JSONException error) { android.util.Log.w("AttendancePlaces", "Could not read stored places"); }
        return places;
    }

    static void save(Context context, List<Place> places) {
        JSONArray list = new JSONArray();
        try {
            for (Place place : places) {
                list.put(new JSONObject().put("id", place.id).put("name", place.name).put("lat", place.latitude)
                    .put("lon", place.longitude).put("meters", place.radius).put("enabled", place.departure).put("arrival", place.arrival));
            }
        } catch (JSONException error) { throw new IllegalArgumentException("地点坐标无效", error); }
        preferences(context).edit().putString("items", list.toString()).apply();
    }

    static boolean hasFineLocation(Context context) { return allowed(context, Manifest.permission.ACCESS_FINE_LOCATION); }

    static boolean hasBackgroundLocation(Context context) {
        return hasFineLocation(context) && (Build.VERSION.SDK_INT < 29 || allowed(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION));
    }

    private static boolean allowed(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static void recordAttendance(Context context, SharedPreferences attendance, String state, long time, boolean recentSignIn) {
        long previous = attendance.getLong("localObservedAt", 0);
        boolean changed = !state.equals(attendance.getString("localState", "")) || time - previous >= STATE_LIFETIME;
        if (changed || time - previous >= 30000) {
            SharedPreferences.Editor edit = attendance.edit().putLong("localObservedAt", time).putString("localState", state);
            if (changed) edit.putString("localSession", UUID.randomUUID().toString()).putLong("localStartedAt", time);
            edit.apply();
        }
        if (changed) {
            SharedPreferences settings = preferences(context);
            settings.edit().remove("lidSession").remove("outsideSession").apply();
            Place oldStart = startPlace(context);
            if (oldStart != null) unregister(context, oldStart);
            settings.edit().remove("startSession").apply();
        }
        if ("active".equals(state) && recentSignIn) captureStartIfNeeded(context, attendance.getLong("localStartedAt", time));
    }

    static String activeSession(Context context, long now) {
        SharedPreferences attendance = context.getSharedPreferences("attendance", Context.MODE_PRIVATE);
        long previous = attendance.getLong("localObservedAt", 0);
        if (previous <= 0 || now < previous || now - previous >= STATE_LIFETIME ||
            !"active".equals(attendance.getString("localState", ""))) return "";
        return attendance.getString("localSession", "");
    }

    static void register(Context context, Place place) {
        if (!tracks(context, place) || registered.contains(place.id) || !hasBackgroundLocation(context)) return;
        LocationManager location = context.getSystemService(LocationManager.class);
        PendingIntent pending = pending(context, place.id);
        try {
            location.addProximityAlert(place.latitude, place.longitude, place.radius, -1, pending);
            registered.add(place.id);
        }
        catch (SecurityException error) { android.util.Log.w("AttendancePlaces", "Location permission missing"); }
    }

    static void unregister(Context context, Place place) {
        registered.remove(place.id);
        LocationManager location = context.getSystemService(LocationManager.class);
        PendingIntent pending = pending(context, place.id);
        try { location.removeProximityAlert(pending); }
        catch (SecurityException error) { android.util.Log.w("AttendancePlaces", "Location permission removed"); }
        pending.cancel();
        preferences(context).edit().remove("inside-" + place.id).apply();
    }

    private static PendingIntent pending(Context context, String id) {
        Intent intent = new Intent(context, PlaceAlerts.class).setAction(TRANSITION)
            .setData(Uri.parse("attendance://place/" + id));
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        return PendingIntent.getBroadcast(context, 0, intent, flags);
    }

    static void registerEnabled(Context context) {
        for (Place place : monitored(context)) register(context, place);
    }

    static boolean usesDepartureLocation(Context context) { return !mode(context).equals("lid"); }

    static boolean tracks(Context context, Place place) {
        return place.arrival || (place.departure && usesDepartureLocation(context));
    }

    static String mode(Context context) { return preferences(context).getString("mode", "lid"); }

    static void changeMode(Context context, String mode) {
        boolean tracked = usesDepartureLocation(context);
        preferences(context).edit().putString("mode", mode).remove("outsideSession").apply();
        if (usesDepartureLocation(context)) registerEnabled(context);
        else if (tracked) {
            for (Place place : monitored(context)) {
                if (place.departure && !place.arrival) unregister(context, place);
            }
        }
    }

    static Place startPlace(Context context) {
        SharedPreferences prefs = preferences(context);
        if (!prefs.contains("startSession")) return null;
        return new Place("checkin-location", "本段签到地点", Double.longBitsToDouble(prefs.getLong("startLat", 0)),
            Double.longBitsToDouble(prefs.getLong("startLon", 0)), prefs.getInt("startRadius", 150),
            prefs.getBoolean("useStart", false), false);
    }

    private static List<Place> monitored(Context context) {
        List<Place> places = load(context);
        SharedPreferences prefs = preferences(context);
        String session = activeSession(context, System.currentTimeMillis());
        if (!session.isEmpty() && session.equals(prefs.getString("startSession", ""))) {
            Place place = startPlace(context);
            if (place != null) places.add(place);
        }
        return places;
    }

    private static boolean capturing;

    private static void captureStartIfNeeded(Context context, long startedAt) {
        long now = System.currentTimeMillis();
        SharedPreferences prefs = preferences(context);
        String session = activeSession(context, now);
        if (capturing || session.isEmpty() || !usesDepartureLocation(context) || !prefs.getBoolean("useStart", false) ||
            !hasBackgroundLocation(context) || session.equals(prefs.getString("startSession", "")) || now - startedAt >= 45000) return;

        LocationManager manager = context.getSystemService(LocationManager.class);
        String provider = manager.getProviders(true).contains("fused") ? "fused" : LocationManager.GPS_PROVIDER;
        if (!manager.isProviderEnabled(provider)) return;
        if (Build.VERSION.SDK_INT < 30) {
            try { saveStart(context, session, startedAt, manager.getLastKnownLocation(provider)); }
            catch (SecurityException ignored) { }
            return;
        }
        capturing = true;
        CancellationSignal cancel = new CancellationSignal();
        Handler handler = new Handler(Looper.getMainLooper());
        Runnable timeout = () -> { cancel.cancel(); capturing = false; };
        try {
            manager.getCurrentLocation(provider, cancel, context.getMainExecutor(), fix -> {
                handler.removeCallbacks(timeout);
                capturing = false;
                saveStart(context, session, startedAt, fix);
            });
            handler.postDelayed(timeout, Math.max(1000, 45000 - (now - startedAt)));
        } catch (IllegalArgumentException | SecurityException error) { capturing = false; }
    }

    private static void saveStart(Context context, String session, long startedAt, Location fix) {
        long now = System.currentTimeMillis();
        SharedPreferences prefs = preferences(context);
        if (fix == null || !fix.hasAccuracy() || now - fix.getTime() > 30000 || now - startedAt > 45000 ||
            fix.getAccuracy() > prefs.getInt("startRadius", 150) || !session.equals(activeSession(context, now))) return;
        prefs.edit().putString("startSession", session).putLong("startLat", Double.doubleToLongBits(fix.getLatitude()))
            .putLong("startLon", Double.doubleToLongBits(fix.getLongitude())).putBoolean("inside-checkin-location", true).apply();
        register(context, startPlace(context));
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
                SharedPreferences prefs = preferences(context);
                SharedPreferences.Editor reset = prefs.edit().remove("lidSession").remove("outsideSession");
                for (Place place : monitored(context)) reset.remove("inside-" + place.id);
                reset.apply();
            }
            registerEnabled(context);
            return;
        }
        if (!TRANSITION.equals(action) || intent.getData() == null || !hasBackgroundLocation(context) ||
            !intent.hasExtra(LocationManager.KEY_PROXIMITY_ENTERING)) return;
        String id = intent.getData().getLastPathSegment();
        SharedPreferences prefs = preferences(context);
        boolean entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false);
        List<Place> places = monitored(context);
        for (Place place : places) {
            if (!place.id.equals(id) || !tracks(context, place)) continue;
            String inside = "inside-" + id;
            boolean wasInside = prefs.getBoolean(inside, false);
            boolean arriving = entering && place.arrival && places.stream()
                .noneMatch(spot -> spot.arrival && prefs.getBoolean("inside-" + spot.id, false));
            prefs.edit().putBoolean(inside, entering).apply();
            if (arriving) ClockReminder.remindCheckIn(context);
            if (place.departure && usesDepartureLocation(context)) {
                if (entering) prefs.edit().remove("outsideSession").apply();
                else if (wasInside) onExit(context, places, prefs);
            }
            break;
        }
    }

    private static void onExit(Context context, List<Place> places, SharedPreferences prefs) {
        String session = activeSession(context, System.currentTimeMillis());
        if (session.isEmpty()) return;
        for (Place place : places) {
            if (place.departure && prefs.getBoolean("inside-" + place.id, false)) return;
        }
        prefs.edit().putString("outsideSession", session).apply();
        evaluate(context, session, prefs);
    }

    static void lidChanged(Context context, boolean closed, long eventTime) {
        String session = activeSession(context, System.currentTimeMillis());
        if (session.isEmpty()) return;
        long start = context.getSharedPreferences("attendance", Context.MODE_PRIVATE).getLong("localStartedAt", 0);
        if (eventTime < start) return;
        SharedPreferences prefs = preferences(context);
        prefs.edit().putString("lidSession", closed ? session : "").apply();
        if (closed) evaluate(context, session, prefs);
    }

    private static void evaluate(Context context, String session, SharedPreferences prefs) {
        if (!AttendanceService.isConnected() || session.equals(prefs.getString("lastAlertSession", ""))) return;
        boolean closed = session.equals(prefs.getString("lidSession", ""));
        boolean outside = session.equals(prefs.getString("outsideSession", ""));
        if (DepartureConditions.ready(mode(context), closed, outside) && ClockReminder.schedule(context, ClockReminder.CHECKOUT_LABEL))
            prefs.edit().putString("lastAlertSession", session).apply();
    }
}
