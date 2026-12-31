package com.example.clocklauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** System page. A single in-flight request per session, no catch-up when hidden. */
final class SystemDashboardView extends FrameLayout {
    private static final int MINT = DrawerUi.MINT, DIM = DrawerUi.DIM, WHITE = DrawerUi.TEXT;
    private static final int BLUE = 0xFF91BBEA, AMBER = 0xFFFFBD80;
    private static final Executor WORKER = Executors.newSingleThreadExecutor(r -> new Thread(r, "Dashboard"));
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final View back;
    private final CpuMonitorView cpu;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private final RectF ram = new RectF(), network = new RectF(), battery = new RectF(), storage = new RectF();
    private final float[] memory = new float[60], download = new float[60], upload = new float[60];
    private final Runnable poll = this::poll;
    private DashboardSampler session;
    private DashboardSampler.Sample sample;
    private int cursor;
    private float unit, inset, header;
    private boolean active;

    SystemDashboardView(Context context) {
        super(context);
        setBackgroundColor(0xFF060A0D);
        setWillNotDraw(false);
        back = DrawerUi.icon(context, DrawerUi.Icon.BACK, MINT, 22);
        back.setBackground(DrawerUi.feedback(0xFF141E25, Math.round(24 * getResources().getDisplayMetrics().density)));
        back.setContentDescription("返回时钟");
        addView(back);
        cpu = new CpuMonitorView(context);
        cpu.setShowMemory(false);
        addView(cpu);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
    }

    void setOnBack(Runnable action) { back.setOnClickListener(v -> action.run()); }
    void setActive(boolean enabled) {
        active = enabled;
        sync();
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); sync(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); sync(); }

    private void sync() {
        if (!active || !isAttachedToWindow()) {
            session = null;
            ui.removeCallbacks(poll);
        } else if (session == null) {
            session = new DashboardSampler(getContext());
            Arrays.fill(memory, Float.NaN);
            Arrays.fill(download, Float.NaN);
            Arrays.fill(upload, Float.NaN);
            cursor = 0;
            sample = null;
            poll();
        }
    }

    private void poll() {
        DashboardSampler current = session;
        if (current == null) return;
        cpu.sample();
        long start = SystemClock.uptimeMillis();
        WORKER.execute(() -> {
            DashboardSampler.Sample data = current.read();
            ui.post(() -> {
                if (session != current) return;
                sample = data;
                memory[cursor] = data.totalRam > 0 ? (float) data.usedRam / data.totalRam : Float.NaN;
                download[cursor] = data.received;
                upload[cursor] = data.sent;
                cursor = (cursor + 1) % memory.length;
                invalidate();
                ui.postAtTime(poll, Math.max(start + 1000, SystemClock.uptimeMillis() + 100));
            });
        });
    }

    private static void measure(View child, float w, float h) {
        child.measure(MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(w)), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(h)), MeasureSpec.EXACTLY));
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        setMeasuredDimension(w, h);
        boolean wide = w > h;
        float density = getResources().getDisplayMetrics().density;
        unit = Math.min(density, Math.min(w / (wide ? 660f : 328f), h / (wide ? 318f : 640f)));
        float gap = 10 * unit;
        inset = (wide ? 26 : 16) * unit;
        header = (wide ? 12 : 32) * density;
        float top = header + 54 * unit, bottom = h - 18 * unit;
        float width = w - 2 * inset, height = bottom - top;
        measure(back, 44 * unit, 44 * unit);
        if (wide) {
            float left = width * .38f, right = width * .26f;
            float mid = (top + bottom) / 2;
            measure(cpu, left, height);
            ram.set(inset + left + gap, top, w - inset - right - gap, mid - gap / 2);
            network.set(ram.left, mid + gap / 2, ram.right, bottom);
            battery.set(w - inset - right, top, w - inset, ram.bottom);
            storage.set(battery.left, network.top, w - inset, bottom);
        } else {
            float row = (height - gap * 3) / 5;
            measure(cpu, width, row * 2);
            ram.set(inset, top + 2 * row + gap, w - inset, top + 3 * row + gap);
            network.set(inset, ram.bottom + gap, w - inset, ram.bottom + gap + row);
            battery.set(inset, network.bottom + gap, (w - gap) / 2, bottom);
            storage.set((w + gap) / 2, battery.top, w - inset, bottom);
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int x = Math.round(inset), y = Math.round(header);
        back.layout(x, y, x + back.getMeasuredWidth(), y + back.getMeasuredHeight());
        y = Math.round(header + 54 * unit);
        cpu.layout(x, y, x + cpu.getMeasuredWidth(), y + cpu.getMeasuredHeight());
    }

    private void label(Canvas c, String value, float x, float y, int color, float size, float maxWidth, boolean end) {
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(color);
        ink.setTextAlign(end ? Paint.Align.RIGHT : Paint.Align.LEFT);
        ink.setTextSize(size * unit);
        float width = ink.measureText(value);
        if (width > maxWidth && maxWidth > 0) ink.setTextSize(ink.getTextSize() * maxWidth / width);
        c.drawText(value, x, y - (ink.ascent() + ink.descent()) / 2, ink);
    }

    private void card(Canvas c, RectF box, String title, String status, int accent) {
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(0xFF10171D);
        c.drawRoundRect(box, 18 * unit, 18 * unit, ink);
        float pad = unit * 14;
        label(c, title, box.left + pad, box.top + 18 * unit, WHITE, 13, box.width() * .4f, false);
        label(c, status, box.right - pad, box.top + 18 * unit, accent, 12, box.width() * .45f, true);
    }

    private void graph(Canvas c, RectF box, float[] values, float max, int color) {
        float left = box.left + 14 * unit, width = box.width() - 28 * unit;
        float bottom = box.bottom - 14 * unit, height = box.height() - 72 * unit;
        ink.setColor(0xFF24333C);
        ink.setStrokeWidth(unit);
        c.drawLine(left, bottom, left + width, bottom, ink);
        ink.setStyle(Paint.Style.STROKE);
        ink.setColor(color);
        ink.setStrokeWidth(1.5f * unit);
        line.rewind();
        boolean start = true;
        for (int i = 0; i < values.length; i++) {
            float v = values[(i + cursor) % values.length];
            if (Float.isNaN(v)) { start = true; continue; }
            float x = left + width * i / (values.length - 1), y = bottom - height * v / max;
            if (start) line.moveTo(x, y); else line.lineTo(x, y);
            start = false;
            if (i == values.length - 1) c.drawCircle(x, y, unit, ink);
        }
        c.drawPath(line, ink);
    }

    private static String gib(long bytes) { return String.format(Locale.US, "%.1f", bytes / 1073741824d); }
    private static String speed(float v) {
        if (Float.isNaN(v)) return "—";
        if (v < 1024) return Math.round(v) + " B/s";
        if (v < 1048576) return String.format(Locale.US, "%.1f KB/s", v / 1024);
        return String.format(Locale.US, "%.1f MB/s", v / 1048576);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float pad = 14 * unit;
        label(c, "系统仪表盘", inset + 56 * unit, header + 22 * unit, WHITE, 18, getWidth() * .32f, false);
        long seconds = SystemClock.elapsedRealtime() / 1000;
        String uptime = String.format(Locale.US, "已开机  %s%02d:%02d:%02d", seconds < 86400 ? "" : seconds / 86400 + "天 ",
                seconds / 3600 % 24, seconds / 60 % 60, seconds % 60);
        label(c, uptime, getWidth() - inset, header + 22 * unit, DIM, 12, getWidth() * .39f, true);
        DashboardSampler.Sample s = sample;
        if (s == null) return;
        int accent = s.lowMemory ? AMBER : MINT;
        card(c, ram, "运行内存", s.totalRam > 0 ? Math.round(100f * s.usedRam / s.totalRam) + "%" : "—", accent);
        label(c, s.totalRam > 0 ? gib(s.usedRam) + " / " + gib(s.totalRam) + " GiB" : "暂无数据",
                ram.left + pad, ram.top + 42 * unit, accent, 17, ram.width() - 2 * pad, false);
        graph(c, ram, memory, 1, accent);
        card(c, network, "网络速率", "近 60 秒", DIM);
        float half = network.width() / 2 - pad;
        label(c, "↓ " + speed(s.received), network.left + pad, network.top + 42 * unit, MINT, 14, half, false);
        label(c, "↑ " + speed(s.sent), network.right - pad, network.top + 42 * unit, BLUE, 14, half, true);
        float peak = 1024;
        for (float v : download) if (v > peak) peak = v;
        for (float v : upload) if (v > peak) peak = v;
        graph(c, network, upload, peak, BLUE);
        graph(c, network, download, peak, MINT);
        card(c, battery, "电池", s.batteryState, MINT);
        String temperature = Float.isNaN(s.temperature) ? "—" : String.format(Locale.US, "%.1f°C", s.temperature);
        String power = Float.isNaN(s.watts) ? (Float.isNaN(s.volts) ? "电池功率  —" :
                String.format(Locale.US, "电压  %.2f V", s.volts)) : String.format(Locale.US, "电池功率  ≈ %.2f W", s.watts);
        label(c, s.charge < 0 ? "—" : s.charge + "%", battery.left + pad, battery.centerY(), WHITE, 25, battery.width() / 2, false);
        label(c, temperature, battery.right - pad, battery.centerY(), s.temperature >= 45 ? AMBER : DIM, 13, battery.width() * .36f, true);
        label(c, power, battery.left + pad, battery.bottom - 20 * unit, DIM, 12, battery.width() - 2 * pad, false);
        double used = s.totalSpace > 0 ? 1 - (double) s.freeSpace / s.totalSpace : 0;
        card(c, storage, "存储", s.totalSpace > 0 ? Math.round(used * 100) + "% 已用" : "—", used > .9 ? AMBER : MINT);
        label(c, s.totalSpace > 0 ? gib(s.freeSpace) + " GiB" : "—", storage.left + pad, storage.centerY(), WHITE, 21, storage.width() - 2 * pad, false);
        label(c, s.totalSpace > 0 ? "可用  /  共 " + gib(s.totalSpace) + " GiB" : "暂无数据", storage.left + pad,
                storage.bottom - 20 * unit, DIM, 12, storage.width() - 2 * pad, false);
    }
}
