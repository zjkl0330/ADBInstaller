package com.dsh.installer;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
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
import android.widget.Toast;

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

    private static final String APK_MIME = "application/vnd.android.package-archive";

    private String apkPath;
    private ApkInfo info;
    private boolean installing;
    /** 用户点了取消；各通道的循环会检查它并尽早收尾。 */
    private volatile boolean cancelRequested;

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
        // 分区存储下读不到 /sdcard 会表现为「无法解析 APK」，主动引导去授权
        if (info.parseFailed) maybeAskAllFiles();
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

        // ---------- 交给 MT 管理器安装 ----------
        // 有些机型/包在静默通道下有问题，但 MT 自己会中转文件、走它的安装器，
        // 所以给用户一个直接跳过去的入口。
        Button mtBtn = new Button(this);
        mtBtn.setText("用 MT 管理器安装");
        mtBtn.setAllCaps(false);
        mtBtn.setTextSize(15);
        mtBtn.setTextColor(Color.parseColor("#202124"));
        mtBtn.setBackgroundResource(R.drawable.bg_btn_secondary);
        mtBtn.setStateListAnimator(null);
        mtBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openWithMt(); }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        mlp.bottomMargin = dp(10);
        root.addView(mtBtn, mlp);

        cancelBtn = new Button(this);
        cancelBtn.setText("取消");
        cancelBtn.setAllCaps(false);
        cancelBtn.setTextSize(15);
        cancelBtn.setTextColor(Color.parseColor("#202124"));
        cancelBtn.setBackgroundResource(R.drawable.bg_btn_secondary);
        cancelBtn.setStateListAnimator(null);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                // 安装期间点取消要真的停下，不能只是关掉界面。
                // 以前这里只有 finish()，且按钮在安装开始时被禁用，
                // 用户看到的是「点了没反应」。
                if (installing) {
                    cancelRequested = true;
                    statusText.setText("正在取消…");
                    cancelBtn.setEnabled(false);
                    return;
                }
                finish();
            }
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

    // ---------------- MT 管理器 ----------------

    private static final String MT_PACKAGE = "bin.mt.plus";
    private static final String MT_ACTIVITY = "bin.mt.plus.OpenFileActivity";

    private boolean isPackageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把当前 APK 交给 MT 管理器。
     * 依次尝试：MT 专用 Activity + content uri → 通用 VIEW + content uri → VIEW + file uri。
     * content uri 需要临时授予读权限，否则 MT 打不开缓存里的文件。
     */
    private void openWithMt() {
        if (apkPath == null || !new File(apkPath).exists()) {
            toast("安装包已不存在，请重新选择");
            return;
        }

        Uri contentUri = null;
        try {
            contentUri = ApkFileProvider.getUriForFile(this, getPackageName() + ".apkprovider",
                    new File(apkPath));
        } catch (Throwable ignore) {}

        // 1) 显式点名 MT + file 路径。MT 有「所有文件访问」权限，能直接读 /sdcard，
        //    这条路实测最稳（content:// 走 grant 反而容易被 ROM 拦）。
        Intent direct = new Intent(Intent.ACTION_VIEW);
        direct.setClassName(MT_PACKAGE, MT_ACTIVITY);
        direct.setDataAndType(Uri.fromFile(new File(apkPath)), APK_MIME);
        direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (launch(direct)) return;

        // 2) 显式 MT + content uri（路径在应用私有目录时走这条）
        if (contentUri != null) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setClassName(MT_PACKAGE, MT_ACTIVITY);
            i.setDataAndType(contentUri, APK_MIME);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (launch(i)) return;
        }

        // 3) 只给包名，让系统挑 MT 能处理的 Activity
        Intent byPkg = new Intent(Intent.ACTION_VIEW);
        byPkg.setDataAndType(Uri.fromFile(new File(apkPath)), APK_MIME);
        byPkg.setPackage(MT_PACKAGE);
        byPkg.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (launch(byPkg)) return;

        // 4) 都不行就弹系统选择器，让用户自己挑 MT
        Intent pick = new Intent(Intent.ACTION_VIEW);
        Uri u = contentUri != null ? contentUri : Uri.fromFile(new File(apkPath));
        pick.setDataAndType(u, APK_MIME);
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(pick, "选择应用打开"));
        } catch (Throwable t) {
            toast("无法打开 MT 管理器：" + t.getMessage());
        }
    }

    private boolean launch(Intent i) {
        try {
            startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void toast(String msg) {
        try { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); } catch (Throwable ignore) {}
    }

    /** Android 11+：没有「所有文件访问」时按路径读 APK 会失败，引导用户去开。 */
    private void maybeAskAllFiles() {
        try {
            if (Build.VERSION.SDK_INT < 30) return;
            if (Environment.isExternalStorageManager()) return;
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignore) {}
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
        cancelBtn.setEnabled(true);   // 大包装很久，必须留一条退路
        cancelRequested = false;
        installBtn.setText("正在安装…");
        progress.setVisibility(View.VISIBLE);
        statusText.setVisibility(View.VISIBLE);
        progress.setProgress(8);
        statusText.setText("正在准备安装…");

        new Thread(new Runnable() {
            public void run() {
                // 确保 Shizuku 可用（冷启动可能还没收到 binder）
                // 不再强制要求 Shizuku：后面有多通道回退。
                // 只在 Shizuku 看起来可用但需要授权时，尝试拉一次 binder。
                if (!ShizukuSupport.isUsable() && ShizukuSupport.isAvailable()) {
                    ShizukuSupport.requestBinderFromShizuku();
                    try { Thread.sleep(900); } catch (Throwable ignore) {}
                }

                setProgress(35, "正在安装…");

                // 三通道回退：Shizuku → Root → ADB。
                // 之前只走 Shizuku，一旦它的后端服务死掉，binder 调用会永久阻塞，
                // 界面就永远停在「正在安装…」。这里每条通道都加硬超时。
                InstallOutcome r = installWithFallback();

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

    /** 一次安装尝试的结果，屏蔽各通道 Result 类型差异。 */
    private static final class InstallOutcome {
        boolean ok;
        String log;
        String hint;
    }

    /** 单条通道的基础等待时间（毫秒）。Shizuku 的 binder 死掉时不会自己返回。 */
    private static final int CHANNEL_TIMEOUT_MS = 90_000;

    /**
     * 按 APK 体积放大超时。
     *
     * 固定 90 秒只够装几十 MB：几百 MB 的包装机（dex2oat）本身就要几分钟，
     * 推送也要时间。以前统一 90 秒，大包必然被当成「无响应」切走，
     * 用户看到的就是一直卡着最后失败。
     *
     * 估算方式：基础 90 秒 + 每 MB 1.5 秒，上限 30 分钟。
     * 291 MB 约 90 + 437 = 527 秒，足够装完。
     */
    private static int channelTimeoutMs(String apkPath) {
        long base = CHANNEL_TIMEOUT_MS;
        try {
            long size = new java.io.File(apkPath).length();
            long mb = Math.max(0, size / (1024L * 1024L));
            base += mb * 1500L;
        } catch (Throwable ignore) {}
        return (int) Math.min(base, 30L * 60L * 1000L);
    }

    /**
     * 依次尝试 Shizuku / Root / ADB，任一成功即停。
     * 每条通道放进独立线程并限时等待，超时就切下一条——这样「正在安装…」不会无限转。
     */
    private InstallOutcome installWithFallback() {
        StringBuilder trace = new StringBuilder();
        InstallOutcome last = new InstallOutcome();

        boolean shizukuOk = ShizukuSupport.isUsable();
        boolean rootOk = Activation.probeRootUsable();
        boolean adbOk = Shim.adb != null && Shim.adb.isConnected();

        if (!shizukuOk && !rootOk && !adbOk) {
            last.log = "没有可用的安装通道";
            last.hint = "请先在主界面激活 Shizuku / Root / ADB 任一方式。";
            return last;
        }

        if (shizukuOk) {
            setProgress(40, "正在通过 Shizuku 安装…");
            last = runChannel("Shizuku", trace, new Channel() {
                public InstallOutcome run() {
                    ShizukuSupport.Result r = ShizukuSupport.install(apkPath);
                    InstallOutcome o = new InstallOutcome();
                    o.ok = r.ok; o.log = r.log; o.hint = r.hint;
                    return o;
                }
            });
            if (last.ok) return last;
            trace.append("Shizuku 通道未成功，尝试下一条\n");
        }

        if (rootOk) {
            setProgress(55, "正在通过 Root 安装…");
            last = runChannel("Root", trace, new Channel() {
                public InstallOutcome run() {
                    Shim.Result r = Shim.installViaRoot(apkPath);
                    InstallOutcome o = new InstallOutcome();
                    o.ok = r.ok; o.log = r.raw; o.hint = r.hint;
                    return o;
                }
            });
            if (last.ok) return last;
            trace.append("Root 通道未成功，尝试下一条\n");
        }

        if (adbOk) {
            setProgress(70, "正在通过 ADB 安装…");
            last = runChannel("ADB", trace, new Channel() {
                public InstallOutcome run() {
                    Shim.Result r = Shim.install(apkPath);
                    InstallOutcome o = new InstallOutcome();
                    o.ok = r.ok; o.log = r.raw; o.hint = r.hint;
                    return o;
                }
            });
            if (last.ok) return last;
        }

        // 全都没成：把每段明细带上，方便定位
        last.log = (last.log == null ? "" : last.log) + "\n--- 通道明细 ---\n" + trace;
        return last;
    }

    private interface Channel { InstallOutcome run(); }

    /** 在独立线程里跑一条通道，超时返回失败而不是一直挂着。 */
    private InstallOutcome runChannel(String name, final StringBuilder trace, final Channel body) {
        final Object lock = new Object();
        final InstallOutcome[] box = new InstallOutcome[1];
        final boolean[] done = new boolean[1];

        Thread t = new Thread(new Runnable() {
            public void run() {
                InstallOutcome o;
                try {
                    o = body.run();
                } catch (Throwable e) {
                    o = new InstallOutcome();
                    o.log = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                synchronized (lock) {
                    box[0] = o;
                    done[0] = true;
                    lock.notifyAll();
                }
            }
        });
        t.setDaemon(true);
        t.start();

        final int budget = channelTimeoutMs(apkPath);
        long deadline = System.currentTimeMillis() + budget;
        synchronized (lock) {
            while (!done[0]) {
                // 用户点了取消就立刻收尾，不必耗到超时
                if (cancelRequested) {
                    trace.append("已取消\n");
                    InstallOutcome o = new InstallOutcome();
                    o.ok = false;
                    o.log = "已取消";
                    o.hint = "安装已中断，可重新点安装。";
                    return o;
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                // 分段等，才能在取消时及时醒过来
                try { lock.wait(Math.min(left, 500)); } catch (InterruptedException e) { break; }
            }
        }
        trace.append("[").append(name).append("] ");
        if (!done[0]) {
            trace.append("超时 ").append(budget / 1000).append(" 秒未返回\n");
            InstallOutcome o = new InstallOutcome();
            o.ok = false;
            o.log = name + " 通道超过 " + (budget / 1000) + " 秒无响应";
            o.hint = "该通道可能已失效，已自动切换其它通道。";
            return o;
        }
        InstallOutcome got = box[0];
        trace.append(got != null && got.ok ? "成功\n" : "失败\n");
        return got == null ? new InstallOutcome() : got;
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
