package com.example.clocklauncher;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import okhttp3.Call;

/** Phone is the final approval point. No imported JSON executes in the editor. */
public final class BoardActivity extends Activity {
    private static final int OPEN = 51, SAVE = 52, BIND = 53;
    private static final String SERVICES = "services";
    private ServiceHub serviceHub;
    private TextView connection, intervalLabel, preview;
    private final Runnable serviceListener = this::updateConnection;
    static void openServices(Context context) {
        context.startActivity(new Intent(context, BoardActivity.class).putExtra(SERVICES, true));
    }
    private static final Executor IO = Executors.newFixedThreadPool(2);
    private static final String LOCAL = "file:///android_asset/studio/index.html#local";
    private SharedPreferences prefs;
    private LinearLayout menu;
    private WebView studio;
    private StudioServer server;
    private AlertDialog pairing, confirm;
    private Call download;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stopServer;
    private String exporting;
    static SharedPreferences store(Context c) { return c.getSharedPreferences("boards_v1", MODE_PRIVATE); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private boolean live() { return !isFinishing() && !isDestroyed(); }
    private void notice(String s) { if (live()) Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private String asset(String file) throws Exception { return BoardSpec.read(getAssets().open("templates/" + file)); }
    private String current() throws Exception {
        String saved = prefs.getString("current", "");
        return saved.isEmpty() ? asset("official/system-overview.json") : saved;
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = store(this);
        getWindow().setStatusBarColor(DrawerUi.BG);
        getWindow().setNavigationBarColor(DrawerUi.BG);
        if (state != null) exporting = state.getString("exporting");
        if (getIntent().getBooleanExtra(SERVICES,false)) {
            serviceHub = new ServiceHub(this);
            serviceHub.listen(serviceListener,true);
        }
        showMenu();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("exporting", exporting);
    }
    private TextView row(String text, Runnable action) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(action == null ? DrawerUi.MINT : DrawerUi.TEXT);
        label.setTextSize(action == null ? 14 : 16);
        label.setPadding(dp(16),dp(14),dp(16),dp(14));
        if (action != null) {
            label.setBackground(DrawerUi.feedback(DrawerUi.PANEL, dp(16)));
            label.setOnClickListener(v -> action.run());
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin = dp(6);
        menu.addView(label,lp);
        return label;
    }
    private void content(View view) {
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(DrawerUi.BG);
        host.setFitsSystemWindows(true);
        host.addView(view);
        setContentView(host);
    }
    private void showMenu() {
        ScrollView scroll = new ScrollView(this);
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(18),dp(12),dp(18),dp(24));
        scroll.addView(menu);
        content(scroll);
        if (serviceHub != null) {
            showServiceSettings();
            return;
        }
        row("‹    看板中心", this::finish);
        String raw = prefs.getString("current", "");
        String title = "未启用 · 选择模板或创建看板";
        if (!raw.isEmpty()) try { title = new BoardSpec(raw).root.optString("name") + (ServiceHub.pageEnabled(this) ? "  ·  服务监控后继续左滑" : "  ·  仪表盘后继续左滑"); }
        catch (Exception e) { title = "配置不可用，请恢复或重新导入"; }
        row(title, null);
        row("在手机上编辑", this::edit);
        row("局域网远程编辑  ·  10 分钟", this::remote);
        row("服务数据源  ·  " + (ServiceBinding.exists(this) ? "已绑定" : "未绑定"), this::manageBinding);
        row("内置模板", null);
        try {
            JSONArray templates = new JSONObject(asset("catalog.json")).getJSONArray("templates");
            for (int i = 0; i < templates.length(); i++) {
                JSONObject item = templates.getJSONObject(i);
                String file = item.getString("config");
                row(item.getString("name"), () -> {
                    try { review(asset(file)); } catch (Exception e) { notice("无法读取模板"); }
                });
            }
        } catch (Exception e) { notice("模板目录不可用"); }
        row("导入与备份", null);
        row("从文件导入", () -> pick(false));
        row("粘贴 JSON", () -> input(false));
        row("从 HTTPS 地址导入", () -> input(true));
        String subscription = prefs.getString("subscription", "");
        if (!subscription.isEmpty()) {
            row("已订阅 · " + Uri.parse(subscription).getHost(), null);
            String candidate = prefs.getString("candidate", "");
            if (!candidate.isEmpty()) row("检查待确认的更新", () -> review(candidate, subscription));
            row("立即检查更新", () -> fetch(subscription, true));
            row("取消订阅并保留本地看板", () -> {
                prefs.edit().remove("subscription").remove("candidate").apply();
                showMenu();
            });
        }
        if (!raw.isEmpty()) {
            row("导出当前看板", () -> pick(true));
            row("停用自定义页面", () -> apply(""));
        }
        String backup = prefs.getString("previous", "");
        if (!backup.isEmpty()) row("恢复上一份看板", () -> review(backup));
    }
    private void input(boolean url) {
        EditText edit = new EditText(this);
        edit.setHint(url ? "https://example.org/dashboard.json" : "粘贴完整 JSON");
        edit.setMaxLines(7);
        edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(BoardSpec.LIMIT + 1)});
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(url ? "仅下载配置，确认前不会连接数据源" : "导入看板")
                .setView(edit).setNegativeButton("取消",null).setPositiveButton(url ? "下载一次" : "预览", (d,w) -> {
                    String value = edit.getText().toString().trim();
                    if (!url) { review(value); return; }
                    fetch(value, false);
                });
        if (url) dialog.setNeutralButton("订阅", (d,w) -> fetch(edit.getText().toString().trim(), true));
        dialog.show();
    }
    private void fetch(String value, boolean subscribe) {
        try {
            if (download != null) download.cancel();
            Call call = BoardHttp.request(value);
            download = call;
            IO.execute(() -> {
                try {
                    String raw = BoardHttp.read(call);
                    main.post(() -> { if (download == call && live()) review(raw, subscribe ? value : ""); });
                } catch (Exception e) { main.post(() -> { if (download == call) notice("下载失败，请检查公网地址与证书"); }); }
            });
        } catch (Exception e) { notice("需要公开 HTTPS 域名，不接受账号、参数或锚点"); }
    }

    static void checkSubscription(Context context) {
        SharedPreferences prefs = store(context.getApplicationContext());
        String url = prefs.getString("subscription", "");
        long now = System.currentTimeMillis();
        if (url.isEmpty() || now - prefs.getLong("checked", 0) < 3600000L) return;
        prefs.edit().putLong("checked",now).apply();
        IO.execute(() -> {
            try {
                String raw = BoardHttp.read(BoardHttp.request(url));
                new BoardSpec(raw);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (url.equals(prefs.getString("subscription", ""))) {
                        prefs.edit().putString("candidate",raw.equals(prefs.getString("current", "")) ? "" : raw).apply();
                    }
                });
            } catch (Exception ignored) { /* Never replace the last confirmed version on failure. */ }
        });
    }
    private void showServiceSettings() {
        row("‹    服务监控", this::finish).setTextSize(18);
        boolean bound = ServiceBinding.exists(this);
        connection = row("",null);
        connection.setBackground(DrawerUi.rounded(0xFF101D21,dp(16)));
        Switch enabled = new Switch(this);
        enabled.setText("显示独立监控页");
        enabled.setTextSize(16);
        enabled.setTextColor(DrawerUi.TEXT);
        enabled.setChecked(ServiceHub.pageEnabled(this));
        enabled.setPadding(dp(16),dp(14),dp(16),dp(14));
        enabled.setBackground(DrawerUi.feedback(DrawerUi.PANEL,dp(16)));
        enabled.setThumbTintList(android.content.res.ColorStateList.valueOf(DrawerUi.MINT));
        enabled.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked},new int[0]},new int[]{0xFF377C70,0xFF40505C}));
        menu.addView(enabled,new LinearLayout.LayoutParams(-1,-2));
        TextView note = row("开启后从时钟左滑两次进入，不替换自定义看板。亮屏且桌面在前台才会轮询。",null);
        note.setTextColor(DrawerUi.DIM);
        note.setTextSize(13);
        preview = row("查看服务监控页  ›", () -> {
            prefs.edit().putBoolean("previewServices",true).apply();
            finish();
        });
        preview.setVisibility(enabled.isChecked() ? View.VISIBLE : View.GONE);
        enabled.setOnCheckedChangeListener((v,checked) -> {
            prefs.edit().putBoolean(ServiceHub.PAGE,checked).apply();
            preview.setVisibility(checked ? View.VISIBLE : View.GONE);
        });
        intervalLabel = row("刷新间隔    " + ServiceHub.interval(this) + " 秒", this::chooseInterval);
        if (bound) row("检测连接", this::restartServiceCheck);
        row(bound ? "更换配对文件" : "绑定服务数据源", this::pickBinding);
        if (bound) row("解除绑定", this::forgetBinding).setTextColor(0xFFFFAB9C);
        else row("请先运行只读 Exporter，再导入它生成的 pair.json。仅接受本机或私网固定地址，配对信息不会随看板导出。",null).setTextColor(DrawerUi.DIM);
        updateConnection();
    }
    private void chooseInterval() {
        int[] choices = ServiceHub.INTERVALS;
        String[] labels = new String[choices.length];
        int selected = 0;
        for (int i=0;i<choices.length;i++) {
            labels[i] = choices[i] + " 秒";
            if (choices[i] == ServiceHub.interval(this)) selected = i;
        }
        DrawerUi.show(DrawerUi.dialog(this).setTitle("刷新间隔").setSingleChoiceItems(labels,selected,(d,index) -> {
            prefs.edit().putInt(ServiceHub.INTERVAL,choices[index]).apply();
            intervalLabel.setText("刷新间隔    " + labels[index]);
            serviceHub.reschedule();
            d.dismiss();
        }).setNegativeButton("取消",null).create(),DrawerUi.PANEL);
    }
    private void updateConnection() {
        if (connection == null) return;
        ServiceHub.Snapshot data = serviceHub.snapshot;
        boolean bound = ServiceBinding.exists(this);
        String state = !bound ? "未绑定" : serviceHub.error;
        if (state == null && data != null) {
            int healthy = 0;
            long now = ServiceHub.now();
            boolean stale = now-data.generated > 60 || data.generated > now+30;
            for (ServiceHub.Entry item : data.entries) if ("healthy".equals(item.state(now,stale))) healthy++;
            state = stale ? "数据已过期" : "已连接  ·  " + healthy + " / " + data.entries.size() + " 正常  ·  " + serviceHub.latency + " ms";
        }
        String when = data == null ? "—" : android.text.format.DateFormat.format("MM-dd HH:mm:ss",data.generated*1000).toString();
        String endpoint = serviceHub.endpoint();
        connection.setText(state + "\n最近更新    " + when + (endpoint.isEmpty() ? "" : "\n" + endpoint));
        connection.setLineSpacing(dp(4),1);
        connection.setTextColor(!bound ? DrawerUi.DIM : serviceHub.failures > 0 ? 0xFFFFBE79 : DrawerUi.MINT);
    }
    private void restartServiceCheck() {
        if (serviceHub == null) return;
        serviceHub.setActive(false);
        if (resumed) serviceHub.setActive(true);
    }
    private boolean resumed;
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (serviceHub != null) serviceHub.setActive(true);
    }
    @Override protected void onPause() {
        resumed = false;
        if (serviceHub != null) serviceHub.setActive(false);
        super.onPause();
    }
    private void pickBinding() {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),BIND); }
        catch (ActivityNotFoundException e) { notice("未找到文件管理器"); }
    }
    private void forgetBinding() {
        new AlertDialog.Builder(this).setTitle("清除手机上的配对信息？").setMessage("不会删除看板或停止 Exporter。")
                .setPositiveButton("清除", (a,b) -> {
                    if (serviceHub != null) serviceHub.setActive(false);
                    IO.execute(() -> {
                        try { ServiceBinding.forget(this); main.post(() -> { if (live()) { showMenu(); restartServiceCheck(); } }); }
                        catch (Exception e) { main.post(() -> { if (live()) { notice("清除失败"); restartServiceCheck(); } }); }
                    });
                }).setNegativeButton("取消",null).show();
    }
    private void manageBinding() {
        boolean bound = ServiceBinding.exists(this);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("只读服务数据源")
                .setMessage("选择可信 Exporter 生成的 pair.json。仅支持本机或私网固定 IP，绑定独立于模板，凭据不会导出。使用服务列表时，亮屏且桌面在前台才会每 " + ServiceHub.interval(this) + " 秒更新。")
                .setNegativeButton("取消",null)
                .setPositiveButton(bound ? "更换文件" : "选择文件", (d,w) -> pickBinding());
        if (bound) dialog.setNeutralButton("解除绑定", (d,w) -> forgetBinding());
        dialog.show();
    }
    private void approveBinding(ServiceBinding source) {
        if (!live()) return;
        new AlertDialog.Builder(this).setTitle("核对地址与证书指纹")
                .setMessage(source.url + "\n\nSHA-256\n" + source.fingerprint + "\n\n请与受信任的提供器核对。确认后向此地址发送配对凭据，验证成功才保存。")
                .setNegativeButton("取消",null).setPositiveButton("验证并绑定", (d,w) -> {
                    AlertDialog wait = new AlertDialog.Builder(this).setMessage("正在验证服务…").setCancelable(false).show();
                    IO.execute(() -> {
                        try {
                            new ServiceHub.Snapshot(BoardHttp.read(source.request(source.client())));
                            source.save(this);
                            main.post(() -> { if (live()) { wait.dismiss(); showMenu(); restartServiceCheck(); notice("已绑定服务数据源"); } });
                        } catch (Exception e) {
                            main.post(() -> { if (live()) { wait.dismiss(); notice("未绑定，请检查连接、证书、配对文件和设备时间"); } });
                        }
                    });
                }).show();
    }
    private void pick(boolean save) {
        Intent intent = new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE).setType(save ? "application/json" : "*/*");
        if (save) {
            exporting = prefs.getString("current", "");
            intent.putExtra(Intent.EXTRA_TITLE, "dashboard.json");
        }
        try { startActivityForResult(intent, save ? SAVE : OPEN); }
        catch (ActivityNotFoundException e) { notice("未找到文件管理器"); }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code,result,data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) { notice("请选择文档提供方中的文件"); return; }
        String outgoing = exporting;
        IO.execute(() -> {
            try {
                if (code == BIND) {
                    ServiceBinding source = new ServiceBinding(BoardSpec.read(getContentResolver().openInputStream(uri)));
                    main.post(() -> approveBinding(source));
                } else if (code == OPEN) {
                    String raw = BoardSpec.read(getContentResolver().openInputStream(uri));
                    main.post(() -> review(raw));
                } else if (code == SAVE && outgoing != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri,"wt")) {
                        if (out == null) throw new IOException();
                        out.write(outgoing.getBytes(StandardCharsets.UTF_8));
                    }
                    main.post(() -> notice("已导出，请留意配置内的地址与文本"));
                }
            } catch (Exception e) { main.post(() -> notice("文件读写失败，需为 64 KiB 以内 UTF-8 文档")); }
        });
    }
    private void review(String json) {
        review(json, "");
    }
    private void review(String json, String subscription) {
        if (!live() || confirm != null && confirm.isShowing()) return;
        try {
            BoardSpec spec = new BoardSpec(json);
            StringBuilder info = new StringBuilder("将替换自定义页面，不影响原时钟和系统仪表盘。\n");
            if (spec.hasServices) info.append("包含服务列表：使用手机单独绑定的数据源，桌面前台每 ").append(ServiceHub.interval(this)).append(" 秒更新。\n");
            if (!subscription.isEmpty()) info.append("订阅：").append(URIText(subscription)).append("\n桌面前台每小时检查一次，在看板中心确认后更新。\n");
            else if (prefs.contains("subscription")) info.append("本地替换将取消原订阅。\n");
            for (int i = 0; i < spec.pages.length(); i++) {
                JSONObject p = spec.pages.getJSONObject(i);
                info.append("\n").append(i+1).append(" · ").append(p.getString("title")).append("\n");
                JSONArray widgets = p.getJSONArray("widgets");
                for (int j = 0; j < widgets.length(); j++) {
                    JSONObject widget = widgets.getJSONObject(j);
                    info.append("  ").append(widget.getString("title")).append("  ·  ").append(widget.optString("metric",widget.optString("type")));
                    if (widget.has("action")) info.append("  → ").append(widget.getString("action"));
                    info.append("\n");
                }
            }
            if (spec.sources.length() > 0) info.append("\n允许页面可见时访问以下地址？请确认域名和路径。\n");
            for (int i = 0; i < spec.sources.length(); i++) {
                JSONObject source = spec.sources.getJSONObject(i);
                info.append("\nGET  ·  ").append(source.getInt("interval")).append(" 秒\n").append(URIText(source.getString("url"))).append("\n");
            }
            confirm = new AlertDialog.Builder(this).setTitle(spec.root.getString("name")).setMessage(info.toString())
                    .setNegativeButton("取消", null).setPositiveButton(spec.sources.length() > 0 ? "授权并应用" : "应用", (d,w) -> apply(json, subscription)).show();
        } catch (Exception e) { notice(e instanceof IllegalArgumentException && e.getCause() == null ? "无法应用：" + e.getMessage() : "无效的看板 JSON，请检查版本、类型和字段"); }
    }
    private static String URIText(String address) { return java.net.URI.create(address).toASCIIString(); }
    private void apply(String raw) {
        apply(raw, "");
    }
    private void apply(String raw, String subscription) {
        String old = prefs.getString("current", "");
        SharedPreferences.Editor save = prefs.edit().putString("current", raw).putBoolean("preview", !raw.isEmpty());
        save.remove("candidate").putLong("checked", System.currentTimeMillis());
        if (subscription.isEmpty()) save.remove("subscription"); else save.putString("subscription", subscription);
        if (!old.isEmpty() && !old.equals(raw)) save.putString("previous", old);
        if (!save.commit()) { prefs.edit().putString("current", old).remove("preview").apply(); notice("保存失败"); return; }
        finish();
    }
    @SuppressLint("SetJavaScriptEnabled") private void edit() {
        final String initial;
        try { initial = current(); } catch (Exception e) { notice("模板不可用"); return; }
        WebView web = new WebView(this);
        studio = web;
        web.setBackgroundColor(DrawerUi.BG);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String path = r.getUrl().toString().split("#",2)[0];
                if (path.matches("file:///android_asset/studio/(index\\.html|app\\.js|style\\.css)")) return null;
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }
        });
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public String load() { return initial; }
            @JavascriptInterface public void publish(String raw) { main.post(() -> { if (web == studio) review(raw); }); }
        }, "Phone");
        content(web);
        web.loadUrl(LOCAL);
    }
    private void remote() {
        new AlertDialog.Builder(this).setTitle("开启局域网编辑？")
                .setMessage("仅在可信 Wi-Fi 下使用。配对后浏览器可读取当前看板中的地址和文本，并向手机提交新配置。手机确认前不会生效。离开本页将关闭服务。")
                .setNegativeButton("取消", null).setPositiveButton("开启", (d,w) -> startServer()).show();
    }
    private void startServer() {
        final String initial;
        try { initial = current(); } catch (Exception e) { notice("模板不可用"); return; }
        final StudioServer session = new StudioServer(this, initial, this::review);
        server = session;
        pairing = new AlertDialog.Builder(this).setTitle("局域网编辑").setMessage("正在准备临时证书…")
                .setNegativeButton("关闭服务", null).create();
        pairing.setOnDismissListener(d -> { if (session == server) stopServer(); });
        pairing.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        pairing.show();
        IO.execute(() -> {
            try {
                String text = session.start();
                main.post(() -> {
                    if (live() && server == session) {
                        pairing.setMessage(text);
                        main.postDelayed(timeout, 600000L);
                    }
                });
            } catch (Exception e) {
                main.post(() -> { if (server == session) {
                    stopServer();
                    notice("启动失败，请检查 Wi-Fi 和系统密钥库：" + e.getClass().getSimpleName());
                }});
            }
        });
    }
    private void stopServer() {
        main.removeCallbacks(timeout);
        StudioServer old = server;
        server = null;
        if (old != null) {
            if (pairing != null) pairing.dismiss();
            if (confirm != null) confirm.dismiss();
            old.close();
        }
    }
    private void destroyEditor() {
        if (studio == null) return;
        ((ViewGroup)studio.getParent()).removeView(studio);
        studio.removeJavascriptInterface("Phone");
        studio.destroy();
        studio = null;
    }
    @Override public void onBackPressed() {
        if (studio == null) super.onBackPressed();
        else { destroyEditor(); showMenu(); }
    }
    @Override protected void onStop() {
        stopServer();
        super.onStop();
    }
    @Override protected void onDestroy() {
        stopServer();
        if (download != null) download.cancel();
        destroyEditor();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
