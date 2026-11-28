package com.localshare.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ArrayAdapter;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private final int ink = Color.rgb(30, 51, 42), green = Color.rgb(53, 120, 96), muted = Color.rgb(115, 129, 120);
    private final int background = Color.rgb(245, 247, 244), line = Color.rgb(223, 230, 222);
    private ShareStore store;
    private LinearLayout page, shell, content, shareList;
    private TextView serviceStatus, address, deviceTitle, shareCount;
    private Button toggle;
    private ImageView qr;
    private String qrUrl = "", shareSnapshot = "";
    private int selectedTab;
    private boolean lastStorageGranted;
    private final Handler handler = new Handler();
    private final Runnable poll = new Runnable() {
        public void run() {
            refreshStatus();
            if (selectedTab == 1 && shareList != null) {
                String next = store.getShares().toString();
                if (!next.equals(shareSnapshot)) renderShares();
            }
            handler.postDelayed(this, 2000);
        }
    };

    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = AppState.store(this);
        lastStorageGranted = storageGranted();
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 27 ? background : ink);
        shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(background);
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(shell);
        showTab(0);
        startSharing();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 71);
    }
    protected void onResume() { super.onResume(); if (!ShareService.running) startSharing(); boolean granted = storageGranted(); if (granted != lastStorageGranted) { lastStorageGranted = granted; showTab(selectedTab); } handler.removeCallbacks(poll); handler.post(poll); }
    protected void onPause() { handler.removeCallbacks(poll); super.onPause(); }
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 72) showTab(selectedTab);
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout vertical() { LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); return box; }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setLineSpacing(dp(3), 1); return view;
    }
    private GradientDrawable rounded(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(fill); d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(dp(1), stroke); return d;
    }
    private void gap(LinearLayout box, int height) { View v = new View(this); box.addView(v, new LinearLayout.LayoutParams(1, dp(height))); }
    private Button button(String title, boolean primary, Runnable action) {
        Button b = new Button(this); b.setText(title); b.setTextSize(14); b.setAllCaps(false);
        b.setTextColor(primary ? Color.WHITE : green); b.setBackground(rounded(primary ? green : Color.WHITE, primary ? 0 : line, 12));
        b.setMinHeight(dp(46)); b.setMinimumHeight(dp(46)); b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setOnClickListener(v -> action.run()); return b;
    }
    private LinearLayout card(LinearLayout parent) {
        LinearLayout box = vertical(); box.setPadding(dp(20), dp(20), dp(20), dp(20)); box.setBackground(rounded(Color.WHITE, line, 20));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.bottomMargin = dp(16); parent.addView(box, p); return box;
    }
    private void rowButtons(LinearLayout parent, Button... buttons) {
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < buttons.length; i++) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); if (i > 0) p.leftMargin = dp(8); row.addView(buttons[i], p); }
        parent.addView(row);
    }
    private void showTab(int tab) {
        selectedTab = tab; shell.removeAllViews(); serviceStatus = null; toggle = null; qr = null; deviceTitle = null; shareCount = null; shareList = null;
        LinearLayout mast = new LinearLayout(this); mast.setGravity(Gravity.CENTER_VERTICAL); mast.setPadding(dp(22), dp(14), dp(22), dp(8));
        mast.addView(text("手机共享", 20, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button donate = button("赞赏 ♡", false, this::donation); mast.addView(donate, new LinearLayout.LayoutParams(dp(86), dp(42))); shell.addView(mast);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true);
        content = vertical(); content.setPadding(dp(22), dp(16), dp(22), dp(20)); scroll.addView(content);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this); nav.setPadding(dp(18), dp(10), dp(18), dp(12)); nav.setBackgroundColor(Color.WHITE);
        String[] tabs = {"连接", "共享", "设置"};
        for (int i = 0; i < tabs.length; i++) { final int index = i; Button b = button(tabs[i], i == tab, () -> showTab(index)); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(48), 1); if (i > 0) p.leftMargin = dp(8); nav.addView(b, p); }
        shell.addView(nav);
        if (tab == 0) home(); else if (tab == 1) shares(); else settings();
        refreshStatus();
    }
    private void home() {
        content.addView(text("你的文件，随时可达。", 28, ink, true)); gap(content, 8);
        content.addView(text("电脑与手机，同一个 Wi-Fi 就能分享。", 14, muted, false)); gap(content, 16);
        LinearLayout status = card(content);
        serviceStatus = text("正在开启共享服务…", 16, green, true); status.addView(serviceStatus); gap(status, 8);
        deviceTitle = text("", 14, muted, false); status.addView(deviceTitle); gap(status, 16);
        toggle = button("关闭共享服务", false, () -> { if (ShareService.running) stopService(new Intent(this, ShareService.class)); else startSharing(); handler.postDelayed(this::refreshStatus, 250); });
        status.addView(toggle);
        LinearLayout connect = card(content); connect.setGravity(Gravity.CENTER_HORIZONTAL);
        connect.addView(text("扫描二维码，打开共享页面", 16, ink, true)); gap(connect, 12);
        qr = new ImageView(this); qr.setContentDescription("浏览器访问共享页面的二维码"); connect.addView(qr, new LinearLayout.LayoutParams(dp(206), dp(206))); gap(connect, 10);
        address = text("", 16, green, true); address.setTextIsSelectable(true); address.setGravity(Gravity.CENTER); connect.addView(address); gap(connect, 14);
        rowButtons(connect, button("复制地址", false, () -> { String url = localUrl(); if (url.isEmpty()) toast("请先连接 Wi-Fi 或开启手机热点"); else copy("共享地址", url); }), button("打开网页", true, () -> {
            if (!ShareService.running) { toast("请先开启共享服务"); return; }
            String url = localUrl(); if (url.isEmpty()) url = "http://127.0.0.1:" + store.getPort();
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception e) { toast("请安装浏览器后打开 " + url); }
        }));
        shareCount = text("", 13, muted, false); gap(content, 4); content.addView(shareCount); gap(content, 14);
        content.addView(button("＋ 添加共享文件或文件夹", true, this::picker));
        if (!storageGranted()) { gap(content, 16); LinearLayout access = card(content); access.addView(text("允许访问手机文件", 16, ink, true)); gap(access, 6); access.addView(text("首次使用请授权文件访问，再选择需要共享的文件或文件夹。", 13, muted, false)); gap(access, 12); access.addView(button("授权文件访问", false, this::requestStorage)); }
        gap(content, 8); content.addView(text("提示：地址需要带端口，例如 http://192.168.1.5:8080。双方连接同一网络；手机热点也可以。", 12, muted, false));
    }
    private String localUrl() { return NetworkAddress.primaryUrl(store.getPort()); }
    private void refreshStatus() {
        if (serviceStatus != null) {
            serviceStatus.setText(ShareService.running ? "● 共享服务已开启" : "○ 共享服务已关闭");
            serviceStatus.setTextColor(ShareService.running ? green : muted);
            if (!ShareService.lastError.isEmpty()) serviceStatus.setText("服务启动失败：" + ShareService.lastError);
            toggle.setText(ShareService.running ? "关闭共享服务" : "开启共享服务");
            JSONObject config = store.snapshotSettings(); deviceTitle.setText(config.optString("deviceName") + "  ·  端口 " + store.getPort());
            shareCount.setText("已共享 " + store.getShares().length() + " 个项目 · 网页修改文件时需管理密码");
            String url = ShareService.running ? localUrl() : "";
            address.setText(url.isEmpty() ? (ShareService.running ? "等待 Wi-Fi / 手机热点连接" : "开启服务后显示访问地址") : url);
            if (!url.equals(qrUrl) || qr.getDrawable() == null) {
                qrUrl = url;
                if (url.isEmpty()) { qr.setImageDrawable(null); qr.setVisibility(View.GONE); }
                else { qr.setVisibility(View.VISIBLE); qr.setImageBitmap(qrBitmap(url)); }
            }
        }
    }
    private Bitmap qrBitmap(String value) {
        try {
            HashMap<EncodeHintType,Object> options = new HashMap<>(); options.put(EncodeHintType.MARGIN, 2);
            BitMatrix matrix = new MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 600, 600, options);
            int[] pixels = new int[600 * 600]; for (int y = 0; y < 600; y++) for (int x = 0; x < 600; x++) pixels[y * 600 + x] = matrix.get(x, y) ? ink : Color.WHITE;
            return Bitmap.createBitmap(pixels, 600, 600, Bitmap.Config.ARGB_8888);
        } catch (Exception e) { toast("二维码生成失败，可复制地址访问"); return null; }
    }
    private void startSharing() {
        try { startForegroundService(new Intent(this, ShareService.class)); } catch (Exception e) { ShareService.lastError = e.getMessage(); toast("无法启动共享服务，请重新打开应用"); }
    }
    private void shares() {
        content.addView(text("共享空间", 30, ink, true)); gap(content, 8);
        content.addView(text("只共享你选择的内容。取消共享不会删除原文件。", 13, muted, false)); gap(content, 20);
        content.addView(button("＋ 添加文件或文件夹", true, this::picker)); gap(content, 20);
        shareList = vertical(); content.addView(shareList); renderShares();
    }
    private void renderShares() {
        if (shareList == null) return; shareList.removeAllViews(); JSONArray values = store.getShares(); shareSnapshot = values.toString();
        if (values.length() == 0) { LinearLayout empty = card(shareList); empty.addView(text("还没有共享项目", 18, ink, true)); gap(empty, 8); empty.addView(text("选择手机上的文件夹、照片、视频或其他文件，它们就会出现在网页上。", 14, muted, false)); }
        for (int i = 0; i < values.length(); i++) {
            JSONObject share = values.optJSONObject(i); if (share == null) continue;
            LinearLayout item = card(shareList); item.addView(text((share.optBoolean("isDirectory") ? "▤  " : "▧  ") + share.optString("name"), 17, ink, true)); gap(item, 6);
            TextView path = text(share.optString("path"), 12, muted, false); path.setTextIsSelectable(true); item.addView(path); gap(item, 8);
            item.addView(text(share.optBoolean("passwordSet") ? "已设置访问密码" : "访问无需密码", 12, green, false)); gap(item, 14);
            rowButtons(item, button("访问密码", false, () -> editSharePassword(share)), button("取消共享", false, () -> {
                new AlertDialog.Builder(this).setTitle("取消共享？").setMessage(share.optString("name") + " 将从网页中移除，手机上的原文件保留。")
                    .setNegativeButton("返回", null).setPositiveButton("取消共享", (dialog, which) -> { store.removeShare(share.optString("id")); renderShares(); }).show();
            }));
        }
    }
    private EditText input(LinearLayout parent, String label, String value, String hint, boolean password, boolean numeric) {
        parent.addView(text(label, 13, muted, true)); gap(parent, 5);
        EditText e = new EditText(this); e.setSingleLine(true); e.setText(value); e.setHint(hint); e.setTextSize(15); e.setTextColor(ink);
        e.setPadding(dp(14), dp(10), dp(14), dp(10)); e.setBackground(rounded(background, line, 10));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else if (numeric) e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        parent.addView(e, new LinearLayout.LayoutParams(-1, dp(48))); gap(parent, 16); return e;
    }
    private void settings() {
        JSONObject config = store.snapshotSettings();
        content.addView(text("按你的方式共享", 28, ink, true)); gap(content, 8); content.addView(text("这些设置也可以通过网页的管理入口修改。", 13, muted, false)); gap(content, 20);
        LinearLayout form = card(content);
        EditText device = input(form, "手机显示名称", config.optString("deviceName"), "例如：我的手机", false, false);
        EditText title = input(form, "网页标题", config.optString("title"), "例如：我的共享空间", false, false);
        EditText subtitle = input(form, "网页说明小字", config.optString("subtitle"), "欢迎访问我的共享文件", false, false);
        EditText limit = input(form, "单次下载大小上限（GB）", String.valueOf(config.optDouble("maxDownloadGb", 5)), "默认 5，可填写小数", false, true);
        EditText port = input(form, "访问端口", String.valueOf(store.getPort()), "8080", false, true);
        form.addView(text("上限同时应用于单文件和批量 ZIP 的原文件总大小。名称仅修改本应用的展示名称。", 12, muted, false)); gap(form, 16);
        form.addView(button("保存设置", true, () -> {
            try {
                int newPort = Integer.parseInt(port.getText().toString().trim()); if (newPort < 1024 || newPort > 65535) throw new Exception("端口范围为 1024–65535");
                JSONObject updates = new JSONObject(); updates.put("deviceName", device.getText().toString().trim()); updates.put("title", title.getText().toString().trim());
                updates.put("subtitle", subtitle.getText().toString().trim()); updates.put("maxDownloadGb", Double.parseDouble(limit.getText().toString().trim()));
                boolean restart = newPort != store.getPort() && ShareService.running;
                store.updateSettings(updates); store.setPort(newPort);
                if (restart) { stopService(new Intent(this, ShareService.class)); handler.postDelayed(this::startSharing, 600); }
                toast("设置已保存" + (restart ? "，服务正在重启" : ""));
            } catch (Exception e) { toast("保存失败：" + e.getMessage()); }
        }));
        LinearLayout admin = card(content); admin.addView(text("网页管理密码", 17, ink, true)); gap(admin, 8);
        admin.addView(text("网页修改设置、上传、重命名、删除等操作需要此密码。请只提供给你信任的人。", 13, muted, false)); gap(admin, 14);
        rowButtons(admin, button("查看 / 复制", false, this::showAdminPassword), button("修改密码", false, this::changeAdminPassword));
        LinearLayout storage = card(content); storage.addView(text("文件访问权限", 17, ink, true)); gap(storage, 8); storage.addView(text(storageGranted() ? "已授权。可管理手机公共存储文件。" : "尚未授权，添加共享前请允许文件访问。", 13, muted, false)); gap(storage, 12);
        storage.addView(button("管理文件访问权限", false, this::requestStorage)); gap(content, 2);
        content.addView(text("手机共享 1.0.2 · Android 8.0 及以上\n文件通过局域网直接传输，不经过云端。", 12, muted, false));
        gap(content, 12); content.addView(button("开源许可", false, () -> {
            try (java.io.InputStream in = getAssets().open("licenses/ZXING-APACHE-2.0.txt"); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096]; int n; while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                TextView license = text("ZXing Core 3.5.3 · Copyright ZXing authors\nhttps://github.com/zxing/zxing\n\n" + out.toString("UTF-8"), 12, muted, false); license.setPadding(dp(20), dp(10), dp(20), dp(10));
                ScrollView scroll = new ScrollView(this); scroll.addView(license); new AlertDialog.Builder(this).setTitle("开源许可").setView(scroll).setPositiveButton("关闭", null).show();
            } catch (Exception error) { toast("许可证位于项目 licenses 目录"); }
        }));
    }
    private void showAdminPassword() {
        String password = store.getAdminPassword();
        new AlertDialog.Builder(this).setTitle("网页管理密码").setMessage(password + "\n\n在网页点击管理入口，输入此密码即可管理文件和应用设置。")
                .setNegativeButton("关闭", null).setPositiveButton("复制密码", (d,w) -> copy("管理密码", password)).show();
    }
    private void changeAdminPassword() {
        LinearLayout form = vertical(); form.setPadding(dp(24), dp(12), dp(24), 0);
        EditText password = input(form, "新管理密码（至少 8 位）", "", "输入新密码", true, false);
        EditText repeat = input(form, "再次输入", "", "确认新密码", true, false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("修改网页管理密码").setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            try { String next = password.getText().toString(); if (!next.equals(repeat.getText().toString())) throw new Exception("两次密码不一致");
                JSONObject change = new JSONObject(); change.put("adminPassword", next); store.updateSettings(change); dialog.dismiss(); toast("密码已修改，请在网页重新登录");
            } catch (Exception e) { toast(e.getMessage()); }
        })); dialog.show();
    }
    private void editSharePassword(JSONObject share) {
        LinearLayout form = vertical(); form.setPadding(dp(24), dp(10), dp(24), 0);
        EditText password = input(form, "访问密码（留空清除密码）", "", "输入新访问密码", true, false);
        form.addView(text("修改后，网页访问者需要重新解锁此共享。", 12, muted, false));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(share.optString("name")).setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            try { store.setSharePassword(share.optString("id"), password.getText().toString()); dialog.dismiss(); renderShares(); toast("访问密码已更新"); }
            catch (Exception e) { toast(e.getMessage()); }
        })); dialog.show();
    }
    private boolean storageGranted() {
        return Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager() : checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }
    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
        } else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 72);
    }
    private void picker() {
        if (!storageGranted()) { requestStorage(); toast("授权后再次点击添加共享"); return; }
        ArrayList<File> roots = new ArrayList<>(); roots.add(Environment.getExternalStorageDirectory());
        if (Build.VERSION.SDK_INT >= 30) {
            StorageManager storage = (StorageManager)getSystemService(STORAGE_SERVICE);
            for (StorageVolume volume : storage.getStorageVolumes()) { File dir = volume.getDirectory(); if (dir != null && !roots.contains(dir) && dir.canRead()) roots.add(dir); }
        }
        if (roots.size() == 1) browse(roots.get(0), roots.get(0));
        else { String[] labels = new String[roots.size()]; for (int i = 0; i < labels.length; i++) labels[i] = roots.get(i).getAbsolutePath();
            new AlertDialog.Builder(this).setTitle("选择存储空间").setItems(labels, (d,w) -> browse(roots.get(w), roots.get(w))).show(); }
    }
    private void browse(File directory, File root) {
        LinearLayout box = vertical(); box.setPadding(dp(20), dp(10), dp(20), dp(8));
        TextView path = text(directory.getAbsolutePath(), 12, muted, false); path.setTextIsSelectable(true); box.addView(path); gap(box, 12);
        LinearLayout filters = new LinearLayout(this); String[] filterLabels = {"全部", "照片", "视频", "音频"}; String[] types = {"all", "image", "video", "audio"};
        ListView list = new ListView(this); list.setDividerHeight(0); ArrayList<File> visible = new ArrayList<>(); ArrayList<String> rows = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, rows); list.setAdapter(adapter);
        Runnable[] refresh = new Runnable[1]; String[] currentType = {"all"};
        refresh[0] = () -> {
            visible.clear(); rows.clear();
            if (!directory.equals(root)) { visible.add(directory.getParentFile()); rows.add("↑  返回上级文件夹"); }
            File[] files = directory.listFiles();
            if (files != null) {
                Arrays.sort(files, Comparator.comparing((File f) -> !f.isDirectory()).thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File f : files) {
                    if (!f.canRead()) continue;
                    if (!f.isDirectory() && !currentType[0].equals("all") && !mediaType(f.getName()).equals(currentType[0])) continue;
                    visible.add(f); rows.add((f.isDirectory() ? "▤  " : "▧  ") + f.getName());
                }
            }
            adapter.notifyDataSetChanged();
            if (files == null) toast("此目录无法读取，请选择公共存储文件夹");
        };
        for (int i = 0; i < filterLabels.length; i++) { final int index = i; Button b = button(filterLabels[i], false, () -> { currentType[0] = types[index]; refresh[0].run(); }); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(42), 1); if (i > 0) p.leftMargin = dp(4); filters.addView(b, p); }
        box.addView(filters); gap(box, 8);
        box.addView(list, new LinearLayout.LayoutParams(-1, dp(310))); refresh[0].run();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("选择文件或文件夹").setView(box).setNegativeButton("关闭", null).setPositiveButton("共享此文件夹", (d,w) -> addShare(directory)).create();
        list.setOnItemClickListener((parent, view, position, id) -> { File f = visible.get(position); dialog.dismiss(); if (f.isDirectory()) browse(f, root); else addShare(f); });
        list.setOnItemLongClickListener((parent, view, position, id) -> { File f = visible.get(position); if (!directory.equals(root) && position == 0) return false; dialog.dismiss(); addShare(f); return true; });
        dialog.show();
    }
    private String mediaType(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.matches(".*\\.(jpg|jpeg|png|gif|webp|bmp|heic|avif)$")) return "image";
        if (n.matches(".*\\.(mp4|m4v|webm|mov|mkv|avi|3gp|ts)$")) return "video";
        if (n.matches(".*\\.(mp3|wav|ogg|m4a|flac|aac|opus)$")) return "audio";
        return "other";
    }
    private void addShare(File file) {
        LinearLayout form = vertical(); form.setPadding(dp(24), dp(10), dp(24), 0); form.addView(text(file.getAbsolutePath(), 12, muted, false)); gap(form, 14);
        EditText password = input(form, "访问密码（可选）", "", "留空则无需密码", true, false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("共享 " + file.getName()).setView(form).setNegativeButton("取消", null).setPositiveButton("开始共享", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            try { store.addShare(file.getAbsolutePath(), password.getText().toString()); dialog.dismiss(); showTab(1); toast("已添加共享"); }
            catch (Exception e) { toast("添加失败：" + e.getMessage()); }
        })); dialog.show();
    }
    private void donation() {
        LinearLayout box = vertical(); box.setPadding(dp(16), dp(8), dp(16), dp(16)); ImageView image = new ImageView(this); image.setAdjustViewBounds(true);
        try (java.io.InputStream in = getAssets().open("web/donation.png")) { image.setImageBitmap(BitmapFactory.decodeStream(in)); } catch (Exception e) { toast("暂时无法打开赞赏码"); return; }
        image.setContentDescription("用户提供的微信收款赞赏码"); box.addView(image, new LinearLayout.LayoutParams(-1, -2)); ScrollView scroll = new ScrollView(this); scroll.addView(box);
        new AlertDialog.Builder(this).setTitle("感谢支持手机共享").setView(scroll).setPositiveButton("关闭", null).show();
    }
    private void copy(String label, String value) { ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(label, value)); toast("已复制" + label); }
    private void toast(String value) { Toast.makeText(this, value == null ? "操作失败" : value, Toast.LENGTH_LONG).show(); }
}
