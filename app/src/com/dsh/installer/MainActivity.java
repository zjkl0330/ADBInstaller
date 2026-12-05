package com.dsh.installer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PICK_APK = 1001;

    private TextView status;
    private TextView overallStatus;
    private TextView log;
    private StateCard cardShizuku, cardRoot, cardAdb;
    private Activation.Snapshot lastSnapshot;
    private String pickedPath;
    private TextView pickedLabel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("ADB 安装器");
        try { getActionBar().setTitle("ADB 安装器 · 激活与安装"); } catch (Throwable ignore) {}
        setContentView(buildUi());
        ensureStoragePermission();
        refreshActivation(true);
        handleIntentApk(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntentApk(intent);
    }

    /**
     * 接管来自外部的 APK 打开请求（文件管理器 / 浏览器点开 APK 时）。
     * 兼容三种 URI：
     *   file://      -> 直接读路径（鸿蒙上 contentResolver 打不开 file://）
     *   content://   -> 走 contentResolver
     *   裸路径字符串 -> 直接当路径
     */
    /** 申请读取存储权限（Android 12 及以下用 READ_EXTERNAL_STORAGE）。 */
    private void ensureStoragePermission() {
        try {
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                        new String[] { android.Manifest.permission.READ_EXTERNAL_STORAGE }, 2001);
            }
        } catch (Throwable ignore) {}
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 2001) {
            boolean ok = res.length > 0
                    && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            append(ok ? "存储权限已授予" : "存储权限被拒，将由 Shizuku 以 shell 身份读取文件");
        }
    }

    private void handleIntentApk(Intent it) {
        if (it == null) return;
        if (!Intent.ACTION_VIEW.equals(it.getAction())) return;

        Uri data = it.getData();
        // 有些文件管理器把路径放在 EXTRA 里
        String extraPath = it.getStringExtra(Intent.EXTRA_STREAM) != null
                ? String.valueOf(it.getStringExtra(Intent.EXTRA_STREAM)) : null;

        try {
            // 1) file:// 直接取路径
            if (data != null && "file".equals(data.getScheme())) {
                String path = data.getPath();
                if (path != null && new File(path).exists()) {
                    pickAndInstall(path, new File(path).getName());
                    return;
                }
            }

            // 2) content:// 走 resolver
            if (data != null && "content".equals(data.getScheme())) {
                String p = copyToCache(data);
                pickAndInstall(p, nameOf(data));
                return;
            }

            // 3) 裸路径
            if (data != null && data.getScheme() == null) {
                String path = data.getPath();
                if (path != null && new File(path).exists()) {
                    pickAndInstall(path, new File(path).getName());
                    return;
                }
            }

            if (extraPath != null) {
                String path = Uri.parse(extraPath).getPath();
                if (path != null && new File(path).exists()) {
                    pickAndInstall(path, new File(path).getName());
                    return;
                }
            }

            append("收到打开请求，但无法解析文件路径: " + data);
            append("请用「选择 APK」手动挑选文件。");
        } catch (Throwable t) {
            append("读取外部 APK 失败: " + t);
            append("请用「选择 APK」手动挑选文件。");
        }
    }

    /**
     * 接管外部 APK 后的入口：先记录选中，再自动开始安装。
     * 等布局完成、Shizuku binder 到位后触发，避免刚启动就装导致失败。
     */
    /**
     * 接管外部 APK 后的入口：打开官方风格的安装确认界面。
     * 该界面点「安装」后由 Shizuku 直接装完，不进系统确认流程。
     */
    private void pickAndInstall(final String path, final String name) {
        setPicked(path, name);
        Intent i = new Intent(this, InstallActivity.class);
        i.putExtra(InstallActivity.EXTRA_PATH, path);
        i.putExtra(InstallActivity.EXTRA_NAME, name);
        startActivity(i);
        finish();
    }

    private View buildUi() {
        ScrollView pageScroll = new ScrollView(this);
        pageScroll.setBackgroundColor(Color.parseColor("#F2F3F5"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, dp(6), pad, dp(24));
        pageScroll.addView(root);

        // ---------- 顶部：设备 + 总状态 ----------
        TextView dev = new TextView(this);
        dev.setText(Shim.deviceInfo());
        dev.setTextSize(12);
        dev.setTextColor(Color.parseColor("#5F6368"));
        root.addView(dev);

        overallStatus = new TextView(this);
        overallStatus.setText("正在检测激活状态…");
        overallStatus.setTextSize(16);
        overallStatus.setTextColor(Color.parseColor("#202124"));
        overallStatus.setPadding(0, dp(8), 0, dp(10));
        root.addView(overallStatus);

        // ---------- 三种激活方式卡片 ----------
        TextView actTitle = new TextView(this);
        actTitle.setText("激活方式（任选其一即可）");
        actTitle.setTextSize(13);
        actTitle.setTextColor(Color.parseColor("#5F6368"));
        actTitle.setPadding(dp(2), dp(4), 0, dp(6));
        root.addView(actTitle);

        cardShizuku = buildStateCard(
                "Shizuku", "推荐 · 授权一次长期有效",
                "授权", new View.OnClickListener() {
                    public void onClick(View v) { shizukuAuth(); }
                });

        cardRoot = buildStateCard(
                "Root", "已有 root 权限时无需其他工具",
                "验证", new View.OnClickListener() {
                    public void onClick(View v) { refreshActivation(true); }
                });

        cardAdb = buildStateCard(
                "ADB", "需要 adbd 在 TCP 上可连",
                "连接", new View.OnClickListener() {
                    public void onClick(View v) { autoConnect(); }
                });

        root.addView(cardShizuku.root);
        root.addView(cardRoot.root);
        root.addView(cardAdb.root);

        // ---------- 安装区 ----------
        TextView instTitle = new TextView(this);
        instTitle.setText("安装");
        instTitle.setTextSize(13);
        instTitle.setTextColor(Color.parseColor("#5F6368"));
        instTitle.setPadding(dp(2), dp(16), 0, dp(6));
        root.addView(instTitle);

        pickedLabel = new TextView(this);
        pickedLabel.setText("未选择文件");
        pickedLabel.setTextSize(13);
        pickedLabel.setTextColor(Color.parseColor("#5F6368"));
        pickedLabel.setPadding(dp(2), 0, 0, dp(8));
        root.addView(pickedLabel);

        root.addView(row(
                btn("选择 APK", new View.OnClickListener() {
                    public void onClick(View v) { pickApk(); }
                }),
                btn("安装", new View.OnClickListener() {
                    public void onClick(View v) { doInstall(); }
                })
        ));

        // ---------- 其他工具 ----------
        TextView toolTitle = new TextView(this);
        toolTitle.setText("工具");
        toolTitle.setTextSize(13);
        toolTitle.setTextColor(Color.parseColor("#5F6368"));
        toolTitle.setPadding(dp(2), dp(14), 0, dp(6));
        root.addView(toolTitle);

        root.addView(row(
                btn("测试 Shell", new View.OnClickListener() {
                    public void onClick(View v) { shizukuTest(); }
                }),
                btn("指定端口", new View.OnClickListener() {
                    public void onClick(View v) { askPort(); }
                })
        ));

        root.addView(row(
                btn("接管安装器", new View.OnClickListener() {
                    public void onClick(View v) { toggleTakeover(); }
                }),
                btn("恢复安装器", new View.OnClickListener() {
                    public void onClick(View v) { restoreInstaller(); }
                })
        ));

        root.addView(row(
                btn("加固设置", new View.OnClickListener() {
                    public void onClick(View v) { harden(); }
                }),
                btn("设备信息", new View.OnClickListener() {
                    public void onClick(View v) { probe(); }
                })
        ));

        root.addView(row(
                btn("控制台", new View.OnClickListener() {
                    public void onClick(View v) {
                        startActivity(new Intent(MainActivity.this, ShellActivity.class));
                    }
                }),
                btn("卸载...", new View.OnClickListener() {
                    public void onClick(View v) { askUninstall(); }
                })
        ));

        // ---------- 日志 ----------
        TextView logTitle = new TextView(this);
        logTitle.setText("日志");
        logTitle.setTextSize(13);
        logTitle.setTextColor(Color.parseColor("#5F6368"));
        logTitle.setPadding(dp(2), dp(16), 0, dp(6));
        root.addView(logTitle);

        log = new TextView(this);
        log.setTextSize(11);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextColor(Color.parseColor("#3C4043"));
        log.setTextIsSelectable(true);
        log.setBackgroundResource(R.drawable.bg_card);
        log.setPadding(dp(10), dp(10), dp(10), dp(10));
        log.setMinHeight(dp(90));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(log, llp);

        status = overallStatus;   // 兼容旧代码里对 status 的引用
        return pageScroll;
    }

    /** 一张激活方式的状态卡片。 */
    private StateCard buildStateCard(String name, String subtitle,
                                     String actionText, View.OnClickListener onAction) {
        StateCard card = new StateCard();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card_state);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(10);
        box.setLayoutParams(blp);

        // 标题行：圆点 + 名称 + 状态标签
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        card.dot = new ImageView(this);
        card.dot.setImageResource(R.drawable.dot_off);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dlp.rightMargin = dp(8);
        titleRow.addView(card.dot, dlp);

        TextView title = new TextView(this);
        title.setText(name);
        title.setTextSize(15);
        title.setTextColor(Color.parseColor("#202124"));
        titleRow.addView(title);

        card.badge = new TextView(this);
        card.badge.setText("检测中");
        card.badge.setTextSize(11);
        card.badge.setTextColor(Color.parseColor("#5F6368"));
        card.badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp2.leftMargin = dp(8);
        titleRow.addView(card.badge, blp2);

        // 右侧动作按钮
        View spacer = new View(this);
        titleRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        card.action = new Button(this);
        card.action.setText(actionText);
        card.action.setAllCaps(false);
        card.action.setTextSize(12);
        card.action.setPadding(dp(12), 0, dp(12), 0);
        card.action.setMinWidth(0);
        card.action.setMinimumWidth(0);
        card.action.setHeight(dp(32));
        card.action.setOnClickListener(onAction);
        titleRow.addView(card.action);

        box.addView(titleRow);

        // 副标题
        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextSize(11);
        sub.setTextColor(Color.parseColor("#9AA0A6"));
        sub.setPadding(dp(18), dp(2), 0, 0);
        box.addView(sub);

        // 详情
        card.detail = new TextView(this);
        card.detail.setText("—");
        card.detail.setTextSize(12);
        card.detail.setTextColor(Color.parseColor("#5F6368"));
        card.detail.setPadding(dp(18), dp(6), 0, 0);
        box.addView(card.detail);

        // 建议动作
        card.hintText = new TextView(this);
        card.hintText.setTextSize(11);
        card.hintText.setTextColor(Color.parseColor("#F29900"));
        card.hintText.setPadding(dp(18), dp(4), 0, 0);
        card.hintText.setVisibility(View.GONE);
        box.addView(card.hintText);

        card.root = box;
        return card;
    }

    /** 状态卡片持有的控件引用。 */
    private static class StateCard {
        LinearLayout root;
        ImageView dot;
        TextView badge;
        TextView detail;
        TextView hintText;
        Button action;
    }

    private void applyState(StateCard card, Activation.State st, boolean isBest) {
        if (st.usable) {
            card.dot.setImageResource(R.drawable.dot_ok);
            card.badge.setText(isBest ? "当前使用" : "可用");
            card.badge.setTextColor(Color.parseColor("#1E8E3E"));
            card.hintText.setVisibility(View.GONE);
        } else if (st.available) {
            card.dot.setImageResource(R.drawable.dot_warn);
            card.badge.setText("需授权");
            card.badge.setTextColor(Color.parseColor("#F29900"));
            if (st.action != null && st.action.length() > 0) {
                card.hintText.setText("→ " + st.action);
                card.hintText.setVisibility(View.VISIBLE);
            } else {
                card.hintText.setVisibility(View.GONE);
            }
        } else {
            card.dot.setImageResource(R.drawable.dot_off);
            card.badge.setText("不可用");
            card.badge.setTextColor(Color.parseColor("#9AA0A6"));
            if (st.action != null && st.action.length() > 0) {
                card.hintText.setText("→ " + st.action);
                card.hintText.setVisibility(View.VISIBLE);
            } else {
                card.hintText.setVisibility(View.GONE);
            }
        }
        card.detail.setText(st.detail == null ? "" : st.detail);
    }

    /** 探测三种激活方式并刷新界面。 */
    private void refreshActivation(final boolean connectAdb) {
        new Thread(new Runnable() {
            public void run() {
                final Activation.Snapshot snap = Activation.probe(connectAdb);
                runOnUiThread(new Runnable() {
                    public void run() {
                        lastSnapshot = snap;
                        applyState(cardShizuku, snap.shizuku, snap.best == snap.shizuku);
                        applyState(cardRoot, snap.root, snap.best == snap.root);
                        applyState(cardAdb, snap.adb, snap.best == snap.adb);

                        if (snap.anyUsable) {
                            overallStatus.setText("✓ 已激活 · 使用 " + Activation.modeName(snap.best.mode)
                                    + " 安装");
                            overallStatus.setTextColor(Color.parseColor("#1E8E3E"));
                        } else {
                            overallStatus.setText("✗ 未激活 · 三种方式都不可用");
                            overallStatus.setTextColor(Color.parseColor("#D93025"));
                        }
                    }
                });
            }
        }).start();
    }

    private LinearLayout row(View a, View b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.rightMargin = dp(8);
        r.addView(a, p);
        r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.setPadding(0, dp(3), 0, dp(3));
        return r;
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private void autoConnect() {
        status.setText("ADB: 连接中...");
        new Thread(new Runnable() {
            public void run() {
                final Shim.Conn c = Shim.connectLocal(15000);
                runOnUiThread(new Runnable() {
                    public void run() {
                        append(c.msg);
                        refreshActivation(false);
                    }
                });
            }
        }).start();
    }

    private void harden() {
        new Thread(new Runnable() {
            public void run() {
                final String out = Shim.hardenNoAccountInstall();
                runOnUiThread(new Runnable() {
                    public void run() { append("--- 加固 ---\n" + out); }
                });
            }
        }).start();
    }

    /** 禁用系统安装器，让点 APK 走本应用。 */
    private void toggleTakeover() {
        new AlertDialog.Builder(this)
                .setTitle("接管系统安装器")
                .setMessage("禁用系统安装器组件后，点击任何 APK 都会由本应用直接安装。\n\n"
                        + "随时可以点「恢复安装器」还原。")
                .setPositiveButton("接管", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        doTakeover(true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void restoreInstaller() {
        doTakeover(false);
    }

    private void doTakeover(final boolean disable) {
        new Thread(new Runnable() {
            public void run() {
                final ShizukuSupport.Result r = ShizukuSupport.takeoverSystemInstaller(disable);
                runOnUiThread(new Runnable() {
                    public void run() {
                        append((disable ? "--- 接管安装器 ---\n" : "--- 恢复安装器 ---\n") + r.log
                                + (r.hint != null ? ("\n提示: " + r.hint) : ""));
                        Toast.makeText(MainActivity.this,
                                disable ? "已接管，点 APK 将自动安装" : "已恢复系统安装器",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void askPort() {
        final EditText et = new EditText(this);
        et.setHint("adbd 端口，如 5555");
        et.setText(Shim.lastPort > 0 ? String.valueOf(Shim.lastPort) : "5555");
        new AlertDialog.Builder(this)
                .setTitle("指定 adbd 端口")
                .setMessage("先让电脑执行 adb tcpip 5555，或插件面板点「固定端口」。")
                .setView(et)
                .setPositiveButton("连接", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        int port;
                        try { port = Integer.parseInt(et.getText().toString().trim()); }
                        catch (Throwable t) { Toast.makeText(MainActivity.this, "端口不合法", Toast.LENGTH_SHORT).show(); return; }
                        connectSpecific(port);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void connectSpecific(final int port) {
        status.setText("ADB: 正在连接 " + port + " ...（若手机弹出 USB 调试授权，请勾选始终允许）");
        new Thread(new Runnable() {
            public void run() {
                final Shim.Conn c = Shim.connectPort(port, 4000);
                runOnUiThread(new Runnable() {
                    public void run() {
                        append(c.msg);
                        refreshActivation(false);
                    }
                });
            }
        }).start();
    }

    private void probe() {
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    if (!Shim.ensureConnected()) {
                        sb.append("adbd 未连接");
                    } else {
                        sb.append("whoami: ").append(Shim.adb.shell("id").trim()).append('\n');
                        sb.append("安装校验: pattern_verifier=")
                          .append(Shim.adb.shell("settings get global package_verifier_enable").trim()).append('\n');
                        sb.append("adb_installs=")
                          .append(Shim.adb.shell("settings get global verifier_verify_adb_installs").trim()).append('\n');
                        sb.append("未知来源: ")
                          .append(Shim.adb.shell("settings get global install_non_market_apps").trim()).append('\n');
                        sb.append("本应用安装权限: ")
                          .append(Shim.adb.shell("appops get " + getPackageName() + " REQUEST_INSTALL_PACKAGES").trim()).append('\n');
                    }
                } catch (Throwable t) {
                    sb.append("探测失败: ").append(t);
                }
                runOnUiThread(new Runnable() {
                    public void run() { append("--- 设备信息 ---\n" + sb); }
                });
            }
        }).start();
    }

    /** 检查 Shizuku 状态并请求授权。 */
    private void shizukuAuth() {
        new Thread(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                boolean avail = ShizukuSupport.isAvailable();
                sb.append("Shizuku 可用: ").append(avail).append('\n');
                if (avail) {
                    sb.append(ShizukuSupport.serverInfo()).append('\n');
                    boolean granted = ShizukuSupport.hasPermission();
                    sb.append("已授权: ").append(granted).append('\n');
                    if (!granted) {
                        ShizukuSupport.requestPermission(1001);
                        sb.append("已发送授权请求，请在弹窗选「始终允许」\n");
                    }
                } else {
                    sb.append("未取得 Shizuku 服务 binder\n");
                    sb.append("--- 诊断 ---\n").append(ShizukuSupport.diagnose());
                }
                final String msg = sb.toString();
                runOnUiThread(new Runnable() {
                    public void run() {
                        append("--- Shizuku ---\n" + msg);
                        status.setText(msg.contains("已授权: true") ? "Shizuku: 已授权（推荐）" : "ADB: " + (Shim.adb.isConnected() ? "已连接" : "未连接"));
                    }
                });
            }
        }).start();
    }

    /** 执行 id / pm 探测，确认拿到的是 shell 权限。 */
    private void shizukuTest() {
        new Thread(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    if (!ShizukuSupport.isAvailable()) {
                        sb.append("Shizuku 未运行");
                    } else if (!ShizukuSupport.hasPermission()) {
                        sb.append("未授权，先点「Shizuku 授权」");
                    } else {
                        ShizukuSupport.Exec e1 = ShizukuSupport.shell("id");
                        sb.append("$ id\n").append(e1.out).append("\n\n");
                        ShizukuSupport.Exec e2 = ShizukuSupport.shell("pm list packages | head -3");
                        sb.append("$ pm list packages\n").append(e2.out).append("\n");
                        boolean isShell = e1.out.contains("uid=2000");
                        sb.append("\nshell 权限: ").append(isShell ? "是（可直接静默安装）" : "否，uid 不是 2000");
                    }
                } catch (Throwable t) {
                    sb.append("测试失败: ").append(t);
                }
                final String msg = sb.toString();
                runOnUiThread(new Runnable() {
                    public void run() { append("--- Shell 测试 ---\n" + msg); }
                });
            }
        }).start();
    }

    private void pickApk() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_APK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_APK && res == RESULT_OK && data != null && data.getData() != null) {
            try {
                Uri u = data.getData();
                String p = copyToCache(u);
                setPicked(p, nameOf(u));
            } catch (Throwable t) {
                append("复制失败: " + t);
            }
        }
    }

    private void setPicked(String path, String name) {
        pickedPath = path;
        pickedLabel.setText("已选: " + name + "  (" + (new File(path).length() / 1024) + " KB)");
        append("选中 APK: " + path);
    }

    private void doInstall() {
        if (pickedPath == null) {
            Toast.makeText(this, "先选择 APK", Toast.LENGTH_SHORT).show();
            return;
        }
        append("--- 安装 " + pickedPath + " ---");
        new Thread(new Runnable() {
            public void run() {
                final String out;
                final boolean ok;
                final String hint;

                // 每次安装前重新判断当前最佳通道
                boolean shizukuOk = ShizukuSupport.isAvailable()
                        && ShizukuSupport.hasPermission();
                boolean rootOk = Activation.probeRootUsable();
                boolean adbOk = Shim.adb != null && Shim.adb.isConnected();

                if (shizukuOk) {
                    append("使用 Shizuku 安装");
                    ShizukuSupport.Result r = ShizukuSupport.install(pickedPath);
                    ok = r.ok; out = r.log; hint = r.hint;
                } else if (rootOk) {
                    append("使用 Root 安装");
                    Shim.Result r = Shim.installViaRoot(pickedPath);
                    ok = r.ok; out = r.raw; hint = r.hint;
                } else if (adbOk) {
                    append("使用 ADB 安装");
                    Shim.Result r = Shim.install(pickedPath);
                    ok = r.ok; out = r.raw; hint = r.hint;
                } else {
                    append("没有可用的激活方式");
                    ok = false;
                    out = "请先在首页激活 Shizuku / Root / ADB 任一方式";
                    hint = null;
                }

                runOnUiThread(new Runnable() {
                    public void run() {
                        append((ok ? "[成功] " : "[失败] ") + out
                                + (hint != null ? ("\n提示: " + hint) : ""));
                        refreshActivation(false);
                    }
                });
            }
        }).start();
    }

    private void askUninstall() {
        final EditText et = new EditText(this);
        et.setHint("包名，如 com.example.app");
        new AlertDialog.Builder(this)
                .setTitle("卸载")
                .setView(et)
                .setPositiveButton("执行", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String pkg = et.getText().toString().trim();
                        if (pkg.length() == 0) return;
                        new Thread(new Runnable() {
                            public void run() {
                                final Shim.Result r = Shim.uninstall(pkg);
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        append("卸载 " + pkg + ": " + r.raw);
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 工具 ----------

    private String copyToCache(Uri u) throws Exception {
        String name = nameOf(u);
        File dir = new File(getCacheDir(), "apk");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, name);
        InputStream is = getContentResolver().openInputStream(u);
        FileOutputStream fo = new FileOutputStream(out);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) fo.write(buf, 0, n);
        fo.close();
        is.close();
        return out.getAbsolutePath();
    }

    private String nameOf(Uri u) {
        String name = null;
        Cursor c = getContentResolver().query(u, null, null, null, null);
        if (c != null) {
            int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx);
            c.close();
        }
        if (name == null) name = "app_" + System.currentTimeMillis() + ".apk";
        return name.replace("/", "_");
    }

    private void append(final String s) {
        runOnUiThread(new Runnable() {
            public void run() {
                log.append(s + "\n");
                if (log.getParent() instanceof ScrollView) {
                    ((ScrollView) log.getParent()).post(new Runnable() {
                        public void run() {
                            ((ScrollView) log.getParent()).fullScroll(View.FOCUS_DOWN);
                        }
                    });
                }
            }
        });
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
