package org.local.attendancebridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public final class PlacesActivity extends Activity {
    private AssistantUi ui;
    private LinearLayout content;
    private List<PlaceAlerts.Place> places;
    private PlaceAlerts.Place pendingPlace;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new AssistantUi(this);
        content = ui.page();
    }

    @Override protected void onResume() {
        super.onResume();
        render();
        PlaceAlerts.registerEnabled(this);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        render();
        PlaceAlerts.registerEnabled(this);
    }

    private void render() {
        content.removeAllViews();
        places = PlaceAlerts.load(this);
        String mode = PlaceAlerts.mode(this);
        ui.header(content, "提醒设置", true);
        LinearLayout rules = ui.card(content);
        ui.add(rules, ui.text("签退提醒方式", 17, true, AssistantUi.INK), 0);
        ui.add(rules, ui.button("当前：" + modeName(mode) + " · 点击修改", false, this::chooseMode), 8);
        ui.add(rules, ui.text("只在你已签到、还没签退时才会提醒，每段最多一次。", 14, false, AssistantUi.MUTED), 9);

        renderLocations();

        int seconds = PlaceAlerts.preferences(this).getInt("timerSeconds", 10);
        LinearLayout timer = ui.card(content);
        ui.add(timer, ui.text("倒计时时长", 17, true, AssistantUi.INK), 0);
        ui.add(timer, ui.text("提醒时手机会用系统时钟启动倒计时，到点响铃。", 14, false, AssistantUi.MUTED), 6);
        ui.add(timer, ui.button(seconds + " 秒 · 修改", false, () -> numberDialog("倒计时（秒）", seconds, 86400, value -> {
            PlaceAlerts.preferences(this).edit().putInt("timerSeconds", value).apply();
            render();
        })), 10);

        if (!mode.equals("place")) {
            ui.add(content, ui.button("电脑连接（合盖提醒需要）", false, () -> startActivity(new Intent(this, ConnectionActivity.class))), 14);
        }
        ui.hint(content, "\uD83D\uDCA1 不确定怎么设置？回首页点右上角「使用帮助」。");
    }

    static String modeName(String mode) {
        if (mode.equals("lid")) return "合盖";
        if (mode.equals("place")) return "离开地点";
        return mode.equals("any") ? "合盖或离开地点" : "合盖且离开地点";
    }

    private void renderLocations() {
        LinearLayout locations = ui.card(content);
        ui.add(locations, ui.text("地点提醒", 17, true, AssistantUi.INK), 0);
        ui.add(locations, ui.text("为每个地点选择到达提醒签到、离开提醒签退，或两项都开。", 14, false, AssistantUi.MUTED), 6);
        if (!PlaceAlerts.hasFineLocation(this)) {
            ui.add(locations, ui.button("允许精确定位", false, () -> requestPermissions(
                new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, 1)), 8);
        } else if (!PlaceAlerts.hasBackgroundLocation(this)) {
            ui.add(locations, ui.button("设置后台定位", false, () -> backgroundPermission(this)), 8);
        }

        boolean usingStart = PlaceAlerts.usesDepartureLocation(this) && PlaceAlerts.preferences(this).getBoolean("useStart", false);
        if (PlaceAlerts.usesDepartureLocation(this)) renderStartLocation(locations);

        if (places.isEmpty() && !usingStart) {
            ui.add(locations, ui.text("还没有地点。点下方按钮，在地图上点选公司位置。", 14, false, AssistantUi.MUTED), 8);
        }

        for (PlaceAlerts.Place spot : places) {
            String purpose = spot.arrival && spot.departure ? "到达和离开" :
                spot.arrival ? "到达签到" : spot.departure ? "离开签退" : "已关闭";
            ui.add(locations, ui.button(spot.name + " · " + spot.radius + " 米 · " + purpose + " · 点击编辑",
                false, () -> editPlace(spot, spot.latitude, spot.longitude)), 10);
        }
        ui.add(locations, ui.button("＋ 从地图添加地点", false, () -> startActivityForResult(new Intent(this, MapActivity.class), 5)), 12);
    }

    private void renderStartLocation(LinearLayout locations) {
        boolean usingStart = PlaceAlerts.preferences(this).getBoolean("useStart", false);
        int radius = PlaceAlerts.preferences(this).getInt("startRadius", 150);
        Switch start = new Switch(this);
        start.setText("签到时的位置");
        start.setTextColor(AssistantUi.INK);
        start.setMinHeight(ui.dp(48));
        start.setChecked(usingStart);
        start.setOnCheckedChangeListener((view, checked) -> {
            PlaceAlerts.Place existing = PlaceAlerts.startPlace(this);
            if (existing != null) PlaceAlerts.unregister(this, existing);
            PlaceAlerts.preferences(this).edit().putBoolean("useStart", checked).apply();
            PlaceAlerts.Place updated = PlaceAlerts.startPlace(this);
            if (updated != null) PlaceAlerts.register(this, updated);
            render();
        });
        ui.add(locations, start, 9);
        if (usingStart) {
            ui.add(locations, ui.button("离开签到地点 " + radius + " 米", false, () -> numberDialog("离开距离（米）", radius, Integer.MAX_VALUE, value -> {
                PlaceAlerts.Place existing = PlaceAlerts.startPlace(this);
                if (existing != null) PlaceAlerts.unregister(this, existing);
                PlaceAlerts.preferences(this).edit().putInt("startRadius", value).apply();
                PlaceAlerts.Place updated = PlaceAlerts.startPlace(this);
                if (updated != null) PlaceAlerts.register(this, updated);
                render();
            })), 3);
        }

    }

    private void chooseMode() {
        String mode = PlaceAlerts.mode(this);
        boolean[] selected = {!mode.equals("place"), !mode.equals("lid")};
        new AlertDialog.Builder(this).setTitle("选择触发条件")
            .setMultiChoiceItems(new String[] {"合上电脑", "离开选定地点"}, selected, (dialog, which, checked) -> selected[which] = checked)
            .setNegativeButton("取消", null).setPositiveButton("下一步", (dialog, which) -> {
                if (!selected[0] && !selected[1]) { Toast.makeText(this, "请选择至少一个条件", Toast.LENGTH_SHORT).show(); return; }
                if (selected[0] && selected[1]) {
                    new AlertDialog.Builder(this).setTitle("什么时候提醒？")
                        .setSingleChoiceItems(new String[] {"任一项满足", "两项都满足"}, mode.equals("all") ? 1 : mode.equals("any") ? 0 : -1,
                            (choice, index) -> { setMode(index == 0 ? "any" : "all"); choice.dismiss(); })
                        .setNegativeButton("取消", null).show();
                } else setMode(selected[0] ? "lid" : "place");
            }).show();
    }

    private void setMode(String mode) { PlaceAlerts.changeMode(this, mode); render(); }

    static void backgroundPermission(Activity activity) {
        String option = Build.VERSION.SDK_INT >= 30 ? activity.getPackageManager().getBackgroundPermissionOptionLabel().toString() : "始终允许";
        new AlertDialog.Builder(activity).setTitle("允许锁屏时使用定位")
            .setMessage("到达和离开地点的提醒需要在锁屏时判断距离。地点坐标保存在本机。请选择「" + option + "」。")
            .setNegativeButton("取消", null).setPositiveButton("打开设置", (dialog, which) -> {
                if (Build.VERSION.SDK_INT == 29) activity.requestPermissions(new String[] {Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 2);
                else activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + activity.getPackageName())));
            }).show();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 5 && result == RESULT_OK && data != null) {
            editPlace(null, data.getDoubleExtra("lat", 0), data.getDoubleExtra("lon", 0));
        } else if (code == 6 && result == RESULT_OK && data != null) {
            PlaceAlerts.Place target = pendingPlace;
            pendingPlace = null;
            editPlace(target, data.getDoubleExtra("lat", 0), data.getDoubleExtra("lon", 0));
        }
    }

    private void editPlace(PlaceAlerts.Place original, double latitude, double longitude) {
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setHint("地点名称");
        if (original != null) name.setText(original.name);
        EditText meters = numberField(original == null ? 150 : original.radius, "距选点多少米");
        LinearLayout box = inputBox();
        box.addView(name);
        TextView unit = new TextView(this);
        unit.setText("范围半径（米）");
        box.addView(unit);
        box.addView(meters);
        CheckBox arrival = new CheckBox(this);
        arrival.setText("到达时提醒签到");
        arrival.setChecked(original != null && original.arrival);
        box.addView(arrival);
        CheckBox departure = new CheckBox(this);
        departure.setText("离开时提醒签退");
        departure.setChecked(original == null ? PlaceAlerts.usesDepartureLocation(this) : original.departure);
        box.addView(departure);
        android.widget.Button repick = ui.button("在地图上重新选点", false, () -> { });
        LinearLayout.LayoutParams repickLayout = new LinearLayout.LayoutParams(-1, -2);
        repickLayout.topMargin = ui.dp(10);
        box.addView(repick, repickLayout);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(original == null ? "保存地图地点" : "编辑地点")
            .setView(box).setNegativeButton("取消", null).setPositiveButton("保存", null);
        if (original != null) builder.setNeutralButton("删除", (dialog, which) -> new AlertDialog.Builder(this)
            .setTitle("删除「" + original.name + "」？").setNegativeButton("取消", null)
            .setPositiveButton("删除", (ask, answer) -> savePlace(original, null)).show());
        AlertDialog dialog = builder.show();
        repick.setOnClickListener(view -> {
            pendingPlace = original;
            dialog.dismiss();
            startActivityForResult(new Intent(this, MapActivity.class)
                .putExtra("lat", latitude).putExtra("lon", longitude), 6);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("请输入地点名称"); return; }
            int radius = readNumber(meters, Integer.MAX_VALUE);
            if (radius < 0) return;
            savePlace(original, new PlaceAlerts.Place(original == null ? null : original.id, title, latitude, longitude,
                radius, departure.isChecked(), arrival.isChecked()));
            dialog.dismiss();
        });
    }

    private void savePlace(PlaceAlerts.Place previous, PlaceAlerts.Place updated) {
        if (previous == null) places.add(updated);
        else {
            int index = places.indexOf(previous);
            if (updated == null) places.remove(index);
            else places.set(index, updated);
            if (updated == null || !PlaceAlerts.tracks(this, updated) || previous.radius != updated.radius ||
                previous.latitude != updated.latitude || previous.longitude != updated.longitude) {
                PlaceAlerts.unregister(this, previous);
            }
        }
        PlaceAlerts.save(this, places);
        if (updated != null) PlaceAlerts.register(this, updated);
        render();
    }

    interface NumberAction { void accept(int value); }

    private void numberDialog(String title, int value, int max, NumberAction action) {
        EditText number = numberField(value, title);
        LinearLayout box = inputBox();
        box.addView(number);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(box)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            int next = readNumber(number, max);
            if (next < 0) return;
            action.accept(next);
            dialog.dismiss();
        });
    }

    private EditText numberField(int value, String hint) {
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER);
        edit.setHint(hint);
        edit.setText(Integer.toString(value));
        return edit;
    }

    private int readNumber(EditText field, int max) {
        try {
            int number = Integer.parseInt(field.getText().toString().trim());
            if (number > 0 && number <= max) return number;
        } catch (NumberFormatException ignored) { }
        field.setError("请输入 1 至 " + max + " 之间的整数");
        return -1;
    }

    private LinearLayout inputBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(getResources().getDisplayMetrics().density * 20);
        box.setPadding(padding, 0, padding, 0);
        return box;
    }

}
