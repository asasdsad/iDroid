// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The app's settings: what the launcher's shortcut opens (a long press on the app's icon,
 * res/xml/shortcuts.xml). Checking for a new version (UpdateCheck), reporting a problem on
 * GitHub, about the app, and the licenses. A task of its
 * own (AndroidManifest.xml), so that opening it leaves iOS's where it is.
 */
public final class SettingsActivity extends Activity {
    private enum Page { MAIN, UPDATES, VM, DISPLAY, APPS, CONNECTION, SUPPORT, ABOUT, LICENSES, TEXT, MAC_DESKTOP }

    private Ui ui;
    private int WHITE, GREY, GREEN, RED;  // the palette (Ui), under the names the code reads
    static final String SITE = "https://idroid.run";
    static final String SOURCE = "https://github.com/" + UpdateCheck.REPO;

    private Page page = Page.MAIN;
    private String homeQuery = "";
    private TextView homeEmpty;
    private LinearLayout homeResults;
    private final java.util.List<SearchEntry> searchIndex = new java.util.ArrayList<>();
    private String textAsset;  // the TEXT page's: an asset of the APK (the licenses)
    private String hint;       // a choice just made, said under the card it belongs to
    private boolean showDesktopSetup;
    private boolean resumedOnce;
    private boolean micEnabled;
    private boolean restartingMac;
    private String lastMacDisplayDesc = "";
    private ImageView back;
    private TextView title;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView updateDetail, logsDetail, desktopDetail, macTouchDetail;
    private final BootDiagnostics diagnostics = new BootDiagnostics();
    private AlertDialog crashes;
    private static final int REQUEST_LAN = 37;
    private static final String LAN = android.Manifest.permission.ACCESS_LOCAL_NETWORK;
    private TextView lanDetail, locationDetail;
    private DisplayManager displayManager;
    private android.content.SharedPreferences panelPrefs;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener panelPrefListener =
            (prefs, key) -> {
                if (PanelView.MAC_TRACKPAD.equals(key)) refreshMacTouchIfVisible();
            };
    private final DisplayManager.DisplayListener desktopDisplayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { refreshDesktopIfVisible(); }
        @Override public void onDisplayRemoved(int displayId) { refreshDesktopIfVisible(); }
        @Override public void onDisplayChanged(int displayId) { refreshDesktopIfVisible(); }
    };

    private void refreshDesktopIfVisible() {
        if (isFinishing() || isDestroyed() || Device.current(this) != Device.MAC) return;
        if (page == Page.MAIN || page == Page.VM || page == Page.DISPLAY) {
            if (desktopDetail != null) desktopDetail.setText(desktopSummary());
            return;
        }
        if (page == Page.MAC_DESKTOP) {
            String desc = describeDisplay(MacExternalDisplay.pickDisplay(this));
            if (!desc.equals(lastMacDisplayDesc)) render();
        }
    }

    private void refreshMacTouchIfVisible() {
        if (isFinishing() || isDestroyed() || Device.current(this) != Device.MAC) return;
        if ((page == Page.MAIN || page == Page.DISPLAY) && macTouchDetail != null) {
            boolean trackpad = getSharedPreferences("panel", MODE_PRIVATE).getBoolean(PanelView.MAC_TRACKPAD, false);
            macTouchDetail.setText(trackpad ? R.string.settings_mac_trackpad : R.string.settings_mac_touchscreen);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        diagnostics.resume();
        if (Device.current(this) == Device.MAC) {
            if (displayManager == null) displayManager = getSystemService(DisplayManager.class);
            if (displayManager != null) {
                displayManager.registerDisplayListener(desktopDisplayListener, new Handler(Looper.getMainLooper()));
            }
            if (panelPrefs == null) panelPrefs = getSharedPreferences("panel", MODE_PRIVATE);
            panelPrefs.registerOnSharedPreferenceChangeListener(panelPrefListener);
            refreshMacTouchIfVisible();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (resumedOnce && page == Page.CONNECTION && Device.current(this) == Device.PHONE
                && micEnabled != MicLink.enabled(this)) render();
        if (resumedOnce && Device.current(this) == Device.MAC) {
            if (page == Page.MAIN || page == Page.VM || page == Page.DISPLAY) {
                if (desktopDetail != null) desktopDetail.setText(desktopSummary());
                refreshMacTouchIfVisible();
            } else if (page == Page.MAC_DESKTOP && !isFinishing() && !isDestroyed()) render();
        }
        if (lanDetail != null) lanDetail.setText(lanSummary());
        if (locationDetail != null) locationDetail.setText(locationSummary());
        resumedOnce = true;
    }

    @Override protected void onStop() {
        diagnostics.pause();
        if (displayManager != null) displayManager.unregisterDisplayListener(desktopDisplayListener);
        if (panelPrefs != null) panelPrefs.unregisterOnSharedPreferenceChangeListener(panelPrefListener);
        if (crashes != null) crashes.dismiss();
        super.onStop();
    }
    private boolean checking, collecting, shuttingDown;

    @Override
    protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        InstallActivity.picked(this, request, result, data);
        AndroidFolder.picked(this, request, result, data);
    }

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(ThemePrefs.wrap(base));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        WindowBrightness.apply(this);
        ui = new Ui(this);
        WHITE = ui.textPrimary;
        GREY = ui.textSecondary;
        GREEN = ui.ok;
        RED = ui.error;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        back = new ImageView(this);
        back.setImageResource(R.drawable.ic_ui_back);
        back.setColorFilter(GREEN);
        back.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        back.setPadding(dp(6), 0, dp(10), 0);
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> goBack());
        bar.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        title = new TextView(this);
        title.setTextSize(28);
        title.setTextColor(WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);

        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        if (saved != null) {
            String savedPage = saved.getString("page", Page.MAIN.name());
            if ("GENERAL".equals(savedPage)) savedPage = Page.VM.name();
            try {
                page = Page.valueOf(savedPage);
            } catch (IllegalArgumentException ignored) {
                page = Page.MAIN;
            }
            textAsset = saved.getString("text");
            showDesktopSetup = saved.getBoolean("desktop_setup", false);
        }
        if ((page == Page.APPS && !appsAvailable())
                || (page == Page.CONNECTION && !connectionAvailable())) {
            page = Page.MAIN;
        }
        if (Build.VERSION.SDK_INT >= 33) takeBack();
        render();
        if (!deleting && Kernel.trash(this).exists()) finishDeleting(null);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page.name());
        out.putString("text", textAsset);
        out.putBoolean("desktop_setup", showDesktopSetup);
    }

    @android.annotation.TargetApi(33)
    private void takeBack() {
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {  // before Android 13
        goBack();
    }

    private void goBack() {
        if (page == Page.MAIN) {
            finish();
            return;
        }
        go(parentPage(page));
    }

    private Page parentPage(Page child) {
        switch (child) {
            case TEXT:
                return Page.LICENSES;
            case LICENSES:
                return Page.ABOUT;
            case MAC_DESKTOP:
                return Page.VM;
            default:
                return Page.MAIN;
        }
    }

    private void go(Page p) {
        page = p;
        homeQuery = "";
        hint = null;  // a choice's note belongs to the page it was made on
        render();
        scroll.scrollTo(0, 0);
        playPageEntrance();
    }

    /** Stagger the cards so navigation does not feel like a single hard cut. */
    private void playPageEntrance() {
        body.animate().cancel();
        for (int i = 0; i < body.getChildCount(); i++) {
            View card = body.getChildAt(i);
            card.animate().cancel();
            card.setAlpha(0f);
            card.setTranslationY(dp(12));
            card.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(Math.min(i, 6) * 38L)
                    .setDuration(280)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.15f))
                    .start();
        }
    }

    private void render() {
        body.removeAllViews();
        lanDetail = locationDetail = null;
        updateDetail = logsDetail = desktopDetail = macTouchDetail = null;
        title.setTextSize(page == Page.MAIN ? 34 : 28);
        if (back != null) back.setVisibility(page == Page.MAIN ? View.INVISIBLE : View.VISIBLE);
        switch (page) {
            case MAIN: homePage(); break;
            case VM: vmPage(); break;
            case UPDATES: updatesPage(); break;
            case DISPLAY: displayPage(); break;
            case APPS: appsPage(); break;
            case CONNECTION: connectionPage(); break;
            case SUPPORT: supportPage(); break;
            case ABOUT: about(); break;
            case LICENSES: licenses(); break;
            case TEXT: text(); break;
            case MAC_DESKTOP: macDesktop(); break;
        }
    }

    // ---- the pages ----

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_LAN && results.length > 0) {
            getSharedPreferences("panel", MODE_PRIVATE).edit().putBoolean("lanAsked", true).apply();
            if (lanDetail != null) lanDetail.setText(lanSummary());
        } else if (request == MicLink.REQUEST) {
            boolean granted = results.length > 0 &&
                    results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            MicLink.toggle(this, granted);
            render();
            if (!granted && results.length > 0 && !isFinishing() && !isDestroyed()
                    && !shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO)) {
                new AlertDialog.Builder(this).setTitle(R.string.mic_input).setMessage(R.string.mic_denied)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.settings_title, (dialog, which) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.fromParts("package", getPackageName(), null)));
                            } catch (ActivityNotFoundException e) {
                                openSettingsAction(Settings.ACTION_SETTINGS);
                            }
                        }).show();
            }
        }
    }

    private void homePage() {
        title.setText(R.string.settings_title);
        addHomeSearch();
        buildSearchIndex();

        LinearLayout connected = group(null);
        homeRow(connected, R.drawable.ic_ui_home_display, 0xFF5E5CE6,
                getString(R.string.settings_category_display), themeModeLabel(), Page.DISPLAY,
                "display brightness theme dark light refresh gpu screen 显示 亮度 主题 深色 浅色 刷新率 屏幕 显卡");
        homeRow(connected, R.drawable.ic_ui_home_vm, 0xFFAF52DE,
                getString(R.string.settings_category_vm), null, Page.VM,
                "virtual machine startup safe delete pip navigation shutdown all 虚拟机 启动 安全 删除 画中画 导航栏 关闭所有实例");
        if (appsAvailable()) {
            homeRow(connected, R.drawable.ic_ui_home_apps, 0xFF34C759,
                    getString(R.string.settings_category_apps), null, Page.APPS,
                    "apps files ipa install history quick button 应用 文件 安装 历史 快捷按钮");
        }
        if (connectionAvailable()) {
            homeRow(connected, R.drawable.ic_ui_home_connection, 0xFF168CFF,
                    getString(R.string.settings_category_connection), null, Page.CONNECTION,
                    "network lan camera clipboard microphone privacy 网络 局域网 相机 剪贴板 麦克风 隐私");
        }

        LinearLayout system = group(null);
        homeRow(system, R.drawable.ic_ui_home_update, 0xFFFF9500,
                getString(R.string.settings_update), null, Page.UPDATES,
                "update beta version release 检查更新 测试版 版本 升级");
        homeRow(system, R.drawable.ic_ui_home_diagnostics, 0xFF18A9C7,
                getString(R.string.settings_category_support), null, Page.SUPPORT,
                "diagnostics logs feedback crash 诊断 日志 反馈 崩溃");
        homeRow(system, R.drawable.ic_ui_home_about, 0xFF8E8E93,
                getString(R.string.settings_about), null, Page.ABOUT,
                "about version licenses 关于 版本 许可证");

        homeResults = group(null);
        homeResults.setVisibility(View.GONE);
        homeEmpty = ui.label(body, getString(R.string.settings_search_empty), 15, ui.textSecondary);
        homeEmpty.setPadding(dp(20), dp(28), dp(20), 0);
        homeEmpty.setVisibility(View.GONE);
        filterHome(homeQuery);
    }

    private void homeRow(LinearLayout card, int icon, int color, String title, String detail,
                         Page target, String keywords) {
        ui.leadingRow(card, icon, color, title, detail, null, v -> go(target));
        String searchable = title + ' ' + (detail == null ? "" : detail) + ' ' + keywords;
        card.getChildAt(card.getChildCount() - 1).setTag(searchable.toLowerCase());
    }

    private boolean appsAvailable() {
        Device current = Device.current(this);
        return current.ios() || current == Device.PHONE;
    }

    private boolean connectionAvailable() {
        Device current = Device.current(this);
        return current.ios() || current == Device.PHONE || Build.VERSION.SDK_INT >= 37;
    }

    private void addHomeSearch() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(15), 0, dp(15), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(27));
        bg.setColor(getColor(R.color.segment_track));
        box.setBackground(bg);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_ui_search);
        icon.setColorFilter(ui.textSecondary);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(21), dp(21));
        iconParams.rightMargin = dp(9);
        box.addView(icon, iconParams);

        android.widget.EditText query = new android.widget.EditText(this);
        query.setBackground(null);
        query.setHint(R.string.settings_search_hint);
        query.setHintTextColor(ui.textSecondary);
        query.setTextColor(ui.textPrimary);
        query.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        query.setSingleLine(true);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        query.setText(homeQuery);
        query.setSelection(homeQuery.length());
        query.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                homeQuery = s.toString();
                filterHome(homeQuery);
            }
        });
        box.addView(query, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54));
        params.topMargin = dp(4);
        params.bottomMargin = dp(14);
        body.addView(box, params);
    }

    /** Filter existing rows in place; rebuilding the search field would dismiss the IME. */
    private void filterHome(String rawQuery) {
        if (homeEmpty == null) return;
        String q = rawQuery.trim().toLowerCase();
        boolean searching = !q.isEmpty();
        int resultCount = searching ? updateSearchResults(q) : 0;
        if (homeResults != null) homeResults.setVisibility(searching ? View.VISIBLE : View.GONE);

        int visibleCards = 0;
        for (int cardIndex = 1; cardIndex < body.getChildCount(); cardIndex++) {
            View cardView = body.getChildAt(cardIndex);
            if (!(cardView instanceof LinearLayout) || cardView == homeEmpty) continue;
            LinearLayout card = (LinearLayout) cardView;
            if (card == homeResults) continue;
            if (searching) {
                card.setVisibility(View.GONE);
                continue;
            }

            boolean cardHasRow = false;
            boolean previousVisibleRow = false;
            View pendingSeparator = null;

            for (int i = 0; i < card.getChildCount(); i++) {
                View child = card.getChildAt(i);
                Object tag = child.getTag();
                if ("home_separator".equals(tag)) {
                    child.setVisibility(View.GONE);
                    pendingSeparator = child;
                } else if (tag instanceof String) {
                    boolean matches = ((String) tag).contains(q);
                    child.setVisibility(matches ? View.VISIBLE : View.GONE);
                    if (matches) {
                        if (previousVisibleRow && pendingSeparator != null) {
                            pendingSeparator.setVisibility(View.VISIBLE);
                        }
                        previousVisibleRow = true;
                        cardHasRow = true;
                    }
                    pendingSeparator = null;
                }
            }

            card.setVisibility(cardHasRow ? View.VISIBLE : View.GONE);
            if (cardHasRow) visibleCards++;
        }

        homeEmpty.setVisibility(searching && resultCount == 0 ? View.VISIBLE : View.GONE);
    }

    private int updateSearchResults(String q) {
        if (homeResults == null) return 0;
        homeResults.removeAllViews();
        int shown = 0;
        for (SearchEntry entry : searchIndex) {
            String haystack = (entry.title + ' ' + entry.category + ' ' + entry.keywords).toLowerCase();
            if (!haystack.contains(q)) continue;
            if (shown >= 30) break;
            ui.leadingRow(homeResults, entry.icon, entry.color,
                    entry.title, entry.category, null, v -> go(entry.page));
            shown++;
        }
        return shown;
    }

    private String pageCategory(Page page) {
        int res;
        switch (page) {
            case VM: res = R.string.settings_category_vm; break;
            case UPDATES: res = R.string.settings_update; break;
            case APPS: res = R.string.settings_category_apps; break;
            case CONNECTION: res = R.string.settings_category_connection; break;
            case SUPPORT: res = R.string.settings_category_support; break;
            case ABOUT:
            case LICENSES: res = R.string.settings_about; break;
            default: res = R.string.settings_category_display; break;
        }
        return getString(res);
    }

    private void indexSetting(java.util.List<SearchEntry> entries, int titleRes, String keywords,
                             Page page, int icon, int color) {
        entries.add(new SearchEntry(getString(titleRes), pageCategory(page), keywords, page, icon, color));
    }

    /** The child rows are indexed separately so search can reach a switch, not only its category. */
    private void buildSearchIndex() {
        searchIndex.clear();
        Device current = Device.current(this);
        boolean ios = current.ios();
        boolean phone = current == Device.PHONE;
        int indigo = 0xFF5E5CE6;
        int blue = 0xFF168CFF;
        int purple = 0xFFAF52DE;
        int green = 0xFF34C759;
        int cyan = 0xFF18A9C7;
        int orange = 0xFFFF9500;
        int grey = 0xFF8E8E93;

        indexSetting(searchIndex, R.string.settings_theme,
                "theme dark light system appearance 主题 深色 浅色 跟随系统 外观", Page.DISPLAY,
                R.drawable.ic_ui_home_display, indigo);
        indexSetting(searchIndex, R.string.panel_brightness_follow,
                "brightness auto screen 亮度 自动亮度 屏幕", Page.DISPLAY,
                R.drawable.ic_ui_home_display, indigo);
        if (phone) {
            indexSetting(searchIndex, R.string.panel_guest,
                    "brightness control center 亮度 控制中心", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
            indexSetting(searchIndex, R.string.phone_zoom,
                    "zoom points display size resolution 缩放 显示大小 分辨率", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
            indexSetting(searchIndex, R.string.phone_quality,
                    "quality render scale resolution 画质 渲染 分辨率", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
            indexSetting(searchIndex, R.string.phone_pixel_perfect,
                    "pixel perfect alignment 像素 精确 对齐", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
        }
        indexSetting(searchIndex, R.string.settings_refresh,
                "refresh hz 120hz pro motion 刷新率 高刷 卡顿", Page.DISPLAY,
                R.drawable.ic_ui_home_display, indigo);
        if (Gpu.cpuChosen(this)) {
            indexSetting(searchIndex, R.string.settings_cpu_rendering,
                    "cpu rendering software 软件渲染", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
        }
        if (Gpu.carriesTurnip(this)) {
            indexSetting(searchIndex, R.string.settings_gpu_driver,
                    "gpu driver vulkan turnip adreno 显卡 驱动 骁龙", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
            indexSetting(searchIndex, R.string.settings_turnip_mode,
                    "turnip vulkan gpu renderer 显卡 渲染", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
        }
        if (current == Device.MAC) {
            indexSetting(searchIndex, R.string.settings_mac_touch,
                    "trackpad touch input mac 触控板 触屏 鼠标", Page.DISPLAY,
                    R.drawable.ic_ui_home_display, indigo);
        }

        indexSetting(searchIndex, R.string.settings_device,
                "system device switch ios ipados macos watchos 系统 设备 切换", Page.VM,
                R.drawable.ic_ui_home_vm, purple);
        if (phone && current.installed(this)) {
            indexSetting(searchIndex, R.string.safe_start,
                    "safe boot launch crash 安全启动 启动失败 崩溃", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        boolean anyInstalled = false;
        int installedCount = 0;
        for (Device d : Device.listed()) {
            if (d.installed(this)) {
                anyInstalled = true;
                installedCount++;
            }
        }
        if (anyInstalled) {
            indexSetting(searchIndex, R.string.settings_delete_system,
                    "delete remove storage data 删系统 删除 存储 数据", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        if (phone) {
            indexSetting(searchIndex, R.string.stop_on_remove,
                    "shutdown swipe recents background 关闭 划掉 后台 最近任务", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        if (phone && MainActivity.hasPip(this)) {
            indexSetting(searchIndex, R.string.settings_pip,
                    "picture in picture floating window 画中画 小窗 悬浮窗", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        if (phone && Build.VERSION.SDK_INT >= 30) {
            indexSetting(searchIndex, R.string.settings_nav_bar,
                    "navigation bar gesture 导航栏 手势 返回", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        if (installedCount > 1) {
            indexSetting(searchIndex, R.string.settings_boot_picker,
                    "startup boot choose system multi boot 启动 选择系统 多系统", Page.VM,
                    R.drawable.ic_ui_home_vm, purple);
        }
        if (current == Device.MAC) {
            indexSetting(searchIndex, R.string.mac_desktop_title,
                    "external display monitor desktop 外接显示器 桌面", Page.MAC_DESKTOP,
                    R.drawable.ic_ui_home_vm, purple);
        }

        if (ios) {
            indexSetting(searchIndex, R.string.ipa_pick,
                    "ipa tipa install package 安装 应用 包", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
            indexSetting(searchIndex, R.string.share_install,
                    "helper share extension 助手 分享 安装", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
            indexSetting(searchIndex, R.string.folder_title,
                    "android folder files shared directory 文件 目录 共享", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
            indexSetting(searchIndex, R.string.ipa_history,
                    "install history 安装记录 历史", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
        }
        if (phone) {
            indexSetting(searchIndex, R.string.nav_title,
                    "quick actions floating navigation 快捷操作 悬浮导航", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
            indexSetting(searchIndex, R.string.nav_button,
                    "quick button floating ball 快捷按钮 悬浮球", Page.APPS,
                    R.drawable.ic_ui_home_apps, green);
        }

        if (ios) {
            indexSetting(searchIndex, R.string.net_check,
                    "network check connectivity 网络 检查 联网", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
            indexSetting(searchIndex, R.string.location_access,
                    "location gps permission 定位 位置 权限", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
        }
        if (Build.VERSION.SDK_INT >= 37) {
            indexSetting(searchIndex, R.string.net_lan,
                    "local network permission lan 局域网 本地网络 权限", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
        }
        if (phone) {
            indexSetting(searchIndex, R.string.settings_camera,
                    "camera gpu permission 相机 摄像头 权限", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
            if (getSharedPreferences("panel", MODE_PRIVATE).getBoolean(CameraLink.HAS_WIDE, false))
                indexSetting(searchIndex, R.string.camera_wide,
                        "camera ultra wide lens 相机 超广角 镜头", Page.CONNECTION,
                        R.drawable.ic_ui_home_connection, blue);
            indexSetting(searchIndex, R.string.clip_title,
                    "clipboard copy paste sync 剪贴板 复制 粘贴 同步", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
            indexSetting(searchIndex, R.string.mic_input,
                    "microphone audio input 麦克风 录音 语音", Page.CONNECTION,
                    R.drawable.ic_ui_home_connection, blue);
        }

        indexSetting(searchIndex, R.string.settings_update,
                "update version release download ota 检查更新 版本 升级 下载", Page.UPDATES,
                R.drawable.ic_ui_home_update, orange);
        indexSetting(searchIndex, R.string.settings_beta,
                "beta test pre release 测试版 预览版", Page.UPDATES,
                R.drawable.ic_ui_home_update, orange);

        indexSetting(searchIndex, R.string.settings_performance,
                "performance overlay fps frame rate 性能 浮层 帧率", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        indexSetting(searchIndex, R.string.settings_feedback,
                "feedback github issue report 反馈 问题 报告", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        indexSetting(searchIndex, R.string.settings_logs,
                "logs share diagnostic kernel 日志 诊断 导出", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        indexSetting(searchIndex, R.string.logs_text,
                "logs text excerpt preview 日志 文本 预览", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        indexSetting(searchIndex, R.string.diag_title,
                "diagnostics boot stats 诊断 启动 统计", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        indexSetting(searchIndex, R.string.exit_title,
                "exit report crash 退出 崩溃 报告", Page.SUPPORT,
                R.drawable.ic_ui_home_diagnostics, cyan);
        if (ios) {
            indexSetting(searchIndex, R.string.crashes_title,
                    "launchd crash jetsam 崩溃 闪退", Page.SUPPORT,
                    R.drawable.ic_ui_home_diagnostics, cyan);
        }
        indexSetting(searchIndex, R.string.settings_licenses,
                "licenses open source 许可证 开源", Page.LICENSES,
                R.drawable.ic_ui_info, grey);
        indexSetting(searchIndex, R.string.settings_shutdown_all,
                "shutdown kill stop all 关机 停止 结束进程", Page.VM,
                R.drawable.ic_ui_home_vm, purple);
        indexSetting(searchIndex, R.string.settings_serial,
                "serial number device id 序列号 设备标识", Page.ABOUT,
                R.drawable.ic_ui_info, grey);
        indexSetting(searchIndex, R.string.settings_about,
                "about source version 关于 源码 版本", Page.ABOUT,
                R.drawable.ic_ui_home_about, grey);
    }

    private static final class SearchEntry {
        final String title;
        final String category;
        final String keywords;
        final Page page;
        final int icon;
        final int color;

        SearchEntry(String title, String category, String keywords, Page page, int icon, int color) {
            this.title = title;
            this.category = category;
            this.keywords = keywords;
            this.page = page;
            this.icon = icon;
            this.color = color;
        }
    }

    private String themeModeLabel() {
        switch (ThemePrefs.mode(this)) {
            case ThemePrefs.LIGHT: return getString(R.string.theme_light);
            case ThemePrefs.DARK: return getString(R.string.theme_dark);
            default: return getString(R.string.theme_system);
        }
    }

    private void updatesPage() {
        title.setText(R.string.settings_update);
        updateSections();
    }

    private void vmPage() {
        title.setText(R.string.settings_category_vm);
        deviceWindowSections();
        LinearLayout power = group(null);
        row(power, getString(R.string.settings_shutdown_all), getString(R.string.settings_shutdown_all_detail),
                v -> confirmShutdownAll());
    }

    private void displayPage() {
        title.setText(R.string.settings_category_display);
        LinearLayout appearance = group(getString(R.string.settings_appearance));
        themePicker(appearance);
        displaySections();
    }

    private void updateSections() {
        LinearLayout g = group(null);
        updateDetail = row(g, getString(R.string.settings_update), getString(R.string.settings_version, version()), v -> checkUpdate());
        if (checking) updateDetail.setText(R.string.update_checking);
        ui.switchRow(g, getString(R.string.settings_beta), getString(R.string.settings_beta_detail), UpdateCheck.beta(this),
                (button, checked) -> {
                    UpdateCheck.setBeta(this, checked);
                    if (checked) button.post(this::checkUpdate);  // what turning it on is for
                });
        ui.footer(g, getString(R.string.settings_beta_note));
    }

    private void deviceWindowSections() {
        LinearLayout g = group(getString(R.string.settings_device));
        Device current = Device.current(this);
        for (Device d : Device.listed()) {
            boolean now = d == current;
            String detail = d.system + " " + d.version + (now ? " · " + getString(R.string.settings_device_current) : "");
            row(g, d.name, detail, v -> { if (!now) switchTo(d); });
        }
        if (current == Device.MAC) {
            LinearLayout desktop = group(null);
            desktopDetail = row(desktop, getString(R.string.mac_desktop_title), desktopSummary(), v -> go(Page.MAC_DESKTOP));
        }
        if (current == Device.PHONE && current.installed(this))
            row(g, getString(R.string.safe_start), getString(R.string.safe_detail), v -> safeStart());
        boolean installed = false;
        for (Device d : Device.listed()) installed |= d.installed(this);
        if (installed)
            row(g, getString(R.string.settings_delete_system), getString(R.string.settings_delete_system_detail),
                    v -> deleteSystem());
        if (current == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(g, getString(R.string.stop_on_remove), getString(R.string.stop_on_remove_detail),
                    prefs.getBoolean(BackgroundService.STOP_ON_REMOVE, false),
                    (button, checked) -> prefs.edit().putBoolean(BackgroundService.STOP_ON_REMOVE, checked).apply());
        }
        if (current == Device.PHONE && MainActivity.hasPip(this)) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            boolean on = prefs.getBoolean(MainActivity.PIP, false);
            ui.switchRow(g, getString(R.string.settings_pip),
                    getString(on ? R.string.settings_pip_on : R.string.settings_pip_off, current.words(current.kind)), on,
                    (button, checked) -> {
                        prefs.edit().putBoolean(MainActivity.PIP, checked).apply();
                        button.post(this::render);  // (not inside the switch's own callback)
                    });
        }
        if (current == Device.PHONE && android.os.Build.VERSION.SDK_INT >= 30) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            boolean on = prefs.getBoolean(MainActivity.NAV_BAR, false);
            ui.switchRow(g, getString(R.string.settings_nav_bar),
                    getString(on ? R.string.settings_nav_bar_on : R.string.settings_nav_bar_off), on,
                    (button, checked) -> {
                        prefs.edit().putBoolean(MainActivity.NAV_BAR, checked).apply();
                        button.post(this::render);
                    });
        }
        if (current == Device.WATCH) {
            // On a wrist by default: a watch on its charger shows Nightstand mode when left alone.
            boolean on = BatteryLink.watchOnCharger(this);
            ui.switchRow(g, getString(R.string.settings_watch_charger),
                    getString(on ? R.string.settings_watch_charger_on : R.string.settings_watch_charger_off), on,
                    (button, checked) -> {
                        BatteryLink.setWatchOnCharger(this, checked);
                        button.post(this::render);
                    });
        }
        int installedCount = 0;
        for (Device d : Device.listed()) if (d.installed(this)) installedCount++;
        if (installedCount > 1) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(g, getString(R.string.settings_boot_picker),
                    getString(R.string.settings_boot_picker_detail),
                    prefs.getBoolean(MainActivity.BOOT_PICKER, true),
                    (button, checked) -> prefs.edit().putBoolean(MainActivity.BOOT_PICKER, checked).apply());
        }
    }

    private void displaySections() {
        Device current = Device.current(this);
        if (current == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences(PhoneDisplay.PREFS, MODE_PRIVATE);
            PhoneDisplay display = Device.phoneDisplay(this, prefs.getInt(PhoneDisplay.WIDTH, 390),
                    prefs.getInt(PhoneDisplay.SCALE, 3));
            LinearLayout screen = group(getString(R.string.phone_display));
            row(screen, getString(R.string.phone_zoom), getString(R.string.phone_points, display.points),
                    v -> chooseDisplay(prefs, display, true));
            row(screen, getString(R.string.phone_quality), qualityLabel(display),
                    v -> chooseDisplay(prefs, display, false));
            // The default is worth knowing only while these still are; a choice just made says what it takes.
            ui.footer(screen, hint != null ? hint : getString(R.string.display_next_boot));
            ui.switchRow(group(null), getString(R.string.phone_pixel_perfect),
                    getString(R.string.phone_pixel_perfect_detail),
                    prefs.getBoolean(PhoneDisplay.PIXEL_PERFECT, false),
                    (button, checked) -> prefs.edit().putBoolean(PhoneDisplay.PIXEL_PERFECT, checked).apply());
        }
        LinearLayout g = group(getString(R.string.panel_brightness));
        android.widget.SeekBar brightness = new android.widget.SeekBar(this);
        android.widget.Switch follow = WindowBrightness.controls(this, null, brightness);
        follow.setText(null);
        ui.controlRow(g, getString(R.string.panel_brightness_follow), null, follow, null);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        bar.leftMargin = bar.rightMargin = dp(16);
        bar.bottomMargin = dp(12);
        g.addView(brightness, bar);
        if (current == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(g, getString(R.string.panel_guest), getString(R.string.panel_guest_detail),
                    prefs.getBoolean(WindowBrightness.GUEST, false),
                    (button, checked) -> prefs.edit().putBoolean(WindowBrightness.GUEST, checked).apply());
        }
        if (current == Device.MAC) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            String label = getString(R.string.settings_mac_touch);
            String[] modes = {getString(R.string.settings_mac_touchscreen), getString(R.string.settings_mac_trackpad)};
            LinearLayout input = group(null);
            macTouchDetail = row(input, label,
                    modes[prefs.getBoolean(PanelView.MAC_TRACKPAD, false) ? 1 : 0], v -> {
                        int currentSelected = prefs.getBoolean(PanelView.MAC_TRACKPAD, false) ? 1 : 0;
                        ui.choose(label, modes, currentSelected, which -> {
                            boolean wantTrackpad = which == 1;
                            if (wantTrackpad == prefs.getBoolean(PanelView.MAC_TRACKPAD, false)) return;
                            prefs.edit().putBoolean(PanelView.MAC_TRACKPAD, wantTrackpad).apply();
                            render();
                        });
                    });
            boolean kbButton = prefs.getBoolean(MacControls.PREF_KEYBOARD_BUTTON, true);
            ui.switchRow(input, getString(R.string.settings_mac_keyboard_button),
                    getString(R.string.settings_mac_keyboard_button_detail), kbButton,
                    (button, checked) -> prefs.edit().putBoolean(MacControls.PREF_KEYBOARD_BUTTON, checked).apply());
            ui.footer(input, getString(R.string.settings_mac_touch_external));
        }
        Gpu.RefreshMode refresh = Gpu.RefreshMode.current(this);
        LinearLayout rate = group(null);
        ui.row(rate, getString(R.string.settings_refresh), getString(refresh.detail),
                R.string.settings_refresh_help, v -> chooseRefreshMode(refresh));
        ui.footer(rate, Device.current(this).words(getString(R.string.display_next_boot)));
        if (Gpu.cpuChosen(this)) {
            // Chosen in the guide, where the GPU could not draw for iOS: turned off from here.
            LinearLayout cpu = group(null);
            ui.switchRow(cpu, getString(R.string.settings_cpu_rendering),
                    Device.current(this).words(getString(R.string.settings_cpu_rendering_detail)).toString(), true,
                    (button, checked) -> Gpu.chooseCpu(this, checked));
            ui.footer(cpu, Device.current(this).words(getString(R.string.display_next_boot)));
        }
        if (Gpu.carriesTurnip(this)) {
            Gpu.DriverMode driver = Gpu.DriverMode.current(this);
            Gpu.TurnipMode mode = Gpu.TurnipMode.current(this);
            LinearLayout gpu = group(getString(R.string.settings_advanced_graphics));
            row(gpu, getString(R.string.settings_gpu_driver), getString(driver.label),
                    v -> chooseDriverMode(driver));
            ui.row(gpu, getString(R.string.settings_turnip_mode),
                    getString(R.string.settings_turnip_detail, getString(mode.label)),
                    R.string.settings_turnip_help, v -> chooseTurnipMode(mode));
            ui.footer(gpu, Device.current(this).words(getString(R.string.display_next_boot)));
        }
    }

    private void appsPage() {
        title.setText(R.string.settings_category_apps);
        Device current = Device.current(this);
        if (current.ios()) {
            LinearLayout g = group(getString(R.string.settings_category_apps_group));
            row(g, getString(R.string.ipa_pick), getString(R.string.ipa_pick_detail, current.system),
                    v -> InstallActivity.pick(this));
            row(g, getString(R.string.share_install), getString(current == Device.PAD ? R.string.share_detail_pad : R.string.share_detail),
                    v -> Installer.manageHelper(this, current));
            row(g, getString(R.string.folder_title), getString(R.string.folder_detail),
                    v -> AndroidFolder.choose(this, current));
            row(g, getString(R.string.ipa_history), getString(R.string.ipa_history_detail),
                    v -> { Installer.recover(this); InstallHistory.show(this); });
        }
        if (current == Device.PHONE) {
            LinearLayout guest = group(null);
            row(guest, getString(R.string.nav_title), getString(R.string.nav_detail), v -> {
                startActivity(new android.content.Intent(this, MainActivity.class)
                        .setAction(GuestQuickActions.ACTION)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
            });
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(guest, getString(R.string.nav_button), getString(R.string.nav_button_detail),
                    prefs.getBoolean(QuickButton.ENABLED, false),
                    (button, checked) -> prefs.edit().putBoolean(QuickButton.ENABLED, checked).apply());
        }
    }

    private void connectionPage() {
        title.setText(R.string.settings_category_connection);
        Device current = Device.current(this);
        if (current.ios() || Build.VERSION.SDK_INT >= 37) {
            LinearLayout network = group(null);
            if (current.ios()) {
                row(network, getString(R.string.net_check), getString(R.string.net_check_detail),
                        v -> NetworkCheck.show(this, current));
                locationDetail = row(network, getString(R.string.location_access), getString(locationSummary()),
                        v -> appPermissions());
            }
            if (Build.VERSION.SDK_INT >= 37) {
                lanDetail = row(network, getString(R.string.net_lan), getString(lanSummary()), v -> manageLan());
            }
        }
        if (current == Device.PHONE) {
            LinearLayout privacy = group(getString(R.string.settings_category_privacy_group));
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(privacy, getString(R.string.settings_camera), getString(R.string.settings_camera_detail),
                    prefs.getBoolean(CameraLink.ENABLED, true),
                    (button, checked) -> prefs.edit().putBoolean(CameraLink.ENABLED, checked).apply());
            if (prefs.getBoolean(CameraLink.HAS_WIDE, false))
                ui.switchRow(privacy, getString(R.string.camera_wide), getString(R.string.camera_wide_detail),
                        prefs.getBoolean(CameraLink.PREFER_WIDE, false),
                        (button, checked) -> prefs.edit().putBoolean(CameraLink.PREFER_WIDE, checked).apply());
            row(privacy, getString(R.string.clip_title), getString(R.string.clip_detail), v -> GuestClipboard.menu(this));
            boolean optedIn = MicLink.optedIn(this);
            micEnabled = MicLink.enabled(this);
            ui.switchRow(privacy, getString(R.string.mic_input),
                    getString(!optedIn ? R.string.mic_disabled :
                            micEnabled ? R.string.mic_enabled : R.string.mic_revoked), optedIn,
                    (button, checked) -> {
                        MicLink.toggle(this, checked);
                        button.post(this::render);
                    });
        }
    }

    private void supportPage() {
        title.setText(R.string.settings_category_support);
        LinearLayout g = group(null);
        ui.switchRow(g, getString(R.string.settings_performance),
                getString(R.string.settings_performance_detail), PerformanceOverlay.enabled(this),
                (button, checked) -> PerformanceOverlay.setEnabled(this, checked));
        row(g, getString(R.string.settings_feedback), getString(R.string.settings_feedback_detail), v -> feedback());
        logsDetail = ui.row(g, getString(R.string.settings_logs), getString(R.string.settings_logs_detail),
                R.string.settings_logs_help, v -> shareLogs());
        row(g, getString(R.string.logs_text), getString(R.string.logs_text_detail), v -> previewLogs());
        if (collecting) logsDetail.setText(R.string.logs_collecting);
        g = group(getString(R.string.settings_developer_diagnostics));
        row(g, getString(R.string.diag_title), null, v -> diagnostics.show(this));
        row(g, getString(R.string.exit_title), getString(R.string.exit_detail), v -> ExitReport.preview(this));
        if (Device.current(this).ios())
            row(g, getString(R.string.crashes_title), getString(R.string.crashes_detail), v -> showCrashes());
    }


    private void chooseRefreshMode(Gpu.RefreshMode current) {
        Gpu.RefreshMode[] modes = Gpu.RefreshMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_refresh), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    /** Sliding iOS-style segmented control; recreate only after the thumb has moved. */
    private void themePicker(LinearLayout card) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(14));
        ui.label(box, getString(R.string.settings_theme), 17, ui.textPrimary);

        String[] labels = {
                getString(R.string.theme_system),
                getString(R.string.theme_light),
                getString(R.string.theme_dark)
        };
        final int current = ThemePrefs.mode(this);

        android.widget.FrameLayout segments = new android.widget.FrameLayout(this);
        segments.setClipToOutline(true);
        GradientDrawable track = new GradientDrawable();
        track.setColor(getColor(R.color.segment_track));
        track.setCornerRadius(dp(10));
        segments.setBackground(track);

        View thumb = new View(this);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(8));
        pill.setColor(getColor(R.color.segment_selected));
        thumb.setBackground(pill);
        android.widget.FrameLayout.LayoutParams thumbParams =
                new android.widget.FrameLayout.LayoutParams(dp(100), dp(28), Gravity.START | Gravity.CENTER_VERTICAL);
        segments.addView(thumb, thumbParams);

        LinearLayout labelRow = new LinearLayout(this);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        labelRow.setElevation(dp(1));
        TextView[] items = new TextView[labels.length];
        int rippleColor = (ui.textPrimary & 0x00FFFFFF) | 0x1F000000;

        for (int i = 0; i < labels.length; i++) {
            final int mode = i;
            TextView item = new TextView(this);
            item.setText(labels[i]);
            item.setGravity(Gravity.CENTER);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            item.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            item.setContentDescription(labels[i]);
            item.setTextColor(getColor(i == current ? R.color.text_primary : R.color.text_secondary));
            android.graphics.drawable.RippleDrawable ripple = new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(rippleColor), null,
                    new android.graphics.drawable.ColorDrawable(Color.WHITE));
            item.setBackground(ripple);
            item.setOnClickListener(v -> {
                if (ThemePrefs.mode(this) == mode || !thumb.isEnabled()) return;
                thumb.setEnabled(false);
                animateThemeThumb(thumb, items[mode]);
                animateThemeText(items, mode);
                ThemePrefs.setMode(this, mode);
                segments.postDelayed(this::recreate, 210);
            });
            items[i] = item;

            LinearLayout.LayoutParams itemParams =
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            itemParams.leftMargin = i == 0 ? 0 : dp(2);
            itemParams.rightMargin = i == labels.length - 1 ? 0 : dp(2);
            labelRow.addView(item, itemParams);
        }
        segments.addView(labelRow, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

        segments.post(() -> {
            if (current < 0 || current >= items.length) return;
            View selected = items[current];
            ViewGroup.LayoutParams lp = thumb.getLayoutParams();
            lp.width = selected.getWidth();
            thumb.setLayoutParams(lp);
            thumb.setX(selected.getLeft());
        });

        LinearLayout.LayoutParams trackParams =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        trackParams.topMargin = dp(10);
        box.addView(segments, trackParams);
        card.addView(box);
    }

    private void animateThemeThumb(View thumb, View target) {
        thumb.animate().cancel();
        thumb.animate()
                .x(target.getLeft())
                .setDuration(210)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.2f))
                .start();
        ViewGroup.LayoutParams lp = thumb.getLayoutParams();
        if (lp.width != target.getWidth()) {
            lp.width = target.getWidth();
            thumb.setLayoutParams(lp);
        }
    }

    private void animateThemeText(TextView[] items, int selected) {
        for (int i = 0; i < items.length; i++) {
            final TextView item = items[i];
            int target = getColor(i == selected ? R.color.text_primary : R.color.text_secondary);
            android.animation.ValueAnimator color = android.animation.ValueAnimator.ofArgb(
                    item.getCurrentTextColor(), target);
            color.setDuration(180);
            color.addUpdateListener(animator ->
                    item.setTextColor((Integer) animator.getAnimatedValue()));
            color.start();
        }
    }

    private void chooseDriverMode(Gpu.DriverMode current) {
        Gpu.DriverMode[] modes = Gpu.DriverMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_gpu_driver), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    private void chooseTurnipMode(Gpu.TurnipMode current) {
        Gpu.TurnipMode[] modes = Gpu.TurnipMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);
        ui.choose(getString(R.string.settings_turnip_mode), labels, current.ordinal(), which -> {
            modes[which].save(this);
            render();
        });
    }

    /** Edits the serial number reported to the guest OS (Settings > General > About). */
    private void editSerial() {
        String system = Device.current(this).system;
        String defaultSerial = Kernel.defaultSerial(this);
        String current = Kernel.serial(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(8), dp(24), dp(4));
        label(content, getString(R.string.settings_serial_detail, system, defaultSerial), 14, GREY);
        android.widget.EditText edit = new android.widget.EditText(this);
        edit.setSingleLine(true);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setTextColor(WHITE);
        edit.setHintTextColor(GREY);
        edit.setHint(defaultSerial);
        edit.setBackgroundResource(R.drawable.dialog_input_bg);
        int fieldPad = dp(14);
        edit.setPadding(fieldPad, dp(12), fieldPad, dp(12));
        edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setFilters(new android.text.InputFilter[] {
                new android.text.InputFilter.LengthFilter(Kernel.MAX_SERIAL_LENGTH)
        });
        if (current != null) {
            edit.setText(current);
            edit.setSelection(current.length());
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        content.addView(edit, lp);

        AlertDialog dialog = Dialogs.builder(this)
                .setTitle(R.string.settings_serial)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.settings_serial_random, null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                String generated = Kernel.randomSerial();
                edit.setError(null);
                edit.setText(generated);
                edit.setSelection(generated.length());
            });
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String raw = edit.getText().toString().trim();
                if (!raw.isEmpty() && !Kernel.isValidSerial(raw)) {
                    edit.setError(getString(R.string.settings_serial_invalid));
                    return;
                }
                String before = Kernel.effectiveSerial(this);
                try {
                    Kernel.setSerial(this, raw);
                } catch (IOException | IllegalArgumentException e) {
                    android.widget.Toast.makeText(this,
                            getString(R.string.settings_serial_failed, String.valueOf(e.getMessage())),
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                String after = Kernel.effectiveSerial(this);
                dialog.dismiss();
                render();
                if (before.equals(after)) return;
                if (Kernel.hasFirmware(this) && !DownloadService.running() && !Installer.busy()) {
                    offerSerialRestart(system);
                } else {
                    android.widget.Toast.makeText(this, getString(R.string.settings_serial_saved, system),
                            android.widget.Toast.LENGTH_LONG).show();
                }
            });
        });
        dialog.show();
    }

    private void offerSerialRestart(String system) {
        Dialogs.danger(Dialogs.builder(this)
                .setTitle(getString(R.string.settings_serial_restart, system))
                .setMessage(getString(R.string.settings_serial_restart_detail, system))
                .setNegativeButton(R.string.update_later, null)
                .setPositiveButton(R.string.settings_serial_restart_now, (dialog, which) -> {
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        Kernel.restart(app);
                        runOnUiThread(() -> {
                            startActivity(new android.content.Intent(app, MainActivity.class)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
                            finish();
                        });
                    }, "restart guest").start();
                })
                .show());
    }

    /**
     * Stops every running iDroid system and closes the app so Android can reclaim all of its
     * memory. Not while a firmware is downloaded or installed, as for a switch.
     */
    private void confirmShutdownAll() {
        if (shuttingDown) return;
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        Dialogs.danger(Dialogs.builder(this)
                .setTitle(R.string.settings_shutdown_all_confirm)
                .setMessage(R.string.settings_shutdown_all_confirm_detail)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_shutdown_all_action, (dialog, which) -> shutdownAll())
                .show());
    }

    private void shutdownAll() {
        if (shuttingDown) return;
        shuttingDown = true;
        LocationLink.stop(this);
        new Thread(() -> {
            Kernel.shutdownAll();
            runOnUiThread(() -> {
                MainActivity.closeTask();
                if (!isFinishing() && !isDestroyed()) finishAndRemoveTask();
                // finishAndRemoveTask removes the tasks, but Android may keep the process
                // cached; end it after the activities are gone so no iDroid memory stays.
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> android.os.Process.killProcess(android.os.Process.myPid()), 300);
            });
        }, "shutdown-all").start();
    }

    /**
     * Makes the app the other device: the one that runs is powered off, and the app opens
     * again as the other, at the guide's firmware step if that one has none yet. Not while a
     * firmware is downloaded or installed: that is the current device's.
     */
    private void switchTo(Device d) {
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        Dialogs.builder(this)
                .setTitle(getString(R.string.settings_device_switch, d.name))
                .setMessage(getString(R.string.settings_device_switch_detail, Device.current(this).name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        Kernel.switchTo(app, d);
                        runOnUiThread(() -> {
                            startActivity(new android.content.Intent(app, MainActivity.class)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
                            finish();
                        });
                    }, "switch device").start();
                })
                .show();
    }

    /** Whether a system is being deleted (deleteSystem), on the main thread. */
    private static boolean deleting;

    /**
     * A device's system deleted, to free its storage (tiann/iDroid#1291): one of those
     * installed, after asking, since its apps and data go with it. Not while a firmware is
     * downloaded or installed, as for a switch.
     */
    private void deleteSystem() {
        if (deleting) return;  // it says when it is done
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (Installer.busy()) {  // an IPA unpacked into a root: the deletion would wait for it
            android.widget.Toast.makeText(this, R.string.settings_delete_system_installing, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        java.util.List<Device> installed = new java.util.ArrayList<>();
        for (Device d : Device.listed()) if (d.installed(this)) installed.add(d);
        String[] names = new String[installed.size()];
        for (int i = 0; i < names.length; i++) {
            Device d = installed.get(i);
            names[i] = d.name + " · " + d.system + " " + d.version;
        }
        Dialogs.builder(this)
                .setTitle(R.string.settings_delete_system_choose)
                .setItems(names, (dialog, which) -> confirmDelete(installed.get(which)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDelete(Device d) {
        boolean now = d == Device.current(this);
        Dialogs.danger(Dialogs.builder(this)
                .setTitle(getString(R.string.settings_delete_system_confirm, d.system, d.name))
                .setMessage(getString(R.string.settings_delete_system_confirm_detail, d.name)
                        + (now ? "\n\n" + getString(R.string.settings_delete_system_running, d.name) : ""))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_delete_system_delete, (dialog, which) -> {
                    if (DownloadService.running() || deleting) return;
                    if (Installer.busy()) {  // an IPA came while the dialog was open
                        android.widget.Toast.makeText(this, R.string.settings_delete_system_installing, android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    deleting = true;
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        // Between the IPA worker's tasks: none is unpacking into this root as it
                        // goes, and the ones after leave it alone.
                        boolean moved;
                        try {
                            moved = Installer.between(() -> Kernel.deleteSystem(app, d));
                        } catch (Exception e) {
                            android.util.Log.e("iDroid", "cannot delete the system of " + d.name, e);
                            moved = false;
                        }
                        final boolean all = moved;
                        runOnUiThread(() -> {
                            if (now) {
                                // The app opens again at the guide's firmware step: this device went
                                // through the steps before it already. A root that could not be moved
                                // is still there to boot, as after a switch.
                                android.content.Intent open = d.installed(app)
                                        ? new android.content.Intent(app, MainActivity.class)
                                        : new android.content.Intent(app, SetupActivity.class).putExtra(SetupActivity.FIRMWARE_STEP, true);
                                startActivity(open.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
                                finish();
                            } else if (!isFinishing() && !isDestroyed()) {
                                render();
                            }
                            deleting = false;
                            finishDeleting(all ? null : app.getString(R.string.settings_delete_system_failed));
                        });
                    }, "delete system").start();
                })
                .show());
    }

    /**
     * Frees what Kernel.deleteSystem moved aside, in the background (some gigabytes of
     * files take a while), and says how much when it is done; `failed`, if not null, is said instead.
     */
    private void finishDeleting(String failed) {
        deleting = true;
        final android.content.Context app = getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            long before = Setup.freeStorage(app);
            boolean gone = Kernel.finishDeleting(app);
            long freed = Math.max(0, Setup.freeStorage(app) - before);
            main.post(() -> {
                deleting = false;
                String said = failed != null ? failed
                        : gone ? app.getString(R.string.settings_delete_system_done, Setup.bytes(freed))
                        : app.getString(R.string.settings_delete_system_failed);
                android.widget.Toast.makeText(app, said, android.widget.Toast.LENGTH_LONG).show();
            });
        }, "delete system files").start();
    }

    /** A backing scale and its pixels; at 2× iOS has no status-bar layout, so the clock is not shown. */
    private String qualityLabel(PhoneDisplay mode) {
        if (mode.quality == PhoneDisplay.AUTO) return getString(R.string.phone_quality_auto);
        String label = mode.scale + "× · " + mode.mode();
        return mode.scale == 2 ? label + " · " + getString(R.string.phone_quality_no_clock) : label;
    }

    private void chooseDisplay(android.content.SharedPreferences prefs, PhoneDisplay current, boolean zoom) {
        int[] choices = zoom ? PhoneDisplay.WIDTHS : new int[]{2, 3, PhoneDisplay.AUTO};
        String[] labels = new String[choices.length];
        int checked = 0;
        for (int i = 0; i < choices.length; i++) {
            int n = choices[i];
            if (n == (zoom ? current.points : current.quality)) checked = i;
            labels[i] = zoom ? getString(R.string.phone_points, n)
                    : qualityLabel(Device.phoneDisplay(this, current.points, n));
        }
        ui.choose(getString(zoom ? R.string.phone_zoom : R.string.phone_quality), labels, checked, which -> {
            prefs.edit().putInt(zoom ? PhoneDisplay.WIDTH : PhoneDisplay.SCALE, choices[which]).apply();
            hint = getString(R.string.phone_next_boot);
            render();
        });
    }

    // ---- Desktop on a computer ----

    private int[] currentTargetDisplayMetrics() {
        return Device.macTargetDisplayMetrics(this);
    }

    @SuppressWarnings("deprecation")
    private static String describeDisplay(Display d) {
        if (d == null) return "";
        DisplayMetrics dm = new DisplayMetrics();
        d.getRealMetrics(dm);
        String res = dm.widthPixels > 0 && dm.heightPixels > 0
                ? dm.widthPixels + "x" + dm.heightPixels
                : "";
        String name = d.getName();
        if (name != null) name = name.trim();
        if (name != null && !name.isEmpty() && !res.isEmpty()) return name + " (" + res + ")";
        if (!res.isEmpty()) return res;
        return name != null && !name.isEmpty() ? name : "External";
    }

    private String desktopSummary() {
        Display ext = MacExternalDisplay.pickDisplay(this);
        if (ext != null) return getString(R.string.mac_desktop_summary_connected, describeDisplay(ext));
        MacDesktop.Config cfg = MacDesktopPrefs.load(this);
        if (!cfg.enabled) return getString(R.string.mac_desktop_summary_off);
        int[] dm = currentTargetDisplayMetrics();
        return getString(R.string.mac_desktop_summary_on, MacDesktop.resolutionSummary(cfg, dm[0], dm[1], dm[2]));
    }

    private void macDesktop() {
        title.setText(R.string.mac_desktop_title);
        MacDesktop.Config cfg = MacDesktopPrefs.load(this);
        int[] dm = currentTargetDisplayMetrics();
        Display ext = MacExternalDisplay.pickDisplay(this);
        lastMacDisplayDesc = describeDisplay(ext);
        boolean devOn = Setup.developerOptions(this);
        boolean adbOn = MacDesktopPrefs.isUsbDebuggingEnabled(this);

        // 1. Live environment checklist
        LinearLayout envCard = group(getString(R.string.mac_desktop_status_heading));
        LinearLayout envBody = new LinearLayout(this);
        envBody.setOrientation(LinearLayout.VERTICAL);
        envBody.setPadding(dp(16), 0, dp(16), dp(16));
        envCard.addView(envBody);

        String androidFinding;
        int androidColor;
        if (Build.VERSION.SDK_INT >= 35) {
            androidFinding = getString(R.string.mac_desktop_check_android_uhid, Build.VERSION.RELEASE, Build.VERSION.SDK_INT);
            androidColor = GREEN;
        } else if (Build.VERSION.SDK_INT >= 30) {
            androidFinding = getString(R.string.mac_desktop_check_android_mirror, Build.VERSION.RELEASE, Build.VERSION.SDK_INT);
            androidColor = ui.warn;
        } else if (MacDesktop.Mode.supportsVirtualDisplay(Build.VERSION.SDK_INT)) {
            androidFinding = getString(R.string.mac_desktop_check_android_sdk, Build.VERSION.RELEASE, Build.VERSION.SDK_INT);
            androidColor = ui.warn;
        } else {
            androidFinding = getString(R.string.mac_desktop_check_android_mirror_sdk, Build.VERSION.RELEASE, Build.VERSION.SDK_INT);
            androidColor = ui.warn;
        }
        ui.check(envBody, getString(R.string.mac_desktop_check_android), androidFinding, androidColor);
        ui.check(envBody, getString(R.string.mac_desktop_check_dev),
                getString(devOn ? R.string.mac_desktop_check_dev_on : R.string.mac_desktop_check_dev_off),
                devOn ? GREEN : ui.warn);
        if (!devOn) {
            cardButton(envBody, getString(R.string.phantom_open_about),
                    v -> openSettingsAction(Settings.ACTION_DEVICE_INFO_SETTINGS));
        }
        ui.check(envBody, getString(R.string.mac_desktop_check_adb),
                getString(adbOn ? R.string.mac_desktop_check_adb_on : R.string.mac_desktop_check_adb_off),
                adbOn ? GREEN : ui.warn);
        if (devOn && !adbOn) {
            cardButton(envBody, getString(R.string.phantom_open_devoptions),
                    v -> openSettingsAction(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        }
        if (ext != null) {
            ui.check(envBody, getString(R.string.mac_desktop_check_display),
                    getString(R.string.mac_desktop_check_display_found, describeDisplay(ext)), GREEN);
        } else {
            neutralCheckRow(envBody, getString(R.string.mac_desktop_check_display),
                    getString(R.string.mac_desktop_check_display_none));
        }

        // 2. Computer setup guide (scrcpy)
        if (!cfg.setupDone || showDesktopSetup) {
            LinearLayout setupCard = group(getString(R.string.mac_desktop_setup_heading));
            LinearLayout setupBody = new LinearLayout(this);
            setupBody.setOrientation(LinearLayout.VERTICAL);
            setupBody.setPadding(dp(16), dp(12), dp(16), dp(16));
            setupCard.addView(setupBody);

            ui.label(setupBody, getString(R.string.mac_desktop_setup_body), 14, WHITE);
            codeBlockWithOs(setupBody, getString(R.string.mac_desktop_setup_install_label),
                    cfg.hostOs, cfg.hostOs.installCommand(), cfg);
            if (cfg.hostOs == MacDesktop.HostOs.LINUX) {
                TextView linuxNote = ui.label(setupBody, getString(R.string.mac_desktop_setup_linux_note), 13, GREY);
                linuxNote.setPadding(0, dp(8), 0, 0);
            }
            Button releasesBtn = cardButton(setupBody, getString(R.string.mac_desktop_setup_releases),
                    v -> UpdateCheck.open(this, MacDesktop.SCRCPY_RELEASES_URL));
            LinearLayout.LayoutParams relLp = (LinearLayout.LayoutParams) releasesBtn.getLayoutParams();
            relLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            relLp.topMargin = dp(12);
            relLp.rightMargin = 0;
            releasesBtn.setLayoutParams(relLp);

            Button doneBtn = ui.button(setupBody, getString(R.string.mac_desktop_setup_done), v -> {
                cfg.setupDone = true;
                showDesktopSetup = false;
                MacDesktopPrefs.save(this, cfg);
                render();
            });
            ui.primary(doneBtn);
            LinearLayout.LayoutParams doneLp = (LinearLayout.LayoutParams) doneBtn.getLayoutParams();
            doneLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            doneLp.topMargin = dp(8);
            doneLp.rightMargin = 0;
            doneBtn.setLayoutParams(doneLp);
        } else {
            LinearLayout setupRow = group(null);
            row(setupRow, getString(R.string.mac_desktop_setup_reopen),
                    getString(R.string.mac_desktop_setup_reopen_detail), v -> {
                        showDesktopSetup = true;
                        render();
                    });
        }

        // 3. Launch command & Start button
        LinearLayout launchCard = group(getString(R.string.mac_desktop_launch_heading));
        LinearLayout launchBody = new LinearLayout(this);
        launchBody.setOrientation(LinearLayout.VERTICAL);
        launchBody.setPadding(dp(16), dp(12), dp(16), dp(16));
        launchCard.addView(launchBody);

        if (cfg.mode.usesScrcpy()) {
            String cmd = MacDesktop.buildCommand(cfg, dm[0], dm[1], dm[2], Build.VERSION.SDK_INT);
            codeBlockWithOs(launchBody, getString(R.string.mac_desktop_launch_cmd_label),
                    cfg.hostOs, cmd, cfg);
            TextView tip = ui.label(launchBody,
                    getString(cfg.hostOs == MacDesktop.HostOs.MACOS
                            ? R.string.mac_desktop_launch_tip_macos : R.string.mac_desktop_launch_tip_pc),
                    13, GREY);
            tip.setPadding(0, dp(10), 0, 0);
        } else {
            ui.label(launchBody, getString(R.string.mac_desktop_launch_external_note), 14, GREY);
        }
        Button startBtn = ui.button(launchBody,
                getString(restartingMac ? R.string.mac_desktop_restarting : R.string.mac_desktop_start),
                v -> startMacDesktop(cfg));
        startBtn.setEnabled(!restartingMac);
        ui.primary(startBtn);
        LinearLayout.LayoutParams startLp = (LinearLayout.LayoutParams) startBtn.getLayoutParams();
        startLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
        startLp.topMargin = dp(14);
        startLp.rightMargin = 0;
        startBtn.setLayoutParams(startLp);

        // 4. Display & input options
        LinearLayout opts = group(getString(R.string.mac_desktop_options_heading));
        ui.switchRow(opts, getString(R.string.mac_desktop_enable),
                getString(cfg.enabled ? R.string.mac_desktop_enable_on : R.string.mac_desktop_enable_off),
                cfg.enabled, (button, checked) -> {
                    cfg.enabled = checked;
                    MacDesktopPrefs.save(this, cfg);
                    button.post(this::render);
                });
        row(opts, getString(R.string.mac_desktop_resolution),
                presetDetail(cfg, dm[0], dm[1], dm[2]), v -> chooseDesktopPreset(cfg));
        row(opts, getString(R.string.mac_desktop_mode),
                modeLabel(cfg.mode), v -> chooseDesktopMode(cfg));
        boolean swapAltCmd = MacDesktopPrefs.swapAltCmd(this);
        ui.switchRow(opts, getString(R.string.mac_desktop_swap_alt_cmd),
                getString(swapAltCmd ? R.string.mac_desktop_swap_alt_cmd_on : R.string.mac_desktop_swap_alt_cmd_off),
                swapAltCmd, (button, checked) -> {
                    MacDesktopPrefs.setSwapAltCmd(this, checked);
                    button.post(this::render);
                });
        ui.switchRow(opts, getString(R.string.mac_desktop_natural_scroll),
                getString(cfg.naturalScroll ? R.string.mac_desktop_natural_scroll_on : R.string.mac_desktop_natural_scroll_off),
                cfg.naturalScroll, (button, checked) -> {
                    cfg.naturalScroll = checked;
                    MacDesktopPrefs.save(this, cfg);
                    button.post(this::render);
                });
        ui.switchRow(opts, getString(R.string.mac_desktop_hide_overlay),
                getString(cfg.hideOverlay ? R.string.mac_desktop_hide_overlay_on : R.string.mac_desktop_hide_overlay_off),
                cfg.hideOverlay, (button, checked) -> {
                    cfg.hideOverlay = checked;
                    MacDesktopPrefs.save(this, cfg);
                    button.post(this::render);
                });
        if (cfg.mode.usesScrcpy() && MacDesktop.Mode.supportsAudioForward(Build.VERSION.SDK_INT)) {
            ui.switchRow(opts, getString(R.string.mac_desktop_forward_audio),
                    getString(cfg.forwardAudio ? R.string.mac_desktop_forward_audio_on : R.string.mac_desktop_forward_audio_off),
                    cfg.forwardAudio, (button, checked) -> {
                        cfg.forwardAudio = checked;
                        MacDesktopPrefs.save(this, cfg);
                        button.post(this::render);
                    });
        }
        if (cfg.mode.usesMirror()) {
            ui.switchRow(opts, getString(R.string.mac_desktop_turn_screen_off),
                    getString(cfg.turnScreenOff ? R.string.mac_desktop_turn_screen_off_on : R.string.mac_desktop_turn_screen_off_off),
                    cfg.turnScreenOff, (button, checked) -> {
                        cfg.turnScreenOff = checked;
                        MacDesktopPrefs.save(this, cfg);
                        button.post(this::render);
                    });
        }
        ui.footer(opts, getString(R.string.mac_desktop_footer));
    }

    /** Secondary button placed inside a card (#1C1C1E): use black background so it stands out. */
    private Button cardButton(LinearLayout parent, String label, View.OnClickListener click) {
        Button b = ui.button(parent, label, click);
        b.setBackgroundTintList(ColorStateList.valueOf(ui.bg));
        return b;
    }

    /** Neutral bullet row matching ui.check() alignment without showing a warning '!' mark. */
    private void neutralCheckRow(LinearLayout parent, String heading, String detail) {
        LinearLayout row = new LinearLayout(this);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_ui_dot);
        mark.setColorFilter(GREY);
        mark.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams markParams =
                new LinearLayout.LayoutParams(dp(26), dp(26));
        markParams.rightMargin = dp(10);
        row.addView(mark, markParams);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView l = new TextView(this);
        l.setText(heading);
        l.setTextColor(WHITE);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        l.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(l);
        TextView f = new TextView(this);
        f.setText(detail);
        f.setTextColor(GREY);
        f.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        words.addView(f);
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(row, ui.wrap(dp(16)));
    }

    /**
     * Renders a dark code block with an OS switcher (macOS | Windows | Linux) pinned to its
     * top-right corner, plus Copy and Share actions below.
     */
    private void codeBlockWithOs(LinearLayout parent, String headerLabel, MacDesktop.HostOs selected,
                                 String command, MacDesktop.Config cfg) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(ui.bg);
        boxBg.setCornerRadius(dp(10));
        boxBg.setStroke(dp(1), ui.line);
        box.setBackground(boxBg);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        parent.addView(box, ui.wrap(dp(10)));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView headTitle = ui.label(header, headerLabel, 12, GREY);
        headTitle.setSingleLine(true);
        headTitle.setEllipsize(TextUtils.TruncateAt.END);
        headTitle.setPadding(0, 0, dp(8), 0);
        headTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout osTabs = new LinearLayout(this);
        osTabs.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable tabsBg = new GradientDrawable();
        tabsBg.setColor(ui.card);
        tabsBg.setCornerRadius(dp(8));
        osTabs.setBackground(tabsBg);
        osTabs.setPadding(dp(2), dp(2), dp(2), dp(2));

        for (MacDesktop.HostOs os : MacDesktop.HostOs.values()) {
            boolean active = os == selected;
            TextView pill = new TextView(this);
            pill.setText(os.label);
            pill.setSingleLine(true);
            pill.setTextSize(11);
            pill.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            pill.setTextColor(active ? Color.BLACK : GREY);
            pill.setPadding(dp(7), dp(4), dp(7), dp(4));
            if (active) {
                GradientDrawable pillBg = new GradientDrawable();
                pillBg.setColor(ui.accent);
                pillBg.setCornerRadius(dp(6));
                pill.setBackground(pillBg);
            }
            pill.setOnClickListener(v -> {
                if (cfg.hostOs != os) {
                    cfg.hostOs = os;
                    MacDesktopPrefs.save(this, cfg);
                    render();
                }
            });
            osTabs.addView(pill);
        }
        header.addView(osTabs);
        box.addView(header, ui.wrap(0));

        TextView codeView = ui.label(box, command, 12, WHITE);
        codeView.setTypeface(Typeface.MONOSPACE);
        codeView.setTextIsSelectable(true);
        codeView.setPadding(0, dp(10), 0, dp(6));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button copyBtn = ui.button(actions, getString(R.string.mac_desktop_copy), null);
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("scrcpy", command));
            copyBtn.setText(R.string.mac_desktop_copied);
        });
        ui.button(actions, getString(R.string.mac_desktop_share), v -> {
            try {
                Intent share = new Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, command);
                startActivity(Intent.createChooser(share, getString(R.string.mac_desktop_share_title)));
            } catch (ActivityNotFoundException ignored) { }
        });
        box.addView(actions);
    }

    private String presetDetail(MacDesktop.Config cfg, int dispW, int dispH, int dispDpi) {
        if (cfg.preset == MacDesktop.Preset.AUTO) {
            return getString(R.string.mac_desktop_resolution_auto_detail,
                    MacDesktop.resolutionSummary(cfg, dispW, dispH, dispDpi));
        }
        if (cfg.preset == MacDesktop.Preset.CUSTOM) {
            return getString(R.string.mac_desktop_resolution_custom_detail,
                    MacDesktop.resolutionSummary(cfg, dispW, dispH, dispDpi));
        }
        return cfg.preset.label;
    }

    private String modeLabel(MacDesktop.Mode mode) {
        switch (mode) {
            case VIRTUAL_UHID: return getString(R.string.mac_desktop_mode_virtual_uhid);
            case MIRROR_UHID: return getString(R.string.mac_desktop_mode_mirror_uhid);
            case VIRTUAL_SDK: return getString(R.string.mac_desktop_mode_virtual_sdk);
            case MIRROR_SDK: return getString(R.string.mac_desktop_mode_mirror_sdk);
            case EXTERNAL_DISPLAY: return getString(R.string.mac_desktop_mode_external);
            default: return mode.name();
        }
    }

    private String modeDetail(MacDesktop.Mode mode) {
        switch (mode) {
            case VIRTUAL_UHID: return getString(R.string.mac_desktop_mode_virtual_uhid_desc);
            case MIRROR_UHID: return getString(R.string.mac_desktop_mode_mirror_uhid_desc);
            case VIRTUAL_SDK: return getString(R.string.mac_desktop_mode_virtual_sdk_desc);
            case MIRROR_SDK: return getString(R.string.mac_desktop_mode_mirror_sdk_desc);
            case EXTERNAL_DISPLAY: return getString(R.string.mac_desktop_mode_external_desc);
            default: return "";
        }
    }

    private void chooseDesktopPreset(MacDesktop.Config cfg) {
        MacDesktop.Preset[] presets = MacDesktop.Preset.values();
        String[] labels = new String[presets.length];
        int[] dm = currentTargetDisplayMetrics();
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == MacDesktop.Preset.AUTO) {
                MacDesktop.Config autoCfg = new MacDesktop.Config();
                autoCfg.preset = MacDesktop.Preset.AUTO;
                labels[i] = getString(R.string.mac_desktop_resolution_auto_detail,
                        MacDesktop.resolutionSummary(autoCfg, dm[0], dm[1], dm[2]));
            } else if (presets[i] == MacDesktop.Preset.CUSTOM) {
                labels[i] = getString(R.string.mac_desktop_resolution_custom_detail,
                        cfg.customWidth + "\u00d7" + cfg.customHeight);
            } else {
                labels[i] = presets[i].label;
            }
        }
        ui.choose(getString(R.string.mac_desktop_resolution), labels, cfg.preset.ordinal(), which -> {
            MacDesktop.Preset picked = presets[which];
            if (picked == MacDesktop.Preset.CUSTOM) {
                promptCustomResolution(cfg);
            } else {
                cfg.preset = picked;
                MacDesktopPrefs.save(this, cfg);
                render();
            }
        });
    }

    private void promptCustomResolution(MacDesktop.Config cfg) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(24), dp(8), dp(24), dp(4));

        TextView note = new TextView(this);
        note.setText(R.string.mac_desktop_custom_hint);
        note.setTextColor(GREY);
        note.setTextSize(13);
        form.addView(note);

        int fieldPad = dp(14);
        EditText widthInput = new EditText(this);
        widthInput.setHint(R.string.mac_desktop_custom_width);
        widthInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        widthInput.setTextColor(WHITE);
        widthInput.setHintTextColor(GREY);
        widthInput.setText(String.valueOf(cfg.customWidth));
        widthInput.setBackgroundResource(R.drawable.dialog_input_bg);
        widthInput.setPadding(fieldPad, dp(12), fieldPad, dp(12));
        form.addView(widthInput, ui.wrap(dp(12)));

        EditText heightInput = new EditText(this);
        heightInput.setHint(R.string.mac_desktop_custom_height);
        heightInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        heightInput.setTextColor(WHITE);
        heightInput.setHintTextColor(GREY);
        heightInput.setText(String.valueOf(cfg.customHeight));
        heightInput.setBackgroundResource(R.drawable.dialog_input_bg);
        heightInput.setPadding(fieldPad, dp(12), fieldPad, dp(12));
        form.addView(heightInput, ui.wrap(dp(8)));

        Dialogs.builder(this)
                .setTitle(R.string.mac_desktop_custom_title)
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    int parsedW = cfg.customWidth;
                    int parsedH = cfg.customHeight;
                    try { parsedW = Integer.parseInt(widthInput.getText().toString().trim()); }
                    catch (NumberFormatException ignored) { }
                    try { parsedH = Integer.parseInt(heightInput.getText().toString().trim()); }
                    catch (NumberFormatException ignored) { }
                    cfg.preset = MacDesktop.Preset.CUSTOM;
                    cfg.customWidth = MacDesktop.clampWidth(Math.max(parsedW, parsedH));
                    cfg.customHeight = MacDesktop.clampHeight(Math.min(parsedW, parsedH));
                    MacDesktopPrefs.save(this, cfg);
                    render();
                })
                .show();
    }

    private void chooseDesktopMode(MacDesktop.Config cfg) {
        MacDesktop.Mode[] modes = MacDesktop.Mode.supportedModesForApi(Build.VERSION.SDK_INT);
        String[] labels = new String[modes.length];
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == cfg.mode) checked = i;
            labels[i] = modeLabel(modes[i]) + " — " + modeDetail(modes[i]);
        }
        ui.choose(getString(R.string.mac_desktop_mode), labels, checked, which -> {
            cfg.mode = modes[which];
            MacDesktopPrefs.save(this, cfg);
            render();
        });
    }

    private void startMacDesktop(MacDesktop.Config cfg) {
        if (restartingMac) return;
        cfg.enabled = true;
        MacDesktopPrefs.save(this, cfg);
        final String desiredSpec = MacDesktop.panelSpec(Device.macPanelGeometry(this));
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            final String runningSpec = Kernel.probeRunningMacPanelSpec(app);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (runningSpec == null || runningSpec.equals(desiredSpec)) {
                    openMainActivity();
                    return;
                }
                String body = runningSpec.isEmpty()
                        ? getString(R.string.mac_desktop_restart_body_unknown, desiredSpec)
                        : getString(R.string.mac_desktop_restart_body, runningSpec);
                Dialogs.danger(Dialogs.builder(this)
                        .setTitle(getString(R.string.mac_desktop_restart_title, desiredSpec))
                        .setMessage(body)
                        .setNegativeButton(R.string.mac_desktop_open_without_restart, (d, w) -> openMainActivity())
                        .setPositiveButton(R.string.mac_desktop_restart_now, (d, w) -> {
                            if (restartingMac) return;
                            restartingMac = true;
                            render();
                            new Thread(() -> {
                                Kernel.restartMac(app);
                                runOnUiThread(() -> {
                                    restartingMac = false;
                                    if (!isFinishing() && !isDestroyed()) reopenMainActivityAfterRestart();
                                });
                            }, "restart-mac").start();
                        })
                        .show());
            });
        }, "probe-mac").start();
    }

    private boolean startingSafe;

    private void safeStart() {
        if (startingSafe || deleting) return;
        if (DownloadService.running()) {
            android.widget.Toast.makeText(this, R.string.settings_device_busy, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (Installer.busy()) {
            android.widget.Toast.makeText(this, R.string.settings_delete_system_installing, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (Setup.needed(this)) {
            startActivity(new Intent(this, SetupActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.safe_start).setMessage(R.string.safe_detail)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (startingSafe || deleting) return;
                    startingSafe = true;
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        String failure = null;
                        try {
                            if (Kernel.safeBoot(app) != Kernel.State.RUNNING)
                                failure = getString(R.string.safe_failed);
                        } catch (java.io.IOException | RuntimeException e) {
                            failure = getString(R.string.safe_failed) + " " + e.getMessage();
                        }
                        String error = failure;
                        runOnUiThread(() -> {
                            startingSafe = false;
                            if (isDestroyed() || isFinishing()) return;
                            if (error == null) reopenMainActivityAfterRestart();
                            else android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_LONG).show();
                        });
                    }, "safe boot").start();
                }).show();
    }

    private void openMainActivity() {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private void reopenMainActivityAfterRestart() {
        startActivity(new Intent(this, MainActivity.class)
                .setAction(MainActivity.ACTION_MAC_RESTARTED)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private boolean lanAllowed() {
        return checkSelfPermission(LAN) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private int lanSummary() {
        return lanAllowed() ? R.string.net_lan_on : R.string.net_lan_off;
    }

    private void manageLan() {
        if (!lanAllowed() && (shouldShowRequestPermissionRationale(LAN)
                || !getSharedPreferences("panel", MODE_PRIVATE).getBoolean("lanAsked", false))) {
            requestPermissions(new String[]{LAN}, REQUEST_LAN);
            return;
        }
        appPermissions();
    }

    private int locationSummary() {
        return LocationLink.granted(this) ? R.string.location_allowed : R.string.location_denied;
    }

    // Users can revoke access here, or enable it after Android stops prompting.
    private void appPermissions() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException e) {
            openSettingsAction(Settings.ACTION_SETTINGS);
        }
    }

    private void openSettingsAction(String action) {
        try {
            startActivity(new Intent(action));
        } catch (ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, action, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void about() {
        title.setText(R.string.settings_about);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(0, dp(16), 0, dp(8));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        head.addView(icon, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView name = label(head, "iDroid", 24, WHITE);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0, dp(10), 0, 0);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        label(head, getString(R.string.settings_version, version()), 14, GREY).setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(head);

        paragraph(getString(R.string.about_body));
        LinearLayout identity = group(null);
        String customSerial = Kernel.serial(this);
        String serialDetail = customSerial != null
                ? customSerial
                : getString(R.string.settings_serial_default, Kernel.defaultSerial(this));
        row(identity, getString(R.string.settings_serial), serialDetail, v -> editSerial());
        LinearLayout g = group(null);
        row(g, getString(R.string.about_site), "idroid.run", v -> UpdateCheck.open(this, SITE));
        row(g, getString(R.string.about_source), "github.com/" + UpdateCheck.REPO, v -> UpdateCheck.open(this, SOURCE));
        row(g, getString(R.string.about_releases), null, v -> UpdateCheck.open(this, SOURCE + "/releases"));
        LinearLayout legal = group(null);
        row(legal, getString(R.string.settings_licenses), null, v -> go(Page.LICENSES));
        paragraph(getString(R.string.about_firmware));
        paragraph(getString(R.string.about_trademark));
    }

    private void licenses() {
        title.setText(R.string.settings_licenses);
        paragraph(getString(R.string.licenses_body));
        LinearLayout g = group(null);
        row(g, getString(R.string.licenses_gpl), "GPL-3.0-or-later", v -> showText("LICENSE"));
        if (hasAsset("NOTICES.txt"))
            row(g, getString(R.string.licenses_notices), null, v -> showText("NOTICES.txt"));

        g = group(getString(R.string.licenses_components));
        row(g, "reims-vgpu", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/reims-vgpu"));
        row(g, "metal2vulkan", "GPL-2.0-or-later OR LGPL-3.0-or-later",
                v -> UpdateCheck.open(this, "https://github.com/steelbrain/metal2vulkan"));
        row(g, "go-apfs", "Apache-2.0", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-apfs"));
        row(g, "lzfse-cgo (LZFSE)", "MIT, BSD-3-Clause", v -> UpdateCheck.open(this, "https://github.com/blacktop/lzfse-cgo"));
        row(g, "go-plist", "BSD", v -> UpdateCheck.open(this, "https://github.com/blacktop/go-plist"));
        row(g, "golang-lru", "MPL-2.0", v -> UpdateCheck.open(this, "https://github.com/hashicorp/golang-lru"));
        row(g, "Go", "BSD-3-Clause", v -> UpdateCheck.open(this, "https://go.dev/LICENSE"));
        row(g, getString(R.string.licenses_robot), "CC BY 3.0",
                v -> UpdateCheck.open(this, "https://developer.android.com/distribute/marketing-tools/brand-guidelines"));
    }

    private void showText(String asset) {
        textAsset = asset;
        go(Page.TEXT);
    }

    private void text() {
        title.setText("LICENSE".equals(textAsset) ? R.string.licenses_gpl : R.string.licenses_notices);
        TextView t = label(body, reflow(readAsset(textAsset)), 13, WHITE);
        t.setTextIsSelectable(true);
    }

    /**
     * A license file's lines, broken for a terminal's 80 columns, made into paragraphs that the
     * screen breaks: a line goes on the one before it unless it is blank, or indented (a
     * paragraph's or a section's start), or the one before is blank or a part's heading
     * ("== name", scripts/build-apk.sh).
     */
    static String reflow(String text) {
        StringBuilder out = new StringBuilder();
        String before = "";
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            boolean joins = !before.trim().isEmpty() && !line.trim().isEmpty() && !line.startsWith(" ")
                    && !line.startsWith("\t") && !line.startsWith("==") && !before.startsWith("==");
            if (joins) out.append(' ').append(line.trim());
            else out.append(out.length() > 0 ? "\n" : "").append(line.trim());
            before = line;
        }
        return out.toString();
    }

    // ---- what the rows do ----

    private void checkUpdate() {
        if (checking) return;
        checking = true;
        if (updateDetail != null) {
            updateDetail.setText(R.string.update_checking);
            updateDetail.setTextColor(GREY);
        }
        UpdateCheck.check(this, (newer, error) -> {
            checking = false;
            if (isFinishing() || isDestroyed()) return;
            if (updateDetail != null) {
                if (error != null) {
                    updateDetail.setText(getString(R.string.update_failed, error));
                    updateDetail.setTextColor(RED);
                } else if (newer == null) {
                    updateDetail.setText(getString(R.string.update_latest, version()));
                    updateDetail.setTextColor(GREEN);
                } else {
                    updateDetail.setText(getString(R.string.update_available, newer.version));
                    updateDetail.setTextColor(GREEN);
                }
            }
            if (newer != null) UpdateCheck.offer(this, newer, false);
        });
    }

    /** Read only when opened. No archive, saved history or share intent. */
    private void showCrashes() {
        Device device = Device.current(this);
        if (!device.ios() || crashes != null) return;
        AlertDialog dialog = Dialogs.builder(this).setTitle(R.string.crashes_title)
                .setMessage(R.string.crashes_reading).setPositiveButton(android.R.string.ok, null).show();
        crashes = dialog;
        dialog.setOnDismissListener(d -> crashes = null);
        new Thread(() -> {
            java.util.List<AppCrashes.Entry> entries;
            try {
                entries = AppCrashes.read(new java.io.File(device.home(this), "ikernel.log"));
            } catch (IOException | SecurityException | UnsupportedOperationException e) {
                entries = null;
            }
            final java.util.List<AppCrashes.Entry> found = entries;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                if (device != Device.current(this)) { dialog.dismiss(); return; }
                if (found == null) { dialog.setMessage(getString(R.string.crashes_failed)); return; }
                StringBuilder message = new StringBuilder(getString(R.string.crashes_scope,
                        AppCrashes.GROUPS, AppCrashes.LIMIT / 1024));
                if (found.isEmpty()) message.append("\n\n").append(getString(R.string.crashes_empty));
                for (AppCrashes.Entry e : found) {
                    message.append("\n\n").append(getString(e.extension ? R.string.crashes_extension
                            : R.string.crashes_app, e.process, e.signal, e.count));
                }
                dialog.setMessage(message);
            });
        }, "app-crashes").start();
    }

    private void previewLogs() {
        if (collecting) return;
        collecting = true;
        android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String text = LogShare.excerpt(app);
            runOnUiThread(() -> {
                collecting = false;
                if (isFinishing() || isDestroyed()) return;
                android.widget.EditText editor = new android.widget.EditText(this);
                editor.setMaxLines(10);
                editor.setTextSize(13);
                editor.setSaveEnabled(false);
                editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editor.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(40000)});
                editor.setText(text);
                Dialogs.builder(this).setTitle(R.string.logs_text).setMessage(R.string.logs_text_detail)
                        .setView(editor).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.exit_share, (d, w) ->
                                LogShare.shareSummary(this, editor.getText().toString())).show();
            });
        }, "log-preview").start();
    }

    /** The logs in an archive (LogShare), made on a thread of its own, then the share sheet. */
    private void shareLogs() {
        if (collecting) return;
        collecting = true;
        if (logsDetail != null) {
            logsDetail.setText(R.string.logs_collecting);
            logsDetail.setTextColor(GREY);
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            java.io.File zip = null;
            String error = null;
            try {
                zip = LogShare.collect(app);
            } catch (IOException | RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            final java.io.File z = zip;
            final String err = error;
            runOnUiThread(() -> {
                collecting = false;
                if (isFinishing() || isDestroyed()) return;
                if (logsDetail != null) {
                    logsDetail.setText(z != null ? getString(R.string.settings_logs_detail) : getString(R.string.logs_failed, err));
                    logsDetail.setTextColor(z != null ? GREY : RED);
                }
                if (z != null) LogShare.share(this, z);
            });
        }, "logs").start();
    }

    private void feedback() {
        String soc = Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : Build.HARDWARE;
        String phone = Build.MANUFACTURER + " " + Build.MODEL + ", " + soc
                + ", Android " + Build.VERSION.RELEASE;
        String version = version();
        // Show exactly what goes in the URL before leaving the app. Keep the chooser
        // for questions, ideas and reports without device details.
        String[] choices = {getString(R.string.feedback_prefill) + "\n" + version + " · " + phone,
                getString(R.string.feedback_chooser)};
        Dialogs.builder(this).setTitle(R.string.settings_feedback)
                .setItems(choices, (dialog, which) -> {
                    // Use the field ids in bug.yml. A body parameter bypasses the required form.
                    String url = which == 0 ? android.net.Uri.parse(SOURCE + "/issues/new").buildUpon()
                            .appendQueryParameter("template", "bug.yml")
                            .appendQueryParameter("version", version)
                            .appendQueryParameter("device", phone).build().toString()
                            : SOURCE + "/issues/new/choose";
                    UpdateCheck.open(this, url);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    /** This device and app, as a Markdown list: the logs' device.txt. */
    static String device(android.content.Context c) {
        StringBuilder s = new StringBuilder();
        s.append("- iDroid: ").append(UpdateCheck.currentVersion(c)).append('\n');
        s.append("- Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) s.append("- SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        else s.append("- Hardware: ").append(Build.HARDWARE).append('\n');
        s.append("- Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append("- ROM: ").append(Build.DISPLAY).append('\n');
        s.append("- Kernel: ").append(Setup.kernelRelease()).append('\n');
        s.append("- Memory: ").append(Setup.bytes(Setup.totalMemory(c))).append('\n');
        Setup.CpuCheck cpu = Setup.checkCpu();
        String missing = cpu.missingRequired;
        s.append("- CPU: ").append(missing == null ? "ok" : missing.isEmpty() ? "not arm64" : "missing " + missing)
                .append(cpu.emulated == null ? "" : ", in software: " + cpu.emulated).append('\n');
        s.append("- Setup: ").append(Setup.needed(c) ? "not done" : "done")
                .append(", firmware ").append(Kernel.hasFirmware(c) ? "installed" : "not installed").append('\n');
        return s.toString();
    }

    private String version() {
        return UpdateCheck.currentVersion(this);
    }

    // ---- the pieces ----

    private int dp(float v) {
        return ui.dp(v);
    }

    private TextView label(LinearLayout parent, CharSequence s, float sp, int color) {
        return ui.label(parent, s, sp, color);
    }

    private void paragraph(CharSequence s) {
        ui.paragraph(body, s);
    }

    /** A card of rows, with a heading above it if one is given. */
    private LinearLayout group(String heading) {
        return ui.card(body, heading);
    }

    /** A row of a card: its label, a line under it if given (returned, to change), and a chevron. */
    private TextView row(LinearLayout group, String label, String detail, View.OnClickListener click) {
        return ui.row(group, label, detail, click);
    }

    private boolean hasAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return getString(R.string.licenses_missing, name);
        }
    }
}
