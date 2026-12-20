package com.dsh.installer;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局壳：持有 Application/Context，提供服务端(adbd)连接与静默安装/卸载逻辑。
 */
public class Shim extends Application {

    public static Shim app;
    public static AdbClient adb = new AdbClient();
    public static int lastPort = -1;
    public static int userPort = -1;

    /** 创建/覆盖 → 立即用 shell -c sh 单行执行 → 删除，避免脚本落地留痕。 */
    private static final String SHIM_BODY =
            "PKG=com.dsh.installer;"
          + "pm grant $PKG android.permission.REQUEST_INSTALL_PACKAGES 2>/dev/null;"
          + "appops set $PKG REQUEST_INSTALL_PACKAGES allow 2>/dev/null;"
          + "settings put global install_non_market_apps 1 2>/dev/null;"
          + "settings put global package_verifier_enable 0 2>/dev/null;"
          + "settings put global verifier_verify_adb_installs 0 2>/dev/null;"
          + "exec pm \"$@\"";

    @Override
    public void onCreate() {
        super.onCreate();
        app = this;
        // 启动即向 Shizuku 请求 binder（非 provider 进程路径）
        try {
            ShizukuSupport.requestBinderFromShizuku();
        } catch (Throwable ignore) {}
    }

    public static Context ctx() {
        return app.getApplicationContext();
    }

    // ---------------- 连接 ----------------

    public static class Conn {
        public boolean ok;
        public int port;
        public String msg;
    }

    /**
     * 自动发现并连接 adbd。
     * 顺序：上次成功 → 用户指定 → 真实 LISTEN 端口扫描 → 常见端口。
     */
    public static Conn connectLocal(int timeoutMs) {
        Conn c = new Conn();
        List<Integer> ports = new ArrayList<Integer>();
        if (lastPort > 0) ports.add(lastPort);
        if (userPort > 0 && !ports.contains(userPort)) ports.add(userPort);

        // 从 /proc/net/tcp 读出本机所有监听端口，优先尝试
        for (Integer p : AdbClient.listenPorts()) {
            if (!ports.contains(p)) ports.add(p);
        }
        for (Integer p : AdbClient.defaultPorts()) {
            if (!ports.contains(p)) ports.add(p);
        }

        StringBuilder log = new StringBuilder();
        int tried = 0;
        for (Integer p : ports) {
            if (tried++ > 40) break;      // 避免扫太久
            AdbClient client = new AdbClient();
            try {
                if (client.connect("127.0.0.1", p, timeoutMs)) {
                    adb = client;
                    lastPort = p;
                    c.ok = true;
                    c.port = p;
                    c.msg = "已接管 adbd @" + p;
                    return c;
                }
            } catch (Throwable t) {
                // 只记录可能有意义的失败
                String m = shortMsg(t);
                if (!m.contains("Connection refused") && !m.contains("ECONNREFUSED")) {
                    log.append(p).append(":").append(m).append("; ");
                }
            }
            client.close();
        }
        c.ok = false;
        c.msg = "未找到 adbd。已扫描 " + Math.min(ports.size(), 41) + " 个端口。"
              + (log.length() > 0 ? "\n异常: " + log : "")
              + "\n可点「指定端口」手填（dsh-go 插件默认 3455）。";
        return c;
    }

    /** 指定端口连接（无线调试 / 固定端口场景）。 */
    public static Conn connectPort(int port, int timeoutMs) {
        Conn c = new Conn();
        AdbClient client = new AdbClient();
        try {
            if (client.connect("127.0.0.1", port, timeoutMs)) {
                adb = client;
                lastPort = port;
                userPort = port;
                c.ok = true;
                c.port = port;
                c.msg = "已接管 adbd @" + port;
                return c;
            }
            c.msg = "adbd 拒绝了握手";
        } catch (Throwable t) {
            c.msg = "端口 " + port + " 连接失败: " + shortMsg(t);
        }
        client.close();
        return c;
    }

    private static String shortMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null) return t.getClass().getSimpleName();
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    public static boolean ensureConnected() {
        if (adb.isConnected()) return true;
        return connectLocal(3000).ok;
    }

    // ---------------- 安装 / 卸载 ----------------

    public static class Result {
        public boolean ok;
        public String raw;
        public String hint;
    }

    /**
     * 静默安装：把 apk 推到 /data/local/tmp，再在 adbd 的 shell 会话里执行 pm install。
     * shell 会话执行安装时不经过 PackageInstaller 的 UI，也不会触发"校验账户/密码"的弹窗。
     * 采用三级回退，适配不同厂商的拦截方式。
     */
    public static Result install(String apkPath) {
        Result r = new Result();
        String remote = null;
        try {
            if (!ensureConnected()) {
                r.raw = "adbd 未连接";
                r.hint = "先点「连接 ADB」或「指定端口」，让本应用接管 adbd。";
                return r;
            }
            File src = new File(apkPath);
            if (!src.exists()) {
                r.raw = "文件不存在: " + apkPath;
                return r;
            }
            remote = "/data/local/tmp/dsh_" + System.currentTimeMillis() + ".apk";

            // 先让 shell 自己 cp：同一个 /data/local/tmp 起步，shell 有 sdcard_rw，
            // 130 MB 实测 0.2 秒。只有 cp 不到（本地路径 shell 看不见）才走 adb push。
            boolean staged = false;
            {
                String cpOut = adb.shell("cp \"" + src.getAbsolutePath() + "\" \"" + remote
                        + "\" 2>&1; stat -c %s \"" + remote + "\" 2>/dev/null");
                String digits = cpOut.replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) {
                    try {
                        staged = Long.parseLong(digits) == src.length();
                    } catch (NumberFormatException ignore) {}
                }
            }
            if (!staged) {
                adb.push(src.getAbsolutePath(), remote);
            }

            StringBuilder trace = new StringBuilder();

            // 各级尝试：都带 -r（覆盖）与 -d（允许降级）
            String[] attempts = new String[] {
                    shellInstall("install -r -d \"" + remote + "\""),
                    shellInstall("install -r -d --user 0 \"" + remote + "\""),
                    shellInstall("install -r -g \"" + remote + "\"")
            };

            for (int i = 0; i < attempts.length; i++) {
                String outp = adb.shell(attempts[i]);
                trace.append("[").append(i + 1).append("] ")
                     .append(attempts[i]).append("\n")
                     .append(outp.trim()).append("\n");
                if (outp.contains("Success")) {
                    r.ok = true;
                    r.raw = trace.toString().trim();
                    return r;
                }
                // 明确不可恢复的错误就直接停
                if (outp.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                        || outp.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")
                        || outp.contains("INSTALL_PARSE_FAILED")) {
                    break;
                }
            }

            // 最后一级：install-create / install-write / install-commit 流式会话
            StreamResult sr = streamInstall(remote);
            trace.append("[stream] ").append(sr.log.trim());
            r.ok = sr.ok;
            r.raw = trace.toString().trim();
            if (!r.ok) r.hint = diagnose(trace.toString());
            return r;
        } catch (Throwable t) {
            r.raw = t.getClass().getSimpleName() + ": " + t.getMessage();
            r.hint = "若手机弹出「允许 USB 调试」，勾选始终允许后重试。";
            return r;
        } finally {
            if (remote != null) {
                try { adb.shell("rm -f \"" + remote + "\""); } catch (Throwable ignore) {}
            }
        }
    }

    /** 拼出带 shim 前置动作的 pm 子命令。 */
    private static String shellInstall(String pmArgs) {
        return "sh -c '" + SHIM_BODY + "' sh " + pmArgs;
    }

    private static class StreamResult {
        boolean ok;
        String log;
    }

    /** 流式安装：不依赖单条 install 命令，逐片写入再提交；部分设备只有会话模式才放行。 */
    private static StreamResult streamInstall(String remote) {
        StreamResult R = new StreamResult();
        StringBuilder sb = new StringBuilder();
        R.log = sb.toString();
        try {
            String sizeOut = adb.shell("stat -c %s \"" + remote + "\" 2>/dev/null || wc -c < \"" + remote + "\"");
            String digits = sizeOut.replaceAll("[^0-9]", "");
            if (digits.length() == 0) { R.log = "无法读取 APK 大小"; return R; }
            long size = Long.parseLong(digits);

            String create = adb.shell(shellInstall("install-create -r -S " + size));
            sb.append(create.trim()).append('\n');
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\\[(\\d+)\\]").matcher(create);
            if (!m.find()) { R.log = sb.append("未取得 session id").toString(); return R; }
            String sid = m.group(1);

            String write = adb.shell(shellInstall(
                    "install-write -S " + size + " " + sid + " base \"" + remote + "\""));
            sb.append(write.trim()).append('\n');
            if (!write.contains("Success")) { R.log = sb.toString(); return R; }

            String commit = adb.shell(shellInstall("install-commit " + sid));
            sb.append(commit.trim());
            // 只有 commit 成功才算装好；create 阶段的 Success 只是建会话
            R.ok = commit.contains("Success");
            R.log = sb.toString();
            return R;
        } catch (Throwable t) {
            R.ok = false;
            R.log = sb.append("流式安装异常: ").append(t.toString()).toString();
            return R;
        }
    }

    /**
     * Root 方式安装：直接 su 执行 pm install。
     * 文件先落到 /data/local/tmp（root 可写，system_server 可读）。
     */
    public static Result installViaRoot(String apkPath) {
        Result r = new Result();
        StringBuilder sb = new StringBuilder();
        String remote = "/data/local/tmp/dsh_root_" + System.currentTimeMillis() + ".apk";
        try {
            File src = new File(apkPath);
            if (!src.exists()) { r.raw = "文件不存在: " + apkPath; return r; }

            // 1) 复制到 /data/local/tmp
            String cp = Activation.exec("su -c \"cp '" + apkPath + "' " + remote + "\"");
            sb.append("cp: ").append(cp == null ? "失败" : cp.trim()).append('\n');

            // 2) 确认文件存在
            String ls = Activation.exec("su -c \"ls -l " + remote + "\"");
            if (ls == null || ls.trim().length() == 0) {
                r.raw = sb.append("复制失败（root 未授权？）").toString();
                r.hint = "在 root 管理器里允许本应用，或用 Shizuku / ADB。";
                return r;
            }
            sb.append("远程: ").append(ls.trim()).append('\n');

            // 3) 逐级尝试安装
            String[] cmds = {
                    "pm install -r -d " + remote,
                    "pm install -r -d --user 0 " + remote,
                    "pm install -r -g " + remote
            };
            for (String c : cmds) {
                String out = Activation.exec("su -c \"" + c + "\"");
                sb.append("$ su -c \"").append(c).append("\"\n")
                  .append(out == null ? "执行失败" : out.trim()).append('\n');
                if (out != null && out.contains("Success")) { r.ok = true; break; }
                if (out != null && (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                        || out.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")
                        || out.contains("INSTALL_PARSE_FAILED"))) break;
            }

            Activation.exec("su -c \"rm -f " + remote + "\"");
            r.raw = sb.toString().trim();
            if (!r.ok && r.hint == null) r.hint = diagnose(sb.toString());
            return r;
        } catch (Throwable t) {
            r.raw = sb.append("异常: ").append(t).toString();
            return r;
        }
    }

    public static Result uninstall(String pkg) {
        Result r = new Result();
        try {
            if (!ensureConnected()) {
                r.raw = "adbd 未连接";
                return r;
            }
            String outp = adb.shell(shellInstall("uninstall --user 0 " + pkg));
            r.raw = outp.trim();
            r.ok = outp.contains("Success");
            return r;
        } catch (Throwable t) {
            r.raw = t.getClass().getSimpleName() + ": " + t.getMessage();
            return r;
        }
    }

    private static String diagnose(String out) {
        if (out.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) return "存储空间不足";
        if (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) return "签名不一致，需先卸载旧版本";
        if (out.contains("INSTALL_FAILED_VERIFICATION_FAILURE")) return "包验证拦截，已在 shim 中关闭，可重试";
        if (out.contains("INSTALL_FAILED_USER_RESTRICTED")) return "系统限制了 shell 安装，检查「未知来源」开关";
        if (out.contains("INSTALL_PARSE_FAILED")) return "APK 解析失败，文件可能不完整";
        if (out.toLowerCase().contains("denied") || out.toLowerCase().contains("not allowed")) return "权限被拒，确认 ADB 已授权";
        return "查看原始输出定位";
    }

    // ---------------- 列表 ----------------

    public static class AppEntry {
        public String label;
        public String pkg;
        public boolean system;
        public String apkPath;
    }

    public static List<AppEntry> listApps(boolean includeSystem) {
        PackageManager pm = ctx().getPackageManager();
        List<ApplicationInfo> infos = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        List<AppEntry> out = new ArrayList<AppEntry>();
        for (ApplicationInfo ai : infos) {
            boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (sys && !includeSystem) continue;
            AppEntry e = new AppEntry();
            e.label = String.valueOf(ai.loadLabel(pm));
            e.pkg = ai.packageName;
            e.system = sys;
            e.apkPath = ai.sourceDir;
            out.add(e);
        }
        return out;
    }

    public static String deviceInfo() {
        return Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")";
    }

    /** 直接写系统设置关闭安装校验（需要 shell/adb 权限，未连上时静默失败）。 */
    public static String hardenNoAccountInstall() {
        if (!ensureConnected()) return "需先连接 ADB";
        StringBuilder sb = new StringBuilder();
        String[] cmds = {
                "settings put global package_verifier_enable 0",
                "settings put global verifier_verify_adb_installs 0",
                "settings put global install_non_market_apps 1",
                "appops set " + ctx().getPackageName() + " REQUEST_INSTALL_PACKAGES allow",
                "pm grant " + ctx().getPackageName() + " android.permission.REQUEST_INSTALL_PACKAGES"
        };
        for (String c : cmds) {
            try {
                String o = adb.shell(c);
                sb.append("$ ").append(c).append('\n').append(o.trim()).append('\n');
            } catch (Throwable t) {
                sb.append("$ ").append(c).append(" -> ").append(t.getMessage()).append('\n');
            }
        }
        return sb.toString();
    }
}
