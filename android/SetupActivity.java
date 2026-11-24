package org.local.attendancebridge;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public final class SetupActivity extends Activity {
    private AssistantUi ui;
    private SharedPreferences preferences;
    private TextView attendanceStatus;
    private TextView nextStep;
    private TextView reminderSummary;
    private Button actionButton;
    private LinearLayout progressList;
    private final SharedPreferences.OnSharedPreferenceChangeListener refresh = (store, key) -> updateStatus();

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("attendance", MODE_PRIVATE);
        ui = new AssistantUi(this);
        LinearLayout content = ui.page();
        ui.header(content, "考勤助手", false, "使用帮助", () -> startActivity(new Intent(this, GuideActivity.class)));

        LinearLayout statusCard = ui.card(content);
        attendanceStatus = ui.text("", 22, true, AssistantUi.INK);
        attendanceStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(statusCard, attendanceStatus, 0);
        nextStep = ui.text("", 15, false, AssistantUi.MUTED);
        ui.add(statusCard, nextStep, 6);
        actionButton = ui.button("", false, () -> { });
        ui.add(statusCard, actionButton, 13);

        LinearLayout progressCard = ui.card(content);
        ui.add(progressCard, ui.text("设置进度", 17, true, AssistantUi.INK), 0);
        progressList = new LinearLayout(this);
        progressList.setOrientation(LinearLayout.VERTICAL);
        ui.add(progressCard, progressList, 2);

        ui.add(content, ui.button("打开飞书假勤打卡", true, () -> openFeishu(this)), 18);

        LinearLayout settings = ui.card(content);
        ui.add(settings, ui.text("当前提醒规则", 17, true, AssistantUi.INK), 0);
        reminderSummary = ui.text("", 15, false, AssistantUi.MUTED);
        ui.add(settings, reminderSummary, 6);
        ui.add(settings, ui.button("修改提醒设置", false, () -> startActivity(new Intent(this, PlacesActivity.class))), 10);

        String pairing = getIntent().getStringExtra("topic");
        if (savedInstanceState == null && AttendanceService.validTopic(pairing))
            startActivity(new Intent(this, ConnectionActivity.class).putExtra("topic", pairing));
        else if (savedInstanceState == null && !preferences.getBoolean("guideDone", false))
            startActivity(new Intent(this, GuideActivity.class));
    }

    @Override protected void onResume() {
        super.onResume();
        preferences.registerOnSharedPreferenceChangeListener(refresh);
        updateStatus();
    }

    @Override protected void onPause() {
        preferences.unregisterOnSharedPreferenceChangeListener(refresh);
        super.onPause();
    }

    static void openFeishu(Activity activity) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("feishu://applink.feishu.cn/client/mini_program/open?appId=cli_9c21a4767c305107"))
                .setPackage(AttendanceService.FEISHU));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(activity, "请在手机飞书的工作台打开假勤", Toast.LENGTH_LONG).show();
        }
    }

    private void updateStatus() {
        boolean recognition = recognitionEnabled(this);
        long now = System.currentTimeMillis();
        long observed = preferences.getLong("localObservedAt", 0);
        boolean recent = observed > 0 && observed <= now && now - observed < 12 * 60 * 60 * 1000L;
        String status = !recognition ? "自动提醒未就绪" : !recent ? "等待飞书考勤状态" :
            PlaceAlerts.activeSession(this, now).isEmpty() ? "当前没有待签退的时段" : "本段已签到，等待签退";
        boolean ready = recognition && recent;
        SpannableStringBuilder dotStatus = new SpannableStringBuilder("● " + status);
        dotStatus.setSpan(new ForegroundColorSpan(ready ? AssistantUi.OK : AssistantUi.AMBER),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        attendanceStatus.setText(dotStatus);

        List<PlaceAlerts.Place> places = PlaceAlerts.load(this);
        String mode = PlaceAlerts.mode(this);
        boolean hasArrival = places.stream().anyMatch(place -> place.arrival);
        boolean needsBg = (hasArrival || PlaceAlerts.usesDepartureLocation(this)) && !PlaceAlerts.hasBackgroundLocation(this);
        boolean needsComputer = !hasArrival && !mode.equals("place") && !ConnectionActivity.receivedSignal(preferences);
        int missingPerms = Permissions.missingRequiredCount(this);

        if (!recognition) {
            nextStep.setText("请开启考勤识别，助手才能区分签到和签退状态。");
            actionButton.setText("⚡ 一键开启所需权限（还差 " + Math.max(1, missingPerms) + " 项）");
            actionButton.setOnClickListener(view -> startActivity(new Intent(this, PermissionsActivity.class)));
            actionButton.setVisibility(View.VISIBLE);
        } else if (needsBg) {
            nextStep.setText("地点提醒需要在「一键权限设置」里开启后台定位。");
            actionButton.setText("⚡ 一键开启所需权限（还差 " + Math.max(1, missingPerms) + " 项）");
            actionButton.setOnClickListener(view -> startActivity(new Intent(this, PermissionsActivity.class)));
            actionButton.setVisibility(View.VISIBLE);
        } else if (missingPerms > 0) {
            nextStep.setText("还有后台运行权限未开启（锁屏时可能无法拉起倒计时），请点下方按钮一键补齐。");
            actionButton.setText("⚡ 一键开启所需权限（还差 " + missingPerms + " 项）");
            actionButton.setOnClickListener(view -> startActivity(new Intent(this, PermissionsActivity.class)));
            actionButton.setVisibility(View.VISIBLE);
        } else if (needsComputer) {
            nextStep.setText("还没收到电脑信号。请到「提醒设置 → 电脑连接」完成配置。");
            actionButton.setText("去连接电脑");
            actionButton.setOnClickListener(view -> startActivity(new Intent(this, ConnectionActivity.class)));
            actionButton.setVisibility(View.VISIBLE);
        } else {
            nextStep.setText(recent ? "条件满足后，手机会启动系统倒计时。" : "打开飞书假勤后，助手会读取当前打卡结果。");
            actionButton.setVisibility(View.GONE);
        }

        progressList.removeAllViews();
        ui.checkRow(progressList, missingPerms == 0, "系统与后台权限",
            missingPerms == 0 ? "定位、省电无限制与后台弹窗均已就绪" : "还差 " + missingPerms + " 项权限，点击一键开启",
            () -> startActivity(new Intent(this, PermissionsActivity.class)));
        ui.checkRow(progressList, recognition, "考勤识别",
            recognition ? "已开启" : "未开启，点击去系统设置",
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        ui.checkRow(progressList, true, "签退提醒方式",
            PlacesActivity.modeName(mode),
            () -> startActivity(new Intent(this, PlacesActivity.class)));
        if (PlaceAlerts.usesDepartureLocation(this) || hasArrival) {
            boolean hasPlaces = !places.isEmpty();
            boolean bgOk = PlaceAlerts.hasBackgroundLocation(this);
            String placeDetail = !hasPlaces ? "还没有地点" :
                bgOk ? "已添加 " + places.size() + " 个地点" : "已添加 " + places.size() + " 个地点（缺少后台定位）";
            ui.checkRow(progressList, hasPlaces && bgOk, "地点提醒", placeDetail,
                () -> startActivity(new Intent(this, PlacesActivity.class)));
        }
        if (!mode.equals("place")) {
            boolean received = ConnectionActivity.receivedSignal(preferences);
            boolean paired = AttendanceService.validTopic(preferences.getString("key", ""));
            String connDetail = received ? "已收到电脑信号" : paired ? "已配对，等待电脑信号" : "尚未配对";
            ui.checkRow(progressList, received, "电脑连接", connDetail,
                () -> startActivity(new Intent(this, ConnectionActivity.class)));
        }

        int seconds = PlaceAlerts.preferences(this).getInt("timerSeconds", 10);
        String checkout = PlacesActivity.modeName(mode) + "提醒签退";
        reminderSummary.setText((hasArrival ? "到达地点提醒签到\n" : "") + checkout + "  ·  " + seconds + " 秒倒计时");
    }

    static boolean recognitionEnabled(Context context) {
        AccessibilityManager manager = context.getSystemService(AccessibilityManager.class);
        if (manager == null) return false;
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            ServiceInfo service = info.getResolveInfo().serviceInfo;
            if (context.getPackageName().equals(service.packageName) && AttendanceService.class.getName().equals(service.name)) return true;
        }
        return false;
    }
}
