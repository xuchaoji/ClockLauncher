package com.example.clocklauncher;

import android.app.ActivityManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** 仅供 CpuMonitorView 的单线程执行器调用。所有差分基线和 I/O 都留在此线程。 */
final class CpuSampler {
    private static final String TAG = "FloatingClockCpu";

    private static final int SOURCE_UNKNOWN = -1;
    private static final int SOURCE_STAT = 0;
    private static final int SOURCE_TIME_IN_STATE = 1;
    private static final int SOURCE_CUR_FREQ = 2;

    private int dataSource = SOURCE_UNKNOWN;
    private long lastSample;
    private long nextTemperature;
    private Frame lastFrame;

    /** /proc/stat 上一次的 {total, idle} 累计值 */
    private long[][] lastStats;

    /** time_in_state 上一次快照 */
    private List<long[]> tisTimes;

    /** 频率模式下每核心当前频率（kHz），用于文字显示 */
    private double[] curFreqKhz;

    private int coreCount;
    private float cpuTemperatureC = Float.NaN;
    private String cpuTemperatureSource;
    private int[] coreOrder;
    private long[] coreMaxFreqs;
    private boolean[] coreIsBig;
    private boolean topologyLogged;

    /**
     * 物理核心的 CPU id 列表（如 8 核就是 0..7）。
     * 注意：不能用 {@code Runtime.availableProcessors()} 当核心总数——
     * 它返回的是「本进程当前可用的核」，会被 ROM 的 cpuset/cgroup 限制
     * 以及内核热插拔（部分核心 offline）影响，常见表现就是 8 核机器只显示 4 个核。
     */
    private int[] cpuIds;
    /** 与 {@link #cpuIds} 一一对应的在线状态；离线核心无频率可读，仅灰显占位。 */
    private boolean[] cpuOnline;

    private final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    private long nextMemorySample;
    private String ramLabel;
    private float ramFraction;

    // 每次采样重新分配动态数组。拓扑数组初始化后不再写，帧可安全分享给多个面板。
    static final class Frame {
        final int[] order;
        final boolean[] big, online;
        final String[] names, values, compactValues;
        final float[] points;
        final boolean frequency, lowMemory;
        final float temperature, ramFraction;
        final String status, ramLabel, summary;

        Frame(CpuSampler s, float[] samples) {
            order = s.coreOrder;
            big = s.coreIsBig;
            online = s.cpuOnline;
            points = samples;
            frequency = s.isFreqMode();
            lowMemory = s.memory.lowMemory;
            temperature = s.cpuTemperatureC;
            ramLabel = s.ramLabel;
            ramFraction = s.ramFraction;
            status = Float.isNaN(temperature) ? s.onlineCount() + " 核在线"
                    : String.format(Locale.US, "%.1f°C", temperature);
            summary = samples == null ? "CPU监控：等待采样" : s.buildSummary(samples);
            int n = samples == null ? 0 : samples.length;
            names = new String[n];
            values = new String[n];
            compactValues = new String[n];
            for (int i = 0; i < n; i++) {
                names[i] = "C" + s.cpuIds[i];
                long max = s.coreMaxFreqs[i];
                if (!online[i]) {
                    values[i] = "离线";
                } else if (frequency) {
                    double cur = s.curFreqKhz[i];
                    values[i] = (cur > 0 ? s.ghz(cur) : "—") + (max > 0 ? " / " + s.ghz(max) : "");
                } else {
                    values[i] = Math.round(samples[i] * 100) + "%";
                }
                compactValues[i] = values[i];
                if (online[i] && !frequency && max > 0) values[i] = s.freqText(i) + "   " + values[i];
            }
        }
    }

    Frame sample(ActivityManager manager) {
        long now = SystemClock.elapsedRealtime();
        // 同一秒内两个页面请求同一批数据，避免重复读文件和极短窗口差分。
        if (lastFrame != null && now - lastSample < 500) return lastFrame;
        if (manager != null && now >= nextMemorySample) {
            nextMemorySample = now + 5000;
            manager.getMemoryInfo(memory);
            if (memory.totalMem > 0) {
                long used = Math.max(0L, memory.totalMem - memory.availMem);
                ramFraction = used / (float) memory.totalMem;
                ramLabel = String.format(Locale.US, "%.1f / %.1f GiB   %d%%",
                        used / 1073741824d, memory.totalMem / 1073741824d, Math.round(ramFraction * 100));
            }
        }
        ensureTopology();
        if (dataSource == SOURCE_UNKNOWN) detectDataSource();
        if (now >= nextTemperature) {
            sampleCpuTemperature();
            nextTemperature = now + 5000;
        }

        float[] values;
        switch (dataSource) {
            case SOURCE_STAT:
                values = sampleFromStat();
                break;
            case SOURCE_TIME_IN_STATE:
                values = sampleFromTimeInState();
                break;
            default:
                values = sampleFromCurFreq();
                break;
        }
        if (values != null && values.length > 0) ensureCoreInfo();
        else values = null;
        lastFrame = new Frame(this, values);
        lastSample = now;
        return lastFrame;
    }

    // ---------------------------------------------------------------- 核心拓扑

    /**
     * 解析物理核心列表。优先级：
     * 1) /sys/devices/system/cpu/possible —— 内核声明的全部 CPU（最权威，含当前离线核）
     * 2) /sys/devices/system/cpu/present
     * 3) 扫描 /sys/devices/system/cpu/cpuN 目录
     * 4) Runtime.availableProcessors() 兜底（会被 cpuset 限制，仅作最后手段）
     */
    private void ensureTopology() {
        if (cpuIds != null && cpuIds.length > 0) {
            refreshOnlineFlags();
            return;
        }
        int[] ids = parseCpuList(readTextFile("/sys/devices/system/cpu/possible"));
        String source = "possible";
        if (ids.length == 0) {
            ids = parseCpuList(readTextFile("/sys/devices/system/cpu/present"));
            source = "present";
        }
        if (ids.length == 0) {
            ids = scanCpuDirs();
            source = "目录扫描";
        }
        if (ids.length == 0) {
            int n = Math.max(1, Runtime.getRuntime().availableProcessors());
            ids = new int[n];
            for (int i = 0; i < n; i++) ids[i] = i;
            source = "availableProcessors(降级)";
        }
        cpuIds = ids;
        coreCount = ids.length;
        refreshOnlineFlags();

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('C').append(ids[i]);
        }
        Log.i(TAG, "CPU核心拓扑：共 " + ids.length + " 核 [" + sb + "] 来源=" + source
                + " 在线=" + onlineCount() + " 进程可见=" + Runtime.getRuntime().availableProcessors());
    }

    /** 解析内核 cpu 列表格式，如 "0-7" 或 "0-3,4-7"，返回展开后的 id 数组。 */
    private int[] parseCpuList(String content) {
        if (content == null || content.trim().isEmpty()) return new int[0];
        List<Integer> ids = new ArrayList<>();
        for (String part : content.trim().split(",")) {
            String token = part.trim();
            if (token.isEmpty()) continue;
            int dash = token.indexOf('-');
            try {
                if (dash > 0) {
                    int from = Integer.parseInt(token.substring(0, dash).trim());
                    int to = Integer.parseInt(token.substring(dash + 1).trim());
                    if (from < 0 || to < from || to > 1024) continue;
                    for (int i = from; i <= to; i++) ids.add(i);
                } else {
                    ids.add(Integer.parseInt(token));
                }
            } catch (NumberFormatException ignored) {
                // 忽略异常 token
            }
        }
        if (ids.isEmpty()) return new int[0];
        int[] result = new int[ids.size()];
        for (int i = 0; i < result.length; i++) result[i] = ids.get(i);
        return result;
    }

    /** 兜底：直接扫描 /sys/devices/system/cpu/cpuN 目录。 */
    private int[] scanCpuDirs() {
        File root = new File("/sys/devices/system/cpu");
        File[] children = root.listFiles();
        if (children == null) return new int[0];
        List<Integer> ids = new ArrayList<>();
        for (File child : children) {
            if (child == null) continue;
            String name = child.getName();
            if (!name.startsWith("cpu")) continue;
            try {
                ids.add(Integer.parseInt(name.substring(3)));
            } catch (NumberFormatException ignored) {
                // cpufreq / cpuidle 等非核心目录
            }
        }
        if (ids.isEmpty()) return new int[0];
        Collections.sort(ids);
        int[] result = new int[ids.size()];
        for (int i = 0; i < result.length; i++) result[i] = ids.get(i);
        return result;
    }

    /** 读取每个核心的 online 状态；cpu0 通常没有 online 节点，视为常在线。 */
    private void refreshOnlineFlags() {
        if (cpuIds == null) return;
        cpuOnline = new boolean[cpuIds.length];
        for (int i = 0; i < cpuIds.length; i++) {
            cpuOnline[i] = isCoreOnline(cpuIds[i]);
        }
    }

    private boolean isCoreOnline(int cpuId) {
        String content = readTextFile("/sys/devices/system/cpu/cpu" + cpuId + "/online");
        if (content == null) return true; // 无该节点 => 不可热插拔 => 常在线
        try {
            return Long.parseLong(content.trim()) != 0L;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private int onlineCount() {
        if (cpuOnline == null) return 0;
        int n = 0;
        for (boolean online : cpuOnline) if (online) n++;
        return n;
    }

    private boolean isOnlineAt(int index) {
        return cpuOnline == null || index < 0 || index >= cpuOnline.length || cpuOnline[index];
    }

    // ---------------------------------------------------------------- 数据源探测

    private void detectDataSource() {
        if (readTextFile("/proc/stat") != null) {
            dataSource = SOURCE_STAT;
        } else if (readTextFile("/sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state") != null) {
            dataSource = SOURCE_TIME_IN_STATE;
        } else {
            dataSource = SOURCE_CUR_FREQ;
        }
        Log.i(TAG, "CPU 数据源：" + sourceLabel()
                + "（/proc/stat " + (dataSource == SOURCE_STAT ? "可读" : "不可读") + "）");
    }

    private String sourceLabel() {
        switch (dataSource) {
            case SOURCE_STAT: return "/proc/stat 真实占用率";
            case SOURCE_TIME_IN_STATE: return "频率监控（time_in_state 窗口平均）";
            default: return "频率监控（瞬时频率）";
        }
    }

    private boolean isFreqMode() {
        return dataSource != SOURCE_STAT;
    }

    // ---------------------------------------------------------------- 三级采样

    /** 1) /proc/stat 累计计数差分 = 真实占用率。按 CPU id 对齐物理核心。 */
    private float[] sampleFromStat() {
        long[][] stats = readProcStat();
        if (stats == null || stats.length == 0) return null;
        if (lastStats == null || lastStats.length != stats.length) {
            lastStats = stats;
            return null;
        }
        float[] values = new float[coreCount];
        for (int i = 0; i < coreCount; i++) {
            long[] now = statRow(stats, i);
            long[] prev = statRow(lastStats, i);
            if (now == null || prev == null) {
                values[i] = 0f; // 离线核心：无 /proc/stat 行
                continue;
            }
            long totalDelta = Math.max(1, now[0] - prev[0]);
            long idleDelta = Math.max(0, now[1] - prev[1]);
            values[i] = clamp01(1f - idleDelta / (float) totalDelta);
        }
        lastStats = stats;
        return values;
    }

    /** 按核心序号取出该 CPU 的 stat 行；索引越界或该核离线时返回 null。 */
    private long[] statRow(long[][] stats, int coreIndex) {
        if (stats == null || coreIndex < 0 || coreIndex >= stats.length) return null;
        return stats[coreIndex];
    }

    /**
     * 2) time_in_state 差分求窗口平均频率，再归一化到 0..1 作为曲线高度。
     * 注意：这是**频率**，不是占用率。
     * 单核读取失败（离线或该核没有 time_in_state 节点）只跳过该核，不再让整块面板变空。
     */
    private float[] sampleFromTimeInState() {
        if (coreCount <= 0) return null;
        List<long[]> freqs = new ArrayList<>();
        List<long[]> times = new ArrayList<>();
        int readable = 0;
        for (int i = 0; i < coreCount; i++) {
            long[][] table = isOnlineAt(i) ? readTimeInState(cpuIds[i]) : null;
            if (table == null) {
                freqs.add(null);
                times.add(null);
                continue;
            }
            freqs.add(table[0]);
            times.add(table[1]);
            readable++;
        }
        if (readable == 0) return null;

        boolean seeded = tisTimes != null && tisTimes.size() == times.size();
        float[] values = new float[coreCount];
        double[] khz = new double[coreCount];
        for (int i = 0; i < coreCount; i++) {
            long[] f = freqs.get(i);
            long[] prev = seeded ? tisTimes.get(i) : null;
            long[] now = times.get(i);
            if (f == null || now == null) {
                values[i] = 0f;
                continue;
            }
            long min = Long.MAX_VALUE;
            long max = 0L;
            for (long v : f) {
                if (v > 0) {
                    min = Math.min(min, v);
                    max = Math.max(max, v);
                }
            }
            double avg = (prev == null) ? 0d : averageFreq(f, prev, now);
            khz[i] = avg;
            values[i] = (min == Long.MAX_VALUE || max <= min || avg <= 0)
                    ? 0f : clamp01((float) ((avg - min) / (double) (max - min)));
        }
        tisTimes = times;
        curFreqKhz = khz;
        if (!seeded) return null; // 首帧只建立基线
        return values;
    }

    /** 3) 兜底：直接用 scaling_cur_freq 的瞬时频率。 */
    private float[] sampleFromCurFreq() {
        if (coreCount <= 0) return null;
        float[] values = new float[coreCount];
        double[] khz = new double[coreCount];
        boolean any = false;
        for (int i = 0; i < coreCount; i++) {
            if (!isOnlineAt(i)) continue;
            long cur = readLongFile(freqPath(cpuIds[i], "scaling_cur_freq"));
            long max = readLongFile(freqPath(cpuIds[i], "cpuinfo_max_freq"));
            long min = readLongFile(freqPath(cpuIds[i], "cpuinfo_min_freq"));
            if (cur > 0 && max > 0) {
                if (min <= 0 || min >= max) min = 0;
                khz[i] = cur;
                values[i] = clamp01((cur - min) / (float) (max - min));
                any = true;
            }
        }
        curFreqKhz = khz;
        return any ? values : null;
    }

    /** 按各频率档位驻留时间加权，得到窗口内的平均频率（kHz）。 */
    private double averageFreq(long[] freqs, long[] prev, long[] now) {
        double weighted = 0d;
        double total = 0d;
        int n = Math.min(freqs.length, Math.min(prev.length, now.length));
        for (int i = 0; i < n; i++) {
            long delta = now[i] - prev[i];
            if (delta < 0) delta = 0; // 计数器被重置
            weighted += delta * (double) freqs[i];
            total += delta;
        }
        return total > 0d ? weighted / total : 0d;
    }

    // ---------------------------------------------------------------- 读取工具

    /**
     * 读取 /proc/stat 的每核累计计数。
     * 返回数组按「物理核心序号」对齐（下标 i 对应 cpuIds[i]），
     * 这样即使内核只暴露部分核心，也不会把 cpu4 的数据错位显示成 cpu0。
     */
    private long[][] readProcStat() {
        if (cpuIds == null || cpuIds.length == 0) return null;
        long[][] result = new long[cpuIds.length][];
        BufferedReader br = null;
        int found = 0;
        try {
            br = new BufferedReader(new FileReader("/proc/stat"));
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.startsWith("cpu")) continue;
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 5 || parts[0].length() <= 3) continue;
                if (!Character.isDigit(parts[0].charAt(3))) continue;
                int cpuId;
                try {
                    cpuId = Integer.parseInt(parts[0].substring(3));
                } catch (NumberFormatException e) {
                    continue;
                }
                int slot = indexOfCpu(cpuId);
                if (slot < 0) continue;
                long user = parse(parts, 1);
                long nice = parse(parts, 2);
                long system = parse(parts, 3);
                long idle = parse(parts, 4);
                long iowait = parse(parts, 5);
                long irq = parse(parts, 6);
                long softirq = parse(parts, 7);
                long steal = parse(parts, 8);
                long idleAll = idle + iowait;
                long total = user + nice + system + idle + iowait + irq + softirq + steal;
                result[slot] = new long[]{total, idleAll};
                found++;
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            close(br);
        }
        return found == 0 ? null : result;
    }

    private int indexOfCpu(int cpuId) {
        if (cpuIds == null) return -1;
        for (int i = 0; i < cpuIds.length; i++) {
            if (cpuIds[i] == cpuId) return i;
        }
        return -1;
    }

    /** 返回 {freqs, times}；读不到返回 null。 */
    private long[][] readTimeInState(int core) {
        String content = readTextFile("/sys/devices/system/cpu/cpu" + core + "/cpufreq/stats/time_in_state");
        if (content == null) return null;
        List<Long> freqs = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        for (String line : content.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\s+");
            if (parts.length < 2) continue;
            try {
                freqs.add(Long.parseLong(parts[0]));
                times.add(Long.parseLong(parts[1]));
            } catch (NumberFormatException ignored) {
                // 跳过表头等非数字行
            }
        }
        if (freqs.isEmpty()) return null;
        long[] freqArr = new long[freqs.size()];
        long[] timeArr = new long[times.size()];
        for (int i = 0; i < freqs.size(); i++) {
            freqArr[i] = freqs.get(i);
            timeArr[i] = times.get(i);
        }
        return new long[][]{freqArr, timeArr};
    }

    private String freqPath(int core, String name) {
        return "/sys/devices/system/cpu/cpu" + core + "/cpufreq/" + name;
    }

    // Only the serial sampler accesses this buffer. Avoid a reader + decoder per sysfs field.
    private final byte[] scratch = new byte[16384];
    private String readTextFile(String path) {
        try (java.io.FileInputStream input = new java.io.FileInputStream(path)) {
            int n = 0;
            while (n < scratch.length) {
                int count = input.read(scratch, n, scratch.length - n);
                if (count <= 0) break;
                n += count;
            }
            return n == 0 ? null : new String(scratch, 0, n, java.nio.charset.StandardCharsets.US_ASCII);
        } catch (java.io.IOException | SecurityException ignored) {
            return null;
        }
    }

    private long readLongFile(String path) {
        String content = readTextFile(path);
        if (content == null) return 0L;
        try {
            return Long.parseLong(content.trim());
        } catch (Exception ignored) {
            return 0L;
        }
    }

    /**
     * 从 thermal_zone 中挑选 CPU 相关传感器。部分设备提供多个核心/簇温度，
     * 这里显示其中最高值，便于及时反映最热核心；过滤明显异常的传感器数值。
     */
    private final java.util.Map<String, String> thermalPaths = new java.util.LinkedHashMap<>();
    private long nextDiscovery;

    private void discoverSensors() {
        thermalPaths.clear();
        File thermalRoot = new File("/sys/class/thermal");
        File[] zones = thermalRoot.listFiles();
        if (zones != null) {
            for (File zone : zones) {
                if (zone == null || !zone.getName().startsWith("thermal_zone")) continue;
                String typeContent = readTextFile(new File(zone, "type").getAbsolutePath());
                if (typeContent == null) continue;
                String type = typeContent.trim().toLowerCase(Locale.US);
                if (!isCpuThermalType(type)) continue;
                thermalPaths.put(new File(zone, "temp").getAbsolutePath(), typeContent.trim());
            }
        }
    }

    private void sampleCpuTemperature() {
        long now = SystemClock.elapsedRealtime();
        if (now >= nextDiscovery) {
            nextDiscovery = now + 300_000;
            discoverSensors();
        }
        float hottest = Float.NaN;
        String hottestType = null;
        for (java.util.Map.Entry<String, String> sensor : thermalPaths.entrySet()) {
            float value = normalizeTemperature(readLongFile(sensor.getKey()));
            if (!Float.isNaN(value) && (Float.isNaN(hottest) || value > hottest)) {
                hottest = value;
                hottestType = sensor.getValue();
            }
        }
        cpuTemperatureC = hottest;
        cpuTemperatureSource = hottestType;
    }

    private boolean isCpuThermalType(String type) {
        if (type == null || type.isEmpty()) return false;
        if (type.contains("cpu") || type.contains("cpuss") || type.contains("soc")) return true;
        return type.contains("ap") && (type.contains("therm") || type.contains("temp"));
    }

    private float normalizeTemperature(long raw) {
        if (raw <= 0L) return Float.NaN;
        double value = raw;
        while (value > 200d) value /= 1000d;
        if (value < -20d || value > 150d) return Float.NaN;
        return (float) value;
    }

    private String temperatureText() {
        if (Float.isNaN(cpuTemperatureC)) return "温度 --";
        return String.format(Locale.getDefault(), "温度 %.1f℃", cpuTemperatureC);
    }

    private void close(BufferedReader br) {
        try { if (br != null) br.close(); } catch (Exception ignored) { }
    }

    private long parse(String[] parts, int index) {
        if (index >= parts.length) return 0L;
        try { return Long.parseLong(parts[index]); } catch (Exception e) { return 0L; }
    }

    private float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    // ---------------------------------------------------------------- 大小核识别

    private void ensureCoreInfo() {
        if (coreCount <= 0 || cpuIds == null) return;
        if (coreOrder != null && coreOrder.length == coreCount
                && coreMaxFreqs != null && coreMaxFreqs.length == coreCount) {
            return;
        }
        coreMaxFreqs = new long[coreCount];
        for (int i = 0; i < coreCount; i++) {
            int cpuId = cpuIds[i];
            long max = readLongFile(freqPath(cpuId, "cpuinfo_max_freq"));
            if (max <= 0) max = readLongFile(freqPath(cpuId, "scaling_max_freq"));
            coreMaxFreqs[i] = max;
        }
        classifyBigLittle();
        coreOrder = new int[coreCount];
        for (int i = 0; i < coreCount; i++) coreOrder[i] = i;
        for (int i = 0; i < coreCount - 1; i++) {
            for (int j = i + 1; j < coreCount; j++) {
                if (coreMaxFreqs[coreOrder[j]] > coreMaxFreqs[coreOrder[i]]) {
                    int t = coreOrder[i];
                    coreOrder[i] = coreOrder[j];
                    coreOrder[j] = t;
                }
            }
        }
        logTopology();
    }

    /** 按最大频率把核心分成大核 / 小核两组，取相邻频率档位之间相对落差最大的位置作为分界。 */
    private void classifyBigLittle() {
        coreIsBig = new boolean[coreCount];
        long maxFreq = 0;
        for (long f : coreMaxFreqs) maxFreq = Math.max(maxFreq, f);
        if (maxFreq <= 0) {
            for (int i = 0; i < coreCount; i++) coreIsBig[i] = true;
            return;
        }
        List<Long> levels = new ArrayList<>();
        for (long f : coreMaxFreqs) {
            if (f <= 0 || levels.contains(f)) continue;
            levels.add(f);
        }
        for (int i = 0; i < levels.size() - 1; i++) {
            for (int j = i + 1; j < levels.size(); j++) {
                if (levels.get(j) > levels.get(i)) {
                    long t = levels.get(i);
                    levels.set(i, levels.get(j));
                    levels.set(j, t);
                }
            }
        }
        long bigThreshold = maxFreq;
        if (levels.size() >= 2) {
            double bestGap = -1d;
            int split = 0;
            for (int i = 0; i < levels.size() - 1; i++) {
                double gap = (levels.get(i) - levels.get(i + 1)) / (double) levels.get(i);
                if (gap > bestGap) {
                    bestGap = gap;
                    split = i;
                }
            }
            bigThreshold = levels.get(split);
        }
        for (int i = 0; i < coreCount; i++) {
            coreIsBig[i] = coreMaxFreqs[i] <= 0 || coreMaxFreqs[i] >= bigThreshold;
        }
    }

    private void logTopology() {
        if (topologyLogged) return;
        topologyLogged = true;
        StringBuilder big = new StringBuilder();
        StringBuilder small = new StringBuilder();
        for (int i = 0; i < coreCount; i++) {
            StringBuilder target = coreIsBig[i] ? big : small;
            if (target.length() > 0) target.append(',');
            target.append('C').append(i);
        }
        Log.i(TAG, "CPU拓扑：大核[" + big + "] 小核[" + small + "] 频率档位=" + levelsSummary());
    }

    private String levelsSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < coreCount; i++) {
            if (i > 0) sb.append(' ');
            sb.append('C').append(i).append('=').append(freqText(i));
        }
        return sb.toString();
    }

    private String freqText(int core) {
        if (coreMaxFreqs == null || core < 0 || core >= coreMaxFreqs.length) return "?";
        long freq = coreMaxFreqs[core];
        if (freq <= 0) return "?";
        return ghz(freq) + "G";
    }

    private String ghz(double khz) {
        return String.format(Locale.US, "%.1f", khz / 1_000_000d);
    }

    private String buildSummary(float[] values) {
        StringBuilder sb = new StringBuilder("CPU监控[")
                .append(dataSource == SOURCE_STAT ? "占用率"
                        : dataSource == SOURCE_TIME_IN_STATE ? "频率/窗口平均" : "频率/瞬时")
                .append("](").append(onlineCount()).append('/').append(coreCount).append("核在线)：");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(' ');
            String coreName = "C" + (cpuIds != null && i < cpuIds.length ? cpuIds[i] : i);
            sb.append(coreName).append('=');
            if (!isOnlineAt(i)) {
                sb.append("离线");
            } else if (isFreqMode() && curFreqKhz != null && i < curFreqKhz.length && curFreqKhz[i] > 0) {
                sb.append(String.format(Locale.US, "%.2fG", curFreqKhz[i] / 1_000_000d));
            } else {
                if (isFreqMode()) sb.append("暂无数据");
                else sb.append(Math.round(values[i] * 100)).append('%');
            }
        }
        sb.append(' ').append(temperatureText());
        if (cpuTemperatureSource != null) sb.append('(').append(cpuTemperatureSource).append(')');
        return sb.toString();
    }

}
