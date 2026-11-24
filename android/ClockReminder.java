package org.local.attendancebridge;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.AlarmClock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class ClockReminder {
    static final String TOPIC_ACTION = "io.heckel.ntfy.MESSAGE_RECEIVED";
    static final String CHECKOUT_LABEL = "飞书签退提醒";
    private static final long SIGNAL_LIFETIME = 120000;
    private static final long CHECKIN_COOLDOWN = 60000;

    static String topic(String key) {
        byte[] bytes = ("clock:" + key).getBytes(StandardCharsets.UTF_8);
        try { return "attendance-clock-" + hex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 32); }
        catch (java.security.GeneralSecurityException error) { throw new IllegalStateException(error); }
    }

    static String signature(String key, String body) throws java.security.GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return hex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    static String hex(byte[] bytes) {
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) output.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return output.toString();
    }

    static void receive(Context context, Intent intent) {
        SharedPreferences attendance = context.getSharedPreferences("attendance", Context.MODE_PRIVATE);
        String key = attendance.getString("key", "");
        String base = intent.getStringExtra("base_url");
        if (!TOPIC_ACTION.equals(intent.getAction()) || !AttendanceService.validTopic(key) ||
            !("https://ntfy.sh".equals(base) || "https://ntfy.sh/".equals(base)) || !topic(key).equals(intent.getStringExtra("topic"))) return;
        String message = intent.getStringExtra("message");
        if (message == null || message.length() > 140) return;
        String[] fields = message.split(":", -1);
        if (fields.length != 4 || !fields[0].equals("v1")) return;
        try {
            long time = Long.parseLong(fields[2]);
            long now = System.currentTimeMillis();
            if (time > now + 120000 || now - time > SIGNAL_LIFETIME) return;
            String expected = signature(key, fields[0] + ":" + fields[1] + ":" + fields[2]);
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), fields[3].getBytes(StandardCharsets.US_ASCII))) return;
            String event = fields[1];
            if (!event.equals("opened") && !event.equals("closed") && !event.equals("checkin") && !event.equals("test")) return;
            String latest = event.equals("opened") || event.equals("closed") ? "lastLidSignal" : "lastSignal-" + event;
            if (time <= attendance.getLong(latest, 0)) return;
            attendance.edit().putLong(latest, time).apply();
            android.util.Log.i("AttendanceClock", "Received verified computer signal: " + event);
            switch (event) {
                case "opened":
                case "closed":
                    PlaceAlerts.lidChanged(context, event.equals("closed"), time);
                    break;
                case "checkin":
                    remindCheckIn(context);
                    break;
                case "test":
                    schedule(context, "飞书考勤倒计时测试");
                    break;
                default: break;
            }
        } catch (java.security.GeneralSecurityException | NumberFormatException error) {
            android.util.Log.w("AttendanceClock", "Ignored invalid clock signal");
        }
    }

    static void remindCheckIn(Context context) {
        long now = System.currentTimeMillis();
        if (!AttendanceService.isConnected() || !PlaceAlerts.activeSession(context, now).isEmpty()) return;
        SharedPreferences attendance = context.getSharedPreferences("attendance", Context.MODE_PRIVATE);
        long lastReminder = attendance.getLong("lastCheckInReminder", 0);
        if (now >= lastReminder && now - lastReminder < CHECKIN_COOLDOWN) return;
        if (schedule(context, "飞书签到提醒")) {
            attendance.edit().putLong("lastCheckInReminder", now).apply();
        }
    }

    static boolean schedule(Context context, String label) {
        int seconds = context.getSharedPreferences("places", Context.MODE_PRIVATE).getInt("timerSeconds", 10);
        Intent alarm = new Intent(AlarmClock.ACTION_SET_TIMER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        try {
            context.startActivity(alarm);
            String detail = label + " · " + seconds + " 秒";
            context.getSharedPreferences("attendance", Context.MODE_PRIVATE).edit().putString("lastAlarm", detail).apply();
            return true;
        } catch (ActivityNotFoundException | SecurityException error) {
            context.getSharedPreferences("attendance", Context.MODE_PRIVATE).edit()
                .putString("lastAlarm", "系统时钟无法创建倒计时").apply();
            return false;
        }
    }
}
