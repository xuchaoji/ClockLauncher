package com.example.clocklauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.content.res.ColorStateList;
import android.view.inputmethod.EditorInfo;
import com.example.clocklauncher.DrawerUi.Icon;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.util.LruCache;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 现代全量应用抽屉：
 * 1. 自动扫描全量可启动应用，中文拼音/拼音首字母/英文智能排序
 * 2. 顶部实时搜索过滤栏 + 快捷返回时钟按钮
 * 3. 响应式自适应网格展示 (竖屏4列，横屏6-7列)
 * 4. 支持点击快速启动、长按呼出应用管理（系统详情、卸载、复制包名）
 * 5. 顶部快捷栏支持一键直达“系统设置”、“设为默认桌面”与“待机时钟设置”
 */
public class AppDrawerView extends LinearLayout {
    public interface OnDrawerActionListener {
        void onBackToClock();
        void onOpenSettings();
        void onSetDefaultLauncher();
    }

    public static class AppItem {
        public String label;
        public String packageName;
        public String activityName;
        public ComponentName component;
        public Intent launchIntent;
        public boolean isSystemApp;
        public String searchKey;
    }

    private EditText searchEdit;
    private TextView countView;
    private View btnClearSearch;
    private RecyclerView recyclerView;
    private ProgressBar loadingBar;
    private TextView emptyView;

    private final List<AppItem> allApps = new ArrayList<>();
    private final List<AppItem> filteredApps = new ArrayList<>();
    private AppAdapter adapter;
    private GridLayoutManager gridLayoutManager;

    private ExecutorService executor;
    private boolean pageActive = true;
    private int generation;
    // 缓存只保存缩放后的像素，不持有系统包资源、Drawable 回调或 Activity。
    private final LruCache<ComponentName, Bitmap> icons = new LruCache<ComponentName, Bitmap>(3 * 1024 * 1024) {
        @Override protected int sizeOf(ComponentName key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private OnDrawerActionListener actionListener;

    /** 状态栏高度（像素）；应用列表页会显示状态栏，头部需按此留出让位空间。 */
    private int statusBarInset = 0;
    private LinearLayout headerContainer;

    /**
     * 设置状态栏让位高度。应用列表页显示状态栏时，头部内容需要下移，
     * 否则搜索框会被状态栏压住。
     */
    public void setStatusBarInset(int insetPx) {
        this.statusBarInset = Math.max(0, insetPx);
        if (headerContainer != null) {
            headerContainer.setPadding(dp(10), statusBarInset + dp(8), dp(10), dp(2));
        }
    }

    public AppDrawerView(@NonNull Context context) {
        this(context, null);
    }

    public AppDrawerView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AppDrawerView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    public void setOnDrawerActionListener(OnDrawerActionListener listener) {
        this.actionListener = listener;
    }

    private void init() {
        setOrientation(VERTICAL);
        setBackgroundColor(DrawerUi.BG); // 现代极简深色桌面背景

        buildHeader();
        buildContent();
    }

    private View action(Icon icon, String label, OnClickListener listener) {
        View view = DrawerUi.icon(getContext(), icon, DrawerUi.TEXT, 23);
        view.setContentDescription(label);
        view.setBackground(DrawerUi.feedback(Color.TRANSPARENT, dp(24)));
        view.setOnClickListener(listener);
        view.setFocusable(true);
        return view;
    }

    private void buildHeader() {
        headerContainer = new LinearLayout(getContext());
        headerContainer.setOrientation(VERTICAL);
        setStatusBarInset(statusBarInset);
        LinearLayout searchRow = new LinearLayout(getContext());
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.addView(action(Icon.BACK, "返回时钟", v -> {
            hideKeyboard();
            if (actionListener != null) actionListener.onBackToClock();
        }), new LayoutParams(dp(48), dp(48)));

        LinearLayout search = new LinearLayout(getContext());
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setBackground(DrawerUi.rounded(DrawerUi.PANEL, dp(24)));
        search.setMinimumHeight(dp(48));
        search.addView(DrawerUi.icon(getContext(), Icon.SEARCH, DrawerUi.DIM, 20),
                new LayoutParams(dp(44), dp(48)));
        searchEdit = new EditText(getContext());
        searchEdit.setHint("搜索应用");
        searchEdit.setHintTextColor(DrawerUi.DIM);
        searchEdit.setTextColor(DrawerUi.TEXT);
        searchEdit.setTextSize(15);
        searchEdit.setBackground(null);
        searchEdit.setSingleLine(true);
        searchEdit.setPadding(0, dp(6), dp(6), dp(6));
        searchEdit.setMinimumHeight(dp(48));
        searchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchEdit.setOnEditorActionListener((v, id, event) -> {
            if (id != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        search.addView(searchEdit, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        btnClearSearch = action(Icon.CLEAR, "清除搜索", v -> searchEdit.setText(""));
        btnClearSearch.setVisibility(GONE);
        search.addView(btnClearSearch, new LayoutParams(dp(48), dp(48)));
        searchRow.addView(search, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(action(Icon.CONTROLS, "快捷菜单", v -> {
            hideKeyboard();
            showQuickMenu();
        }), new LayoutParams(dp(48), dp(48)));
        headerContainer.addView(searchRow);

        LinearLayout subRow = new LinearLayout(getContext());
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        subRow.setPadding(dp(12), 0, dp(4), 0);
        countView = new TextView(getContext());
        countView.setText("正在读取应用…");
        countView.setTextColor(DrawerUi.DIM);
        countView.setTextSize(13);
        subRow.addView(countView, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView home = new TextView(getContext());
        home.setText("默认桌面");
        home.setTextSize(13);
        home.setTextColor(DrawerUi.MINT);
        home.setGravity(Gravity.CENTER);
        home.setMinHeight(dp(48));
        home.setPadding(dp(8), 0, dp(8), 0);
        home.setBackground(DrawerUi.feedback(Color.TRANSPARENT, dp(14)));
        home.setOnClickListener(v -> {
            hideKeyboard();
            if (actionListener != null) actionListener.onSetDefaultLauncher();
        });
        subRow.addView(home);
        headerContainer.addView(subRow);
        addView(headerContainer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String query = s.toString().trim();
                btnClearSearch.setVisibility(TextUtils.isEmpty(query) ? GONE : VISIBLE);
                filterApps(query);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
    }

    private void buildContent() {
        FrameLayout contentContainer = new FrameLayout(getContext());

        recyclerView = new RecyclerView(getContext());
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(dp(10), 0, dp(10), dp(36));
        int initialSpan = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 6 : 4;
        gridLayoutManager = new GridLayoutManager(getContext(), initialSpan);
        recyclerView.setLayoutManager(gridLayoutManager);

        adapter = new AppAdapter();
        recyclerView.setAdapter(adapter);
        contentContainer.addView(recyclerView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        loadingBar = new ProgressBar(getContext());
        loadingBar.setIndeterminateTintList(ColorStateList.valueOf(DrawerUi.MINT));
        FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(
                dp(48), dp(48), Gravity.CENTER);
        contentContainer.addView(loadingBar, pbLp);

        emptyView = new TextView(getContext());
        emptyView.setText("未找到匹配的应用");
        emptyView.setTextColor(DrawerUi.DIM);
        emptyView.setTextSize(15);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(GONE);
        contentContainer.addView(emptyView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        addView(contentContainer, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.0f));
    }

    // ViewPager 的相邻页面可能仍然附着，单靠 onDetached 无法释放可见行。
    public void setPageActive(boolean active) {
        if (pageActive == active) return;
        pageActive = active;
        if (active && isAttachedToWindow()) loadInstalledApps();
        else releaseDrawer();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (pageActive) loadInstalledApps();
    }

    @Override protected void onDetachedFromWindow() {
        releaseDrawer();
        super.onDetachedFromWindow();
    }

    private void releaseDrawer() {
        generation++;
        if (executor != null) executor.shutdownNow();
        executor = null;
        mainHandler.removeCallbacksAndMessages(null);
        recyclerView.setAdapter(null);
        icons.evictAll();
        allApps.clear();
        filteredApps.clear();
        loadingBar.setVisibility(GONE);
        emptyView.setVisibility(GONE);
    }

    public void loadInstalledApps() {
        if (!pageActive || !isAttachedToWindow()) return;
        releaseDrawer();
        int token = generation;
        executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "ClockApps"));
        recyclerView.setAdapter(adapter);
        countView.setText("正在读取应用…");
        loadingBar.setVisibility(VISIBLE);
        PackageManager pm = getContext().getApplicationContext().getPackageManager();
        String myPkg = getContext().getPackageName();
        executor.execute(() -> {
            try {
                List<AppItem> list = queryApps(pm, myPkg);
                mainHandler.post(() -> {
                    if (generation != token) return;
                    allApps.addAll(list);
                    emptyView.setText("未找到匹配的应用");
                    filterApps(searchEdit.getText().toString().trim());
                    loadingBar.setVisibility(GONE);
                });
            } catch (RuntimeException error) {
                Log.w("ClockApps", "读取应用列表失败", error);
                mainHandler.post(() -> {
                    if (generation != token) return;
                    loadingBar.setVisibility(GONE);
                    countView.setText("读取失败");
                    emptyView.setText("请在快捷菜单中刷新应用列表");
                    emptyView.setVisibility(VISIBLE);
                });
            }
        });
    }

    private static List<AppItem> queryApps(PackageManager pm, String myPkg) {
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> resolveInfos = pm.queryIntentActivities(mainIntent, 0);
        List<AppItem> list = new ArrayList<>();

        for (ResolveInfo ri : resolveInfos) {
            if (Thread.currentThread().isInterrupted()) break;
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(myPkg)) continue; // 过滤自身桌面入口，避免递归套娃

            AppItem item = new AppItem();
            item.packageName = pkg;
            item.activityName = ri.activityInfo.name;
            CharSequence labelCs = ri.loadLabel(pm);
            item.label = (labelCs != null && labelCs.length() > 0) ? labelCs.toString() : pkg;
            item.component = new ComponentName(pkg, item.activityName);
            item.launchIntent = Intent.makeMainActivity(item.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            item.isSystemApp = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            item.searchKey = item.label.toLowerCase(Locale.getDefault()) + " " + pkg.toLowerCase(Locale.getDefault());
            list.add(item);
        }

        // 中文汉字拼音排序
        Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(list, (a, b) -> collator.compare(a.label, b.label));

        return list;
    }

    private static Bitmap renderIcon(PackageManager pm, ComponentName component, int size) {
        Drawable icon;
        try {
            icon = pm.getActivityIcon(component);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            icon = pm.getDefaultActivityIcon();
        }
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int w = Math.max(1, icon.getIntrinsicWidth());
        int h = Math.max(1, icon.getIntrinsicHeight());
        float scale = size / (float) Math.max(w, h);
        int x = (size - Math.round(w * scale)) / 2;
        int y = (size - Math.round(h * scale)) / 2;
        icon.setBounds(x, y, size - x, size - y);
        icon.draw(new Canvas(bitmap));
        return bitmap;
    }

    private void bindIcon(AppViewHolder holder, AppItem app) {
        holder.cancelIcon();
        holder.bound = app;
        Bitmap cached = icons.get(app.component);
        if (cached != null) {
            holder.iconView.setImageBitmap(cached);
            return;
        }
        if (executor == null) return;
        int token = generation;
        int size = dp(50);
        PackageManager pm = getContext().getApplicationContext().getPackageManager();
        holder.job = executor.submit(() -> {
            Bitmap bitmap;
            try {
                bitmap = renderIcon(pm, app.component, size);
            } catch (RuntimeException e) {
                Log.w("ClockApps", "图标不可用: " + app.packageName, e);
                mainHandler.post(() -> {
                    if (generation == token && holder.bound == app) {
                        holder.iconView.setImageResource(android.R.drawable.sym_def_app_icon);
                    }
                });
                return;
            }
            mainHandler.post(() -> {
                if (generation != token || holder.bound != app) return;
                icons.put(app.component, bitmap);
                holder.iconView.setImageBitmap(bitmap);
            });
        });
    }

    private void filterApps(String query) {
        filteredApps.clear();
        if (TextUtils.isEmpty(query)) {
            filteredApps.addAll(allApps);
            countView.setText(String.format(Locale.getDefault(), "全部应用 · %d", allApps.size()));
        } else {
            String lower = query.toLowerCase(Locale.getDefault());
            for (AppItem app : allApps) {
                if (app.searchKey.contains(lower)) {
                    filteredApps.add(app);
                }
            }
            countView.setText(String.format(Locale.getDefault(), "搜索结果 · %d / %d", filteredApps.size(), allApps.size()));
        }
        emptyView.setVisibility(filteredApps.isEmpty() ? VISIBLE : GONE);
        adapter.notifyDataSetChanged();
    }

    public void clearSearch() {
        if (searchEdit != null) {
            searchEdit.setText("");
        }
        hideKeyboard();
    }

    private void showQuickMenu() {
        String[] options = new String[]{
                "默认桌面",
                "桌面设置",
                "系统设置",
                "刷新应用列表"
        };
        AlertDialog dialog = DrawerUi.dialog(getContext())
                .setTitle("快捷菜单")
                .setItems(options, (d, which) -> {
                    switch (which) {
                        case 0:
                            if (actionListener != null) actionListener.onSetDefaultLauncher();
                            break;
                        case 1:
                            if (actionListener != null) actionListener.onOpenSettings();
                            break;
                        case 2:
                            openSystemSettings();
                            break;
                        case 3:
                            loadInstalledApps();
                            Toast.makeText(getContext(), "已重新扫描应用", Toast.LENGTH_SHORT).show();
                            break;
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        DrawerUi.show(dialog, DrawerUi.PANEL);
    }

    private void showAppDetailDialog(AppItem item, Drawable icon) {
        String[] actions = new String[]{
                "打开",
                "应用信息",
                "卸载",
                "复制包名"
        };

        AlertDialog dialog = DrawerUi.dialog(getContext())
                .setTitle(item.label)
                .setIcon(icon == null || icon.getConstantState() == null ? null
                        : icon.getConstantState().newDrawable(getResources()))
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0:
                            launchApp(item);
                            break;
                        case 1:
                            openAppDetails(item.packageName);
                            break;
                        case 2:
                            uninstallApp(item.packageName);
                            break;
                        case 3:
                            copyToClipboard(item.packageName);
                            break;
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        DrawerUi.show(dialog, DrawerUi.PANEL);
    }

    private void launchApp(AppItem item) {
        if (item.launchIntent != null) {
            try {
                getContext().startActivity(item.launchIntent);
            } catch (Exception e) {
                Toast.makeText(getContext(), "启动失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(getContext(), "该应用无启动入口", Toast.LENGTH_SHORT).show();
        }
    }

    private void openAppDetails(String packageName) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + packageName));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(getContext(), "无法打开应用设置", Toast.LENGTH_SHORT).show();
        }
    }

    private void uninstallApp(String packageName) {
        try {
            Intent intent = new Intent(Intent.ACTION_DELETE);
            intent.setData(Uri.parse("package:" + packageName));
            getContext().startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(getContext(), "无法卸载系统核心应用", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("package", text));
            Toast.makeText(getContext(), "已复制包名: " + text, Toast.LENGTH_SHORT).show();
        }
    }

    private void openSystemSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(getContext(), "无法打开系统设置", Toast.LENGTH_SHORT).show();
        }
    }

    private void hideKeyboard() {
        if (searchEdit != null && getContext() instanceof Activity) {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(searchEdit.getWindowToken(), 0);
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && gridLayoutManager != null) {
            int span = Math.max(1, (w - dp(20)) / dp(78));
            gridLayoutManager.setSpanCount(span);
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ================== RecyclerView Adapter ==================
    private class AppAdapter extends RecyclerView.Adapter<AppViewHolder> {
        @NonNull
        @Override
        public AppViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout itemLayout = new LinearLayout(getContext());
            itemLayout.setOrientation(VERTICAL);
            itemLayout.setGravity(Gravity.CENTER_HORIZONTAL);
            itemLayout.setPadding(dp(3), dp(10), dp(3), dp(12));

            // 点击水波纹反馈
            itemLayout.setBackground(DrawerUi.feedback(Color.TRANSPARENT, dp(14)));
            itemLayout.setFocusable(true);
            itemLayout.setLayoutParams(new RecyclerView.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            ImageView iconView = new ImageView(getContext());
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LayoutParams iconLp = new LayoutParams(dp(50), dp(50));
            iconLp.bottomMargin = dp(6);
            itemLayout.addView(iconView, iconLp);

            TextView labelView = new TextView(getContext());
            labelView.setGravity(Gravity.CENTER);
            labelView.setTextColor(DrawerUi.TEXT);
            labelView.setTextSize(12);
            labelView.setSingleLine(true);
            labelView.setEllipsize(TextUtils.TruncateAt.END);
            labelView.setPadding(dp(2), 0, dp(2), 0);
            itemLayout.addView(labelView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            return new AppViewHolder(itemLayout, iconView, labelView);
        }

        @Override
        public void onBindViewHolder(@NonNull AppViewHolder holder, int position) {
            AppItem app = filteredApps.get(position);
            holder.labelView.setText(app.label);
            bindIcon(holder, app);

            holder.itemView.setOnClickListener(v -> {
                hideKeyboard();
                launchApp(app);
            });

            holder.itemView.setOnLongClickListener(v -> {
                hideKeyboard();
                showAppDetailDialog(app, holder.iconView.getDrawable());
                return true;
            });
        }

        @Override
        public void onViewRecycled(@NonNull AppViewHolder holder) {
            holder.cancelIcon();
            holder.itemView.setOnClickListener(null);
            holder.itemView.setOnLongClickListener(null);
        }

        @Override
        public int getItemCount() {
            return filteredApps.size();
        }
    }

    private static class AppViewHolder extends RecyclerView.ViewHolder {
        ImageView iconView;
        TextView labelView;
        AppItem bound;
        Future<?> job;

        void cancelIcon() {
            if (job != null) job.cancel(false);
            job = null;
            bound = null;
            iconView.setImageDrawable(null);
        }

        public AppViewHolder(@NonNull View itemView, ImageView iconView, TextView labelView) {
            super(itemView);
            this.iconView = iconView;
            this.labelView = labelView;
        }
    }
}
