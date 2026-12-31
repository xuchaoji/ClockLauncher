package com.example.clocklauncher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * 待机桌面时钟核心组件：
 * 默认显示大屏时钟、实时日期、电池电量、实时网速、天气卡片、CPU每核心监控。
 * 支持防烧屏微漂移、左侧上下滑动调亮度、双击切换夜间模式、长按打开桌面设置。
 * 支持右滑/左滑/点击底部提示呼出应用列表。
 */
public class StandbyClockView extends FrameLayout {
    private static final String TAG = "StandbyClockView";
    private static final long BURN_IN_MOVE_INTERVAL_MS = 90_000L;
    private boolean pageActive;
    private boolean simpleNight;
    private boolean controlsHidden;
    private boolean drawerOpened;
    private long tickPeriod = 1000L;
    private final Runnable hideControls = () -> setControlsVisible(false);

    public interface OnClockActionListener {
        void onOpenDashboard();
        void onNightChanged(boolean night);
        void onOpenAppDrawer();
        void onOpenSettings();
    }

    private TextView clockView;
    private TextView dateView;
    private TextView batteryView;
    private TextView networkView;
    private WeatherCardView weatherCardView;
    private CpuMonitorView cpuMonitorView;
    private TextView hintView;
    private FrameLayout bottomDockBar;
    private FrameLayout rotateButton;
    private FrameLayout settingsButton;
    private boolean resumed;
    private long lastMinute = -1;
    private final SimpleDateFormat calendarLabel = new SimpleDateFormat("M月d日    EEEE", Locale.CHINA);
    private View dimOverlayView;

    private Handler handler;
    private SimpleDateFormat formatter;
    private SharedPreferences prefs;
    private final Random random = new Random();

    private float brightness = -1f;

    // ===== 自动亮度（环境光）=====
    private SensorManager sensorManager;
    private Sensor lightSensor;
    private boolean lightSensorRegistered = false;
    /** 最近一次环境光照度（lux）；-1 表示尚未读到。 */
    private float ambientLux = -1f;
    /** 自动亮度经过低通滤波后的目标值，避免光照抖动导致亮度跳变。 */
    private float autoSmoothedBrightness = -1f;
    /** 最近一次真正下发的亮度百分比，用于抑制无意义的高频写入。 */
    private int lastAppliedBrightnessPercent = -1;

    private final SensorEventListener lightListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.sensor.getType() != Sensor.TYPE_LIGHT) return;
            onAmbientLuxChanged(event.values[0]);
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    };

    private float touchDownX;
    private float touchDownY;
    private float brightnessStartValue;
    private boolean brightnessGesture;
    private boolean gestureDetermined;
    private boolean movedDuringTouch;
    private boolean nightModeActive = false;
    private Boolean manualNightOverride = null;
    private Boolean lastScheduleState = null;
    private float savedNormalBrightness = -1f;
    private long lastTapTime = 0L;

    private boolean showDate = true;
    private boolean showBattery = true;
    private boolean showNetwork = true;
    private boolean showCpu = true;
    private boolean showWeather = true;
    private String cachedWeatherJson;

    private long lastRxBytes = -1L;
    private long lastTxBytes = -1L;
    private long lastNetworkSampleMs = -1L;

    private OnClockActionListener actionListener;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (pageActive) updateTime(); else checkNightModeSchedule();
            scheduleTick();
        }
    };

    private final Runnable burnInMover = new Runnable() {
        @Override public void run() {
            moveClockSlightly();
            handler.postDelayed(this, BURN_IN_MOVE_INTERVAL_MS);
        }
    };

    private final Runnable batteryUpdater = new Runnable() {
        @Override public void run() {
            updateBattery();
            handler.postDelayed(this, 60_000L);
        }
    };

    private final Runnable networkUpdater = new Runnable() {
        @Override public void run() {
            updateNetworkSpeed();
            handler.postDelayed(this, 2000L - System.currentTimeMillis() % 2000L);
        }
    };

    private final Runnable cpuUpdater = new Runnable() {
        @Override public void run() {
            if (cpuMonitorView != null && showCpu) cpuMonitorView.sample();
            handler.postDelayed(this, 2000L - System.currentTimeMillis() % 2000L);
        }
    };

    private final Runnable weatherUpdater = new Runnable() {
        @Override public void run() {
            if (showWeather) refreshWeather(false);
            handler.postDelayed(this, 30 * 60 * 1000L);
        }
    };

    private final Runnable longPressSettingsRunnable = new Runnable() {
        @Override
        public void run() {
            if (actionListener != null) {
                actionListener.onOpenSettings();
            }
        }
    };

    public StandbyClockView(@NonNull Context context) {
        this(context, null);
    }

    public StandbyClockView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public StandbyClockView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    public void setOnClockActionListener(OnClockActionListener listener) {
        this.actionListener = listener;
    }

    private void init() {
        handler = new Handler(Looper.getMainLooper());
        prefs = getContext().getSharedPreferences(ClockPrefs.NAME, Context.MODE_PRIVATE);
        ClockPrefs.ensureDefaults(prefs);
        setBackgroundColor(Color.BLACK);

        buildViews();
        applySettings();
    }

    private void buildViews() {
        // 1. 时钟主文字
        clockView = new TextView(getContext());
        clockView.setGravity(Gravity.CENTER);
        clockView.setIncludeFontPadding(false);
        clockView.setSingleLine(true);
        clockView.setText("12:34:56");
        clockView.setFontFeatureSettings("tnum");
        clockView.setLetterSpacing(-0.035f);
        addView(clockView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 2. 日期文本
        dateView = new TextView(getContext());
        dateView.setSingleLine(true);
        dateView.setText("0000-00-00 星期一");
        dateView.setTextColor(Color.argb(215, 255, 255, 255));
        dateView.setTextSize(20);
        dateView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        dateView.setGravity(Gravity.CENTER);
        dateView.setPadding(dp(8), dp(4), dp(8), dp(4));
        addView(dateView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        // 3. 电量文本
        batteryView = new TextView(getContext());
        batteryView.setSingleLine(true);
        batteryView.setGravity(Gravity.CENTER_VERTICAL);
        batteryView.setText("电量 --%");
        batteryView.setTextColor(Color.argb(195, 255, 255, 255));
        batteryView.setTextSize(17);
        batteryView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        batteryView.setPadding(dp(8), dp(4), dp(8), dp(4));
        addView(batteryView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        // 4. 网速文本
        networkView = new TextView(getContext());
        networkView.setText(networkSpeedText("0 B/s", "0 B/s"));
        networkView.setTextColor(Color.argb(185, 255, 255, 255));
        networkView.setTextSize(15);
        networkView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        networkView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        networkView.setSingleLine(false);
        networkView.setLines(2);
        networkView.setIncludeFontPadding(false);
        networkView.setPadding(dp(8), dp(4), dp(8), dp(4));
        addView(networkView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        // 5. 天气卡片
        weatherCardView = new WeatherCardView(getContext());
        addView(weatherCardView, new LayoutParams(dp(290), dp(96)));
        weatherCardView.setOnClickListener(v -> cycleWeatherMode());
        weatherCardView.setOnLongClickListener(v -> {
            Toast.makeText(getContext(), "正在刷新天气数据...", Toast.LENGTH_SHORT).show();
            refreshWeather(true);
            return true;
        });

        // 6. CPU 曲线监控
        cpuMonitorView = new CpuMonitorView(getContext());
        cpuMonitorView.setContentDescription("查看系统仪表盘");
        cpuMonitorView.setOnClickListener(v -> {
            if (actionListener != null) actionListener.onOpenDashboard();
        });
        addView(cpuMonitorView, new LayoutParams(dp(140), dp(220)));

        settingsButton = control(R.drawable.ic_tune, "桌面设置");
        settingsButton.setOnClickListener(v -> {
            if (actionListener != null) actionListener.onOpenSettings();
        });
        bottomDockBar = new FrameLayout(getContext());
        bottomDockBar.setBackground(controlBackground());
        hintView = new TextView(getContext());
        hintView.setTextColor(0xFFD9E9E7);
        hintView.setTextSize(13);
        hintView.setGravity(Gravity.CENTER);
        hintView.setSingleLine(true);
        hintView.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_apps, 0, 0, 0);
        hintView.setCompoundDrawablePadding(dp(9));
        bottomDockBar.addView(hintView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(bottomDockBar);
        bottomDockBar.setOnClickListener(v -> {
            if (actionListener != null) actionListener.onOpenAppDrawer();
        });
        rotateButton = control(R.drawable.ic_rotate, "旋转屏幕，长按恢复跟随系统");
        rotateButton.setOnClickListener(v -> {
            v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(80)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                    .start();
            rotateScreenNext();
        });

        rotateButton.setOnLongClickListener(v -> {
            v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(80)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                    .start();
            resetScreenOrientation();
            return true;
        });



        // 8. 夜间模式纯黑微调遮罩
        dimOverlayView = new View(getContext()) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                return false;
            }
        };
        dimOverlayView.setBackgroundColor(Color.BLACK);
        dimOverlayView.setVisibility(View.GONE);
        addView(dimOverlayView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private android.graphics.drawable.Drawable controlBackground() {
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0xFF141E25);
        fill.setCornerRadius(dp(24));
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x447BE1C3), fill, null);
    }

    private FrameLayout control(int icon, String description) {
        FrameLayout button = new FrameLayout(getContext());
        button.setBackground(controlBackground());
        button.setContentDescription(description);
        android.widget.ImageView glyph = new android.widget.ImageView(getContext());
        glyph.setImageResource(icon);
        button.addView(glyph, new LayoutParams(dp(21), dp(21), Gravity.CENTER));
        addView(button);
        return button;
    }

    public void applySettings() {
        ClockPrefs.ensureDefaults(prefs);

        try {
            clockView.setTextColor(Color.parseColor(ClockPrefs.getDesktopTextColor(prefs)));
        } catch (IllegalArgumentException e) {
            clockView.setTextColor(Color.WHITE);
        }

        int shadow;
        try {
            shadow = Color.parseColor(ClockPrefs.getDesktopShadowColor(prefs));
        } catch (IllegalArgumentException e) {
            shadow = Color.BLACK;
        }
        clockView.setShadowLayer(dp(2), 0, dp(1), shadow);
        clockView.setTextSize(ClockPrefs.getDesktopTextSize(prefs));
        clockView.setTypeface(ClockPrefs.isDesktopBold(prefs) ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-light", Typeface.NORMAL));

        showDate = prefs.getBoolean(DesktopConfig.KEY_SHOW_DATE, true);
        showBattery = ClockPrefs.showDesktopBattery(prefs);
        showNetwork = ClockPrefs.showDesktopNetwork(prefs);
        showCpu = ClockPrefs.showDesktopCpu(prefs);
        showWeather = prefs.getBoolean(DesktopConfig.KEY_SHOW_WEATHER, true);

        dateView.setVisibility(showDate ? View.VISIBLE : View.GONE);
        batteryView.setVisibility(showBattery ? View.VISIBLE : View.GONE);
        networkView.setVisibility(showNetwork ? View.VISIBLE : View.GONE);
        cpuMonitorView.setVisibility(showCpu ? View.VISIBLE : View.GONE);
        weatherCardView.setVisibility(showWeather ? View.VISIBLE : View.GONE);
        if (rotateButton != null) {
            rotateButton.setVisibility(DesktopConfig.isShowRotateButton(prefs) ? View.VISIBLE : View.GONE);
        }

        applyTextStyle(dateView, DesktopConfig.KEY_DATE_COLOR, DesktopConfig.KEY_DATE_SIZE,
                DesktopConfig.KEY_DATE_BOLD, "#D2FFFFFF", 20, false);
        applyTextStyle(batteryView, DesktopConfig.KEY_BATTERY_COLOR, DesktopConfig.KEY_BATTERY_SIZE,
                DesktopConfig.KEY_BATTERY_BOLD, "#B9FFFFFF", 18, false);
        applyTextStyle(networkView, DesktopConfig.KEY_NETWORK_COLOR, DesktopConfig.KEY_NETWORK_SIZE,
                DesktopConfig.KEY_NETWORK_BOLD, "#B9FFFFFF", 15, true);

        weatherCardView.setPanelAlpha(prefs.getInt(DesktopConfig.KEY_WEATHER_ALPHA, 100));
        weatherCardView.setCityName(prefs.getString(DesktopConfig.KEY_WEATHER_CITY, "北京"));
        weatherCardView.setCardMode(prefs.getInt(DesktopConfig.KEY_WEATHER_MODE, WeatherCardView.MODE_DAILY));
        try {
            weatherCardView.setTextColor(Color.parseColor(prefs.getString(DesktopConfig.KEY_WEATHER_COLOR, "#D2FFFFFF")));
        } catch (Exception ignored) {
            weatherCardView.setTextColor(Color.WHITE);
        }
        weatherCardView.setTextBold(prefs.getBoolean(DesktopConfig.KEY_WEATHER_BOLD, true));
        weatherCardView.setTextScale(prefs.getInt(DesktopConfig.KEY_WEATHER_TEXT_SCALE, 100) / 100f);

        cpuMonitorView.setPanelAlpha(prefs.getInt(DesktopConfig.KEY_CPU_ALPHA, 100));

        updateDate();
        updateBattery();
        resetNetworkSample();
        updateWeatherDisplay();

        savedNormalBrightness = prefs.getFloat(DesktopConfig.KEY_NORMAL_BRIGHTNESS, DesktopConfig.DEFAULT_NORMAL_BRIGHTNESS);
        boolean isNight = determineNightModeActive();
        applyNightModeState(isNight, false);


        String format = ClockPrefs.getDesktopFormat(prefs);
        try {
            formatter = ClockPrefs.createFormatter(format);
        } catch (IllegalArgumentException e) {
            formatter = ClockPrefs.createFormatter(ClockPrefs.DEFAULT_DESKTOP_FORMAT);
        }

        tickPeriod = formatter.toPattern().contains("s") ? 1000L : 60_000L;
        updateTime();
        requestLayout();
        if (resumed) scheduleUpdates();
    }

    public void onResume() {
        resumed = true;
        applySettings();
    }

    public boolean isNight() { return nightModeActive; }

    public void setPageActive(boolean active) {
        if (pageActive == active) return;
        pageActive = active;
        if (active) {
            updateTime();
            updateBattery();
            resetNetworkSample();
        }
        scheduleUpdates();
    }

    private void scheduleTick() {
        handler.removeCallbacks(ticker);
        if (!resumed) return;
        long period = pageActive ? tickPeriod : 60_000L;
        handler.postDelayed(ticker, period - System.currentTimeMillis() % period);
    }

    private void scheduleUpdates() {
        scheduleTick();
        handler.removeCallbacks(batteryUpdater);
        handler.removeCallbacks(networkUpdater);
        handler.removeCallbacks(cpuUpdater);
        handler.removeCallbacks(weatherUpdater);
        handler.removeCallbacks(burnInMover);
        handler.removeCallbacks(hideControls);
        handler.removeCallbacks(longPressSettingsRunnable);
        if (!resumed || !pageActive) return;
        revealControls();
        handler.postDelayed(burnInMover, BURN_IN_MOVE_INTERVAL_MS);
        if (simpleNight) return;
        if (showBattery) handler.postDelayed(batteryUpdater, 60_000L);
        if (showNetwork) handler.postDelayed(networkUpdater, 1000L);
        if (showCpu) handler.post(cpuUpdater);
        if (showWeather) {
            refreshWeather(false);
            handler.postDelayed(weatherUpdater, 30 * 60 * 1000L);
        }
    }

    private void revealControls() {
        if (!resumed || !pageActive) return;
        handler.removeCallbacks(hideControls);
        setControlsVisible(true);
        if (simpleNight || prefs.getBoolean(DesktopConfig.KEY_HIDE_CONTROLS, true)) {
            handler.postDelayed(hideControls, simpleNight ? 3500L : 15_000L);
        }
    }

    private void setControlsVisible(boolean visible) {
        if (visible != controlsHidden) return;
        controlsHidden = !visible;
        for (View control : new View[]{settingsButton, bottomDockBar, rotateButton}) {
            control.animate().cancel();
            if (control.getVisibility() == GONE) continue;
            if (visible) control.setVisibility(VISIBLE);
            control.animate().alpha(visible ? 1 : 0).setDuration(visible ? 150 : 350)
                    .withEndAction(() -> {
                        if (controlsHidden && control.getVisibility() != GONE) control.setVisibility(INVISIBLE);
                    }).start();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        // Wake only after hit testing, so a tap on an invisible button cannot launch it.
        boolean handled = super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) handler.removeCallbacks(hideControls);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || brightnessGesture) revealControls();
        return handled;
    }

    public void onPause() {
        resumed = false;
        scheduleUpdates();
        stopLightSensor();
    }

    // Use fixed slots, not margins updated from onLayout: a ticking clock must not
    // trigger a second layout pass or drift when its text changes width.
    private boolean custom;
    private int panelWidth, gap, edge, dockTop, statusTop, clockTop, dateTop;

    private void measureSlot(View child, int width, int height) {
        child.measure(MeasureSpec.makeMeasureSpec(Math.max(1, width), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.max(1, height), MeasureSpec.EXACTLY));
    }

    private void fitText(TextView view, int width, int height, int sp) {
        float px = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                sp, getResources().getDisplayMetrics());
        android.text.TextPaint paint = new android.text.TextPaint(view.getPaint());
        paint.setTextSize(px);
        float textWidth = android.text.Layout.getDesiredWidth(view.getText(), paint);
        float scale = Math.min((width - view.getPaddingLeft() - view.getPaddingRight()) / Math.max(1f, textWidth),
                (height - view.getPaddingTop() - view.getPaddingBottom()) / (paint.getFontSpacing() * view.getMaxLines()));
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Math.max(1f, px * Math.min(1f, scale)));
        measureSlot(view, width, height);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        boolean wide = w > h;
        gap = Math.min(dp(12), h / 30);
        edge = Math.min(dp(wide ? 24 : 18), w / 16);
        int control = Math.min(dp(48), Math.min(w / 6, h / 7));
        dockTop = h - control - gap * 2;
        measureSlot(settingsButton, control, control);
        measureSlot(rotateButton, control, control);
        measureSlot(bottomDockBar, Math.min(dp(146), w - 2 * (edge + control + gap)), control);
        measureSlot(dimOverlayView, w, h);
        int weatherW = dp(prefs.getInt(DesktopConfig.KEY_WEATHER_WIDTH, 300));
        int cpuW = dp(prefs.getInt(DesktopConfig.KEY_CPU_WIDTH, 300));
        int weatherH = dp(prefs.getInt(DesktopConfig.KEY_WEATHER_HEIGHT, 96));
        int cpuH = dp(prefs.getInt(DesktopConfig.KEY_CPU_HEIGHT, 180));
        if (simpleNight) {
            custom = false;
            panelWidth = 0;
            clockTop = dockTop / 2 - Math.min(h / 2, dockTop - 2 * gap) / 2;
            fitText(clockView, w - 2 * edge, dockTop - 2 * clockTop, ClockPrefs.getDesktopTextSize(prefs));
            return;
        }
        custom = DesktopConfig.hasPosition(prefs, DesktopConfig.COMPONENT_CLOCK);
        if (custom) {
            clockView.setTextSize(ClockPrefs.getDesktopTextSize(prefs));
            batteryView.setTextSize(prefs.getInt(DesktopConfig.KEY_BATTERY_SIZE, 15));
            networkView.setTextSize(prefs.getInt(DesktopConfig.KEY_NETWORK_SIZE, 13));
            dateView.setTextSize(prefs.getInt(DesktopConfig.KEY_DATE_SIZE, 17));
            measureSlot(weatherCardView, Math.min(weatherW, w), Math.min(weatherH, h));
            measureSlot(cpuMonitorView, Math.min(cpuW, w), Math.min(cpuH, h));
            for (TextView view : new TextView[]{dateView, batteryView, networkView}) {
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
            }
            int cw = Math.min(w, (int)Math.ceil(android.text.Layout.getDesiredWidth(clockView.getText(), clockView.getPaint())) + dp(4));
            int ch = Math.min(h, (int)Math.ceil(clockView.getPaint().getFontSpacing()));
            if (cw < w && !overlapsCustomWidgets(w, h, cw, ch)) {
                measureSlot(clockView, cw, ch);
                return;
            }
            // A landscape preset may not fit after rotation. Never overwrite it.
            custom = false;
        }
        int usable = w - edge * 2;
        panelWidth = wide && (showWeather || showCpu) ? Math.min(usable * 39 / 100,
                Math.max(showWeather ? weatherW : 0, showCpu ? cpuW : 0)) : 0;
        int main = usable - (panelWidth > 0 ? panelWidth + edge : 0);
        if (wide) measureSlot(bottomDockBar, Math.min(bottomDockBar.getMeasuredWidth(),
                main - 2 * (control + gap)), control);
        int statusH = (showBattery || showNetwork) ? Math.min(dp(52), h / 7) : 0;
        int dateH = showDate ? Math.min(dp(40), h / 9) : 0;
        int available = dockTop - gap * 3 - statusH - dateH;
        int panels = wide ? h - gap * 4 : available * 62 / 100;
        int wh = showWeather ? Math.min(weatherH, showCpu ? panels * 38 / 100 : panels) : 0;
        int ph = showCpu ? Math.min(cpuH, panels - wh) : 0;
        int col = wide ? panelWidth : usable;
        measureSlot(weatherCardView, Math.min(col, weatherW), wh);
        measureSlot(cpuMonitorView, Math.min(col, cpuW), ph);
        statusTop = gap * 2;
        fitText(batteryView, main * 42 / 100, statusH, prefs.getInt(DesktopConfig.KEY_BATTERY_SIZE, 15));
        fitText(networkView, main / 2, statusH, prefs.getInt(DesktopConfig.KEY_NETWORK_SIZE, 13));
        int begin = statusTop + statusH + (wide || !showWeather ? 0 : wh + gap);
        int end = dockTop - gap - (wide || !showCpu ? 0 : ph + gap);
        int clockH = Math.min(dp(220), end - begin - dateH);
        clockTop = begin + (end - begin - clockH - dateH) / 2;
        fitText(clockView, main, clockH, ClockPrefs.getDesktopTextSize(prefs));
        int extra = Math.max(0, clockH - (int)clockView.getPaint().getFontSpacing());
        dateTop = clockTop + clockH - extra / 2;
        fitText(dateView, main, dateH, prefs.getInt(DesktopConfig.KEY_DATE_SIZE, 17));
    }

    private android.graphics.Rect customBounds(String id, int w, int h, int width, int height) {
        int x = Math.round(clamp(DesktopConfig.getX(prefs, id), 0, 1) * (w - width));
        int y = Math.round(clamp(DesktopConfig.getY(prefs, id), 0, 1) * (h - height));
        return new android.graphics.Rect(x, y, x + width, y + height);
    }

    private boolean overlapsCustomWidgets(int w, int h, int cw, int ch) {
        android.graphics.Rect clock = customBounds(DesktopConfig.COMPONENT_CLOCK, w, h, cw, ch);
        clock.inset(0, ch / 8); // Ignore font ascent/descent whitespace.
        java.util.ArrayList<android.graphics.Rect> occupied = new java.util.ArrayList<>();
        int dockHalf = bottomDockBar.getMeasuredWidth() / 2 + gap + settingsButton.getMeasuredWidth();
        android.graphics.Rect dock = new android.graphics.Rect(w / 2 - dockHalf, dockTop,
                w / 2 + dockHalf, dockTop + settingsButton.getMeasuredHeight());
        if (android.graphics.Rect.intersects(dock, clock)) return true;
        occupied.add(dock);
        occupied.add(clock);
        View[] views = {weatherCardView, cpuMonitorView, dateView, batteryView, networkView};
        String[] ids = {DesktopConfig.COMPONENT_WEATHER, DesktopConfig.COMPONENT_CPU,
                DesktopConfig.COMPONENT_DATE, DesktopConfig.COMPONENT_BATTERY, DesktopConfig.COMPONENT_NETWORK};
        for (int i = 0; i < views.length; i++) {
            View v = views[i];
            if (v.getVisibility() == GONE) continue;
            android.graphics.Rect bounds = customBounds(ids[i], w, h, v.getMeasuredWidth(), v.getMeasuredHeight());
            for (android.graphics.Rect other : occupied) {
                if (android.graphics.Rect.intersects(bounds, other)) return true;
            }
            occupied.add(bounds);
        }
        return false;
    }

    private void place(View view, int x, int y) {
        if (view.getVisibility() != GONE) view.layout(x, y, x + view.getMeasuredWidth(), y + view.getMeasuredHeight());
    }

    private void restore(View view, String id) {
        android.graphics.Rect bounds = customBounds(id, getWidth(), getHeight(), view.getMeasuredWidth(), view.getMeasuredHeight());
        place(view, bounds.left, bounds.top);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int w = right - left, h = bottom - top;
        int start = edge + (panelWidth > 0 && !custom ? panelWidth + edge : 0);
        int center = (start + w - edge) / 2;
        if (simpleNight) {
            place(clockView, edge, clockTop);
        } else if (custom) {
            restore(clockView, DesktopConfig.COMPONENT_CLOCK);
            restore(dateView, DesktopConfig.COMPONENT_DATE);
            restore(weatherCardView, DesktopConfig.COMPONENT_WEATHER);
            restore(cpuMonitorView, DesktopConfig.COMPONENT_CPU);
            restore(batteryView, DesktopConfig.COMPONENT_BATTERY);
            restore(networkView, DesktopConfig.COMPONENT_NETWORK);
        } else {
            boolean wide = w > h;
            int panelCenter = wide ? edge + panelWidth / 2 : w / 2;
            int wh = showWeather ? weatherCardView.getMeasuredHeight() : 0;
            int ph = showCpu ? cpuMonitorView.getMeasuredHeight() : 0;
            int space = showWeather && showCpu ? gap : 0;
            int panelY = wide ? (h - wh - ph - space) / 2 : statusTop + batteryView.getMeasuredHeight();
            place(weatherCardView, panelCenter - weatherCardView.getMeasuredWidth() / 2, panelY);
            place(cpuMonitorView, panelCenter - cpuMonitorView.getMeasuredWidth() / 2,
                    wide ? panelY + wh + space : dockTop - gap * 2 - ph);
            place(batteryView, start, statusTop);
            place(networkView, w - edge - networkView.getMeasuredWidth(), statusTop);
            place(clockView, start, clockTop);
            place(dateView, start, dateTop);
        }
        int dockW = bottomDockBar.getMeasuredWidth();
        int button = settingsButton.getMeasuredWidth();
        int dockX = center - dockW / 2;
        place(bottomDockBar, dockX, dockTop);
        place(settingsButton, dockX - gap - button, dockTop);
        place(rotateButton, dockX + dockW + gap, dockTop);
        place(dimOverlayView, 0, 0);
        if (changed) {
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).setTranslationX(0);
                getChildAt(i).setTranslationY(0);
            }
        }
    }

    private static final java.util.regex.Pattern TIME_WITH_SECONDS =
            java.util.regex.Pattern.compile("[0-9]{1,2}:[0-9]{2}:[0-9]{2}");

    private void updateTime() {
        if (formatter == null) formatter = ClockPrefs.createFormatter(ClockPrefs.DEFAULT_DESKTOP_FORMAT);
        Date now = new Date();
        String time = formatter.format(now);
        if (TIME_WITH_SECONDS.matcher(time).matches()) {
            SpannableString face = new SpannableString(time);
            int start = time.lastIndexOf(':');
            face.setSpan(new RelativeSizeSpan(0.48f), start, time.length(), 0);
            face.setSpan(new ForegroundColorSpan(clockView.getCurrentTextColor() == Color.WHITE
                    ? 0xFF7BE1C3 : clockView.getCurrentTextColor()), start, time.length(), 0);
            clockView.setText(face);
        } else if (!time.contentEquals(clockView.getText())) clockView.setText(time);
        if (lastMinute != now.getTime() / 60000L) {
            lastMinute = now.getTime() / 60000L;
            updateDate();
            checkNightModeSchedule();
        }
    }

    private void updateDate() {
        dateView.setText(calendarLabel.format(new Date()));
    }

    private void updateBattery() {
        if (batteryView == null || !showBattery) return;
        Intent battery = getContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) {
            batteryView.setText("电量 --%");
            return;
        }
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int percent = scale > 0 && level >= 0 ? Math.round(level * 100f / scale) : -1;
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
        String text = (charging ? "充电中  " : "电量  ") + (percent >= 0 ? percent + "%" : "--%");
        batteryView.setText(text);
    }

    private void resetNetworkSample() {
        lastRxBytes = TrafficStats.getTotalRxBytes();
        lastTxBytes = TrafficStats.getTotalTxBytes();
        lastNetworkSampleMs = SystemClock.elapsedRealtime();
        if (networkView != null && showNetwork) networkView.setText(networkSpeedText("0 B/s", "0 B/s"));
    }

    private void updateNetworkSpeed() {
        if (networkView == null || !showNetwork) return;
        long rxBytes = TrafficStats.getTotalRxBytes();
        long txBytes = TrafficStats.getTotalTxBytes();
        long now = SystemClock.elapsedRealtime();
        if (rxBytes == TrafficStats.UNSUPPORTED || txBytes == TrafficStats.UNSUPPORTED) {
            networkView.setText(networkSpeedText("--", "--"));
            return;
        }
        if (lastRxBytes < 0L || lastTxBytes < 0L || lastNetworkSampleMs <= 0L
                || rxBytes < lastRxBytes || txBytes < lastTxBytes) {
            lastRxBytes = rxBytes;
            lastTxBytes = txBytes;
            lastNetworkSampleMs = now;
            networkView.setText(networkSpeedText("0 B/s", "0 B/s"));
            return;
        }
        long elapsedMs = Math.max(1L, now - lastNetworkSampleMs);
        double downloadBytesPerSecond = (rxBytes - lastRxBytes) * 1000d / elapsedMs;
        double uploadBytesPerSecond = (txBytes - lastTxBytes) * 1000d / elapsedMs;
        networkView.setText(networkSpeedText(
                formatSpeed(downloadBytesPerSecond),
                formatSpeed(uploadBytesPerSecond)));
        lastRxBytes = rxBytes;
        lastTxBytes = txBytes;
        lastNetworkSampleMs = now;
    }

    private String networkSpeedText(String download, String upload) {
        return String.format(Locale.getDefault(), "↓ %8s\n↑ %8s", download, upload);
    }

    private String formatSpeed(double bytesPerSecond) {
        double speed = Math.max(0d, bytesPerSecond);
        if (speed < 1024d) return String.format(Locale.getDefault(), "%.0f B/s", speed);
        speed /= 1024d;
        if (speed < 1024d) return String.format(Locale.getDefault(), speed < 10d ? "%.1f K/s" : "%.0f K/s", speed);
        speed /= 1024d;
        if (speed < 1024d) return String.format(Locale.getDefault(), speed < 10d ? "%.1f M/s" : "%.0f M/s", speed);
        speed /= 1024d;
        return String.format(Locale.getDefault(), speed < 10d ? "%.1f G/s" : "%.0f G/s", speed);
    }

    private void applyTextStyle(TextView view, String colorKey, String sizeKey, String boldKey,
                                String defaultColor, int defaultSize, boolean monospace) {
        try { view.setTextColor(Color.parseColor(prefs.getString(colorKey, defaultColor))); }
        catch (Exception ignored) { view.setTextColor(Color.WHITE); }
        view.setTextSize(Math.max(10, Math.min(72, prefs.getInt(sizeKey, defaultSize))));
        boolean bold = prefs.getBoolean(boldKey, true);
        view.setTypeface(monospace ? Typeface.MONOSPACE : Typeface.DEFAULT,
                bold ? Typeface.BOLD : Typeface.NORMAL);
        if (view != networkView) {
            view.setSingleLine(true);
            view.setMaxLines(1);
        }
    }

    private void moveClockSlightly() {
        // One discreet reposition instead of 28 seconds of full-rate GPU rendering.
        int dx = Math.round(randomOffset(dp(simpleNight ? 14 : 5)));
        int dy = Math.round(randomOffset(simpleNight ? getHeight() / 5 : dp(5)));
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == dimOverlayView || child.getVisibility() == GONE) continue;
            boolean control = child == bottomDockBar || child == settingsButton || child == rotateButton;
            int bottom = simpleNight && !control ? dockTop - gap : getHeight();
            child.setTranslationX(clampInt(dx, -child.getLeft(), getWidth() - child.getRight()));
            child.setTranslationY(clampInt(simpleNight && control ? 0 : dy, -child.getTop(), bottom - child.getBottom()));
        }
    }

    private void cycleWeatherMode() {
        if (weatherCardView == null) return;
        int currentMode = weatherCardView.getCardMode();
        int nextMode = (currentMode == WeatherCardView.MODE_DAILY) ? WeatherCardView.MODE_HOURLY : WeatherCardView.MODE_DAILY;
        weatherCardView.setCardMode(nextMode);
        prefs.edit().putInt(DesktopConfig.KEY_WEATHER_MODE, nextMode).apply();
        weatherCardView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
    }

    private void updateWeatherDisplay() {
        if (!showWeather || weatherCardView == null) return;
        int mode = prefs.getInt(DesktopConfig.KEY_WEATHER_MODE, WeatherCardView.MODE_DAILY);
        String city = prefs.getString(DesktopConfig.KEY_WEATHER_CITY, "北京");
        weatherCardView.setCityName(city);
        weatherCardView.setCardMode(mode);
        if (cachedWeatherJson != null) {
            weatherCardView.updateWeatherData(cachedWeatherJson, false);
        } else {
            String cache = prefs.getString(DesktopConfig.KEY_WEATHER_DATA_CACHE, null);
            if (cache != null) {
                cachedWeatherJson = cache;
                weatherCardView.updateWeatherData(cachedWeatherJson, false);
            } else {
                weatherCardView.updateWeatherData(null, false);
            }
        }
    }

    private void refreshWeather(boolean force) {
        if (!showWeather) return;
        float lat = prefs.getFloat(DesktopConfig.KEY_WEATHER_LAT, 39.9042f);
        float lon = prefs.getFloat(DesktopConfig.KEY_WEATHER_LON, 116.4074f);
        WeatherManager.fetchWeather(getContext(), lat, lon, force, new WeatherManager.WeatherCallback() {
            @Override
            public void onSuccess(String json) {
                cachedWeatherJson = json;
                updateWeatherDisplay();
                if (force) Toast.makeText(getContext(), "天气已更新", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onError(String message) {
                if (cachedWeatherJson == null && weatherCardView != null) {
                    weatherCardView.updateWeatherData(null, true);
                }
                if (force) Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 左侧亮度手势感应区宽度：取屏宽 1/6 与 80dp 的较大值，保证单手也能轻松够到。 */
    private int brightnessZoneWidth() {
        return Math.max(dp(80), getWidth() / 6);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // 在拦截阶段就记录起点：子 View（天气卡片等）可能吞掉 DOWN，
                // 那样 onTouchEvent 永远收不到 DOWN，亮度手势就会失效。
                touchDownX = ev.getX();
                touchDownY = ev.getY();
                brightnessStartValue = currentBrightness();
                brightnessGesture = false;
                gestureDetermined = false;
                movedDuringTouch = false;
                break;

            case MotionEvent.ACTION_MOVE:
                if (!gestureDetermined && touchDownX <= brightnessZoneWidth()) {
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = Math.abs(ev.getY() - touchDownY);
                    // 大幅上滑优先判定为「呼出应用列表」，不在左区抢事件
                    boolean upwardFling = (ev.getY() - touchDownY) < -dp(70);
                    // 起手就是纵向滑动 => 判定为调节亮度，从子 View 手里抢过事件流
                    if (!upwardFling && dy > touchSlop && dy > dx * 1.2f) {
                        brightnessGesture = true;
                        gestureDetermined = true;
                        handler.removeCallbacks(longPressSettingsRunnable);
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                }
                break;

            default:
                break;
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int leftZone = brightnessZoneWidth();
        int touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = event.getX();
                touchDownY = event.getY();
                brightnessStartValue = currentBrightness();
                brightnessGesture = false;
                gestureDetermined = false;
                movedDuringTouch = false;
                drawerOpened = false;
                handler.postDelayed(longPressSettingsRunnable, ViewConfiguration.getLongPressTimeout());
                return true;

            case MotionEvent.ACTION_MOVE:
                float dx = event.getX() - touchDownX;
                float dy = event.getY() - touchDownY;

                if (!gestureDetermined) {
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.2f && touchDownX <= leftZone) {
                        brightnessGesture = true;
                        gestureDetermined = true;
                        handler.removeCallbacks(longPressSettingsRunnable);
                        getParent().requestDisallowInterceptTouchEvent(true);
                    } else if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        brightnessGesture = false;
                        gestureDetermined = true;
                        handler.removeCallbacks(longPressSettingsRunnable);
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                }

                if (brightnessGesture) {
                    float delta = (touchDownY - event.getY()) / Math.max(1f, getHeight());
                    setBrightness(clamp(brightnessStartValue + delta, 0.01f, 1f));
                    movedDuringTouch = true;
                    return true;
                }

                if (Math.abs(dx) > dp(16) || Math.abs(dy) > dp(16)) {
                    movedDuringTouch = true;
                    handler.removeCallbacks(longPressSettingsRunnable);
                }

                // 向上滑动快捷呼出应用列表
                if (!drawerOpened && dy < -dp(70) && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                    drawerOpened = true;
                    if (actionListener != null) {
                        actionListener.onOpenAppDrawer();
                    }
                    return true;
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressSettingsRunnable);
                float totalDx = event.getX() - touchDownX;
                float totalDy = event.getY() - touchDownY;

                if (!brightnessGesture && event.getAction() == MotionEvent.ACTION_UP) {
                    // 1. 判断是否为水平右滑手势 (向右滑动 或 向左滑动超过阈值)
                    if (Math.abs(totalDx) > dp(50) && Math.abs(totalDx) > Math.abs(totalDy) * 1.2f) {
                        if (actionListener != null) {
                            if (totalDx < 0) actionListener.onOpenDashboard(); else actionListener.onOpenAppDrawer();
                        }
                        return true;
                    }

                    // 2. 双击切换夜间模式
                    if (!movedDuringTouch) {
                        long now = SystemClock.uptimeMillis();
                        if (now - lastTapTime < 350L) {
                            lastTapTime = 0L;
                            toggleNightModeManual();
                        } else {
                            lastTapTime = now;
                        }
                    }
                }
                brightnessGesture = false;
                gestureDetermined = false;
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private boolean determineNightModeActive() {
        if (manualNightOverride != null) return manualNightOverride;
        if (prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, false)) return true;
        return isWithinAutoSchedule();
    }

    private boolean isWithinAutoSchedule() {
        if (!prefs.getBoolean(DesktopConfig.KEY_NIGHT_MODE_AUTO, false)) return false;
        String start = prefs.getString(DesktopConfig.KEY_NIGHT_MODE_START, DesktopConfig.DEFAULT_NIGHT_START);
        String end = prefs.getString(DesktopConfig.KEY_NIGHT_MODE_END, DesktopConfig.DEFAULT_NIGHT_END);
        return DesktopConfig.isTimeInRange(start, end, Calendar.getInstance());
    }

    private float getNightBrightness() {
        int percent = prefs.getInt(DesktopConfig.KEY_NIGHT_MODE_BRIGHTNESS, DesktopConfig.DEFAULT_NIGHT_BRIGHTNESS);
        return clamp(percent / 100f, 0.01f, 1f);
    }

    private void applyNightModeState(boolean night, boolean showToast) {
        boolean changed = nightModeActive != night;
        nightModeActive = night;
        simpleNight = night && prefs.getBoolean(DesktopConfig.KEY_NIGHT_SIMPLE, false);
        setBackgroundColor(night || prefs.getBoolean(DesktopConfig.KEY_OLED, false) ? Color.BLACK : 0xFF060A0D);
        dateView.setVisibility(!simpleNight && showDate ? VISIBLE : GONE);
        batteryView.setVisibility(!simpleNight && showBattery ? VISIBLE : GONE);
        networkView.setVisibility(!simpleNight && showNetwork ? VISIBLE : GONE);
        cpuMonitorView.setVisibility(!simpleNight && showCpu ? VISIBLE : GONE);
        weatherCardView.setVisibility(!simpleNight && showWeather ? VISIBLE : GONE);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setTranslationX(0);
            getChildAt(i).setTranslationY(0);
        }
        if (night) {
            float cur = currentBrightness();
            if (changed && showToast && cur > 0.05f && brightnessMode() == DesktopConfig.BRIGHTNESS_MODE_MANUAL) {
                savedNormalBrightness = cur;
                prefs.edit().putFloat(DesktopConfig.KEY_NORMAL_BRIGHTNESS, savedNormalBrightness).apply();
            }
            float nightBrightness = getNightBrightness();
            setBrightnessInternal(nightBrightness);
            if (dimOverlayView != null) {
                boolean extraDim = prefs.getBoolean(DesktopConfig.KEY_NIGHT_EXTRA_DIM, DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM);
                if (extraDim) {
                    int depth = prefs.getInt(DesktopConfig.KEY_NIGHT_EXTRA_DIM_DEPTH, DesktopConfig.DEFAULT_NIGHT_EXTRA_DIM_DEPTH);
                    dimOverlayView.setAlpha(clamp(depth / 100f, 0.1f, 0.95f));
                    dimOverlayView.setVisibility(View.VISIBLE);
                } else {
                    dimOverlayView.setVisibility(View.GONE);
                }
            }
            if (showToast) {
                Toast.makeText(getContext(), "已开启夜间模式", Toast.LENGTH_SHORT).show();
            }
        } else {
            float restore = (savedNormalBrightness > 0.05f) ? savedNormalBrightness
                    : prefs.getFloat(DesktopConfig.KEY_NORMAL_BRIGHTNESS, DesktopConfig.DEFAULT_NORMAL_BRIGHTNESS);
            setBrightnessInternal(clamp(restore, 0.05f, 1f));
            if (dimOverlayView != null) {
                dimOverlayView.setVisibility(View.GONE);
            }
            if (showToast) {
                Toast.makeText(getContext(), "已退出夜间模式", Toast.LENGTH_SHORT).show();
            }
        }
        // 夜间模式进入/退出会改变亮度归属：进入时让自动亮度让位，退出时恢复原模式
        applyBrightnessMode();
        if (changed && actionListener != null) actionListener.onNightChanged(night);
        if (changed && resumed) {
            resetNetworkSample();
            updateBattery();
            scheduleUpdates();
            requestLayout();
        }
    }

    private void toggleNightModeManual() {
        if (nightModeActive) {
            manualNightOverride = false;
            prefs.edit().putBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, false).apply();
            applyNightModeState(false, true);
        } else {
            manualNightOverride = true;
            prefs.edit().putBoolean(DesktopConfig.KEY_NIGHT_MODE_MANUAL, true).apply();
            applyNightModeState(true, true);
        }
    }

    public void rotateScreenNext() {
        int current = DesktopConfig.getScreenOrientation(prefs);
        boolean isLandscape = getWidth() > getHeight();
        int next = DesktopConfig.getNextOrientation(current, isLandscape);

        DesktopConfig.setScreenOrientation(prefs, next);
        applyOrientationDirectly(next);

        String label = DesktopConfig.getOrientationLabel(next);
        Toast.makeText(getContext(), "已固定屏幕方向：" + label, Toast.LENGTH_SHORT).show();
    }

    public void resetScreenOrientation() {
        DesktopConfig.setScreenOrientation(prefs, DesktopConfig.ORIENT_UNSPECIFIED);
        applyOrientationDirectly(DesktopConfig.ORIENT_UNSPECIFIED);
        Toast.makeText(getContext(), "屏幕方向已重置为：跟随系统", Toast.LENGTH_SHORT).show();
    }

    private void applyOrientationDirectly(int orient) {
        if (getContext() instanceof Activity) {
            Activity act = (Activity) getContext();
            act.setRequestedOrientation(DesktopConfig.toActivityInfoOrientation(orient));
        }
    }

    private void checkNightModeSchedule() {
        boolean autoScheduleNow = isWithinAutoSchedule();
        if (lastScheduleState == null) {
            lastScheduleState = autoScheduleNow;
        } else if (lastScheduleState != autoScheduleNow) {
            lastScheduleState = autoScheduleNow;
            manualNightOverride = null;
        }
        boolean shouldBeNight = determineNightModeActive();
        if (shouldBeNight != nightModeActive) {
            applyNightModeState(shouldBeNight, true);
        }
    }

    private void updateHintText() {
        if (hintView == null) return;
        String label = nightModeActive ? "夜间" : brightnessMode() == DesktopConfig.BRIGHTNESS_MODE_AUTO
                ? "自动" : brightnessMode() == DesktopConfig.BRIGHTNESS_MODE_SYSTEM ? "系统" : "亮度";
        if (brightnessMode() != DesktopConfig.BRIGHTNESS_MODE_SYSTEM || nightModeActive) {
            label += " " + Math.max(1, Math.round(currentBrightness() * 100)) + "%";
        }
        hintView.setText("应用  ·  " + label);
    }

    // ==================== 亮度模式：手动 / 自动(环境光) / 跟随系统 ====================

    /** 当前亮度模式。 */
    public int brightnessMode() {
        return prefs.getInt(DesktopConfig.KEY_BRIGHTNESS_MODE, DesktopConfig.BRIGHTNESS_MODE_MANUAL);
    }

    /**
     * 依据当前亮度模式注册/注销环境光监听。
     * 夜间模式优先级最高：夜间模式期间不接管亮度，避免把屏幕"调亮"破坏睡眠场景。
     */
    private void applyBrightnessMode() {
        int mode = brightnessMode();
        if (mode == DesktopConfig.BRIGHTNESS_MODE_AUTO && !nightModeActive) {
            startLightSensor();
            if (ambientLux >= 0f) {
                applyAutoBrightness(ambientLux, false);
            } else {
                // 还没读到环境光，先沿用当前值，等第一次回调再接管
                autoSmoothedBrightness = currentBrightness();
            }
        } else {
            stopLightSensor();
            lastAppliedBrightnessPercent = -1;
            if (mode == DesktopConfig.BRIGHTNESS_MODE_SYSTEM && !nightModeActive) {
                applySystemBrightness();
            }
        }
        updateHintText();
    }

    private void startLightSensor() {
        if (!resumed) return;
        if (sensorManager == null) {
            sensorManager = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
        }
        if (sensorManager == null) return;
        if (lightSensor == null) {
            lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
        }
        if (lightSensor == null || lightSensorRegistered) return;
        lightSensorRegistered = sensorManager.registerListener(
                lightListener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL);
    }

    private void stopLightSensor() {
        if (sensorManager != null && lightSensorRegistered) {
            sensorManager.unregisterListener(lightListener);
        }
        lightSensorRegistered = false;
    }

    private void onAmbientLuxChanged(float lux) {
        ambientLux = lux;
        if (nightModeActive) return;
        if (brightnessMode() != DesktopConfig.BRIGHTNESS_MODE_AUTO) return;
        applyAutoBrightness(lux, false);
    }

    /**
     * 环境光 → 亮度映射。
     * 人眼对亮度是近似对数感知的，所以用 log10(lux) 做归一化：
     * 0 lux 落到最暗档，约 3000 lux（明亮室内/阴天）到达最亮档。
     * 再做一次低通滤波，避免云影、灯光闪烁造成亮度抖动。
     */
    private void applyAutoBrightness(float lux, boolean immediate) {
        int minPercent = clampInt(prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MIN,
                DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MIN), 1, 95);
        int maxPercent = clampInt(prefs.getInt(DesktopConfig.KEY_AUTO_BRIGHTNESS_MAX,
                DesktopConfig.DEFAULT_AUTO_BRIGHTNESS_MAX), minPercent + 1, 100);

        double norm = Math.log10(Math.max(0f, lux) + 1.0d) / Math.log10(3001.0d);
        float ratio = (float) clamp(norm, 0d, 1d);
        float target = (minPercent + (maxPercent - minPercent) * ratio) / 100f;

        if (immediate || autoSmoothedBrightness <= 0f) {
            autoSmoothedBrightness = target;
        } else {
            autoSmoothedBrightness += (target - autoSmoothedBrightness) * 0.30f;
        }

        int percent = Math.max(1, Math.round(autoSmoothedBrightness * 100));
        if (percent == lastAppliedBrightnessPercent) return;
        lastAppliedBrightnessPercent = percent;
        setBrightnessInternal(autoSmoothedBrightness);
    }

    /** 跟随系统亮度：把窗口亮度交还给系统（含系统的自动亮度）。 */
    private void applySystemBrightness() {
        if (getContext() instanceof Activity) {
            Activity activity = (Activity) getContext();
            WindowManager.LayoutParams attrs = activity.getWindow().getAttributes();
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            activity.getWindow().setAttributes(attrs);
        }
        brightness = -1f;
    }

    /** 环境光文本，如 "128 lux"。 */
    public String ambientLuxText() {
        if (lightSensor == null) return "无光感";
        if (ambientLux < 0f) return "读取中";
        if (ambientLux < 10f) return String.format(Locale.getDefault(), "%.1f lux", ambientLux);
        return String.format(Locale.getDefault(), "%d lux", Math.round(ambientLux));
    }

    /** 是否存在环境光传感器（部分设备没有）。 */
    public boolean hasLightSensor() {
        if (sensorManager == null) {
            sensorManager = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
        }
        if (lightSensor == null && sensorManager != null) {
            lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
        }
        return lightSensor != null;
    }

    /** 供设置面板展示的亮度状态摘要。 */
    public String brightnessStatusText() {
        switch (brightnessMode()) {
            case DesktopConfig.BRIGHTNESS_MODE_AUTO:
                return "环境光 " + ambientLuxText() + " · 自动亮度 " + Math.max(1, Math.round(currentBrightness() * 100)) + "%";
            case DesktopConfig.BRIGHTNESS_MODE_SYSTEM:
                return "跟随系统亮度 · 当前 " + Math.max(1, Math.round(currentBrightness() * 100)) + "%";
            default:
                return "手动亮度 · 当前 " + Math.max(1, Math.round(currentBrightness() * 100)) + "%";
        }
    }

    /** 切换到手动亮度（手势或滑块被用户主动调整时调用）。 */
    private void switchToManualBrightness(String reason) {
        if (brightnessMode() == DesktopConfig.BRIGHTNESS_MODE_MANUAL) return;
        prefs.edit().putInt(DesktopConfig.KEY_BRIGHTNESS_MODE, DesktopConfig.BRIGHTNESS_MODE_MANUAL).apply();
        stopLightSensor();
        lastAppliedBrightnessPercent = -1;
        Toast.makeText(getContext(), reason, Toast.LENGTH_SHORT).show();
    }

    /** 供设置面板等外部读取当前亮度百分比。 */
    public int getBrightnessPercent() {
        return Math.max(1, Math.round(currentBrightness() * 100));
    }

    /** 供设置面板直接设定亮度。 */
    /** 供设置面板在切换亮度模式后调用，让桌面立即按新模式接管亮度。 */
    public void reapplyBrightnessMode() {
        lastAppliedBrightnessPercent = -1;
        autoSmoothedBrightness = -1f;
        applyBrightnessMode();
    }

    public void setBrightnessPercent(int percent) {
        float value = clamp(percent / 100f, 0.01f, 1f);
        if (nightModeActive) {
            prefs.edit().putInt(DesktopConfig.KEY_NIGHT_MODE_BRIGHTNESS, Math.max(1, percent)).apply();
            setBrightnessInternal(value);
        } else {
            // 用户主动拖动滑块 => 切回手动亮度，否则会被自动亮度立刻覆盖回去
            switchToManualBrightness("已切换为手动亮度");
            setBrightness(value);
        }
    }

    private float currentBrightness() {
        if (brightness > 0f) return brightness;
        if (getContext() instanceof Activity) {
            float sb = ((Activity) getContext()).getWindow().getAttributes().screenBrightness;
            if (sb > 0f) return sb;
        }
        return 0.7f;
    }

    private void setBrightness(float value) {
        // 手势滑动属于用户主动干预，退出自动/跟随系统模式，否则会被立刻覆盖
        if (!nightModeActive) {
            switchToManualBrightness("已切换为手动亮度");
        }
        setBrightnessInternal(value);
        if (!nightModeActive) {
            savedNormalBrightness = value;
            prefs.edit().putFloat(DesktopConfig.KEY_NORMAL_BRIGHTNESS, value).apply();
        }
    }

    private void setBrightnessInternal(float value) {
        brightness = value;
        if (getContext() instanceof Activity) {
            Activity a = (Activity) getContext();
            WindowManager.LayoutParams attrs = a.getWindow().getAttributes();
            attrs.screenBrightness = value;
            a.getWindow().setAttributes(attrs);
        }
        updateHintText();
    }

    private int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private float randomOffset(int max) {
        if (max <= 0) return 0f;
        return random.nextInt(max * 2 + 1) - max;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
