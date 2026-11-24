package org.local.attendancebridge;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class GuideActivity extends Activity {
    private int index;
    private final List<String> steps = new ArrayList<>();
    private AssistantUi ui;
    private LinearLayout content;
    private SharedPreferences preferences;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) index = savedInstanceState.getInt("index", 0);
        preferences = getSharedPreferences("attendance", MODE_PRIVATE);
        ui = new AssistantUi(this);
        content = ui.page();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("index", index);
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        render();
    }

    @Override public void onBackPressed() {
        if (index > 0) {
            goToStep(index - 1);
        } else {
            super.onBackPressed();
        }
    }

    private void goToStep(int next) {
        index = next;
        render();
        if (content.getParent() instanceof ScrollView) ((ScrollView) content.getParent()).scrollTo(0, 0);
    }

    private void render() {
        steps.clear();
        steps.add("welcome");
        steps.add("recognition");
        steps.add("mode");
        boolean hasArrival = PlaceAlerts.load(this).stream().anyMatch(place -> place.arrival);
        String mode = PlaceAlerts.mode(this);
        if (PlaceAlerts.usesDepartureLocation(this) || hasArrival) steps.add("place");
        if (!mode.equals("place")) steps.add("computer");
        steps.add("done");
        if (index >= steps.size()) index = steps.size() - 1;
        if (index < 0) index = 0;

        content.removeAllViews();
        ui.add(content, ui.stepBadge("新手教程 · 第 " + (index + 1) + " / " + steps.size() + " 步"), 0);

        String step = steps.get(index);
        if (step.equals("welcome")) renderWelcome();
        else if (step.equals("recognition")) renderRecognition();
        else if (step.equals("mode")) renderMode(mode);
        else if (step.equals("place")) renderPlace();
        else if (step.equals("computer")) renderComputer();
        else renderDone();

        renderNav();
    }

    private void renderWelcome() {
        ui.header(content, "欢迎使用飞书考勤助手", false);
        LinearLayout card = ui.card(content);
        ui.add(card, ui.text("它帮你在该签到、该签退时用手机系统倒计时提醒你，避免忘记打卡。", 16, false, AssistantUi.INK), 0);
        ui.add(card, ui.text("① 到达公司 → 提醒签到", 15, true, AssistantUi.INK), 12);
        ui.add(card, ui.text("② 离开公司或合上电脑 → 提醒签退", 15, true, AssistantUi.INK), 6);
        ui.add(card, ui.text("③ 你仍然在飞书里自己打卡，助手只负责提醒", 15, true, AssistantUi.INK), 6);
        ui.hint(card, "\uD83D\uDCA1 设置大约需要 2 分钟，随时可点「跳过」，之后在首页右上角「使用帮助」重新打开。");
    }

    private void renderRecognition() {
        ui.header(content, "开启考勤识别", false);
        LinearLayout card = ui.card(content);
        boolean enabled = SetupActivity.recognitionEnabled(this);
        ui.add(card, ui.text("助手需要读取飞书假勤页的打卡结果，才知道你是否已签到。只读取飞书，不读取其它应用。", 15, false, AssistantUi.INK), 0);
        ui.checkRow(card, enabled, enabled ? "已开启" : "未开启",
            enabled ? "考勤识别已就绪，可以继续下一步" : "请点击下方按钮前往系统设置开启", null);
        ui.add(card, ui.button(enabled ? "已开启 · 查看系统设置" : "去系统设置开启", !enabled,
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))), 12);
        ui.add(card, ui.button("⚡ 一键检查并开启全部权限", false,
            () -> startActivity(new Intent(this, PermissionsActivity.class))), 10);
        ui.hint(card, "\uD83D\uDCA1 在设置里找到「已下载的应用」或「已安装的服务」→「飞书考勤助手」→ 打开开关，然后返回这里。");
    }

    private void renderMode(String currentMode) {
        ui.header(content, "什么时候提醒你签退？", false);
        LinearLayout card = ui.card(content);
        ui.add(card, ui.text("请选择你最方便的下班提醒方式（之后可在「提醒设置」随时更改）：", 15, false, AssistantUi.MUTED), 0);
        ui.add(card, modeButton(currentMode, "place", "离开公司时（只用手机）"), 12);
        ui.add(card, modeButton(currentMode, "lid", "合上电脑时（需要电脑端工具）"), 10);
        ui.add(card, modeButton(currentMode, "any", "离开公司或合上电脑，任一满足"), 10);
        if (currentMode.equals("all")) {
            ui.hint(card, "当前：合盖且离开地点（可在提醒设置修改）");
        }
    }

    private Button modeButton(String currentMode, String value, String title) {
        boolean selected = currentMode.equals(value);
        return ui.button((selected ? "✓ " : "") + title, selected, () -> {
            PlaceAlerts.changeMode(this, value);
            render();
        });
    }

    private void renderPlace() {
        ui.header(content, "添加你的公司位置", false);
        LinearLayout card = ui.card(content);
        boolean fine = PlaceAlerts.hasFineLocation(this);
        boolean bg = PlaceAlerts.hasBackgroundLocation(this);
        List<PlaceAlerts.Place> places = PlaceAlerts.load(this);

        Runnable askFine = () -> requestPermissions(
            new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, 1);
        ui.checkRow(card, fine, "精确定位", fine ? "已允许" : "点击授权精确定位", fine ? null : askFine);
        ui.checkRow(card, bg, "后台定位",
            bg ? "已允许锁屏时判断位置" : (fine ? "点击去系统设置开启「始终允许」" : "请先允许精确定位"),
            bg ? null : (fine ? () -> PlacesActivity.backgroundPermission(this) : askFine));
        ui.checkRow(card, !places.isEmpty(), "地点",
            places.isEmpty() ? "还没有地点，点击去添加" : "已添加 " + places.size() + " 个地点",
            () -> startActivity(new Intent(this, PlacesActivity.class)));
        ui.hint(card, "\uD83D\uDCA1 在地图上点选公司位置，勾选「到达时提醒签到」「离开时提醒签退」。");
    }

    private void renderComputer() {
        ui.header(content, "连接电脑", false);
        LinearLayout card = ui.card(content);
        ui.add(card, ui.text("1. 在电脑运行 FeishuAttendanceReminder.exe，打开「手机提醒」页，点「复制主题名」，并勾选「使用手机系统倒计时提醒」。\n\n2. 把主题名发到手机（如飞书发给自己）。\n\n3. 点下方按钮粘贴并保存配对，再订阅电脑信号。", 15, false, AssistantUi.INK), 0);
        boolean received = ConnectionActivity.receivedSignal(preferences);
        boolean paired = AttendanceService.validTopic(preferences.getString("key", ""));
        String detail = received ? "已收到电脑信号" : paired ? "已配对，等待电脑信号" : "尚未配对";
        ui.checkRow(card, received, received ? "已收到电脑信号" : (paired ? "已配对（等待电脑信号）" : "未配对"),
            detail, () -> startActivity(new Intent(this, ConnectionActivity.class)));
        ui.add(card, ui.button("打开电脑连接", !received, () -> startActivity(new Intent(this, ConnectionActivity.class))), 12);
    }

    private void renderDone() {
        ui.header(content, "设置完成 \uD83C\uDF89", false);
        LinearLayout card = ui.card(content);
        int seconds = PlaceAlerts.preferences(this).getInt("timerSeconds", 10);
        ui.add(card, ui.text("以后只需：照常在飞书打卡。到点时手机会自动启动 " + seconds + " 秒系统倒计时提醒你。", 16, false, AssistantUi.INK), 0);
        ui.add(card, ui.button("打开飞书假勤试一试", false, () -> SetupActivity.openFeishu(this)), 14);
        ui.hint(card, "\uD83D\uDCA1 以后可在首页查看「设置进度」，或点击右上角「使用帮助」再次查看本教程。");
    }

    private void renderNav() {
        StringBuilder dots = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) {
            if (i > 0) dots.append(" ");
            dots.append(i == index ? "●" : "○");
        }
        TextView progress = ui.text("第 " + (index + 1) + " / " + steps.size() + " 步   " + dots, 14, false, AssistantUi.MUTED);
        progress.setGravity(Gravity.CENTER);
        ui.add(content, progress, 16);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);

        boolean last = index == steps.size() - 1;
        if (!last) {
            nav.addView(ui.button("跳过", false, this::finishGuide), new LinearLayout.LayoutParams(-2, -2));
        }

        View spacer = new View(this);
        nav.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1f));

        if (index > 0) {
            Button prev = ui.button("上一步", false, () -> goToStep(index - 1));
            LinearLayout.LayoutParams prevLayout = new LinearLayout.LayoutParams(-2, -2);
            prevLayout.rightMargin = ui.dp(8);
            nav.addView(prev, prevLayout);
        }

        Button next = ui.button(last ? "完成" : "下一步", true, () -> {
            if (last) finishGuide();
            else goToStep(index + 1);
        });
        nav.addView(next, new LinearLayout.LayoutParams(-2, -2));
        ui.add(content, nav, 12);
    }

    private void finishGuide() {
        preferences.edit().putBoolean("guideDone", true).apply();
        finish();
    }
}
