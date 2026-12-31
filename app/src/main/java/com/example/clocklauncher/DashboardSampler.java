package com.example.clocklauncher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;

/** One instance per visible session. Accessed exclusively by the dashboard worker. */
final class DashboardSampler {
    static final class Sample {
        long timestamp;
        long totalRam, usedRam, totalSpace, freeSpace;
        float received = Float.NaN, sent = Float.NaN;
        int charge = -1;
        String batteryState = "";
        float temperature = Float.NaN, watts = Float.NaN, volts = Float.NaN;
        boolean lowMemory;
    }

    private final Context context;
    private final ActivityManager activity;
    private final BatteryManager battery;
    private final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    private final IntentFilter batteryFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
    private long lastRx = -1, lastTx = -1, lastTick, batteryDue, storageDue;
    private Sample previous;

    DashboardSampler(Context context) {
        this.context = context.getApplicationContext();
        activity = this.context.getSystemService(ActivityManager.class);
        battery = this.context.getSystemService(BatteryManager.class);
    }

    Sample read() {
        Sample s = new Sample();
        s.timestamp = SystemClock.elapsedRealtime();
        try {
            if (activity != null) {
                activity.getMemoryInfo(memory);
                if (memory.totalMem > 0 && memory.availMem >= 0 && memory.availMem <= memory.totalMem) {
                    s.totalRam = memory.totalMem;
                    s.usedRam = memory.totalMem - memory.availMem;
                    s.lowMemory = memory.lowMemory;
                }
            }
        } catch (RuntimeException ignored) { /* ROM restricts this metric. */ }

        try {
            long rx = TrafficStats.getTotalRxBytes(), tx = TrafficStats.getTotalTxBytes();
            long delta = s.timestamp - lastTick;
            if (delta > 0 && delta < 3000) {
                if (lastRx >= 0 && rx >= lastRx) s.received = (rx - lastRx) * 1000f / delta;
                if (lastTx >= 0 && tx >= lastTx) s.sent = (tx - lastTx) * 1000f / delta;
            }
            lastRx = rx;
            lastTx = tx;
            lastTick = s.timestamp;
        } catch (RuntimeException ignored) {
            lastRx = lastTx = -1;
        }

        if (previous == null || s.timestamp >= storageDue) {
            storageDue = s.timestamp + 30000;
            try {
                StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
                long total = fs.getTotalBytes(), free = fs.getAvailableBytes();
                if (total > 0 && free >= 0 && free <= total) {
                    s.totalSpace = total;
                    s.freeSpace = free;
                }
            } catch (RuntimeException ignored) { /* Show unavailable instead of zero bytes. */ }
        } else {
            s.totalSpace = previous.totalSpace;
            s.freeSpace = previous.freeSpace;
        }
        if (previous == null || s.timestamp >= batteryDue) {
            batteryDue = s.timestamp + 5000;
            readBattery(s);
        } else {
            s.batteryState = previous.batteryState;
            s.charge = previous.charge;
            s.temperature = previous.temperature;
            s.watts = previous.watts;
            s.volts = previous.volts;
        }
        previous = s;
        return s;
    }

    private void readBattery(Sample s) {
        try {
            Intent state = context.registerReceiver(null, batteryFilter);
            if (state == null) return;
            int level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
            if (scale > 0 && level >= 0 && level <= scale) s.charge = Math.round(level * 100f / scale);
            switch (state.getIntExtra(BatteryManager.EXTRA_STATUS, 0)) {
                case BatteryManager.BATTERY_STATUS_CHARGING: s.batteryState = "充电中"; break;
                case BatteryManager.BATTERY_STATUS_DISCHARGING: s.batteryState = "放电中"; break;
                case BatteryManager.BATTERY_STATUS_NOT_CHARGING: s.batteryState = "未充电"; break;
                case BatteryManager.BATTERY_STATUS_FULL: s.batteryState = "已充满"; break;
            }
            int temp = state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (temp >= -500 && temp <= 1200) s.temperature = temp / 10f;
            int mv = state.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
            if (mv <= 0) return;
            s.volts = mv / 1000f;
            if (battery == null) return;
            int microamps = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            // Android specifies µA and mV. This is net battery power, not charger input.
            if (microamps != Integer.MIN_VALUE && microamps != Integer.MAX_VALUE) {
                double watts = Math.abs((double) microamps * mv) / 1_000_000_000d;
                // Reject near-zero readings: some ROMs expose mA instead of µA.
                if (watts >= .01 && watts <= 300) s.watts = (float) watts;
            }
        } catch (RuntimeException ignored) { /* Preserve level/temperature when only current fails. */ }
    }
}
