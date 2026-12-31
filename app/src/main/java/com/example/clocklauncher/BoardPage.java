package com.example.clocklauncher;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.view.View;
import android.widget.FrameLayout;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.Call;

/** A 12 × 12 board page. Only the visible page owns a session. */
final class BoardPage extends FrameLayout {
    private static final Executor IO = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;
    private final BoardSpec spec;
    private final JSONObject page;
    private final Runnable home, next;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final View back;
    private final float density;
    private final List<Tile> tiles = new ArrayList<>();
    private final Set<String> used = new HashSet<>();
    private final Map<String,Object> values = new HashMap<>();
    private final Map<String,Call> requests = new HashMap<>();
    static final class SourceCache {
        final Map<String,Long> started = new HashMap<>();
        final Map<String,JSONObject> responses = new HashMap<>();
    }
    private final SourceCache cache;
    private final Map<String,Long> shown = new HashMap<>();
    private final java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US);
    private boolean active, busy;
    private DashboardSampler sampler;
    private CpuSampler cpu;
    private int margin, top;

    private final ServiceHub services;
    private boolean monitors;
    boolean hasServices() { return monitors; }
    BoardPage(Context c, BoardSpec spec, int index, Runnable home, Runnable next, SourceCache cache, ServiceHub services) {
        super(c);
        this.services = services;
        this.spec = spec;
        this.home = home;
        this.next = next;
        this.cache = cache;
        page = spec.pages.optJSONObject(index);
        density = getResources().getDisplayMetrics().density;
        setBackgroundColor(0xFF060A0D);
        setWillNotDraw(false);
        back = DrawerUi.icon(c, DrawerUi.Icon.BACK, DrawerUi.MINT, 22);
        back.setBackground(DrawerUi.feedback(0xFF141E25, dp(24)));
        back.setContentDescription("返回时钟");
        back.setOnClickListener(v -> home.run());
        addView(back);
        JSONArray list = page.optJSONArray("widgets");
        for (int i = 0; i < list.length(); i++) {
            Tile tile = new Tile(c, list.optJSONObject(i));
            tiles.add(tile);
            addView(tile);
            if (tile.type.equals("serviceList")) monitors = true;
            else if (!tile.type.equals("text") && !tile.type.equals("clock")) used.add(tile.metric);
        }
    }

    private int dp(float n) { return Math.round(n * density); }
    void setActive(boolean value) { active = value; sync(); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); sync(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); sync(); }
    private void sync() {
        if (!active || !isAttachedToWindow()) {
            main.removeCallbacks(tick);
            sampler = null;
            busy = false;
            for (Call call : requests.values()) call.cancel();
            requests.clear();
        } else if (sampler == null) {
            sampler = new DashboardSampler(getContext());
            time.setTimeZone(TimeZone.getDefault());
            tick();
        }
    }
    private void tick() {
        DashboardSampler owner = sampler;
        if (owner == null) return;
        for (Tile tile : tiles) if (tile.type.equals("clock")) tile.update(time.format(new Date()));
        if (!busy && !Collections.disjoint(used, BoardSpec.LOCAL)) {
            busy = true;
            boolean readCpu = used.contains("cpuTemp");
            ActivityManager manager = getContext().getSystemService(ActivityManager.class);
            IO.execute(() -> {
                DashboardSampler.Sample s = owner.read();
                float temperature = Float.NaN;
                if (readCpu) {
                    synchronized (this) {
                        if (cpu == null) cpu = new CpuSampler();
                        try { temperature = cpu.sample(manager).temperature; } catch (RuntimeException ignored) { }
                    }
                }
                float t = temperature;
                main.post(() -> {
                    if (sampler != owner) return;
                    busy = false;
                    values.put("battery", s.charge < 0 ? null : s.charge);
                    values.put("ram", s.totalRam > 0 ? 100d * s.usedRam / s.totalRam : null);
                    values.put("storage", s.totalSpace > 0 ? 100d * (s.totalSpace - s.freeSpace) / s.totalSpace : null);
                    values.put("uptime", s.timestamp / 1000);
                    values.put("download", s.received / 1024);
                    values.put("upload", s.sent / 1024);
                    values.put("cpuTemp", t);
                    for (Tile tile : tiles) if (BoardSpec.LOCAL.contains(tile.metric)) tile.update(values.get(tile.metric));
                });
            });
        }
        for (int i = 0; i < spec.sources.length(); i++) fetch(spec.sources.optJSONObject(i), false);
        main.removeCallbacks(tick);
        main.postDelayed(tick, 1000 - System.currentTimeMillis() % 1000);
    }

    private void fetch(JSONObject src, boolean force) {
        String id = src.optString("id"), url = src.optString("url");
        long now = SystemClock.elapsedRealtime();
        if (requests.containsKey(id)) return;
        Long last = cache.started.get(url);
        if (last != null && now - last < (force || !cache.responses.containsKey(url) ? 15000L : src.optInt("interval") * 1000L)) {
            if (!last.equals(shown.get(id)) && cache.responses.containsKey(url)) {
                display(id, cache.responses.get(url));
                shown.put(id, last);
            }
            return;
        }
        List<JSONObject> fields = new ArrayList<>();
        for (int i = 0; i < spec.metrics.length(); i++) {
            JSONObject m = spec.metrics.optJSONObject(i);
            if (id.equals(m.optString("source")) && used.contains(m.optString("id"))) fields.add(m);
        }
        if (fields.isEmpty()) return;
        Call call = BoardHttp.request(url);
        requests.put(id, call);
        cache.started.put(url, now);
        cache.responses.remove(url);
        IO.execute(() -> {
            JSONObject data;
            try {
                data = BoardSpec.object(BoardHttp.read(call));
            } catch (Exception ignored) { data = new JSONObject(); }
            JSONObject result = data;
            main.post(() -> {
                if (requests.get(id) != call) return;
                requests.remove(id);
                cache.responses.put(url, result);
                shown.put(id, now);
                display(id, result);
            });
        });
    }

    private void display(String id, JSONObject data) {
        for (int i = 0; i < spec.metrics.length(); i++) {
            JSONObject field = spec.metrics.optJSONObject(i);
            if (!id.equals(field.optString("source"))) continue;
            Object value = BoardHttp.value(data, field.optString("path"));
            for (Tile tile : tiles) if (tile.metric.equals(field.optString("id"))) tile.update(value);
        }
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        setMeasuredDimension(w,h);
        margin = dp(w > h ? 24 : 12);
        top = dp(w > h ? 8 : 32);
        back.measure(MeasureSpec.makeMeasureSpec(dp(44), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(44), MeasureSpec.EXACTLY));
        float dx = (w - 2 * margin) / 12f, dy = Math.max(1, h - top - dp(68)) / 12f;
        for (Tile tile : tiles) {
            JSONObject p = tile.widget.optJSONObject("position");
            tile.x = margin + Math.round(dx * p.optInt("x")) + dp(3);
            tile.y = top + dp(52) + Math.round(dy * p.optInt("y")) + dp(3);
            tile.measure(MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(dx * p.optInt("w")) - dp(6)), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(dy * p.optInt("h")) - dp(6)), MeasureSpec.EXACTLY));
        }
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        back.layout(margin, top, margin + dp(44), top + dp(44));
        for (Tile tile : tiles) tile.layout(tile.x, tile.y, tile.x + tile.getMeasuredWidth(), tile.y + tile.getMeasuredHeight());
    }
    @Override protected void onDraw(Canvas canvas) {
        paint.setColor(DrawerUi.TEXT);
        paint.setTextSize(dp(18));
        String title = page.optString("title");
        canvas.drawText(title, 0, paint.breakText(title, true, getWidth() - 2 * margin - dp(56), null),
                margin + dp(56), top + dp(28), paint);
    }

    private final class Tile extends FrameLayout {
        final JSONObject widget;
        final String type, metric;
        final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float[] history = new float[60];
        final Path path = new Path();
        final int accent;
        String label;
        int x, y, count;
        float fraction;
        Tile(Context c, JSONObject obj) {
            super(c);
            widget = obj;
            type = obj.optString("type");
            metric = obj.optString("metric");
            accent = Color.parseColor(obj.optString("color", "#7BE1C3"));
            label = type.equals("text") ? obj.optString("value") : "—";
            setWillNotDraw(false);
            if (type.equals("serviceList")) {
                addView(new ServicePanel(c, services, widget.optString("title"), accent,
                        widget.optString("action"), home, next), new LayoutParams(-1,-1));
                return;
            }
            setContentDescription(obj.optString("title") + " " + label);
            if (obj.has("action")) {
                setForeground(DrawerUi.feedback(Color.TRANSPARENT, dp(18)));
                setOnClickListener(v -> {
                    switch (obj.optString("action")) {
                        case "clock": home.run(); break;
                        case "next": next.run(); break;
                        case "refresh":
                            for (int i = 0; i < spec.sources.length(); i++) fetch(spec.sources.optJSONObject(i), true);
                            tick(); break;
                    }
                });
            }
        }
        void update(Object value) {
            if (type.equals("text")) return;
            double n = value instanceof Number ? ((Number)value).doubleValue() : Double.NaN;
            if (Double.isFinite(n)) {
                label = String.format(Locale.US, Math.abs(n) > 1e9 ? "%.2g" : n == Math.rint(n) ? "%.0f" : "%.1f", n) + widget.optString("unit");
                fraction = (float)Math.max(0, Math.min(1, n / widget.optDouble("max",100)));
            } else {
                label = value instanceof String || value instanceof Boolean ? value.toString() : "—";
                fraction = Float.NaN;
            }
            if (count == history.length) System.arraycopy(history, 1, history, 0, --count);
            history[count++] = fraction;
            setContentDescription(widget.optString("title") + " " + label);
            invalidate();
        }
        void drawLabel(Canvas c, String text, float left, float y, float width, float size, int color) {
            pen.setTextSize(size);
            pen.setColor(color);
            pen.setStyle(Paint.Style.FILL);
            float length = pen.measureText(text);
            if (length > width) pen.setTextSize(Math.max(dp(9), size * width / length));
            int end = pen.breakText(text, true, width, null);
            if (end < text.length()) text = text.substring(0, Math.max(0, end - 1)) + "…";
            c.drawText(text, left, y - (pen.ascent() + pen.descent()) / 2, pen);
        }
        @Override protected void onDraw(Canvas c) {
            if (type.equals("serviceList")) return;
            float w = getWidth(), h = getHeight(), pad = Math.min(dp(15), Math.min(w * .1f, h * .15f));
            float span = w - 2 * pad;
            pen.setStyle(Paint.Style.FILL);
            pen.setColor(0xFF10171D);
            c.drawRoundRect(0,0,w,h,dp(16),dp(16),pen);
            drawLabel(c, widget.optString("title"), pad, Math.min(dp(20), h * .22f), span, Math.min(dp(14), h * .22f), DrawerUi.DIM);
            boolean chart = type.equals("lineChart"), bar = type.equals("progress"), status = type.equals("status");
            float offset = status ? Math.min(dp(16), span * .2f) : 0;
            if (status) {
                pen.setColor(label.equals("—") ? DrawerUi.DIM : accent);
                c.drawCircle(pad + offset / 3, h * .61f, offset / 4, pen);
            }
            drawLabel(c, label, pad + offset, h * (chart || bar ? .5f : .61f), span - offset,
                    Math.min(dp(type.equals("clock") ? 84 : 34), h * (chart || bar ? .25f : .39f)), accent);
            if (bar) {
                pen.setColor(0xFF263740);
                c.drawRoundRect(pad,h*.77f,w-pad,h*.83f,dp(6),dp(6),pen);
                pen.setColor(accent);
                if (fraction > 0) c.drawRoundRect(pad,h*.77f,pad+span*fraction,h*.83f,dp(6),dp(6),pen);
            } else if (chart) {
                path.rewind();
                boolean start = true;
                for (int i = 0; i < count; i++) {
                    if (Float.isNaN(history[i])) { start = true; continue; }
                    float px = pad + span * (60 - count + i) / 59, py = h * (.90f - history[i] * .23f);
                    if (start) path.moveTo(px, py); else path.lineTo(px, py);
                    if (i == count - 1) c.drawCircle(px, py, dp(2), pen);
                    start = false;
                }
                pen.setStyle(Paint.Style.STROKE);
                pen.setStrokeWidth(dp(1.5f));
                c.drawPath(path, pen);
            }
        }
    }
}
