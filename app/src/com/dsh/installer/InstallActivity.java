package com.dsh.installer;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

/**
 * 官方风格的安装确认界面。
 *
 * 版式对齐系统 PackageInstaller：
 *   顶部应用图标 + 名称 + 版本
 *   灰底说明卡（版本号 / 包名 / 大小 / 来源）
 *   权限列表（带小圆点）
 *   底部「取消」「安装」两个胶囊按钮
 *
 * 与官方唯一的不同：「安装」按下后用 Shizuku 以 shell 身份直接装完，
 * 不进入系统的 PackageInstaller 会话，因此不弹"验证账户/输入密码"。
 */
public class InstallActivity extends Activity {

    public static final String EXTRA_PATH = "apk_path";
    public static final String EXTRA_NAME = "apk_name";

    private TextView statusText;
    private ProgressBar progress;
    private Button installBtn;
    private Button cancelBtn;

    private String apkPath;
    private ApkInfo info;
    private boolean installing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            Window w = getWindow();
            w.setStatusBarColor(Color.parseColor("#F2F3F5"));
            w.setNavigationBarColor(Color.WHITE);
        } catch (Throwable ignore) {}
        try {
            getActionBar().hide();
        } catch (Throwable ignore) {}

        apkPath = getIntent().getStringExtra(EXTRA_PATH);
        if (apkPath == null) {
            apkPath = resolvePath(getIntent());
        }
        if (apkPath == null) {
            // 解析不出来就退回主界面，让用户手动选
            Intent fallback = new Intent(this, MainActivity.class);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(fallback);
            finish();
            return;
        }
        info = ApkInfo.from(this, apkPath);
        setContentView(buildUi());
    }

    @Override
    protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        String p = resolvePath(it);
        if (p != null && !p.equals(apkPath)) {
            apkPath = p;
            info = ApkInfo.from(this, apkPath);
            installing = false;
            setContentView(buildUi());
        }
    }

    /**
     * 从 intent 解析出本地 APK 路径。
     * 兼容 file:// / content:// / 裸路径 / EXTRA_STREAM。
     */
    private String resolvePath(Intent it) {
        if (it == null) return null;
        Uri data = it.getData();
        try {
            if (data != null && "file".equals(data.getScheme())) {
                String p = data.getPath();
                if (p != null && new File(p).exists()) return p;
            }
            if (data != null && "content".equals(data.getScheme())) {
                return copyToCache(data);
            }
            if (data != null && data.getScheme() == null) {
                String p = data.getPath();
                if (p != null && new File(p).exists()) return p;
            }
            String extra = it.getStringExtra(Intent.EXTRA_STREAM);
            if (extra != null) {
                Uri u = Uri.parse(extra);
                String p = u.getPath();
                if (p != null && new File(p).exists()) return p;
            }
        } catch (Throwable ignore) {}
        return null;
    }

    /** 把 content:// 复制到缓存，供后续读取。 */
    private String copyToCache(Uri u) {
        try {
            String name = "apk_" + System.currentTimeMillis() + ".apk";
            java.io.File dir = new java.io.File(getCacheDir(), "incoming");
            if (!dir.exists()) dir.mkdirs();
            java.io.File out = new java.io.File(dir, name);
            java.io.InputStream is = getContentResolver().openInputStream(u);
            if (is == null) return null;
            java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) fo.write(buf, 0, n);
            fo.close();
            is.close();
            return out.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private int dpf(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#F2F3F5"));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(20));
        scroll.addView(root);

        // ---------- 顶部：图标 + 名称 + 版本 ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        int iconSize = dp(64);
        icon.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));
        if (info.icon != null) {
            icon.setImageDrawable(info.icon);
        } else {
            icon.setImageResource(R.drawable.ic_launcher);
        }
        header.addView(icon);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(16);
        titleBox.setLayoutParams(tlp);

        TextView name = new TextView(this);
        name.setText(info.label);
        name.setTextSize(22);
        name.setTextColor(Color.parseColor("#202124"));
        name.setMaxLines(2);
        titleBox.addView(name);

        TextView sub = new TextView(this);
        sub.setText(info.parseFailed ? "无法读取版本信息"
                : ("版本 " + (info.versionName.length() == 0 ? "未知" : info.versionName)));
        sub.setTextSize(13);
        sub.setTextColor(Color.parseColor("#5F6368"));
        sub.setPadding(0, dp(4), 0, 0);
        titleBox.addView(sub);

        header.addView(titleBox);
        root.addView(header);

        // ---------- 说明文案 ----------
        TextView headline = new TextView(this);
        headline.setText(info.parseFailed ? "此安装包无法安装" : "要安装此应用吗？");
        headline.setTextSize(17);
        headline.setTextColor(Color.parseColor("#202124"));
        headline.setPadding(0, dp(24), 0, dp(10));
        root.addView(headline);

        // ---------- 信息卡 ----------
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.addView(card);

        if (info.parseFailed) {
            addRow(card, "错误", info.error);
        } else {
            addRow(card, "包名", info.packageName);
            addRow(card, "大小", ApkInfo.humanSize(info.sizeBytes));
            addRow(card, "来源", sourceLabel());
            if (info.sdkTarget > 0) {
                addRow(card, "目标版本", "Android " + sdkToAndroid(info.sdkTarget));
            }
        }

        // ---------- 权限 ----------
        if (!info.permissions.isEmpty()) {
            TextView permTitle = new TextView(this);
            permTitle.setText("此应用将获得以下权限");
            permTitle.setTextSize(15);
            permTitle.setTextColor(Color.parseColor("#202124"));
            permTitle.setPadding(0, dp(22), 0, dp(8));
            root.addView(permTitle);

            LinearLayout permCard = new LinearLayout(this);
            permCard.setOrientation(LinearLayout.VERTICAL);
            permCard.setBackgroundResource(R.drawable.bg_card);
            permCard.setPadding(dp(16), dp(10), dp(16), dp(10));
            root.addView(permCard);

            int shown = 0;
            java.util.Set<String> seenPerm = new java.util.HashSet<String>();
            for (String p : info.permissions) {
                String desc = ApkInfo.describe(p);
                if (!seenPerm.add(desc)) continue;   // 同一描述只显示一次
                if (shown >= 30) {
                    TextView more = new TextView(this);
                    more.setText("… 等共 " + info.permissions.size() + " 项");
                    more.setTextSize(13);
                    more.setTextColor(Color.parseColor("#5F6368"));
                    more.setPadding(0, dp(4), 0, dp(4));
                    permCard.addView(more);
                    break;
                }
                permCard.addView(permRow(desc));
                shown++;
            }
        }

        // ---------- 状态行 / 进度 ----------
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgress(0);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        plp.topMargin = dp(18);
        root.addView(progress, plp);

        statusText = new TextView(this);
        statusText.setTextSize(13);
        statusText.setTextColor(Color.parseColor("#5F6368"));
        statusText.setPadding(0, dp(12), 0, 0);
        statusText.setVisibility(View.GONE);
        root.addView(statusText);

        // 占位，把按钮压到底部
        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(12)));

        // ---------- 底部按钮 ----------
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(20), 0, dp(8));

        cancelBtn = new Button(this);
        cancelBtn.setText("取消");
        cancelBtn.setAllCaps(false);
        cancelBtn.setTextSize(15);
        cancelBtn.setTextColor(Color.parseColor("#202124"));
        cancelBtn.setBackgroundResource(R.drawable.bg_btn_secondary);
        cancelBtn.setStateListAnimator(null);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        clp.rightMargin = dp(10);
        buttons.addView(cancelBtn, clp);

        installBtn = new Button(this);
        installBtn.setText("安装");
        installBtn.setAllCaps(false);
        installBtn.setTextSize(15);
        installBtn.setTextColor(Color.WHITE);
        installBtn.setBackgroundResource(R.drawable.bg_btn_primary);
        installBtn.setStateListAnimator(null);
        if (info.parseFailed) installBtn.setEnabled(false);
        installBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startInstall(); }
        });
        buttons.addView(installBtn, new LinearLayout.LayoutParams(0, dp(48), 1f));

        root.addView(buttons);
        return scroll;
    }

    private void addRow(LinearLayout parent, String key, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView k = new TextView(this);
        k.setText(key);
        k.setTextSize(13);
        k.setTextColor(Color.parseColor("#5F6368"));
        k.setWidth(dp(76));
        row.addView(k);

        TextView v = new TextView(this);
        v.setText(value == null ? "" : value);
        v.setTextSize(13);
        v.setTextColor(Color.parseColor("#202124"));
        v.setTextIsSelectable(true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(v, vlp);

        parent.addView(row);
    }

    private LinearLayout permRow(String text) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        ImageView dot = new ImageView(this);
        dot.setImageResource(R.drawable.ic_perm_dot);
        int s = dp(8);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(s, s);
        dlp.rightMargin = dp(10);
        row.addView(dot, dlp);

        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(Color.parseColor("#202124"));
        row.addView(t);
        return row;
    }

    private String sourceLabel() {
        try {
            if (apkPath != null && apkPath.contains("/Download/")) return "下载";
            if (apkPath != null && apkPath.contains("/DCIM/")) return "相册";
        } catch (Throwable ignore) {}
        return "本地文件";
    }

    private String sdkToAndroid(int sdk) {
        switch (sdk) {
            case 21: return "5.0";
            case 22: return "5.1";
            case 23: return "6.0";
            case 24: return "7.0";
            case 25: return "7.1";
            case 26: return "8.0";
            case 27: return "8.1";
            case 28: return "9";
            case 29: return "10";
            case 30: return "11";
            case 31: return "12";
            case 32: return "12L";
            case 33: return "13";
            case 34: return "14";
            case 35: return "15";
            default: return sdk <= 0 ? "未知" : String.valueOf(sdk);
        }
    }

    // ---------------- 安装 ----------------

    private void startInstall() {
        if (installing) return;
        installing = true;
        installBtn.setEnabled(false);
        cancelBtn.setEnabled(false);
        installBtn.setText("正在安装…");
        progress.setVisibility(View.VISIBLE);
        statusText.setVisibility(View.VISIBLE);
        progress.setProgress(8);
        statusText.setText("正在准备安装…");

        new Thread(new Runnable() {
            public void run() {
                // 确保 Shizuku 可用（冷启动可能还没收到 binder）
                boolean ready = ShizukuSupport.isAvailable()
                        && ShizukuSupport.hasPermission();
                if (!ready) {
                    ShizukuSupport.requestBinderFromShizuku();
                    try { Thread.sleep(900); } catch (Throwable ignore) {}
                    ready = ShizukuSupport.isAvailable() && ShizukuSupport.hasPermission();
                }

                if (!ready) {
                    showFailure("需要先用 Shizuku 授权\n请回到主界面点「Shizuku 授权」允许一次，再重试。");
                    return;
                }

                setProgress(35, "正在安装…");

                ShizukuSupport.Result r = ShizukuSupport.install(apkPath);

                if (r.ok) {
                    setProgress(100, "安装成功");
                    Handler h = new Handler(getMainLooper());
                    h.postDelayed(new Runnable() {
                        public void run() {
                            setResult(RESULT_OK);
                            finish();
                        }
                    }, 900);
                } else {
                    String msg = r.log == null ? "未知错误" : r.log;
                    if (r.hint != null) msg = msg + "\n" + r.hint;
                    showFailure(msg);
                }
            }
        }).start();
    }

    private void setProgress(final int pct, final String text) {
        runOnUiThread(new Runnable() {
            public void run() {
                progress.setProgress(pct);
                statusText.setText(text);
            }
        });
    }

    private void showFailure(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                installing = false;
                installBtn.setEnabled(true);
                cancelBtn.setEnabled(true);
                installBtn.setText("重试");
                progress.setProgress(100);
                progress.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#D93025")));
                statusText.setTextColor(Color.parseColor("#D93025"));
                String summary = summarize(msg);
                statusText.setText(summary);
                statusText.setTextIsSelectable(true);
                // 详情放到可展开的长文本里
                TextView detail = new TextView(InstallActivity.this);
                detail.setText(msg);
                detail.setTextSize(12);
                detail.setTextColor(Color.parseColor("#5F6368"));
                detail.setTextIsSelectable(true);
                detail.setPadding(0, dp(8), 0, 0);
                if (statusText.getParent() instanceof LinearLayout) {
                    LinearLayout p = (LinearLayout) statusText.getParent();
                    int idx = p.indexOfChild(statusText);
                    if (p.getChildCount() == idx + 1 || p.getChildAt(idx + 1) != detail) {
                        p.addView(detail, idx + 1);
                    }
                }
            }
        });
    }

    private String summarize(String log) {
        if (log.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) return "签名不一致，需先卸载旧版本";
        if (log.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) return "存储空间不足";
        if (log.contains("INSTALL_FAILED_VERSION_DOWNGRADE")) return "版本低于已安装版本";
        if (log.contains("INSTALL_PARSE_FAILED")) return "安装包无法解析";
        if (log.contains("INSTALL_FAILED_INVALID_APK")) return "安装包无效";
        if (log.contains("INSTALL_FAILED_USER_RESTRICTED")) return "系统限制了安装";
        if (log.contains("Success")) return "安装成功";
        return "安装失败";
    }
}
