package com.example.clocklauncher;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Independent of imported dashboard layouts, but shares their authorized data source. */
final class ServiceDashboardView extends LinearLayout {
    private final LinearLayout header;
    private final View back, gear;
    private final TextView heading;
    private final ServicePanel panel;

    ServiceDashboardView(Context context, ServiceHub hub, Runnable home) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(0xFF060A0D);
        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        back = button(DrawerUi.Icon.BACK, "返回时钟", home);
        header.addView(back);
        heading = new TextView(context);
        heading.setText("服务监控");
        heading.setTextColor(DrawerUi.TEXT);
        heading.setSingleLine(true);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(heading, new LayoutParams(0, -2, 1));
        gear = button(DrawerUi.Icon.CONTROLS, "服务监控设置", () -> BoardActivity.openServices(context));
        header.addView(gear);
        addView(header, new LayoutParams(-1, dp(48)));
        panel = new ServicePanel(context, hub, "服务状态", DrawerUi.MINT, "refresh", home, home, true);
        LayoutParams panelParams = new LayoutParams(-1, 0, 1);
        panelParams.topMargin = dp(10);
        addView(panel, panelParams);
    }

    private View button(DrawerUi.Icon icon, String label, Runnable callback) {
        View v = DrawerUi.icon(getContext(), icon, DrawerUi.MINT, 22);
        v.setContentDescription(label);
        v.setBackground(DrawerUi.feedback(0xFF141E25, dp(24)));
        v.setOnClickListener(view -> callback.run());
        return v;
    }

    private int dp(int n) {
        return Math.round(getResources().getDisplayMetrics().density * n);
    }

    private void setSize(View view, int size) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            lp = new LayoutParams(size, size);
        }
        if (lp.width == size && lp.height == size) return;
        lp.width = size;
        lp.height = size;
        view.setLayoutParams(lp);
    }

    @Override protected void onMeasure(int ws, int hs) {
        boolean wide = MeasureSpec.getSize(ws) > MeasureSpec.getSize(hs);
        int horizontal = dp(wide ? 24 : 16);
        int top = dp(wide ? 5 : 36);
        int bottom = dp(wide ? 7 : 24);
        if (getPaddingLeft() != horizontal || getPaddingTop() != top ||
                getPaddingRight() != horizontal || getPaddingBottom() != bottom) {
            setPadding(horizontal, top, horizontal, bottom);
        }
        int headerHeight = dp(wide ? 40 : 48);
        setHeight(header, headerHeight);
        setSize(back, headerHeight);
        setSize(gear, headerHeight);
        if (heading.getTextSize() != (wide ? 17f : 18f) * getResources().getDisplayMetrics().scaledDensity) {
            heading.setTextSize(wide ? 17 : 18);
        }
        heading.setPadding(dp(wide ? 9 : 12), 0, 0, 0);
        LayoutParams panelParams = (LayoutParams) panel.getLayoutParams();
        int margin = dp(wide ? 6 : 10);
        if (panelParams.topMargin != margin) {
            panelParams.topMargin = margin;
            panel.setLayoutParams(panelParams);
        }
        super.onMeasure(ws, hs);
    }

    private static void setHeight(View view, int height) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            lp = new LayoutParams(LayoutParams.MATCH_PARENT, height);
        }
        if (lp.height == height) return;
        lp.height = height;
        view.setLayoutParams(lp);
    }
}
