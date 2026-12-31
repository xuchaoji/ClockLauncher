package com.example.clocklauncher;

import android.util.JsonReader;
import android.util.JsonToken;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** All entry points, including local assets, go through the same bounded v1 parser. */
final class BoardSpec {
    static final int LIMIT = 65536;
    static final Set<String> LOCAL = new HashSet<>(Arrays.asList("battery", "ram", "storage", "cpuTemp", "download", "upload", "uptime"));
    final JSONObject root;
    final JSONArray pages, sources, metrics;
    final String raw;
    boolean hasServices;
    private final Set<String> ids = new HashSet<>();
    private final Set<String> bindings = new HashSet<>(LOCAL);

    static String read(InputStream input) throws Exception {
        if (input == null) throw new IllegalArgumentException("无法读取文件");
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) {
                check(out.size() + n <= LIMIT, "文件超过 64 KiB");
                out.write(buffer, 0, n);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    private static Object parse(JsonReader reader, int depth) throws Exception {
        check(depth <= 16, "嵌套过深");
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JSONObject obj = new JSONObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    check(!obj.has(key), "重复字段");
                    obj.put(key, parse(reader, depth + 1));
                }
                reader.endObject(); return obj;
            case BEGIN_ARRAY:
                JSONArray array = new JSONArray();
                reader.beginArray();
                while (reader.hasNext()) array.put(parse(reader, depth + 1));
                reader.endArray(); return array;
            case STRING: return reader.nextString();
            case NUMBER: return reader.nextDouble();
            case BOOLEAN: return reader.nextBoolean();
            case NULL: reader.nextNull(); return JSONObject.NULL;
            default: throw new IllegalArgumentException("无效的 JSON");
        }
    }

    static JSONObject object(String text) throws Exception {
        check(text != null && text.length() <= LIMIT && text.getBytes(StandardCharsets.UTF_8).length <= LIMIT, "配置超过 64 KiB");
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            Object root = parse(reader, 0);
            check(root instanceof JSONObject && reader.peek() == JsonToken.END_DOCUMENT, "需要单个 JSON 对象");
            return (JSONObject) root;
        }
    }

    static void url(String address) {
        URI uri = URI.create(address);
        String host = uri.getHost();
        check(address.length() <= 512 && address.startsWith("https://") && host != null &&
                host.matches("(?i)([a-z0-9][a-z0-9-]{0,62}\\.)+[a-z]{2,63}") &&
                uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null &&
                (uri.getPort() == -1 || uri.getPort() == 443) && !address.contains("\\"), "仅支持公开 HTTPS 域名，不含账号、查询或片段");
    }

    private static void keys(JSONObject obj, String... allowed) {
        java.util.Iterator<String> it = obj.keys();
        while (it.hasNext()) check(Arrays.asList(allowed).contains(it.next()), "存在不支持的字段");
    }
    private static String text(JSONObject obj, String key, int min, int max) {
        Object value = obj.opt(key);
        check(value instanceof String, key + " 应为文本");
        String str = (String) value;
        check(str.trim().length() >= min && str.codePointCount(0, str.length()) <= max, key + " 长度不符");
        return str;
    }
    private static int integer(JSONObject obj, String key, int min, int max) {
        Object value = obj.opt(key);
        check(value instanceof Number, key + " 应为整数");
        double n = ((Number)value).doubleValue();
        check(n == (int)n && n >= min && n <= max, key + " 超出范围");
        return (int)n;
    }
    private static JSONArray list(JSONObject obj, String key, int min, int max) {
        JSONArray a = obj.optJSONArray(key);
        if (min == 0 && !obj.has(key)) return new JSONArray();
        check(a != null && a.length() >= min && a.length() <= max, key + " 数量不符");
        return a;
    }
    private String id(JSONObject obj) {
        String key = text(obj, "id", 1, 32);
        check(key.matches("[A-Za-z][A-Za-z0-9_-]*") && ids.add(key), "标识符重复或无效");
        return key;
    }

    BoardSpec(String json) throws Exception {
        root = object(json);
        raw = json;
        keys(root, "schemaVersion", "name", "pages", "sources", "metrics");
        integer(root, "schemaVersion", 1, 1);
        text(root, "name", 1, 40);
        sources = list(root, "sources", 0, 8);
        metrics = list(root, "metrics", 0, 8);
        pages = list(root, "pages", 1, 5);
        Set<String> endpoints = new HashSet<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject s = sources.getJSONObject(i);
            keys(s, "id", "url", "interval");
            endpoints.add(id(s));
            url(text(s, "url", 1, 512));
            integer(s, "interval", 15, 3600);
        }
        for (int i = 0; i < metrics.length(); i++) {
            JSONObject m = metrics.getJSONObject(i);
            keys(m, "id", "source", "path");
            check(bindings.add(id(m)) && endpoints.contains(text(m, "source", 1, 32)), "指标重复或找不到数据源");
            check(text(m, "path", 1, 256).matches("\\$(\\.[a-zA-Z0-9_]+){1,6}"), "字段路径应为 $.field.name");
        }
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.getJSONObject(i);
            keys(page, "id", "title", "widgets");
            id(page); text(page, "title", 1, 40);
            boolean[][] grid = new boolean[12][12];
            JSONArray widgets = list(page, "widgets", 1, 24);
            for (int j = 0; j < widgets.length(); j++) widget(widgets.getJSONObject(j), grid);
        }
    }

    private void widget(JSONObject w, boolean[][] grid) throws Exception {
        keys(w, "type", "title", "value", "metric", "unit", "max", "color", "position", "action");
        text(w, "title", 1, 40);
        String type = text(w, "type", 1, 12);
        check(type.matches("clock|text|metric|status|lineChart|progress|serviceList"), "未知组件");
        boolean services = type.equals("serviceList");
        hasServices |= services;
        if (services) keys(w, "type", "title", "position", "color", "action");
        if (type.equals("text") || w.has("value")) text(w, "value", 1, 120);
        if ((!type.equals("text") && !type.equals("clock") && !services) || w.has("metric"))
            check(bindings.contains(text(w, "metric", 1, 32)), "指标未定义");
        if (w.has("unit")) text(w, "unit", 0, 12);
        if (w.has("color")) check(text(w, "color", 7, 7).matches("#[0-9a-fA-F]{6}"), "颜色需为 #RRGGBB");
        if (w.has("action")) check(text(w, "action", 1, 10).matches("refresh|clock|next"), "未授权的动作");
        if (w.has("max")) check(w.opt("max") instanceof Number && w.getDouble("max") > 0 && w.getDouble("max") <= 1e12, "量程无效");
        JSONObject pos = w.getJSONObject("position");
        keys(pos, "x", "y", "w", "h");
        int x = integer(pos, "x", 0, 10), y = integer(pos, "y", 0, 10);
        int width = integer(pos, "w", 2, 12 - x), height = integer(pos, "h", 2, 12 - y);
        if (services) check(width >= 6 && height >= 6, "服务列表最小为 6 × 6");
        for (int col = x; col < x + width; col++) for (int row = y; row < y + height; row++) {
            check(!grid[col][row], "组件位置重叠");
            grid[col][row] = true;
        }
    }
}
