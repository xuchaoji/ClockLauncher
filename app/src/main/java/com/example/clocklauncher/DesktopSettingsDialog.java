package com.example.clocklauncher;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import com.example.clocklauncher.DrawerUi.Icon;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;

import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Switch;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** 待机桌面设置。 */
public final class DesktopSettingsDialog {

    /** 设置中心与宿主 Activity 的交互回调。 */
    public interface Host {
        /** 任意设置项变更后调用，用于实时刷新桌面组件。 */
        void onSettingsChanged();

        boolean isDefaultLauncher();

        void requestSetDefaultLauncher();

        void openLayoutEditor();

        /** 读取当前屏幕亮度百分比（1~100）。 */
        int getBrightnessPercent();

        /** 直接设定屏幕亮度百分比（1~100），会切回手动模式。 */
        void setBrightnessPercent(int percent);

        /** 让桌面重新按当前亮度模式接管亮度（注册/注销环境光监听）。 */
        void refreshBrightnessStatus();

        /** 亮度模式与当前环境光的文字摘要。 */
        String getBrightnessStatusText();

        /** 本机是否有环境光传感器。 */
        boolean hasLightSensor();

        /** 立即刷新并应用当前屏幕方向配置。 */
        void applyScreenOrientation();
    }

    // ===== 配色 =====
    private static final int COLOR_DIALOG_BG = DrawerUi.BG;
    private static final int COLOR_CARD_BG = DrawerUi.PANEL;
    private static final int COLOR_CARD_STROKE = 0x18FFFFFF;
    private static final int COLOR_ACCENT = DrawerUi.MINT;
    private static final int COLOR_TEXT = DrawerUi.TEXT;
    private static final int COLOR_TEXT_DIM = DrawerUi.DIM;
    private static final int COLOR_WARN = 0xFFFFC857;

    // ===== 时间格式预设 =====
    private static final String[] TIME_FORMAT_PRESETS = new String[]{
            "HH:mm:ss", "HH:mm", "hh:mm:ss", "hh:mm",
            "HH:mm:ss EEE", "MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss"
    };
    private static final String[] TIME_FORMAT_LABELS = new String[]{
            "24小时 时:分:秒", "24小时 时:分", "12小时 时:分:秒", "12小时 时:分",
            "时:分:秒 + 星期", "月-日 时:分", "年-月-日 时:分:秒"
    };

    private final Context context;
    private final SharedPreferences prefs;
    private final Host host;

    private DesktopSettingsDialog(Context context, SharedPreferences prefs, Host host) {
        this.context = context;
        this.prefs = prefs;
        this.host = host;
    }

    public static void show(Context context, SharedPreferences prefs, Host host) {
        ClockPrefs.ensureDefaults(prefs);
        new DesktopSettingsDialog(context, prefs, host).showCategoryMenu();
    }

    // ==================================================================
    //  主界面：分类入口
    // ==================================================================
    private void showCategoryMenu() {
        LinearLayout column = column();

        column.addView(titleView("桌面设置"));
        column.addView(sectionView("外观与组件"));
        addEntry(column, Icon.LAYOUT, "看板中心", "模板、编辑与同步", () -> {
            categoryDialog.dismiss();
            context.startActivity(new android.content.Intent(context, BoardActivity.class));
        });
        addEntry(column, Icon.STATUS, "服务监控", ServiceHub.pageEnabled(context)
                ? (ServiceBinding.exists(context) ? "已开启 · " + ServiceHub.interval(context) + " 秒" : "待绑定") : "独立页未开启", () -> {
            categoryDialog.dismiss();
            BoardActivity.openServices(context);
        });
        addEntry(column, Icon.STATUS, "待机与分页", "左滑查看仪表盘", this::showStandbyOptions);
        addEntry(column, Icon.LAYOUT, "薄荷夜色", "推荐风格", this::confirmMintStyle);
        addEntry(column, Icon.CLOCK, "时钟样式", ClockPrefs.getDesktopFormat(prefs) + " · "
                + ClockPrefs.getDesktopTextSize(prefs) + " sp", this::showClockStyleDialog);
        addEntry(column, Icon.STATUS, "状态组件", "日期、电量、网速", this::showStatusComponentsDialog);
        addEntry(column, Icon.CPU, "CPU 与内存", ClockPrefs.showDesktopCpu(prefs)
                ? prefs.getInt(DesktopConfig.KEY_CPU_WIDTH, 300) + " × "
                + prefs.getInt(DesktopConfig.KEY_CPU_HEIGHT, 180) + " dp" : "已关闭", this::showCpuDialog);
        addEntry(column, Icon.CLOUD, "天气", prefs.getBoolean(DesktopConfig.KEY_SHOW_WEATHER, true)
                ? prefs.getString(DesktopConfig.KEY_WEATHER_CITY, "北京") + " · "
                + weatherModeLabel(prefs.getInt(DesktopConfig.KEY_WEATHER_MODE, 0)) : "已关闭", this::showWeatherDialog);
        addEntry(column, Icon.LAYOUT, "布局与预设", DesktopConfig.hasPosition(prefs, DesktopConfig.COMPONENT_CLOCK)
                ? "自定义" : "自适应", this::showLayoutDialog);
        column.addView(sectionView("显示与系统"));
        addEntry(column, Icon.NIGHT, "夜间模式", nightModeSummary(), this::showNightModeDialog);
        addEntry(column, Icon.SUN, "手势与亮度", host.getBrightnessPercent() + "%", this::showGestureDialog);
        addEntry(column, Icon.ROTATE, "屏幕方向", DesktopConfig.getOrientationLabel(
                DesktopConfig.getScreenOrientation(prefs)), this::showOrientationDialog);
        addEntry(column, Icon.HOME, "默认桌面", host.isDefaultLauncher() ? "已设置" : "未设置",
                host::requestSetDefaultLauncher);
        column.addView(space(8));
        column.addView(button("恢复默认设置", false, v -> confirmRestoreDefaults()));

        categoryDialog = showDarkDialog("待机桌面设置", column, null, null);
    }
    private AlertDialog categoryDialog;

    // ==================================================================
    //  1. 时钟样式
    // ==================================================================
    private void showClockStyleDialog() {
        LinearLayout column = column();
        column.addView(titleView("时钟样式"));

        column.addView(sectionView("文字颜色与阴影"));
        column.addView(colorRow(
                "文字颜色", ClockPrefs.getDesktopTextColor(prefs), false,
                hex -> {
                    prefs.edit().putString(ClockPrefs.KEY_DESKTOP_TEXT_COLOR, hex).apply();
                    refresh();
                }));
        column.addView(colorRow(
                "阴影颜色", ClockPrefs.getDesktopShadowColor(prefs), true,
                hex -> {
                    prefs.edit().putString(ClockPrefs.KEY_DESKTOP_SHADOW_COLOR, hex).apply();
                    refresh();
                }));

        column.addView(sectionView("字号与字重"));
        column.addView(seekRow("时钟字号", 36, 180,
                ClockPrefs.getDesktopTextSize(prefs), "sp", value -> {
                    prefs.edit().putInt(ClockPrefs.KEY_DESKTOP_TEXT_SIZE, value).apply();
                    refresh();
                }));
        column.addView(checkRow("粗体", ClockPrefs.isDesktopBold(prefs), checked -> {
            prefs.edit().putBoolean(ClockPrefs.KEY_DESKTOP_BOLD, checked).apply();
            refresh();
        }));

        column.addView(sectionView("时间格式"));

        // 当前生效格式（毫秒已被剔除，保证和实际值一致）
        final String initialFormat = ClockPrefs.getDesktopFormat(prefs);
        final int customIndex = TIME_FORMAT_LABELS.length;

        // 先创建输入框：下拉框的回调需要回填它
        final EditText formatEdit = editRow("自定义格式（如 HH:mm:ss）", InputType.TYPE_CLASS_TEXT, initialFormat);

        final String[] formatLabels = new String[TIME_FORMAT_LABELS.length + 1];
        System.arraycopy(TIME_FORMAT_LABELS, 0, formatLabels, 0, TIME_FORMAT_LABELS.length);
        formatLabels[customIndex] = "自定义";

        final Spinner spinner = spinnerView();
        spinner.setAdapter(new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_dropdown_item, formatLabels));

        final boolean[] syncing = new boolean[]{false};

        // 关键：先把选中项定好，再挂监听。
        // 否则当前是自定义格式时 indexOfFormat 返回 -1，Spinner 会默认选中第 0 项并触发回调，
        // 光打开这个面板就会把自定义格式悄悄改成 HH:mm:ss。
        int presetIndex = indexOfFormat(initialFormat);
        spinner.setSelection(presetIndex >= 0 ? presetIndex : customIndex);

        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (syncing[0]) return;
                if (position < 0 || position >= TIME_FORMAT_PRESETS.length) {
                    // 选中"自定义"：不改设置，提示用户去下面填写
                    return;
                }
                String pattern = TIME_FORMAT_PRESETS[position];
                prefs.edit().putString(ClockPrefs.KEY_DESKTOP_FORMAT, pattern).apply();
                // 关键修复：把预设回填到输入框。
                // 否则输入框停留在旧值，用户看到两边不一致，顺手点一下「应用」就把刚选的预设又改回去了。
                formatEdit.setText(pattern);
                formatEdit.setSelection(pattern.length());
                refresh();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        column.addView(spinner);
        column.addView(formatEdit);

        LinearLayout formatActions = row();
        addWeighted(formatActions, button("应用格式", true, v -> {
            String pattern = formatEdit.getText().toString().trim();
            if (pattern.isEmpty()) {
                toast("请先输入时间格式，例如 HH:mm:ss");
                return;
            }
            try {
                ClockPrefs.validateFormat(pattern);
                String normalized = ClockPrefs.stripMilliseconds(pattern);
                prefs.edit().putString(ClockPrefs.KEY_DESKTOP_FORMAT, normalized).apply();
                formatEdit.setText(normalized);
                formatEdit.setSelection(normalized.length());
                // 同步下拉框：命中预设就选中对应预设，否则落到"自定义"
                int match = indexOfFormat(normalized);
                syncing[0] = true;
                spinner.setSelection(match >= 0 ? match : customIndex);
                syncing[0] = false;
                refresh();
                toast("时间格式已应用：" + normalized);
            } catch (IllegalArgumentException e) {
                toast("时间格式非法，请检查（例如 HH:mm:ss）");
            }
        }));
        column.addView(formatActions);
        column.addView(tipView("格式中的毫秒（S）会自动移除。"));

        showDarkDialog("时钟样式", column, null, null);
    }

    // ==================================================================
    //  2. 状态组件（日期 / 电量 / 网速）
    // ==================================================================
    private void showStatusComponentsDialog() {
        LinearLayout column = column();
        column.addView(titleView("状态组件"));

        // ---- 日期 ----
        column.addView(sectionView("日期与星期"));
        column.addView(checkRow("显示日期组件", prefs.getBoolean(DesktopConfig.KEY_SHOW_DATE, true), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_SHOW_DATE, checked).apply();
            refresh();
        }));
        column.addView(colorRow("日期颜色", prefs.getString(DesktopConfig.KEY_DATE_COLOR, "#D2FFFFFF"), true,
                hex -> {
                    prefs.edit().putString(DesktopConfig.KEY_DATE_COLOR, hex).apply();
                    refresh();
                }));
        column.addView(seekRow("日期字号", 12, 48, prefs.getInt(DesktopConfig.KEY_DATE_SIZE, 17), "sp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_DATE_SIZE, value).apply();
                    refresh();
                }));
        column.addView(checkRow("日期粗体", prefs.getBoolean(DesktopConfig.KEY_DATE_BOLD, false), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_DATE_BOLD, checked).apply();
            refresh();
        }));

        // ---- 电量 ----
        column.addView(sectionView("电池电量"));
        column.addView(checkRow("显示电量组件", ClockPrefs.showDesktopBattery(prefs), checked -> {
            prefs.edit().putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_BATTERY, checked).apply();
            refresh();
        }));
        column.addView(colorRow("电量颜色", prefs.getString(DesktopConfig.KEY_BATTERY_COLOR, "#B9FFFFFF"), true,
                hex -> {
                    prefs.edit().putString(DesktopConfig.KEY_BATTERY_COLOR, hex).apply();
                    refresh();
                }));
        column.addView(seekRow("电量字号", 12, 48, prefs.getInt(DesktopConfig.KEY_BATTERY_SIZE, 15), "sp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_BATTERY_SIZE, value).apply();
                    refresh();
                }));
        column.addView(checkRow("电量粗体", prefs.getBoolean(DesktopConfig.KEY_BATTERY_BOLD, false), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_BATTERY_BOLD, checked).apply();
            refresh();
        }));

        // ---- 网速 ----
        column.addView(sectionView("实时上下行网速"));
        column.addView(checkRow("显示网速组件", ClockPrefs.showDesktopNetwork(prefs), checked -> {
            prefs.edit().putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_NETWORK, checked).apply();
            refresh();
        }));
        column.addView(colorRow("网速颜色", prefs.getString(DesktopConfig.KEY_NETWORK_COLOR, "#B9FFFFFF"), true,
                hex -> {
                    prefs.edit().putString(DesktopConfig.KEY_NETWORK_COLOR, hex).apply();
                    refresh();
                }));
        column.addView(seekRow("网速字号", 10, 40, prefs.getInt(DesktopConfig.KEY_NETWORK_SIZE, 13), "sp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_NETWORK_SIZE, value).apply();
                    refresh();
                }));
        column.addView(checkRow("网速粗体（等宽字体）", prefs.getBoolean(DesktopConfig.KEY_NETWORK_BOLD, false),
                checked -> {
                    prefs.edit().putBoolean(DesktopConfig.KEY_NETWORK_BOLD, checked).apply();
                    refresh();
                }));

        showDarkDialog("状态组件", column, null, null);
    }

    // ==================================================================
    //  3. CPU 监控面板
    // ==================================================================
    private void showCpuDialog() {
        LinearLayout column = column();
        column.addView(titleView("CPU 与内存"));

        column.addView(checkRow("显示 CPU 与整机内存", ClockPrefs.showDesktopCpu(prefs), checked -> {
            prefs.edit().putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_CPU, checked).apply();
            refresh();
        }));

        column.addView(sectionView("面板尺寸与外观"));
        column.addView(seekRow("面板宽度", 100, 400, prefs.getInt(DesktopConfig.KEY_CPU_WIDTH, 300), "dp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_CPU_WIDTH, value).apply();
                    refresh();
                }));
        column.addView(seekRow("面板高度", 120, 460, prefs.getInt(DesktopConfig.KEY_CPU_HEIGHT, 180), "dp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_CPU_HEIGHT, value).apply();
                    refresh();
                }));
        column.addView(seekRow("背景透明度", 10, 100, prefs.getInt(DesktopConfig.KEY_CPU_ALPHA, 100), "%",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_CPU_ALPHA, value).apply();
                    refresh();
                }));

        showDarkDialog("CPU 监控面板", column, null, null);
    }

    // ==================================================================
    //  4. 天气组件
    // ==================================================================
    private void showWeatherDialog() {
        LinearLayout column = column();
        column.addView(titleView("天气"));
        column.addView(tipView("Open-Meteo · 缓存 20 分钟"));

        column.addView(checkRow("显示天气卡片", prefs.getBoolean(DesktopConfig.KEY_SHOW_WEATHER, true), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_SHOW_WEATHER, checked).apply();
            refresh();
        }));

        column.addView(sectionView("城市与数据"));
        EditText cityEdit = editRow("城市名称", InputType.TYPE_CLASS_TEXT,
                prefs.getString(DesktopConfig.KEY_WEATHER_CITY, "北京"));
        column.addView(cityEdit);

        float lat = prefs.getFloat(DesktopConfig.KEY_WEATHER_LAT, 39.9042f);
        float lon = prefs.getFloat(DesktopConfig.KEY_WEATHER_LON, 116.4074f);
        TextView coordView = statusView(String.format(Locale.getDefault(),
                "坐标  %.4f, %.4f", lat, lon));
        column.addView(coordView);

        LinearLayout cityActions = row();
        addWeighted(cityActions, button("绑定城市", true, v -> {
            String city = cityEdit.getText().toString().trim();
            if (city.isEmpty()) {
                toast("请输入城市名称，例如：北京");
                return;
            }
            toast("正在查询 " + city + " 的经纬度...");
            WeatherManager.searchCity(city, new WeatherManager.CitySearchCallback() {
                @Override
                public void onSuccess(String cityName, float latitude, float longitude) {
                    prefs.edit()
                            .putString(DesktopConfig.KEY_WEATHER_CITY, cityName)
                            .putFloat(DesktopConfig.KEY_WEATHER_LAT, latitude)
                            .putFloat(DesktopConfig.KEY_WEATHER_LON, longitude)
                            .apply();
                    cityEdit.setText(cityName);
                    coordView.setText(String.format(Locale.getDefault(),
                            "坐标  %.4f, %.4f", latitude, longitude));
                    toast("已绑定 " + cityName);
                    refresh();
                    WeatherManager.fetchWeather(context, latitude, longitude, true,
                            new WeatherManager.WeatherCallback() {
                                @Override public void onSuccess(String json) { refresh(); }
                                @Override public void onError(String message) { }
                            });
                }

                @Override
                public void onError(String message) {
                    toast(message);
                }
            });
        }));
        addWeighted(cityActions, button("刷新天气", false, v -> {
            float curLat = prefs.getFloat(DesktopConfig.KEY_WEATHER_LAT, 39.9042f);
            float curLon = prefs.getFloat(DesktopConfig.KEY_WEATHER_LON, 116.4074f);
            toast("正在获取最新天气...");
            WeatherManager.fetchWeather(context, curLat, curLon, true, new WeatherManager.WeatherCallback() {
                @Override
                public void onSuccess(String json) {
                    refresh();
                    toast("天气已更新");
                }

                @Override
                public void onError(String message) {
                    toast("更新失败：" + message);
                }
            });
        }));
        column.addView(cityActions);

        column.addView(sectionView("默认卡片模式"));
        Spinner modeSpinner = spinnerView();
        String[] modes = new String[]{"三日对比", "逐小时"};
        modeSpinner.setAdapter(new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_dropdown_item, modes));
        modeSpinner.setSelection(Math.max(0, Math.min(1, prefs.getInt(DesktopConfig.KEY_WEATHER_MODE, 0))));
        modeSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putInt(DesktopConfig.KEY_WEATHER_MODE, position).apply();
                refresh();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        column.addView(modeSpinner);
        column.addView(tipView("轻点桌面天气卡片可临时切换。"));

        column.addView(sectionView("卡片外观"));
        column.addView(colorRow("卡片文字颜色", prefs.getString(DesktopConfig.KEY_WEATHER_COLOR, "#D2FFFFFF"), true,
                hex -> {
                    prefs.edit().putString(DesktopConfig.KEY_WEATHER_COLOR, hex).apply();
                    refresh();
                }));
        column.addView(checkRow("卡片文字粗体", prefs.getBoolean(DesktopConfig.KEY_WEATHER_BOLD, false), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_WEATHER_BOLD, checked).apply();
            refresh();
        }));
        column.addView(seekRow("卡片宽度", 180, 520, prefs.getInt(DesktopConfig.KEY_WEATHER_WIDTH, 300), "dp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_WEATHER_WIDTH, value).apply();
                    refresh();
                }));
        column.addView(seekRow("卡片高度", 72, 240, prefs.getInt(DesktopConfig.KEY_WEATHER_HEIGHT, 96), "dp",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_WEATHER_HEIGHT, value).apply();
                    refresh();
                }));
        column.addView(seekRow("卡片背景透明度", 10, 100, prefs.getInt(DesktopConfig.KEY_WEATHER_ALPHA, 100), "%",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_WEATHER_ALPHA, value).apply();
                    refresh();
                }));
        column.addView(seekRow("卡片内文字缩放", 70, 150, prefs.getInt(DesktopConfig.KEY_WEATHER_TEXT_SCALE, 100), "%",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_WEATHER_TEXT_SCALE, value).apply();
                    refresh();
                }));

        showDarkDialog("天气组件", column, null, null);
    }

    // ==================================================================
    //  5. 夜间模式
    // ==================================================================
    private void showNightModeDialog() {
        LinearLayout column = column();
        column.addView(titleView("夜间模式"));

        boolean manual = prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, false);
        boolean auto = prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_AUTO, false);
        TextView stateView = statusView(nightModeSummary());
        column.addView(stateView);
        column.addView(checkRow("手动开启", manual, checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, checked).apply();
            stateView.setText(nightModeSummary());
            refresh();
        }));
        column.addView(checkRow("定时开启", auto, checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_NIGHT_MODE_AUTO, checked).apply();
            stateView.setText(nightModeSummary());
            refresh();
        }));

        column.addView(sectionView("定时时段"));
        LinearLayout timeRow = row();
        EditText startEdit = editRow("开始 HH:mm",
                InputType.TYPE_CLASS_DATETIME | InputType.TYPE_TEXT_VARIATION_NORMAL,
                prefs.getString(DesktopConfig.KEY_NIGHT_MODE_START, DesktopConfig.DEFAULT_NIGHT_START));
        EditText endEdit = editRow("结束 HH:mm",
                InputType.TYPE_CLASS_DATETIME | InputType.TYPE_TEXT_VARIATION_NORMAL,
                prefs.getString(DesktopConfig.KEY_NIGHT_MODE_END, DesktopConfig.DEFAULT_NIGHT_END));
        addWeighted(timeRow, startEdit);
        addWeighted(timeRow, endEdit);
        column.addView(timeRow);
        column.addView(button("应用时段", true, v -> {
            String start = startEdit.getText().toString().trim();
            String end = endEdit.getText().toString().trim();
            if (!isValidTime(start) || !isValidTime(end)) {
                toast("时间格式应为 HH:mm，例如 22:00");
                return;
            }
            prefs.edit()
                    .putString(DesktopConfig.KEY_NIGHT_MODE_START, start)
                    .putString(DesktopConfig.KEY_NIGHT_MODE_END, end)
                    .apply();
            refresh();
            stateView.setText(nightModeSummary());
            toast("夜间时段已更新为 " + start + " ~ " + end);
        }));

        column.addView(sectionView("亮度与遮罩"));
        column.addView(seekRow("夜间最低亮度", 1, 60, prefs.getInt(DesktopConfig.KEY_NIGHT_MODE_BRIGHTNESS,
                DesktopConfig.DEFAULT_NIGHT_BRIGHTNESS), "%", value -> {
            prefs.edit().putInt(DesktopConfig.KEY_NIGHT_MODE_BRIGHTNESS, value).apply();
            refresh();
        }));
        column.addView(checkRow("叠加极暗纯黑遮罩", prefs.getBoolean(DesktopConfig.KEY_NIGHT_EXTRA_DIM,
                DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM), checked -> {
            prefs.edit().putBoolean(DesktopConfig.KEY_NIGHT_EXTRA_DIM, checked).apply();
            refresh();
        }));
        column.addView(seekRow("遮罩深度", 10, 95, prefs.getInt(DesktopConfig.KEY_NIGHT_EXTRA_DIM_DEPTH,
                DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM_DEPTH), "%", value -> {
            prefs.edit().putInt(DesktopConfig.KEY_NIGHT_EXTRA_DIM_DEPTH, value).apply();
            refresh();
        }));
        column.addView(tipView("双击桌面空白处可切换夜间模式。"));

        showDarkDialog("夜间模式", column, null, null);
    }

    // ==================================================================
    //  6. 手势与亮度
    // ==================================================================
    private void showStandbyOptions() {
        LinearLayout column = column();
        column.addView(titleView("待机与分页"));
        column.addView(tipView("左滑或轻点 CPU 面板查看系统仪表盘，右滑或上滑打开应用列表。"));
        column.addView(sectionView("待机显示"));
        standbySwitch(column, "静置 15 秒隐藏操作栏", DesktopConfig.KEY_HIDE_CONTROLS, true);
        standbySwitch(column, "OLED 纯黑背景", DesktopConfig.KEY_OLED, false);
        standbySwitch(column, "夜间仅显示时钟", DesktopConfig.KEY_NIGHT_SIMPLE, false);
        column.addView(tipView("轻触空白处唤出操作栏。夜间双击空白处退出。"));
        column.addView(sectionView("自动翻页"));
        standbySwitch(column, "仪表盘静置 1 分钟返回时钟", DesktopConfig.KEY_RETURN, false);
        standbySwitch(column, "每分钟轮播时钟和仪表盘", DesktopConfig.KEY_CYCLE, false);
        column.addView(tipView("轮播优先于自动返回，夜间暂停。应用列表不参与轮播。"));
        showDarkDialog("待机与分页", column, null, null);
    }

    private void standbySwitch(LinearLayout column, String label, String key, boolean fallback) {
        column.addView(checkRow(label, prefs.getBoolean(key, fallback), enabled -> {
            prefs.edit().putBoolean(key, enabled).apply();
            refresh();
        }));
    }

    private void showGestureDialog() {
        LinearLayout column = column();
        column.addView(titleView("手势与亮度"));
        column.addView(tipView("仅调整桌面亮度，不影响系统设置。"));

        // ---------- 亮度模式 ----------
        column.addView(sectionView("亮度模式"));
        final TextView modeStatus = statusView(host.getBrightnessStatusText());
        modeStatus.setTextColor(COLOR_ACCENT);
        column.addView(modeStatus);

        Spinner modeSpinner = spinnerView();
        final String[] modeNames = new String[]{
                "手动亮度（手势 / 滑块）",
                "自动亮度（跟随环境光）",
                "跟随系统亮度"
        };
        modeSpinner.setAdapter(new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_dropdown_item, modeNames));
        modeSpinner.setSelection(Math.max(0, Math.min(2,
                prefs.getInt(DesktopConfig.KEY_BRIGHTNESS_MODE, DesktopConfig.BRIGHTNESS_MODE_MANUAL))));
        modeSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putInt(DesktopConfig.KEY_BRIGHTNESS_MODE, position).apply();
                refresh();
                host.refreshBrightnessStatus();
                modeStatus.setText(host.getBrightnessStatusText());
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        column.addView(modeSpinner);
        if (!host.hasLightSensor()) {
            TextView noSensor = statusView("未检测到环境光传感器，无法自动调节。");
            noSensor.setTextColor(COLOR_WARN);
            column.addView(noSensor);
        }

        // ---------- 自动亮度范围 ----------
        column.addView(sectionView("自动亮度范围"));
        column.addView(seekRow("最暗时亮度（0 lux）", 1, 60,
                prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MIN, DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MIN), "%",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MIN, value).apply();
                    // 保证最暗档不超过最亮档
                    int max = prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MAX,
                            DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MAX);
                    if (max <= value) {
                        prefs.edit().putInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MAX,
                                Math.min(100, value + 10)).apply();
                    }
                    refresh();
                }));
        column.addView(seekRow("最亮时亮度（约 3000 lux）", 20, 100,
                prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MAX, DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MAX), "%",
                value -> {
                    prefs.edit().putInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MAX, value).apply();
                    int min = prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MIN,
                            DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MIN);
                    if (min >= value) {
                        prefs.edit().putInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MIN,
                                Math.max(1, value - 10)).apply();
                    }
                    refresh();
                }));

        // ---------- 手动亮度 ----------
        column.addView(sectionView("手动亮度"));
        IntConsumer setManual = percent -> {
            host.setBrightnessPercent(percent);
            modeSpinner.setSelection(DesktopConfig.BRIGHTNESS_MODE_MANUAL);
            host.refreshBrightnessStatus();
            modeStatus.setText(host.getBrightnessStatusText());
        };
        LinearLayout sliderBox = seekRow("亮度", 1, 100, host.getBrightnessPercent(), "%", setManual);
        column.addView(sliderBox);
        LinearLayout quickRow = row();
        for (int percent : new int[]{10, 50, 100}) {
            addWeighted(quickRow, button(percent + "%", false, v -> {
                setManual.accept(percent);
                ((SeekBar) sliderBox.getChildAt(1)).setProgress(percent - 1);
            }));
        }
        column.addView(quickRow);

        column.addView(sectionView("桌面手势"));
        column.addView(tipView("左滑查看系统仪表盘，右滑或上滑打开应用列表。沿左侧上下滑调节亮度。\n双击空白处切换夜间模式，长按打开设置。\n轻点天气卡片切换视图。"));

        AlertDialog dialog = showDarkDialog("手势与亮度", column, null, null);
        // 打开期间定时刷新环境光读数，方便边看边调
        if (dialog != null) {
            final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable tick = new Runnable() {
                @Override
                public void run() {
                    host.refreshBrightnessStatus();
                    modeStatus.setText(host.getBrightnessStatusText());
                    handler.postDelayed(this, 800L);
                }
            };
            dialog.setOnDismissListener(d -> handler.removeCallbacks(tick));
            handler.postDelayed(tick, 800L);
        }
    }

    // ==================================================================
    //  6.5 屏幕方向
    // ==================================================================
    private void showOrientationDialog() {
        LinearLayout column = column();
        column.addView(titleView("屏幕方向"));
        column.addView(tipView("仅对桌面生效。"));

        column.addView(sectionView("屏幕方向锁定"));
        int currentOrient = DesktopConfig.getScreenOrientation(prefs);
        final TextView orientStatus = statusView("当前方向：" + DesktopConfig.getOrientationLabel(currentOrient));
        orientStatus.setTextColor(COLOR_ACCENT);
        column.addView(orientStatus);

        Spinner orientSpinner = spinnerView();
        final String[] orientLabels = new String[]{
                "跟随系统", "锁定横屏", "锁定反向横屏", "自动横屏", "锁定竖屏", "自动旋转（四向）"
        };
        final int[] orientValues = new int[]{
                DesktopConfig.ORIENT_UNSPECIFIED,
                DesktopConfig.ORIENT_LANDSCAPE,
                DesktopConfig.ORIENT_REVERSE_LANDSCAPE,
                DesktopConfig.ORIENT_SENSOR_LANDSCAPE,
                DesktopConfig.ORIENT_PORTRAIT,
                DesktopConfig.ORIENT_FULL_SENSOR
        };

        orientSpinner.setAdapter(new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_dropdown_item, orientLabels));

        int selectedIndex = 0;
        for (int i = 0; i < orientValues.length; i++) {
            if (orientValues[i] == currentOrient) {
                selectedIndex = i;
                break;
            }
        }
        orientSpinner.setSelection(selectedIndex);
        orientSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                int targetOrient = orientValues[position];
                DesktopConfig.setScreenOrientation(prefs, targetOrient);
                host.applyScreenOrientation();
                refresh();
                orientStatus.setText("当前方向：" + DesktopConfig.getOrientationLabel(targetOrient));
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        column.addView(orientSpinner);

        column.addView(space(10));
        column.addView(sectionView("桌面快捷旋转"));
        column.addView(checkRow("显示旋转按钮", DesktopConfig.isShowRotateButton(prefs), checked -> {
            DesktopConfig.setShowRotateButton(prefs, checked);
            refresh();
        }));
        column.addView(tipView("轻点旋转并锁定方向，长按恢复跟随系统。"));

        showDarkDialog("屏幕方向", column, null, null);
    }

    // ==================================================================
    //  7. 布局与预设
    // ==================================================================
    private AlertDialog layoutDialog;

    private void showLayoutDialog() {
        if (layoutDialog != null) layoutDialog.dismiss();
        LinearLayout column = column();
        column.addView(titleView("布局与预设"));

        boolean custom = DesktopConfig.hasPosition(prefs, DesktopConfig.COMPONENT_CLOCK);
        TextView stateView = statusView(custom ? "当前布局：自定义" : "当前布局：自适应");
        stateView.setTextColor(custom ? COLOR_ACCENT : COLOR_TEXT_DIM);
        column.addView(stateView);

        column.addView(button("编辑布局", true, v -> {
            host.openLayoutEditor();
        }));
        column.addView(button("恢复自适应布局", false, v -> {
            DesktopConfig.resetAllPositions(prefs);
            refresh();
            stateView.setText("当前布局：自适应");
            toast("已恢复系统自适应排版");
        }));

        column.addView(sectionView("配置预设"));
        List<String> names = DesktopConfig.presetNames(prefs);
        column.addView(statusView(names.isEmpty() ? "暂无已保存的预设" : "已保存：" + join(names)));

        column.addView(button("保存为新预设", false, v ->
                promptText("保存预设", "预设名称", "我的桌面样式", name -> {
                    try {
                        DesktopConfig.savePreset(prefs, name);
                        toast("预设「" + name + "」已保存");
                        showLayoutDialog();
                    } catch (Exception e) {
                        toast("保存失败：" + e.getMessage());
                    }
                })));

        if (!names.isEmpty()) {
            Spinner spinner = spinnerView();
            spinner.setAdapter(new ArrayAdapter<>(context,
                    android.R.layout.simple_spinner_dropdown_item, names));
            column.addView(spinner);

            column.addView(button("应用选中预设", true, v -> {
                int index = spinner.getSelectedItemPosition();
                if (index < 0 || index >= names.size()) return;
                try {
                    DesktopConfig.applyPreset(prefs, index);
                    refresh();
                    toast("已应用预设「" + names.get(index) + "」");
                } catch (Exception e) {
                    toast("应用失败：" + e.getMessage());
                }
            }));

            LinearLayout presetActions = row();
            addWeighted(presetActions, button("重命名", false, v -> {
                int index = spinner.getSelectedItemPosition();
                if (index < 0 || index >= names.size()) return;
                promptText("重命名预设", "新名称", names.get(index), newName -> {
                    try {
                        DesktopConfig.renamePreset(prefs, index, newName);
                        toast("已重命名");
                        showLayoutDialog();
                    } catch (Exception e) {
                        toast("重命名失败：" + e.getMessage());
                    }
                });
            }));
            addWeighted(presetActions, button("删除", false, v -> {
                int index = spinner.getSelectedItemPosition();
                if (index < 0 || index >= names.size()) return;
                DrawerUi.show(DrawerUi.dialog(context)
                        .setTitle("删除预设")
                        .setMessage("确定删除「" + names.get(index) + "」？")
                        .setPositiveButton("删除", (d, w) -> {
                            try {
                                DesktopConfig.deletePreset(prefs, index);
                                toast("已删除");
                                showLayoutDialog();
                            } catch (Exception e) {
                                toast("删除失败：" + e.getMessage());
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create(), COLOR_CARD_BG);
            }));
            column.addView(presetActions);
        }

        column.addView(sectionView("备份与迁移"));
        LinearLayout backupActions = row();
        addWeighted(backupActions, button("导出 JSON", false, v -> {
            try {
                String json = DesktopConfig.exportAll(prefs);
                copyToClipboard("桌面配置", json);
                toast("配置 JSON 已复制到剪贴板");
            } catch (Exception e) {
                toast("导出失败：" + e.getMessage());
            }
        }));
        addWeighted(backupActions, button("导入 JSON", false, v ->
                promptText("导入配置", "粘贴配置 JSON", "", json -> {
                    if (json == null || json.trim().isEmpty()) {
                        toast("内容为空");
                        return;
                    }
                    try {
                        DesktopConfig.importAll(prefs, json.trim());
                        refresh();
                        toast("配置已导入");
                    } catch (Exception e) {
                        toast("导入失败：JSON 格式有误");
                    }
                })));
        column.addView(backupActions);

        layoutDialog = showDarkDialog("布局与预设", column, null, null);
    }

    // ==================================================================
    //  通用 UI 构件
    // ==================================================================
    private Spinner spinnerView() {
        Spinner spinner = new Spinner(context, Spinner.MODE_DROPDOWN);
        spinner.setMinimumHeight(dp(48));
        spinner.setPopupBackgroundDrawable(DrawerUi.rounded(COLOR_CARD_BG, dp(12)));
        spinner.setBackgroundTintList(ColorStateList.valueOf(COLOR_ACCENT));
        return spinner;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_DIALOG_BG);
        bg.setCornerRadius(dp(18));
        layout.setBackground(bg);
        return layout;
    }

    private TextView titleView(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT);
        tv.setTextSize(22);
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private TextView sectionView(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(COLOR_ACCENT);
        tv.setTextSize(14);
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tv.setPadding(dp(2), dp(12), 0, dp(8));
        return tv;
    }

    private TextView tipView(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT_DIM);
        tv.setTextSize(13);
        tv.setLineSpacing(dp(2), 1f);
        return tv;
    }

    private TextView statusView(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT_DIM);
        tv.setTextSize(13);
        tv.setPadding(0, dp(4), 0, dp(4));
        return tv;
    }

    private View space(int dpValue) {
        View v = new View(context);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(dpValue)));
        return v;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(0, dp(4), 0, dp(4));
        return layout;
    }

    /** 按权重把子视图横向排布到一行中，便于并排展示两个输入框。 */
    private void addWeighted(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (parent.getChildCount() > 0) lp.leftMargin = dp(8);
        parent.addView(child, lp);
    }

    /** 分类入口卡片。 */
    private void addEntry(LinearLayout parent, Icon icon, String title, String summary, Runnable onClick) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(8), dp(10), dp(8));
        card.setMinimumHeight(dp(54));
        card.setBackground(DrawerUi.feedback(COLOR_CARD_BG, dp(13)));
        card.setFocusable(true);
        card.addView(DrawerUi.icon(context, icon, COLOR_ACCENT, 21), new LinearLayout.LayoutParams(dp(24), dp(28)));
        TextView label = new TextView(context);
        label.setText(title);
        label.setTextSize(15);
        label.setTextColor(COLOR_TEXT);
        label.setPadding(dp(12), 0, dp(6), 0);
        card.addView(label);
        TextView detail = statusView(summary);
        detail.setGravity(Gravity.END);
        detail.setSingleLine();
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(detail, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(DrawerUi.icon(context, Icon.NEXT, COLOR_TEXT_DIM, 16), new LinearLayout.LayoutParams(dp(22), dp(24)));

        card.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        parent.addView(card, lp);
    }

    private Switch checkRow(String text, boolean checked, Consumer<Boolean> onChange) {
        Switch cb = new Switch(context);
        cb.setMinimumHeight(dp(48));
        int[][] states = {{android.R.attr.state_checked}, {}};
        cb.setThumbTintList(new ColorStateList(states, new int[]{COLOR_ACCENT, COLOR_TEXT_DIM}));
        cb.setTrackTintList(new ColorStateList(states, new int[]{0x887BE1C3, 0xFF37414B}));
        cb.setText(text);
        cb.setTextColor(COLOR_TEXT);
        cb.setTextSize(14);
        cb.setChecked(checked);
        cb.setPadding(0, dp(6), 0, dp(6));
        cb.setOnCheckedChangeListener((buttonView, isChecked) -> onChange.accept(isChecked));
        return cb;
    }

    /** 带数值回显的滑动条。 */
    private LinearLayout seekRow(String label, int min, int max, int value, String unit, IntConsumer onChange) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(2));

        TextView valueLabel = new TextView(context);
        int clamped = Math.max(min, Math.min(max, value));
        valueLabel.setText(String.format(Locale.getDefault(), "%s：%d%s", label, clamped, unit));
        valueLabel.setTextColor(COLOR_TEXT);
        valueLabel.setTextSize(13);
        box.addView(valueLabel);

        SeekBar seek = new SeekBar(context);
        seek.setMinimumHeight(dp(44));
        seek.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(COLOR_ACCENT));
        seek.setMax(max - min);
        seek.setProgress(clamped - min);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int current = min + progress;
                valueLabel.setText(String.format(Locale.getDefault(), "%s：%d%s", label, current, unit));
                if (fromUser) onChange.accept(current);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { }

            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        box.addView(seek);
        return box;
    }

    private EditText editRow(String hint, int inputType, String value) {
        EditText edit = new EditText(context);
        edit.setHint(hint);
        edit.setText(value);
        edit.setInputType(inputType);
        edit.setTextColor(COLOR_TEXT);
        edit.setHintTextColor(COLOR_TEXT_DIM);
        edit.setMinimumHeight(dp(48));
        edit.setTextSize(14);
        edit.setSingleLine(true);
        edit.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD_BG);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), COLOR_CARD_STROKE);
        edit.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        edit.setLayoutParams(lp);
        return edit;
    }

    /** 颜色选择按钮行，右侧显示当前色值。 */
    private View colorRow(String label, String currentColor, boolean allowAlpha, Consumer<String> onPicked) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(dp(12), dp(10), dp(12), dp(10));
        layout.setMinimumHeight(dp(48));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD_BG);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), COLOR_CARD_STROKE);
        layout.setBackground(bg);

        TextView nameView = new TextView(context);
        nameView.setText(label);
        nameView.setTextColor(COLOR_TEXT);
        nameView.setTextSize(14);
        layout.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final String[] holder = new String[]{currentColor};
        TextView valueView = new TextView(context);
        valueView.setText(currentColor);
        valueView.setTextColor(COLOR_TEXT_DIM);
        valueView.setTextSize(12);
        valueView.setPadding(dp(8), 0, 0, 0);
        layout.addView(valueView);

        View swatch = new View(context);
        try {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(Color.parseColor(currentColor));
            dot.setStroke(dp(1), 0x66FFFFFF);
            swatch.setBackground(dot);
        } catch (Exception ignored) {
            swatch.setBackgroundColor(Color.GRAY);
        }
        LinearLayout.LayoutParams swatchLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        swatchLp.leftMargin = dp(8);
        layout.addView(swatch, swatchLp);

        layout.setOnClickListener(v -> ColorPickerDialog.show(context, label, holder[0], allowAlpha, hex -> {
            holder[0] = hex;
            valueView.setText(hex);
            try {
                GradientDrawable dot = new GradientDrawable();
                dot.setShape(GradientDrawable.OVAL);
                dot.setColor(Color.parseColor(hex));
                dot.setStroke(dp(1), 0x66FFFFFF);
                swatch.setBackground(dot);
            } catch (Exception ignored) { }
            onPicked.accept(hex);
        }));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        layout.setLayoutParams(lp);
        return layout;
    }

    private View button(String text, boolean primary, View.OnClickListener listener) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(11), dp(10), dp(11));

        tv.setMinHeight(dp(48));
        tv.setBackground(DrawerUi.feedback(primary ? COLOR_ACCENT : COLOR_CARD_BG, dp(12)));
        tv.setTextColor(primary ? COLOR_DIALOG_BG : COLOR_TEXT);
        tv.setOnClickListener(listener);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    // ==================================================================
    //  对话框基础设施
    // ==================================================================
    private AlertDialog showDarkDialog(String title, View content, DialogInterface.OnClickListener positive,
                                       String positiveText) {
        // 手势屏蔽：长按桌面弹出的瞬间，手指抬起的那一下不应误触到分类卡片
        TouchGuardLayout guard = new TouchGuardLayout(context);
        guard.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(context);
        scroll.addView(guard, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder builder = DrawerUi.dialog(context);
        if (positiveText != null) builder.setPositiveButton(positiveText, positive);
        builder.setNegativeButton(positiveText == null ? "关闭" : "取消", null);
        AlertDialog dialog = builder.setView(scroll).create();
        DrawerUi.show(dialog, COLOR_DIALOG_BG);
        guard.arm();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(Math.min(dp(520), (int) (context.getResources().getDisplayMetrics().widthPixels * .94f)),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dialog;
    }

    private void promptText(String title, String hint, String initial, Consumer<String> onConfirm) {
        EditText edit = editRow(hint, InputType.TYPE_CLASS_TEXT, initial);
        LinearLayout box = column();
        box.addView(titleView(title));
        box.addView(edit);
        showDarkDialog(title, box, (d, which) ->
                onConfirm.accept(edit.getText().toString().trim()), "确定");
    }

    private void confirmRestoreDefaults() {
        DrawerUi.show(DrawerUi.dialog(context)
                .setTitle("恢复全部默认设置")
                .setMessage("将重置时钟样式、组件开关、天气外观、夜间模式与自定义排版，此操作不可撤销。")
                .setPositiveButton("恢复默认", (d, which) -> {
                    resetAllToDefaults();
                    refresh();
                    toast("已恢复全部默认设置");
                })
                .setNegativeButton("取消", null)
                .create(), COLOR_CARD_BG);
    }

    private void confirmMintStyle() {
        DrawerUi.show(DrawerUi.dialog(context)
                .setTitle("应用薄荷夜色？")
                .setMessage("当前外观会保存到「布局与预设」。保留城市、亮度、夜间模式和屏幕方向。")
                .setPositiveButton("应用", (d, which) -> {
                    String name = "切换前的桌面";
                    java.util.List<String> names = DesktopConfig.presetNames(prefs);
                    for (int i = 2; names.contains(name); i++) name = "切换前的桌面 " + i;
                    try {
                        DesktopConfig.savePreset(prefs, name);
                    } catch (org.json.JSONException e) {
                        toast("未能保存原预设，未切换风格");
                        return;
                    }
                    SharedPreferences.Editor editor = prefs.edit();
                    applyMintAppearance(editor);
                    editor.apply();
                    DesktopConfig.resetAllPositions(prefs);
                    refresh();
                    toast("已应用薄荷夜色");
                }).setNegativeButton("取消", null).create(), COLOR_CARD_BG);
    }

    private void applyMintAppearance(SharedPreferences.Editor editor) {
        editor.putString(ClockPrefs.KEY_DESKTOP_TEXT_COLOR, ClockPrefs.DEFAULT_DESKTOP_TEXT_COLOR);
        editor.putString(ClockPrefs.KEY_DESKTOP_SHADOW_COLOR, ClockPrefs.DEFAULT_DESKTOP_SHADOW_COLOR);
        editor.putInt(ClockPrefs.KEY_DESKTOP_TEXT_SIZE, ClockPrefs.DEFAULT_DESKTOP_TEXT_SIZE);
        editor.putString(ClockPrefs.KEY_DESKTOP_FORMAT, ClockPrefs.DEFAULT_DESKTOP_FORMAT);
        editor.putBoolean(ClockPrefs.KEY_DESKTOP_BOLD, false);
        editor.putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_BATTERY, true);
        editor.putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_NETWORK, true);
        editor.putBoolean(ClockPrefs.KEY_DESKTOP_SHOW_CPU, true);

        editor.putBoolean(DesktopConfig.KEY_SHOW_DATE, true);
        editor.putString(DesktopConfig.KEY_DATE_COLOR, "#D2FFFFFF");
        editor.putInt(DesktopConfig.KEY_DATE_SIZE, 17);
        editor.putBoolean(DesktopConfig.KEY_DATE_BOLD, false);
        editor.putString(DesktopConfig.KEY_BATTERY_COLOR, "#B9FFFFFF");
        editor.putInt(DesktopConfig.KEY_BATTERY_SIZE, 15);
        editor.putBoolean(DesktopConfig.KEY_BATTERY_BOLD, false);
        editor.putString(DesktopConfig.KEY_NETWORK_COLOR, "#B9FFFFFF");
        editor.putInt(DesktopConfig.KEY_NETWORK_SIZE, 13);
        editor.putBoolean(DesktopConfig.KEY_NETWORK_BOLD, false);

        editor.putInt(DesktopConfig.KEY_CPU_WIDTH, 300);
        editor.putInt(DesktopConfig.KEY_CPU_HEIGHT, 180);
        editor.putInt(DesktopConfig.KEY_CPU_ALPHA, 100);

        editor.putBoolean(DesktopConfig.KEY_SHOW_WEATHER, true);
        editor.putString(DesktopConfig.KEY_WEATHER_COLOR, "#D2FFFFFF");
        editor.putBoolean(DesktopConfig.KEY_WEATHER_BOLD, false);
        editor.putInt(DesktopConfig.KEY_WEATHER_WIDTH, 300);
        editor.putInt(DesktopConfig.KEY_WEATHER_HEIGHT, 96);
        editor.putInt(DesktopConfig.KEY_WEATHER_ALPHA, 100);
        editor.putInt(DesktopConfig.KEY_WEATHER_TEXT_SCALE, 100);
        editor.putInt(DesktopConfig.KEY_WEATHER_MODE, 0);
    }

    private void resetAllToDefaults() {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean(DesktopConfig.KEY_HIDE_CONTROLS, true);
        editor.putBoolean(DesktopConfig.KEY_CYCLE, false);
        editor.putBoolean(DesktopConfig.KEY_RETURN, false);
        editor.putBoolean(DesktopConfig.KEY_OLED, false);
        editor.putBoolean(DesktopConfig.KEY_NIGHT_SIMPLE, false);
        applyMintAppearance(editor);
        editor.putBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, false);
        editor.putBoolean(DesktopConfig.KEY_NIGHT_MODE_AUTO, false);
        editor.putString(DesktopConfig.KEY_NIGHT_MODE_START, DesktopConfig.DEFAULT_NIGHT_START);
        editor.putString(DesktopConfig.KEY_NIGHT_MODE_END, DesktopConfig.DEFAULT_NIGHT_END);
        editor.putInt(DesktopConfig.KEY_NIGHT_MODE_BRIGHTNESS, DesktopConfig.DEFAULT_NIGHT_BRIGHTNESS);
        editor.putBoolean(DesktopConfig.KEY_NIGHT_EXTRA_DIM, DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM);
        editor.putInt(DesktopConfig.KEY_NIGHT_EXTRA_DIM_DEPTH, DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM_DEPTH);

        editor.putInt(DesktopConfig.KEY_SCREEN_ORIENTATION, DesktopConfig.ORIENT_UNSPECIFIED);
        editor.putBoolean(DesktopConfig.KEY_SHOW_ROTATE_BUTTON, true);

        editor.apply();
        DesktopConfig.resetAllPositions(prefs);
        ClockPrefs.ensureDefaults(prefs);
        host.applyScreenOrientation();
    }

    // ==================================================================
    //  工具方法
    // ==================================================================
    private void refresh() {
        host.onSettingsChanged();
    }

    private void toast(String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    private static int indexOfFormat(String pattern) {
        if (pattern == null) return -1;
        for (int i = 0; i < TIME_FORMAT_PRESETS.length; i++) {
            if (TIME_FORMAT_PRESETS[i].equals(pattern)) return i;
        }
        return -1;
    }

    private static boolean isValidTime(String text) {
        if (text == null) return false;
        String[] parts = text.trim().split(":");
        if (parts.length != 2) return false;
        try {
            int h = Integer.parseInt(parts[0].trim());
            int m = Integer.parseInt(parts[1].trim());
            return h >= 0 && h <= 23 && m >= 0 && m <= 59;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String weatherModeLabel(int mode) {
        return mode == WeatherCardView.MODE_HOURLY ? "逐小时" : "三日对比";
    }

    private String nightModeSummary() {
        boolean manual = prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, false);
        boolean auto = prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_AUTO, false);
        if (manual) return "手动开启";
        if (auto) {
            return "定时 " + prefs.getString(DesktopConfig.KEY_NIGHT_MODE_START, DesktopConfig.DEFAULT_NIGHT_START)
                    + " ~ " + prefs.getString(DesktopConfig.KEY_NIGHT_MODE_END, DesktopConfig.DEFAULT_NIGHT_END);
        }
        return "已关闭";
    }

    private static String join(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String name : names) {
            if (sb.length() > 0) sb.append("、");
            sb.append(name);
        }
        return sb.toString();
    }

    private int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
