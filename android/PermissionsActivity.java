package org.local.attendancebridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public final class PermissionsActivity extends Activity {
    private static final class Item {
        final String key;
        final boolean done;
        final String title;
        final String detail;
        final Runnable directAction;
        final Runnable guidedAction;

        Item(String key, boolean done, String title, String detail, Runnable directAction, Runnable guidedAction) {
            this.key = key;
            this.done = done;
            this.title = title;
            this.detail = detail;
            this.directAction = directAction;
            this.guidedAction = guidedAction;
        }
    }

    private AssistantUi ui;
    private LinearLayout content;
    private boolean autoSequence;
    private String pendingKey;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new AssistantUi(this);
        content = ui.page();
    }

    @Override protected void onResume() {
        super.onResume();
        render();
        continueSequenceIfGranted();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        render();
    }

    private void continueSequenceIfGranted() {
        if (!autoSequence || pendingKey == null) return;
        boolean granted = false;
        for (Item item : buildItems()) {
            if (item.key.equals(pendingKey)) {
                granted = item.done;
                break;
            }
        }
        if (granted) {
            pendingKey = null;
            launchNextMissing();
        } else {
            autoSequence = false;
            pendingKey = null;
        }
    }

    private List<Item> buildItems() {
        List<Item> items = new ArrayList<>();
        boolean fine = Permissions.hasFineLocation(this);
        boolean bgLoc = Permissions.hasBackgroundLocation(this);
        boolean battery = Permissions.ignoresBatteryOptimizations(this);
        boolean recognition = Permissions.hasRecognition(this);

        if (Permissions.needsLocation(this)) {
            Runnable askFine = () -> requestPermissions(
                new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            items.add(new Item("fine", fine, "精确定位",
                fine ? "已开启" : "用于地图选点与判断公司距离", askFine, askFine));

            Runnable askBgDirect = fine ? () -> PlacesActivity.backgroundPermission(this) : askFine;
            Runnable askBgGuided = fine ? () -> guideDialog("允许后台始终定位",
                "请在跳转后的「权限 → 位置信息」中选择「始终允许」，然后按返回继续。",
                () -> {
                    if (Build.VERSION.SDK_INT == 29) {
                        requestPermissions(new String[] {Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 2);
                    } else {
                        startActivity(Permissions.appDetailsIntent(this));
                    }
                }) : askFine;
            items.add(new Item("bgLoc", bgLoc, "后台始终定位",
                bgLoc ? "已允许始终定位" : (fine ? "锁屏揣兜里也能检测到达与离开" : "请先开启上方精确定位"),
                askBgDirect, askBgGuided));
        }

        Runnable openBattery = () -> Permissions.openBatteryUnrestricted(this);
        items.add(new Item("battery", battery, "省电策略无限制",
            battery ? "已设为无限制" : "防止锁屏后系统冻结后台提醒", openBattery, openBattery));

        if (Permissions.isMiui(this)) {
            boolean bgPopup = Permissions.hasBackgroundPopup(this);
            Runnable popupDialog = () -> guideDialog("开启「后台弹出界面」",
                "点击「去开启」直达小米权限页，请把「后台弹出界面」和「锁屏显示」设为始终允许，再按返回。",
                () -> Permissions.openMiuiBgPopup(this));
            items.add(new Item("bgPopup", bgPopup, "后台弹出界面（小米必开）",
                bgPopup ? "已允许后台拉起倒计时" : "允许后台到点时拉起系统时钟倒计时",
                popupDialog, popupDialog));

            boolean autoStart = Permissions.hasAutoStart(this);
            Runnable autoDialog = () -> guideDialog("开启「应用自启动」",
                "点击「去开启」直达应用信息页，请打开「自启动」开关，再按返回。",
                () -> Permissions.openAutoStart(this));
            items.add(new Item("autoStart", autoStart, "应用自启动（小米必开）",
                autoStart ? "已开启自启动" : "防止清理后台或重启后考勤识别中断",
                autoDialog, autoDialog));
        }

        Runnable openAccess = () -> guideDialog("开启「飞书考勤识别」",
            "在无障碍设置中找到「已下载的应用」→「飞书考勤助手」打开开关，然后按返回。",
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        items.add(new Item("recognition", recognition, "飞书考勤识别",
            recognition ? "已开启" : "只读取飞书假勤打卡状态，不读其它应用",
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)), openAccess));

        return items;
    }

    private void render() {
        content.removeAllViews();
        ui.header(content, "一键权限设置", true);

        List<Item> items = buildItems();
        int missing = 0;
        for (Item item : items) {
            if (!item.done) missing++;
        }

        LinearLayout summary = ui.card(content);
        String statusText = missing == 0
            ? "全部 " + items.size() + " 项权限已开启"
            : "还差 " + missing + " 项权限待开启";
        SpannableStringBuilder dotStatus = new SpannableStringBuilder("● " + statusText);
        dotStatus.setSpan(new ForegroundColorSpan(missing == 0 ? AssistantUi.OK : AssistantUi.AMBER),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView heading = ui.text("", 20, true, AssistantUi.INK);
        heading.setText(dotStatus);
        ui.add(summary, heading, 0);

        ui.add(summary, ui.text(
            "受安卓系统安全保护，应用不能私自篡改系统开关；点击下方按钮会自动按顺序直达每一项设置页，你只需点允许并返回，即会自动跳到下一项。",
            14, false, AssistantUi.MUTED), 8);

        if (missing > 0) {
            int remaining = missing;
            ui.add(summary, ui.button("⚡ 一键引导开启剩余 " + remaining + " 项权限", true, () -> {
                autoSequence = true;
                pendingKey = null;
                launchNextMissing();
            }), 12);
        }

        LinearLayout listCard = ui.card(content);
        ui.add(listCard, ui.text("权限清单（点击任意项单独设置）", 17, true, AssistantUi.INK), 0);
        for (Item item : items) {
            ui.checkRow(listCard, item.done, item.title, item.detail, item.directAction);
        }

        if (!Permissions.needsLocation(this)) {
            ui.hint(content, "\uD83D\uDCA1 当前签退方式不需要定位，因此未要求定位权限。如需地点提醒，请在「提醒设置」切换方式。");
        }
    }

    private void launchNextMissing() {
        for (Item item : buildItems()) {
            if (!item.done) {
                pendingKey = item.key;
                item.guidedAction.run();
                return;
            }
        }
        autoSequence = false;
        pendingKey = null;
        render();
        Toast.makeText(this, "全部权限已开启！", Toast.LENGTH_SHORT).show();
    }

    private void guideDialog(String title, String message, Runnable go) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("去开启", (dialog, which) -> go.run())
            .setNegativeButton(autoSequence ? "停止引导" : "取消", (dialog, which) -> {
                autoSequence = false;
                pendingKey = null;
            });
        builder.setOnCancelListener(dialog -> {
            autoSequence = false;
            pendingKey = null;
        });
        builder.show();
    }
}
