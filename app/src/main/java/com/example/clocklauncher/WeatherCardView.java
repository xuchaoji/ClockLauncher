package com.example.clocklauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 紧凑型结构化天气卡片（不占多余高度）：
 * 1. 去除首列冗余标题（日期/天气/温度行标），纯数据表格更宽敞。
 * 2. 温度改为单行显示（如 11~23°），高度大幅缩减（仅 ~96dp）。
 * 3. 支持轻触在【三日对比】与【逐小时走势】间直接切换。
 */
public class WeatherCardView extends View {
    public static final int MODE_DAILY = 0;   // 三日对比卡片
    public static final int MODE_HOURLY = 1;  // 逐小时走势卡片

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path symbol = new Path();
    private static final int MINT = 0xFF7BE1C3;
    private static final int SECONDARY = 0xFF9AAEBD;

    private int cardMode = MODE_DAILY;
    private int panelAlphaPercent = 100;
    private int customTextColor = Color.WHITE;
    private boolean customBold = true;
    private float textScale = 1.0f;

    private String cityName = "北京";
    private String currentSummary = "";
    private String details = "";
    private boolean isOffline;

    // 解析后的每日数据
    private final List<DailyItem> dailyItems = new ArrayList<>();
    // 解析后的逐小时数据
    private final List<HourlyItem> hourlyItems = new ArrayList<>();

    public static class DailyItem {
        public String dateStr;    // "10/1"
        public String sublabel;   // "昨", "今", "明"
        public String weatherDesc;// "晴"
        public int code;
        public int maxTemp;       // 23
        public int minTemp;       // 11
        public boolean isToday;
    }

    public static class HourlyItem {
        public String timeStr;    // "12:00"
        public String sublabel;   // "前", "现", "+1h"
        public String weatherDesc;// "多云"
        public int code;
        public int temp;          // 20
        public boolean isNow;
    }

    public interface OnModeChangeListener {
        void onModeChanged(int newMode);
    }

    private OnModeChangeListener modeChangeListener;

    public WeatherCardView(Context context) {
        super(context);
        init();
    }

    public WeatherCardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setClickable(true);
        setFocusable(true);
    }

    public void setOnModeChangeListener(OnModeChangeListener listener) {
        this.modeChangeListener = listener;
    }

    public int getCardMode() {
        return cardMode;
    }

    public void setCardMode(int mode) {
        if (this.cardMode != mode) {
            this.cardMode = mode;
            invalidate();
            if (modeChangeListener != null) {
                modeChangeListener.onModeChanged(mode);
            }
        }
    }

    public void toggleMode() {
        setCardMode(cardMode == MODE_DAILY ? MODE_HOURLY : MODE_DAILY);
    }

    public void setPanelAlpha(int percent) {
        this.panelAlphaPercent = Math.max(10, Math.min(100, percent));
        invalidate();
    }

    public void setTextColor(int color) {
        this.customTextColor = color;
        invalidate();
    }

    public void setTextBold(boolean bold) {
        this.customBold = bold;
        invalidate();
    }

    /** 卡片内文字缩放比例（1.0 为默认） */
    public void setTextScale(float scale) {
        this.textScale = Math.max(0.6f, Math.min(1.8f, scale));
        invalidate();
    }

    public void setCityName(String name) {
        this.cityName = (name != null && !name.trim().isEmpty()) ? name.trim() : "本地";
        invalidate();
    }

    /**
     * 更新天气数据并解析成卡片表格数据
     */
    public void updateWeatherData(String jsonStr, boolean offline) {
        this.isOffline = offline;
        parseJson(jsonStr);
        invalidate();
    }

    private void parseJson(String jsonStr) {
        dailyItems.clear();
        hourlyItems.clear();
        currentSummary = details = "";
        if (jsonStr == null || jsonStr.trim().isEmpty()) {
            return;
        }

        try {
            JSONObject root = new JSONObject(jsonStr);
            JSONObject current = root.optJSONObject("current");
            JSONObject daily = root.optJSONObject("daily");
            JSONObject hourly = root.optJSONObject("hourly");

            // 1. 顶部摘要解析
            if (current != null) {
                double temp = current.optDouble("temperature_2m", 0);
                double appTemp = current.optDouble("apparent_temperature", temp);
                int hum = current.optInt("relative_humidity_2m", 0);
                int code = current.optInt("weather_code", 0);

                currentSummary = WeatherManager.getWeatherDesc(code) + "  " + Math.round(temp) + "°";
                details = "体感 " + Math.round(appTemp) + "°   湿度 " + hum + "%";
            }

            // 2. 三日表格数据解析 (昨、今、明)
            if (daily != null) {
                JSONArray timeArr = daily.optJSONArray("time");
                JSONArray maxArr = daily.optJSONArray("temperature_2m_max");
                JSONArray minArr = daily.optJSONArray("temperature_2m_min");
                JSONArray codeArr = daily.optJSONArray("weather_code");

                String[] sublabels = new String[]{"昨", "今", "明", "后"};
                int count = (timeArr != null) ? Math.min(3, timeArr.length()) : 0;
                for (int i = 0; i < count; i++) {
                    DailyItem item = new DailyItem();
                    String tStr = timeArr.optString(i, "");
                    item.dateStr = formatMonthDay(tStr);
                    item.sublabel = (i < sublabels.length) ? sublabels[i] : "";
                    item.isToday = (i == 1);
                    int code = (codeArr != null) ? codeArr.optInt(i, 0) : 0;
                    item.weatherDesc = WeatherManager.getWeatherDesc(code);
                    item.code = code;
                    item.maxTemp = (maxArr != null) ? (int) Math.round(maxArr.optDouble(i, 0)) : 0;
                    item.minTemp = (minArr != null) ? (int) Math.round(minArr.optDouble(i, 0)) : 0;
                    dailyItems.add(item);
                }
            }

            // 3. 逐小时表格数据解析 (前一小时、现在、未来三小时)
            if (hourly != null) {
                JSONArray hTime = hourly.optJSONArray("time");
                JSONArray hTemp = hourly.optJSONArray("temperature_2m");
                JSONArray hCode = hourly.optJSONArray("weather_code");

                if (hTime != null && hTemp != null && hTime.length() >= 16) {
                    int nowIdx = 12;
                    String currTime = (current != null) ? current.optString("time", "") : "";
                    if (currTime.length() >= 13) {
                        String currPrefix = currTime.substring(0, 13);
                        for (int k = 0; k < hTime.length(); k++) {
                            if (hTime.optString(k, "").startsWith(currPrefix)) {
                                nowIdx = k;
                                break;
                            }
                        }
                    }

                    int[] offsets = new int[]{-1, 0, 1, 2, 3};
                    String[] subs = new String[]{"前", "现", "+1h", "+2h", "+3h"};
                    for (int o = 0; o < offsets.length; o++) {
                        int idx = nowIdx + offsets[o];
                        if (idx >= 0 && idx < hTime.length()) {
                            HourlyItem item = new HourlyItem();
                            String fullT = hTime.optString(idx, "");
                            item.timeStr = extractHourMinute(fullT);
                            item.sublabel = subs[o];
                            item.isNow = (offsets[o] == 0);
                            int c = (hCode != null) ? hCode.optInt(idx, 0) : 0;
                            item.weatherDesc = WeatherManager.getWeatherDesc(c);
                            item.code = c;
                            item.temp = (int) Math.round(hTemp.optDouble(idx, 0));
                            hourlyItems.add(item);
                        }
                    }
                }
            }

        } catch (Exception e) {
            isOffline = true;
        }
    }

    private String formatMonthDay(String dateStr) {
        if (dateStr == null || dateStr.length() < 10) return dateStr;
        try {
            String[] parts = dateStr.split("-");
            if (parts.length >= 3) {
                int m = Integer.parseInt(parts[1]);
                int d = Integer.parseInt(parts[2]);
                return m + "/" + d;
            }
        } catch (Exception ignored) { }
        return dateStr;
    }

    private String extractHourMinute(String isoTime) {
        if (isoTime == null) return "--:--";
        int tIdx = isoTime.indexOf('T');
        if (tIdx >= 0 && tIdx + 6 <= isoTime.length()) {
            return isoTime.substring(tIdx + 1, tIdx + 6);
        }
        return isoTime;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = getResources().getDisplayMetrics().density;
        int defWidth = Math.round(290 * density);
        int defHeight = Math.round(96 * density);

        int width = resolveSize(defWidth, widthMeasureSpec);
        int height = resolveSize(defHeight, heightMeasureSpec);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float u = Math.min(density, Math.min(w / 245f, h / 90f));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF10171D);
        paint.setAlpha(Math.round(255f * panelAlphaPercent / 100f));
        canvas.drawRoundRect(0, 0, w, h, 18 * density, 18 * density, paint);
        boolean daily = cardMode == MODE_DAILY;
        int count = daily ? dailyItems.size() : hourlyItems.size();
        if (count == 0 && currentSummary.isEmpty()) {
            drawIcon(canvas, 3, w / 2f, h * .33f, 27 * u, MINT);
            label(canvas, cityName + (isOffline ? "  ·  天气暂不可用" : "  ·  正在更新天气"),
                    w / 2f, h * .68f, w * .86f, 12 * u, SECONDARY, Paint.Align.CENTER);
            return;
        }

        float inset = 14 * u;
        float mid = h * .18f;
        float available = w - 2 * inset;
        label(canvas, cityName + "   " + currentSummary, inset, mid, available * .55f,
                13 * u, customTextColor, Paint.Align.LEFT);
        label(canvas, details, w - inset, mid, available * .42f, 10.5f * u, SECONDARY, Paint.Align.RIGHT);
        if (count == 0) {
            label(canvas, "暂无预报", w / 2f, h * .64f, available, 12 * u, SECONDARY, Paint.Align.CENTER);
            return;
        }
        float col = (w - 14 * u) / count;
        for (int i = 0; i < count; i++) {
            float x = 7 * u + (i + .5f) * col;
            boolean active;
            int code;
            String date, desc, temp;
            if (daily) {
                DailyItem item = dailyItems.get(i);
                active = item.isToday;
                code = item.code;
                date = item.sublabel + "天  " + item.dateStr;
                desc = item.weatherDesc;
                temp = item.minTemp + "° / " + item.maxTemp + "°";
            } else {
                HourlyItem item = hourlyItems.get(i);
                active = item.isNow;
                code = item.code;
                date = active ? "现在" : item.timeStr;
                desc = item.weatherDesc;
                temp = item.temp + "°";
            }
            if (active) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x147BE1C3);
                canvas.drawRoundRect(x - col * .49f, h * .33f, x + col * .49f, h * .95f,
                        11 * u, 11 * u, paint);
            }
            int accent = active ? MINT : SECONDARY;
            label(canvas, date, x, h * .445f, col * .88f, 10.5f * u, accent, Paint.Align.CENTER);
            float size = 16 * u;
            float y = h * .64f;
            if (daily || desc.length() <= 2) {
                float textW = Math.min(col * .9f - size - 3 * u,
                        desc.length() * 11 * u * Math.min(1.22f, textScale));
                float left = x - (size + 3 * u + textW) / 2;
                drawIcon(canvas, code, left + size / 2, y, size, accent);
                label(canvas, desc, left + size + 3 * u, y, textW, 11 * u, customTextColor, Paint.Align.LEFT);
            } else {
                drawIcon(canvas, code, x, y, size, accent);
            }
            label(canvas, temp, x, h * .835f, col * .9f, 12.5f * u,
                    active ? MINT : customTextColor, Paint.Align.CENTER);
        }
    }

    private void label(Canvas canvas, String text, float x, float y, float width, float size,
                       int color, Paint.Align align) {
        if (text.isEmpty() || width <= 0) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(align);
        paint.setFakeBoldText(customBold && color != SECONDARY);
        paint.setColor(color);
        paint.setTextSize(Math.min(size * textScale, getHeight() * .15f));
        float measured = paint.measureText(text);
        if (measured > width) paint.setTextSize(paint.getTextSize() * width / measured);
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    // 图标统一使用 24 × 24 坐标，避免设备字体或彩色表情影响夜间显示。
    private void drawIcon(Canvas c, int code, float x, float y, float size, int color) {
        c.save();
        c.translate(x - size / 2, y - size / 2);
        c.scale(size / 24, size / 24);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(1.85f);
        paint.setColor(color);
        if (code == 0) {
            c.drawCircle(12, 12, 5, paint);
            for (int i = 0; i < 8; i++) {
                c.drawLine(12, 1, 12, 3.5f, paint);
                c.rotate(45, 12, 12);
            }
        } else if (code == 45 || code == 48) {
            c.drawLine(3, 6, 17, 6, paint);
            c.drawLine(7, 12, 21, 12, paint);
            c.drawLine(3, 18, 17, 18, paint);
        } else {
            if (code == 1 || code == 2) {
                c.drawArc(3, 4, 12, 13, 150, 185, false, paint);
                c.drawLine(7, 1, 7, 2, paint);
                c.drawLine(1, 3, 2, 4, paint);
            }
            if (code < 45) c.translate(0, code < 3 ? 5 : 3);
            symbol.rewind();
            symbol.moveTo(6, 15);
            symbol.cubicTo(0, 15, 0, 7, 6, 7);
            symbol.cubicTo(8, 0, 18, 1, 18, 8);
            symbol.cubicTo(23.5f, 8, 23.5f, 15, 18, 15);
            symbol.close();
            c.drawPath(symbol, paint);
            if (code >= 95) {
                symbol.rewind();
                symbol.moveTo(12, 16);
                symbol.lineTo(10, 19);
                symbol.lineTo(14, 19);
                symbol.lineTo(12, 22);
                c.drawPath(symbol, paint);
            } else if ((code >= 71 && code <= 77) || code == 85 || code == 86) {
                c.drawPoint(7, 19, paint);
                c.drawPoint(12, 22, paint);
                c.drawPoint(17, 19, paint);
            } else if (code >= 51) {
                for (int i = 7; i <= 17; i += 5) c.drawLine(i, 18, i - 1, 21, paint);
            }
        }
        c.restore();
    }
}
