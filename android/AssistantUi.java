package org.local.attendancebridge;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class AssistantUi {
    private static final int PAGE = 0xfff2f6f3;
    static final int INK = 0xff182a23;
    static final int MUTED = 0xff4c6258;
    static final int GREEN = 0xff17604c;
    static final int GREEN_SOFT = 0xffe1eee6;
    static final int AMBER = 0xffb26a00;
    static final int OK = 0xff17604c;
    private final Activity activity;

    AssistantUi(Activity activity) { this.activity = activity; }

    LinearLayout page() {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAGE);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(22), dp(20), dp(22), dp(26));
        scroll.addView(column, new ScrollView.LayoutParams(-1, -2));
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
                column.setPadding(dp(22) + safe.left, dp(20) + safe.top, dp(22) + safe.right,
                    dp(26) + Math.max(safe.bottom, keyboard));
                return insets;
            });
            scroll.post(() -> {
                WindowInsetsController controller = scroll.getWindowInsetsController();
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                if (controller != null) controller.setSystemBarsAppearance(light, light);
            });
        } else {
            activity.getWindow().setStatusBarColor(PAGE);
            activity.getWindow().setNavigationBarColor(PAGE);
            activity.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        activity.setContentView(scroll);
        return column;
    }

    TextView text(String title, int size, boolean bold, int color) {
        TextView view = new TextView(activity);
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    void add(LinearLayout parent, View view, int spaceBefore) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(spaceBefore);
        parent.addView(view, layout);
    }

    void header(LinearLayout parent, String title, boolean back) {
        header(parent, title, back, null, null);
    }

    void header(LinearLayout parent, String title, boolean back, String actionTitle, Runnable action) {
        if (back) {
            Button button = button("‹  返回", false, activity::finish);
            parent.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text(title, 27, true, INK);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        row.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));
        if (actionTitle != null && action != null) {
            Button extra = button(actionTitle, false, action);
            extra.setTextSize(14);
            extra.setMinHeight(dp(40));
            extra.setMinimumHeight(dp(40));
            extra.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams extraLayout = new LinearLayout.LayoutParams(-2, -2);
            extraLayout.leftMargin = dp(10);
            row.addView(extra, extraLayout);
        }
        add(parent, row, back ? 12 : 2);
    }

    TextView hint(LinearLayout parent, String text) {
        TextView view = text(text, 14, false, INK);
        view.setBackground(surface(0xffeef5f0, 10));
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        add(parent, view, 10);
        return view;
    }

    LinearLayout checkRow(LinearLayout parent, boolean done, String title, String detail, Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable background = surface(0xfff5f9f6, 12);
        if (action != null) {
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2217604c), background, null));
            row.setOnClickListener(view -> action.run());
        } else {
            row.setBackground(background);
        }

        TextView icon = text(done ? "✓" : "○", 20, true, done ? OK : AMBER);
        icon.setGravity(Gravity.CENTER);
        if (done) icon.setBackground(surface(GREEN_SOFT, 16));
        LinearLayout.LayoutParams iconLayout = new LinearLayout.LayoutParams(dp(32), dp(32));
        iconLayout.rightMargin = dp(12);
        row.addView(icon, iconLayout);

        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(text(title, 16, true, INK));
        if (detail != null && !detail.isEmpty()) {
            TextView sub = text(detail, 13, false, MUTED);
            LinearLayout.LayoutParams subLayout = new LinearLayout.LayoutParams(-1, -2);
            subLayout.topMargin = dp(2);
            column.addView(sub, subLayout);
        }
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1f));

        if (action != null) {
            TextView arrow = text("›", 20, false, MUTED);
            LinearLayout.LayoutParams arrowLayout = new LinearLayout.LayoutParams(-2, -2);
            arrowLayout.leftMargin = dp(8);
            row.addView(arrow, arrowLayout);
        }
        add(parent, row, 8);
        return row;
    }

    TextView stepBadge(String text) {
        return text(text, 13, true, GREEN);
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(15), dp(16), dp(15));
        GradientDrawable shape = surface(0xffffffff, 17);
        shape.setStroke(dp(1), 0xffdae5dd);
        card.setBackground(shape);
        add(parent, card, 13);
        return card;
    }

    Button button(String title, boolean primary, Runnable action) {
        Button button = new Button(activity);
        button.setText(title);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setTextColor(primary ? 0xffffffff : GREEN);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinimumWidth(0);
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2217604c),
            surface(primary ? GREEN : 0xffe1eee6, 12), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
}
