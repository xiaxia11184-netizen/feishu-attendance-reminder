package org.local.attendancebridge;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

public final class AttendanceService extends AccessibilityService {
    static final String FEISHU = "com.ss.android.lark";
    private static boolean connected;
    private static final Pattern TOPIC = Pattern.compile("attendance-[a-f0-9]{32}");
    private static final Pattern CARD = Pattern.compile("(?:^|.*/)card[0-9]+$");
    private static final Pattern CURRENT = Pattern.compile("(?:^|.*/)last_clock_timeline_card$");
    private static final Pattern PUNCHED = Pattern.compile("^已打卡\\s*([0-9]{1,2}):([0-9]{2})(?:\\D.*)?$");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private final Runnable scan = () -> { scanPending = false; scan(); };
    private boolean scanPending;
    private boolean receiverRegistered;
    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { ClockReminder.receive(AttendanceService.this, intent); }
    };
    private String lastState;
    private String lastKey;
    private long lastAttempt;
    private boolean stopped;

    static boolean validTopic(String key) { return key != null && TOPIC.matcher(key).matches(); }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!FEISHU.contentEquals(event.getPackageName() == null ? "" : event.getPackageName())) return;
        if (scanPending) return;
        scanPending = true;
        handler.postDelayed(scan, 220);
    }

    @Override protected void onServiceConnected() {
        connected = true;
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(ClockReminder.TOPIC_ACTION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(clockReceiver, filter, Context.RECEIVER_EXPORTED);
            else registerReceiver(clockReceiver, filter);
            receiverRegistered = true;
        }
        handler.post(scan);
    }
    @Override public void onInterrupt() { handler.removeCallbacks(scan); scanPending = false; }

    @Override public boolean onUnbind(Intent intent) {
        connected = false;
        return super.onUnbind(intent);
    }

    static boolean isConnected() { return connected; }

    @Override public void onDestroy() {
        stopped = true;
        connected = false;
        if (receiverRegistered) unregisterReceiver(clockReceiver);
        handler.removeCallbacksAndMessages(null);
        requests.shutdownNow();
        super.onDestroy();
    }

    private void scan() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        Timeline timeline = new Timeline();
        try {
            if (!FEISHU.contentEquals(root.getPackageName() == null ? "" : root.getPackageName())) return;
            readTimeline(root, timeline, 0);
        } finally { root.recycle(); }

        String state = timeline.state();
        if (state == null) return;
        SharedPreferences preferences = getSharedPreferences("attendance", MODE_PRIVATE);
        long observedAt = System.currentTimeMillis();
        PlaceAlerts.recordAttendance(this, preferences, state, observedAt, timeline.recentSignIn());
        String key = preferences.getString("key", "");
        if (!validTopic(key)) return;
        long elapsed = SystemClock.elapsedRealtime();
        if (state.equals(lastState) && key.equals(lastKey) && elapsed - lastAttempt < 300000) return;
        lastState = state;
        lastKey = key;
        lastAttempt = elapsed;
        requests.execute(() -> sync(preferences, key, state, observedAt));
    }

    private void sync(SharedPreferences preferences, String key, String state, long observedAt) {
        boolean published = false;
        for (int attempt = 0; attempt < 2 && !Thread.currentThread().isInterrupted(); attempt++) {
            try {
                publish(key, state, observedAt);
                published = true;
                break;
            } catch (Exception error) {
                try { if (attempt == 0) Thread.sleep(2500); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        }
        final boolean delivered = published;
        handler.post(() -> {
            if (stopped || !key.equals(lastKey) || !state.equals(lastState)) return;
            if (!delivered) lastAttempt = SystemClock.elapsedRealtime() - 285000;
            String text = state.equals("active") ? "本段已签到，等候签退" : "当前没有未签退的时段";
            preferences.edit().putString("status", delivered ? "已同步 · " + text : "手机同步失败，请检查 ntfy 网络").apply();
        });
    }

    private static void publish(String key, String state, long observedAt) throws Exception {
        byte[] topicHash = MessageDigest.getInstance("SHA-256").digest(("state:" + key).getBytes(StandardCharsets.UTF_8));
        String control = "attendance-state-" + hex(topicHash).substring(0, 32);
        String message = "v1:" + state + ":" + observedAt;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signed = message + ":" + hex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        byte[] json = new JSONObject().put("topic", control).put("message", signed).put("firebase", "no")
            .toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection client = (HttpsURLConnection) new URL("https://ntfy.sh/").openConnection();
        try {
            client.setInstanceFollowRedirects(false);
            client.setConnectTimeout(7500);
            client.setReadTimeout(7500);
            client.setRequestMethod("POST");
            client.setDoOutput(true);
            client.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            client.setFixedLengthStreamingMode(json.length);
            try (OutputStream out = client.getOutputStream()) { out.write(json); }
            if (client.getResponseCode() != 200) throw new java.io.IOException("ntfy rejected the update");
        } finally { client.disconnect(); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) output.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return output.toString();
    }

    private static void readTimeline(AccessibilityNodeInfo node, Timeline timeline, int depth) {
        if (depth > 64) return;
        String id = node.getViewIdResourceName();
        CharSequence text = node.getText();
        if (text != null && "考勤规则".contentEquals(text)) timeline.hasRules = true;
        if (id != null && (CARD.matcher(id).find() || CURRENT.matcher(id).find())) {
            Card card = new Card();
            readCard(node, card, 0);
            if (CURRENT.matcher(id).find()) timeline.current = card;
            else {
                int ordinal = Integer.parseInt(id.substring(id.lastIndexOf("card") + 4));
                if (card.complete && card.phase != null && ordinal > timeline.lastOrdinal) {
                    timeline.lastCompleted = card;
                    timeline.lastOrdinal = ordinal;
                }
            }
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try { readTimeline(child, timeline, depth + 1); }
            finally { child.recycle(); }
        }
    }

    private static void readCard(AccessibilityNodeInfo node, Card card, int depth) {
        if (depth > 16) return;
        CharSequence text = node.getText();
        if (text != null) {
            String label = text.toString().trim();
            if (card.phase == null && (label.equals("上班") || label.equals("下班"))) card.phase = label;
            Matcher punch = PUNCHED.matcher(label);
            if (punch.matches()) {
                card.complete = true;
                card.punchMinutes = Integer.parseInt(punch.group(1)) * 60 + Integer.parseInt(punch.group(2));
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try { readCard(child, card, depth + 1); }
            finally { child.recycle(); }
        }
    }

    private static final class Card {
        String phase;
        boolean complete;
        int punchMinutes = -1;
    }

    private static final class Timeline {
        boolean hasRules;
        Card current;
        Card lastCompleted;
        int lastOrdinal = -1;

        String state() {
            if (!hasRules || current == null || current.phase == null) return null;
            if (current.complete) return current.phase.equals("上班") ? "active" : "idle";
            if (current.phase.equals("上班")) return "idle";
            return lastCompleted != null && "上班".equals(lastCompleted.phase) ? "active" : null;
        }

        boolean recentSignIn() {
            Card latest = current != null && current.complete ? current : lastCompleted;
            if (latest == null || !"上班".equals(latest.phase) || latest.punchMinutes < 0) return false;
            Calendar now = Calendar.getInstance();
            int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
            return (minute - latest.punchMinutes + 1440) % 1440 <= 2;
        }
    }
}
