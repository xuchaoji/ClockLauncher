package com.example.clocklauncher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.Call;
import okhttp3.OkHttpClient;

/** One foreground sampler shared by all service cards, including across page transitions. */
final class ServiceHub {
    static final String PAGE = "servicePage";
    static final String INTERVAL = "serviceInterval";
    static final int[] INTERVALS = {5, 10, 15, 30, 60};
    static boolean pageEnabled(Context c) { return BoardActivity.store(c).getBoolean(PAGE,false); }
    static int interval(Context c) {
        int seconds = BoardActivity.store(c).getInt(INTERVAL,15);
        for (int option : INTERVALS) if (option == seconds) return option;
        return 15;
    }
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Runnable poll = this::refresh;
    private final Set<Runnable> consumers = new HashSet<>();
    private boolean running, pending;
    private volatile int epoch;
    private volatile Call call;
    private long nextAllowed;
    private ServiceBinding binding;
    private OkHttpClient client;
    Snapshot snapshot;
    String error = "尚未绑定";
    int failures;
    long latency;
    ServiceHub(Context c) { context = c.getApplicationContext(); }
    boolean isRunning() { return running; }
    String endpoint() { return binding == null ? "" : binding.url; }
    void reschedule() {
        if (!running || pending || !ServiceBinding.exists(context)) return;
        main.removeCallbacks(poll);
        main.postDelayed(poll, interval(context) * 1000L);
    }
    void listen(Runnable r, boolean add) { if (add) consumers.add(r); else consumers.remove(r); }
    private void notifyCards() { for (Runnable listener : consumers) listener.run(); }
    void setActive(boolean active) {
        if (running == active) return;
        running = active;
        epoch++;
        pending = false;
        main.removeCallbacks(poll);
        if (call != null) call.cancel();
        call = null;
        if (!active) {
            binding = null;
            client = null;
            snapshot = null;
            failures = 0;
            error = "已暂停";
            notifyCards();
            return;
        }
        if (!ServiceBinding.exists(context)) { error = "尚未绑定"; notifyCards(); return; }
        error = "正在连接";
        notifyCards();
        nextAllowed = 0;
        refresh();
    }
    void refresh() {
        if (!running || pending || SystemClock.elapsedRealtime() < nextAllowed || !ServiceBinding.exists(context)) return;
        pending = true;
        main.removeCallbacks(poll);
        nextAllowed = SystemClock.elapsedRealtime() + 5000;
        int session = epoch;
        ServiceBinding existing = binding;
        OkHttpClient http = client;
        IO.execute(() -> {
            try {
                ServiceBinding source = existing == null ? ServiceBinding.load(context) : existing;
                OkHttpClient transport = http == null ? source.client() : http;
                Call request = source.request(transport);
                call = request;
                if (session != epoch) { request.cancel(); return; }
                long start = SystemClock.elapsedRealtime();
                Snapshot data = new Snapshot(BoardHttp.read(request));
                long elapsed = SystemClock.elapsedRealtime() - start;
                main.post(() -> {
                    if (epoch != session) return;
                    binding = source;
                    client = transport;
                    snapshot = data;
                    latency = elapsed;
                    error = null;
                    failures = 0;
                    finish();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (epoch != session) return;
                    failures++;
                    error = e instanceof javax.net.ssl.SSLException ? "证书校验失败" : e instanceof java.net.ConnectException ? "提供器未连接" : "无法更新";
                    finish();
                });
            }
        });
    }
    private void finish() {
        pending = false;
        call = null;
        notifyCards();
        reschedule();
    }
    static final class Snapshot {
        final long generated;
        final List<Entry> entries = new ArrayList<>();
        Snapshot(String raw) throws Exception {
            JSONObject root = BoardSpec.object(raw);
            if (root.getInt("schemaVersion") != 1) throw new IOException();
            generated = root.getLong("generatedAt");
            if (generated <= 0 || generated > now() + 30) throw new IOException();
            JSONArray items = root.getJSONArray("services");
            if (items.length() > 32) throw new IOException();
            Set<String> ids = new HashSet<>();
            for (int i=0; i<items.length(); i++) {
                Entry e = new Entry(items.getJSONObject(i));
                if (!ids.add(e.id)) throw new IOException();
                entries.add(e);
            }
        }
    }
    static long now() { return System.currentTimeMillis() / 1000; }
    static final class Entry {
        final String id, name, status, detail, compact;
        final long updated;
        Entry(JSONObject item) throws Exception {
            id = item.getString("id"); name = item.getString("name"); status = item.getString("status");
            updated = item.getLong("updatedAt");
            if (!id.matches("[A-Za-z][A-Za-z0-9_-]{0,31}") || name.length() > 80 || name.trim().isEmpty() ||
                    !status.matches("healthy|degraded|down|unknown|stale") || updated <= 0 || updated > now()+30) throw new IOException();
            String life = item.has("uptimeSeconds") ? "运行 " + duration(item.getLong("uptimeSeconds")) : "";
            JSONObject metrics = item.optJSONObject("metrics");
            String cpu = "", memory = "", download = "", upload = "", active = "", waiting = "";
            List<String> extra = new ArrayList<>();
            if (metrics != null) {
                if (metrics.length() > 16) throw new IOException();
                Set<String> known = new HashSet<>(Arrays.asList("cpuPercent", "memoryBytes", "heapBytes",
                        "downloadSpeed", "uploadSpeed", "numActive", "numWaiting"));
                for (Iterator<String> it = metrics.keys(); it.hasNext();) {
                    String key = it.next();
                    if (!(metrics.get(key) instanceof Number)) continue;
                    double v = metrics.getDouble(key);
                    switch (key) {
                        case "cpuPercent": cpu = String.format(Locale.US,"CPU %.1f%%",v); break;
                        case "downloadSpeed": download = "↓ " + speed(v); break;
                        case "uploadSpeed": upload = "↑ " + speed(v); break;
                        case "numActive": active = "进行中 " + Math.round(v) + " 项"; break;
                        case "numWaiting": waiting = "等待 " + Math.round(v) + " 项"; break;
                        case "heapBytes": case "memoryBytes":
                            memory = String.format(Locale.US,"%s %.1f MiB",key.equals("heapBytes") ? "堆" : "内存",v/1048576); break;
                        default:
                            if (!known.contains(key)) extra.add(key + " " + metrics.optString(key));
                    }
                }
            }
            List<String> parts = new ArrayList<>();
            if (!life.isEmpty()) parts.add(life);
            if (!cpu.isEmpty()) parts.add(cpu);
            if (!memory.isEmpty()) parts.add(memory);
            if (!download.isEmpty()) parts.add(download);
            if (!upload.isEmpty()) parts.add(upload);
            if (!active.isEmpty()) parts.add(active);
            if (!waiting.isEmpty()) parts.add(waiting);
            parts.addAll(extra);
            detail = parts.isEmpty() ? id : android.text.TextUtils.join("  ·  ", parts);
            // The wide, dedicated page trims the same reading order into at most
            // three short lines: resources, network, then uptime / task counts.
            List<String> lines = new ArrayList<>();
            String resources = join(cpu, memory);
            String network = join(download, upload);
            String footer = join(life, active, waiting);
            if (!extra.isEmpty()) footer = join(footer, android.text.TextUtils.join(" · ", extra));
            if (!resources.isEmpty()) lines.add(resources);
            if (!network.isEmpty()) lines.add(network);
            if (!footer.isEmpty()) lines.add(footer);
            compact = lines.isEmpty() ? id : android.text.TextUtils.join("\n", lines);
        }
        private static String join(String... values) {
            StringBuilder out = new StringBuilder();
            for (String value : values) {
                if (value == null || value.isEmpty()) continue;
                if (out.length() > 0) out.append(" · ");
                out.append(value);
            }
            return out.toString();
        }
        String state(long now, boolean expired) {
            if (expired || now-updated > 60 || updated > now + 30) return "stale";
            return status;
        }
    }
    private static String speed(double bytes) {
        if (bytes < 0) return "—";
        if (bytes < 1024) return Math.round(bytes) + " B/s";
        if (bytes < 1048576) return String.format(Locale.US,"%.1f KiB/s",bytes/1024);
        return String.format(Locale.US,"%.1f MiB/s",bytes/1048576);
    }
    static String duration(long seconds) {
        if (seconds < 60) return Math.max(0,seconds)+" 秒";
        if (seconds < 3600) return seconds/60+" 分";
        if (seconds < 86400) return seconds/3600+" 时 "+seconds/60%60+" 分";
        return seconds/86400+" 天 "+seconds/3600%24+" 时";
    }
}
