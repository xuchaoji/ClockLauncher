package com.example.clocklauncher;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.*;
import java.util.*;

/** Neutral service list. Its only data source is the binding approved on this device. */
final class ServicePanel extends LinearLayout {
    private final ServiceHub hub;
    private final LinearLayout head, list;
    private final TextView titleView, summary, caption;
    private final ScrollView scroller;
    private final GradientDrawable backdrop = new GradientDrawable();
    private final boolean dedicated;
    private final int accent;
    private final Runnable render = this::refreshPanel;
    private final Runnable age = new Runnable() {
        @Override public void run() {
            if (hub.isRunning() && hub.snapshot != null) refreshPanel();
        }
    };
    private final Set<String> expanded = new HashSet<>();
    private boolean dense;
    private LinearLayout gridRow;
    private int gridColumn;

    ServicePanel(Context context, ServiceHub hub, String title, int accent, String action, Runnable home, Runnable next) {
        this(context, hub, title, accent, action, home, next, false);
    }

    ServicePanel(Context context, ServiceHub hub, String title, int accent, String action, Runnable home, Runnable next, boolean dedicated) {
        super(context);
        this.hub = hub;
        this.accent = accent;
        this.dedicated = dedicated;
        setOrientation(VERTICAL);
        backdrop.setColor(0xFF10171D);
        setBackground(backdrop);

        head = row();
        titleView = text(title, 16, DrawerUi.TEXT);
        summary = text("", 13, accent);
        caption = text("", 12, DrawerUi.DIM);
        addView(head, new LayoutParams(-1, dp(28)));

        scroller = new ScrollView(context);
        scroller.setFillViewport(false);
        scroller.setVerticalScrollBarEnabled(true);
        scroller.setScrollbarFadingEnabled(false);
        list = new LinearLayout(context);
        list.setOrientation(VERTICAL);
        scroller.addView(list, new ScrollView.LayoutParams(-1, -2));
        addView(scroller, new LayoutParams(-1, 0, 1));
        applyDensity(false);

        if (!action.isEmpty()) {
            head.setBackground(DrawerUi.feedback(0, 10));
            head.setOnClickListener(v -> {
                if (action.equals("clock")) home.run();
                else if (action.equals("next")) next.run();
                else hub.refresh();
            });
        }
    }

    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }
    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }
    private TextView text(String value, float size, int color) {
        TextView t = new TextView(getContext());
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** The standalone page uses a compact three-column grid in landscape. */
    private void applyDensity(boolean wide) {
        dense = wide;
        setPadding(dp(dense ? 10 : 12), dp(dense ? 6 : 10),
                dp(dense ? 10 : 12), dp(dense ? 4 : 8));
        backdrop.setCornerRadius(dp(dense ? 16 : 18));

        head.removeAllViews();
        if (caption.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) caption.getParent()).removeView(caption);
        }
        if (dense) {
            titleView.setTextSize(14);
            summary.setTextSize(12);
            caption.setTextSize(11.5f);
            caption.setPadding(dp(10), 0, dp(8), 0);
            head.addView(titleView, new LayoutParams(-2, -1));
            head.addView(caption, new LayoutParams(0, -1, 1));
            head.addView(summary, new LayoutParams(-2, -1));
            setViewHeight(head, dp(22));
        } else {
            titleView.setTextSize(16);
            summary.setTextSize(13);
            caption.setTextSize(12);
            caption.setPadding(0, 0, 0, 0);
            head.addView(titleView, new LayoutParams(0, -1, 1));
            head.addView(summary, new LayoutParams(-2, -1));
            setViewHeight(head, dp(28));
            addView(caption, 1, new LayoutParams(-1, dp(24)));
        }
        redraw();
    }

    private static void setViewHeight(android.view.View view, int height) {
        android.view.ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) lp = new LayoutParams(-1, height);
        if (lp.height != height) {
            lp.height = height;
            view.setLayoutParams(lp);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        boolean next = dedicated && w > h;
        if (next != dense) {
            // Rebuild after this layout pass; mutating weighted children during
            // onSizeChanged can otherwise leave one clipped frame until the next
            // unrelated redraw (for example the 15 s refresh).
            post(() -> {
                if (isAttachedToWindow() && ((getWidth() > getHeight()) == next) && next != dense) {
                    applyDensity(next);
                }
            });
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        hub.listen(render, true);
        refreshPanel();
    }
    @Override protected void onDetachedFromWindow() {
        removeCallbacks(age);
        hub.listen(render, false);
        super.onDetachedFromWindow();
    }
    private void refreshPanel() {
        removeCallbacks(age);
        redraw();
        if (hub.isRunning() && hub.snapshot != null) postDelayed(age, 15000);
    }

    private void redraw() {
        list.removeAllViews();
        gridRow = null;
        gridColumn = 0;
        ServiceHub.Snapshot data = hub.snapshot;
        long now = ServiceHub.now();
        boolean expired = hub.error != null || data == null || now - data.generated > 60 || data.generated > now + 30;
        String info = hub.error != null ? hub.error + (hub.failures > 0 ? "  ·  连续失败 " + hub.failures + " 次" : "") :
                expired ? "提供器数据已过期" : "刚刚更新  ·  " + hub.latency + " ms";
        if (data != null && hub.error == null && !expired) info = "更新于 " +
                android.text.format.DateFormat.format("HH:mm:ss", data.generated * 1000) + "  ·  " + hub.latency + " ms";
        caption.setText(info);
        summary.setTextColor(expired ? 0xFFFFBE79 : accent);
        if (data == null || data.entries.isEmpty()) {
            summary.setText("—");
            TextView hint = text(data != null ? "暂无服务心跳" : ServiceBinding.exists(getContext()) ?
                    "等待有效数据，未确认服务是否正常" : "前往桌面设置 → 服务监控，绑定只读数据源", 14, DrawerUi.DIM);
            hint.setSingleLine(false);
            hint.setPadding(0, dp(20), 0, 0);
            list.addView(hint);
            return;
        }

        int healthy = 0;
        for (int i = 0; i < data.entries.size(); i++) {
            ServiceHub.Entry e = data.entries.get(i);
            String state = e.state(now, expired);
            int color;
            String label;
            switch (state) {
                case "healthy": color = accent; label = "正常"; healthy++; break;
                case "down": color = 0xFFFF8888; label = "异常"; break;
                case "degraded": color = 0xFFFFBE79; label = "降级"; break;
                case "stale": color = 0xFFFFBE79; label = "已过期"; break;
                default: color = DrawerUi.DIM; label = "未知";
            }
            boolean open = expanded.contains(e.id);
            LinearLayout block = new LinearLayout(getContext());
            block.setOrientation(VERTICAL);
            block.setBackground(DrawerUi.feedback(0xFF19242C, dp(dense ? 11 : 12)));
            block.setPadding(dp(dense ? 9 : 12), dp(dense ? 7 : 12),
                    dp(dense ? 9 : 12), dp(dense ? 6 : 12));
            if (dense) block.setMinimumHeight(dp(72));

            LinearLayout line = row();
            line.addView(text("●  ", dense ? 10 : 11, color));
            TextView name = text(e.name, dense ? 14 : 15, DrawerUi.TEXT);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            line.addView(name, new LayoutParams(0, -2, 1));
            line.addView(text(label, dense ? 12 : 13, color));
            block.addView(line);

            String shown = dense ? e.compact : (expired ? "上次记录 · " : "") + e.detail;
            if (open) {
                shown = (dense ? e.compact : e.detail) + "\n上报于 " + ServiceHub.duration(now - e.updated) + "前";
            }
            TextView stats = text(shown, dense ? 11.5f : 13, DrawerUi.DIM);
            stats.setPadding(0, dp(dense ? 3 : 6), 0, 0);
            stats.setSingleLine(false);
            stats.setEllipsize(TextUtils.TruncateAt.END);
            stats.setIncludeFontPadding(false);
            if (dense) {
                stats.setLineSpacing(0, 1.04f);
                stats.setMaxLines(open ? 4 : 3);
                stats.setGravity(Gravity.TOP);
            } else {
                stats.setMaxLines(open ? Integer.MAX_VALUE : 2);
            }
            block.addView(stats, new LayoutParams(-1, -2));
            block.setContentDescription(e.name + " " + label + " " + shown.replace('\n', ' '));
            block.setOnClickListener(v -> {
                if (!expanded.add(e.id)) expanded.remove(e.id);
                redraw();
            });

            if (dense) {
                if (gridRow == null || gridColumn == 3) {
                    gridRow = new LinearLayout(getContext());
                    gridRow.setOrientation(HORIZONTAL);
                    gridRow.setBaselineAligned(false);
                    gridRow.setWeightSum(3);
                    LayoutParams rowParams = new LayoutParams(-1, -2);
                    rowParams.bottomMargin = dp(6);
                    list.addView(gridRow, rowParams);
                    gridColumn = 0;
                }
                LayoutParams cell = new LayoutParams(0, -2, 1);
                cell.setMargins(dp(3), 0, dp(3), 0);
                gridRow.addView(block, cell);
                gridColumn++;
            } else {
                LayoutParams lp = new LayoutParams(-1, -2);
                lp.topMargin = dp(8);
                list.addView(block, lp);
            }
        }
        if (dense && gridRow != null) {
            while (gridColumn < 3) {
                Space space = new Space(getContext());
                LayoutParams cell = new LayoutParams(0, 1, 1);
                cell.setMargins(dp(3), 0, dp(3), 0);
                gridRow.addView(space, cell);
                gridColumn++;
            }
        }
        summary.setText(expired ? "待更新" : healthy + " / " + data.entries.size() + " 正常");
    }
}
