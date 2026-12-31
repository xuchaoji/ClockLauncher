package com.example.clocklauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.Log;
import android.view.View;

import android.app.ActivityManager;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CPU 每核心监控曲线。
 *
 * 关键前提：很多 ROM（如 EMUI）对普通应用屏蔽了 {@code /proc/stat}，
 * 此时**无法取得真实 CPU 占用率**，只能读到 cpufreq 频率。
 * 因此这里按「能测到什么就显示什么」分两种模式，并在面板上明确标注：
 *
 *  1. 利用率模式：{@code /proc/stat} 可读 → 显示真实占用率（数字 + 曲线）
 *  2. 频率模式：  /proc/stat 不可读 → 显示真实频率（{@code 1.6/1.9G} + 频率曲线），
 *                绝不把频率包装成"占用率"，避免误读
 *
 * 频率优先用 {@code cpufreq/stats/time_in_state} 差分求窗口平均频率（平滑、无采样混叠），
 * 读不到时退回 {@code scaling_cur_freq} 的瞬时值。
 */
public class CpuMonitorView extends View {
    private static final int HISTORY = 60;
    private static final String TAG = "FloatingClockCpu";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<float[]> history = new ArrayList<>();
    private int panelAlphaPercent = 100;
    private final Path curve = new Path();
    private static final int MINT = 0xFF7BE1C3;
    private static final int MUTED = 0xFF96ABBB;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r ->
            new Thread(r, "ClockCpuSampler"));
    private static final CpuSampler SAMPLER = new CpuSampler();
    private final ActivityManager manager;
    private CpuSampler.Frame frame;
    private boolean showMemory = true;
    private boolean pending, sampleOnAttach;
    private int generation;

    public CpuMonitorView(Context context) {
        super(context);
        manager = context.getApplicationContext().getSystemService(android.app.ActivityManager.class);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setPanelAlpha(int percent) {
        panelAlphaPercent = Math.max(10, Math.min(100, percent));
        invalidate();
    }

    public void setShowMemory(boolean show) {
        showMemory = show;
        invalidate();
    }

    // 布局编辑器在 addView 之前就会请求一次采样，附着后再提交。
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (sampleOnAttach) {
            sampleOnAttach = false;
            sample();
        }
    }

    @Override protected void onDetachedFromWindow() {
        generation++;
        pending = false;
        super.onDetachedFromWindow();
    }

    public void sample() {
        if (!isAttachedToWindow()) {
            sampleOnAttach = true;
            return;
        }
        if (pending) return;
        pending = true;
        request(new WeakReference<>(this), generation, manager);
    }

    private static void request(WeakReference<CpuMonitorView> ref, int generation, ActivityManager manager) {
        WORKER.execute(() -> {
            CpuSampler.Frame result = null;
            try {
                result = SAMPLER.sample(manager);
            } catch (RuntimeException e) {
                Log.w(TAG, "系统采样暂不可用", e);
            }
            CpuSampler.Frame snapshot = result;
            MAIN.post(() -> {
                CpuMonitorView view = ref.get();
                if (view == null || view.generation != generation || !view.isAttachedToWindow()) return;
                view.pending = false;
                if (snapshot == null || snapshot == view.frame) return;
                view.frame = snapshot;
                if (snapshot.points != null) {
                    view.history.add(snapshot.points);
                    if (view.history.size() > HISTORY) view.history.remove(0);
                }
                view.setContentDescription(snapshot.summary + (view.showMemory && snapshot.ramLabel != null
                        ? " 内存 " + snapshot.ramLabel : ""));
                view.invalidate();
            });
        });
    }

    // ---------------------------------------------------------------- 绘制

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        float d = getResources().getDisplayMetrics().density;
        setMeasuredDimension(resolveSize(Math.round(290 * d), widthSpec),
                resolveSize(Math.round(180 * d), heightSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        boolean wide = w >= 220 * d;
        float u = Math.min(d, Math.min(w / (wide ? 264f : 132f), h / 155f));
        float pad = (wide ? 14 : 10) * u;
        float content = w - 2 * pad;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF10171D);
        paint.setAlpha(Math.round(255f * panelAlphaPercent / 100f));
        canvas.drawRoundRect(0, 0, w, h, 18 * d, 18 * d, paint);

        float titleY = 17 * u;
        text(canvas, "CPU", pad, titleY, 29 * u, 13 * u, 0xFFE6EFF3, true, false);
        if (frame == null) {
            text(canvas, "等待采样", pad, h * .55f, content, 11 * u, MUTED, false, false);
            return;
        }
        text(canvas, frame.frequency ? "频率 GHz" : "占用率", pad + 32 * u, titleY,
                content - 73 * u, 10 * u, MUTED, false, false);
        text(canvas, frame.status, w - pad, titleY, wide ? 66 * u : 39 * u,
                11 * u, temperatureColor(), false, true);
        String ramLabel = showMemory ? frame.ramLabel : null;
        float footer = ramLabel == null ? 0 : 28 * u;
        if (ramLabel != null) {
            int accent = frame.lowMemory ? 0xFFFFAB86 : MINT;
            float y = h - 25 * u;
            text(canvas, "内存", pad, y, 24 * u, 11 * u, MUTED, false, false);
            text(canvas, ramLabel, w - pad, y, content - 28 * u, 11 * u, accent, false, true);
            paint.setColor(0xFF28383F);
            canvas.drawRoundRect(pad, h - 14*u, w - pad, h - 11*u, 2*u, 2*u, paint);
            paint.setColor(accent);
            canvas.drawRoundRect(pad, h - 14*u, pad + content * frame.ramFraction, h - 11*u, 2*u, 2*u, paint);
        }
        int coreCount = frame.names.length;
        if (coreCount == 0) {
            text(canvas, "等待采样", pad, h * .55f, content, 11 * u, MUTED, false, false);
            return;
        }
        int big = 0;
        for (int i = 0; i < coreCount; i++) if (frame.big[i]) big++;
        int small = coreCount - big;
        int bigCols = wide ? 2 : 1;
        int smallCols = wide ? 4 : 1;
        int bigRows = (big + bigCols - 1) / bigCols;
        int smallRows = (small + smallCols - 1) / smallCols;
        float top = 31 * u;
        float rowH = (h - top - footer - 9 * u) / (bigRows + smallRows);
        int seenBig = 0, seenSmall = 0;
        for (int i = 0; i < coreCount; i++) {
            int core = frame.order[i];
            boolean large = frame.big[core];
            int index = large ? seenBig++ : seenSmall++;
            int cols = large ? bigCols : smallCols;
            int row = (large ? 0 : bigRows) + index / cols;
            int actualCols = Math.min(cols, (large ? big : small) - index / cols * cols);
            float gap = (large ? 16 : 10) * u;
            float cell = (content + gap) / actualCols - gap;
            float x = pad + index % cols * (cell + gap);
            drawCore(canvas, core, x, top + row * rowH, cell, rowH, u, wide && rowH >= 24 * u);
        }
    }

    private void text(Canvas c, String label, float x, float y, float width, float size,
                      int color, boolean bold, boolean right) {
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);
        paint.setFakeBoldText(bold);
        paint.setColor(color);
        paint.setTextSize(size);
        float measured = paint.measureText(label);
        if (measured > width) paint.setTextSize(size * width / measured);
        c.drawText(label, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private void drawCore(Canvas c, int core, float x, float y, float width, float height,
                          float u, boolean stacked) {
        boolean online = frame.online[core];
        boolean compact = width < 85 * u;
        float font = Math.min((compact ? 9 : 10.5f) * u, height * .69f);
        float mid = y + (stacked ? 8 * u : height / 2);
        float nameWidth = 16 * u;
        text(c, frame.names[core], x, mid, nameWidth, font, online ? MUTED : 0xFF677784, false, false);
        String value = compact ? frame.compactValues[core] : frame.values[core];
        float valueWidth = stacked ? width - nameWidth : Math.min(55 * u, width * .52f);
        text(c, value, x + width, mid, valueWidth, font, online ? 0xFFD3E0E7 : MUTED, false, true);
        if (!online) return;

        float left = stacked ? x : x + nameWidth + 3 * u;
        float right = x + width - (stacked ? 0 : valueWidth + 3 * u);
        float top = y + (stacked ? 17 * u : height * .22f);
        float bottom = y + height - (stacked ? 5 * u : height * .22f);
        if (right <= left || bottom <= top) return;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(u);
        paint.setColor(0xFF26353F);
        c.drawLine(left, bottom, right, bottom, paint);
        int count = history.size();
        float step = (right - left) / (HISTORY - 1);
        curve.rewind();
        float py = bottom;
        for (int i = 0; i < count; i++) {
            float px = right - (count - 1 - i) * step;
            py = bottom - valueAt(i, core) * (bottom - top);
            if (i == 0) curve.moveTo(px, py);
            else curve.lineTo(px, py);
        }
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(1.2f * u);
        paint.setColor(frame.big[core] ? MINT : 0xFF84A8BE);
        c.drawPath(curve, paint);
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(right, py, 1.55f * u, paint);
    }

    private float valueAt(int historyIndex, int core) {
        if (historyIndex < 0 || historyIndex >= history.size()) return 0f;
        float[] values = history.get(historyIndex);
        return core < values.length ? values[core] : 0f;
    }

    private int temperatureColor() {
        if (Float.isNaN(frame.temperature)) return MUTED;
        if (frame.temperature >= 80f) return Color.rgb(255, 90, 90);
        if (frame.temperature >= 65f) return Color.rgb(255, 190, 90);
        return MINT;
    }
}
