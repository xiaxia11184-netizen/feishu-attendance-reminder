package org.local.attendancebridge;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public final class ConnectionActivity extends Activity {
    private SharedPreferences preferences;
    private TextView status;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("attendance", MODE_PRIVATE);
        AssistantUi ui = new AssistantUi(this);
        LinearLayout content = ui.page();
        ui.header(content, "电脑连接", true);

        LinearLayout statusCard = ui.card(content);
        status = ui.text("", 18, true, AssistantUi.INK);
        ui.add(statusCard, status, 0);

        LinearLayout step1 = ui.card(content);
        ui.add(step1, ui.stepBadge("第 1 步"), 0);
        ui.add(step1, ui.text("复制主题名", 17, true, AssistantUi.INK), 4);
        ui.add(step1, ui.text("在电脑运行 FeishuAttendanceReminder.exe →「手机提醒」→「复制主题名」，再发到手机。",
            15, false, AssistantUi.MUTED), 6);

        LinearLayout step2 = ui.card(content);
        ui.add(step2, ui.stepBadge("第 2 步"), 0);
        ui.add(step2, ui.text("粘贴并保存", 17, true, AssistantUi.INK), 4);
        EditText key = new EditText(this);
        key.setSingleLine();
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setHint("电脑 ntfy 主题名");
        String incoming = getIntent().getStringExtra("topic");
        key.setText(AttendanceService.validTopic(incoming) ? incoming : preferences.getString("key", ""));
        ui.add(step2, key, 9);
        ui.add(step2, ui.button("从剪贴板粘贴", false, () -> pasteTopic(key)), 9);
        ui.add(step2, ui.button("保存配对", true, () -> {
            String value = key.getText().toString().trim();
            if (!AttendanceService.validTopic(value)) { key.setError("请从电脑工具复制正确的主题名"); return; }
            if (!value.equals(preferences.getString("key", ""))) {
                preferences.edit().putString("key", value).putString("status", "已配对，等候飞书假勤结果")
                    .remove("lastLidSignal").remove("lastSignal-checkin").remove("lastSignal-test").apply();
            }
            updateStatus();
            Toast.makeText(this, "已保存配对", Toast.LENGTH_SHORT).show();
        }), 9);

        LinearLayout step3 = ui.card(content);
        ui.add(step3, ui.stepBadge("第 3 步"), 0);
        ui.add(step3, ui.text("订阅电脑信号", 17, true, AssistantUi.INK), 4);
        ui.add(step3, ui.text("手机需安装 ntfy 应用来接收电脑的合盖与签到信号。", 15, false, AssistantUi.MUTED), 6);
        ui.add(step3, ui.button("安装 ntfy", false, this::installNtfy), 9);
        ui.add(step3, ui.button("订阅电脑信号", false, () -> subscribe(key)), 9);

        LinearLayout step4 = ui.card(content);
        ui.add(step4, ui.stepBadge("第 4 步"), 0);
        ui.add(step4, ui.text("设置 ntfy", 17, true, AssistantUi.INK), 4);
        ui.add(step4, ui.text("在 ntfy 打开「考勤倒计时信号」→ 开启「即时交付」→ 通知设为「直到手动恢复」；在电脑勾选「使用手机系统倒计时提醒」后点「测试手机倒计时」，这里会显示「已收到电脑信号」。",
            15, false, AssistantUi.MUTED), 6);
    }

    private void pasteTopic(EditText key) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text != null) {
                String pasted = text.toString().trim();
                if (!pasted.isEmpty()) {
                    key.setText(pasted);
                    key.setError(null);
                    Toast.makeText(this, "已粘贴", Toast.LENGTH_SHORT).show();
                    return;
                }
            }
        }
        Toast.makeText(this, "剪贴板里没有文本", Toast.LENGTH_SHORT).show();
    }

    private void installNtfy() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=io.heckel.ntfy")));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "无法打开应用商店，请自行搜索安装 ntfy", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onResume() { super.onResume(); updateStatus(); }

    static boolean receivedSignal(SharedPreferences preferences) {
        return preferences.getLong("lastLidSignal", 0) > 0 || preferences.getLong("lastSignal-checkin", 0) > 0 ||
            preferences.getLong("lastSignal-test", 0) > 0;
    }

    private void updateStatus() {
        status.setText(receivedSignal(preferences) ? "已收到电脑信号" :
            AttendanceService.validTopic(preferences.getString("key", "")) ? "已配对，等待电脑信号" : "尚未配对");
    }

    private void subscribe(EditText key) {
        String pairing = preferences.getString("key", "");
        if (!AttendanceService.validTopic(pairing) || !pairing.equals(key.getText().toString().trim())) {
            key.setError("请先保存配对");
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("ntfy://ntfy.sh/" + ClockReminder.topic(pairing)
                + "?display=" + Uri.encode("考勤倒计时信号"))).setPackage("io.heckel.ntfy"));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "请先安装 ntfy", Toast.LENGTH_LONG).show();
        }
    }
}
