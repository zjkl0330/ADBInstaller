package com.dsh.installer;

import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;

/**
 * Shizuku 支持：经 Shizuku 以 shell uid 执行 pm install。
 *
 * 关键常量全部来自 Shizuku 13.x 的实际实现（不是猜的）：
 *   authority  : moe.shizuku.privileged.api.shizuku
 *   method     : getBinder
 *   bundle key : moe.shizuku.privileged.api.intent.extra.BINDER
 *   值类型     : moe.shizuku.api.BinderContainer（内部字段 binder）
 *   权限       : moe.shizuku.manager.permission.API_V23
 */
public final class ShizukuSupport {

    /** Shizuku Manager 的 provider authority：<manager pkg>.shizuku */
    private static final String AUTHORITY = "moe.shizuku.privileged.api.shizuku";
    /** Sui（Magisk 方案）的 authority */
    private static final String AUTHORITY_SUI = "rikka.sui.server.SuiProvider";

    private static final String M_GET_BINDER = "getBinder";
    private static final String KEY_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";

    private static IShizukuService sService;
    private static Boolean sPermitted;
    private static String lastError;

    private ShizukuSupport() {}

    // ---------------- 服务获取 ----------------

    public static synchronized IShizukuService service() {
        if (sService != null) {
            try {
                if (sService.asBinder().pingBinder()) return sService;
            } catch (Throwable ignore) {}
            sService = null;
        }

        IBinder b = null;
        // 1) ServiceManager
        b = serviceManagerGet("shizuku");
        // 2) ContentProvider
        if (b == null) b = binderFromProvider(AUTHORITY);
        // 3) 官方 ShizukuProvider 的静态 binder（广播接收后写入）
        if (b == null) b = binderFromProviderClass();
        // 4) Sui
        if (b == null) b = binderFromProvider(AUTHORITY_SUI);
        if (b == null) return null;

        sService = IShizukuService.Stub.asInterface(b);
        return sService;
    }

    public static boolean isAvailable() { return service() != null; }

    /**
     * 真活性探测：拿到 binder 不代表服务还活着。Shizuku 服务被杀掉后，
     * 本地缓存的 binder / provider 仍可能返回对象，此时发起调用会永久阻塞，
     * 界面就一直停在「正在安装…」。这里在限时线程里发一次最轻的调用验证。
     */
    public static boolean probeAlive(int timeoutMs) {
        final IShizukuService s = service();
        if (s == null) return false;
        final Object lock = new Object();
        final boolean[] ok = new boolean[1];
        final boolean[] done = new boolean[1];
        Thread t = new Thread(new Runnable() {
            public void run() {
                boolean alive = false;
                try { alive = s.getVersion() > 0; } catch (Throwable ignore) {}
                synchronized (lock) { ok[0] = alive; done[0] = true; lock.notifyAll(); }
            }
        });
        t.setDaemon(true);
        t.start();
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (!done[0]) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { lock.wait(left); } catch (InterruptedException e) { break; }
            }
        }
        return done[0] && ok[0];
    }

    /** 真正可用于安装：有 binder、有授权、且服务在限定时间内有应答。 */
    public static boolean isUsable() {
        if (!isAvailable()) return false;
        if (!probeAlive(1500)) return false;
        return hasPermission();
    }

    private static IBinder serviceManagerGet(String name) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getDeclaredMethod("getService", String.class);
            get.setAccessible(true);
            return (IBinder) get.invoke(null, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 通过 ContentProvider.call("getBinder") 取 Shizuku binder。
     * 返回值 Bundle 里 key=KEY_BINDER，value 是 BinderContainer(Parcelable)。
     */
    private static IBinder binderFromProvider(String authority) {
        try {
            Bundle res = Shim.ctx().getContentResolver()
                    .call(authority, M_GET_BINDER, null, new Bundle());
            if (res == null) return null;
            res.setClassLoader(ShizukuSupport.class.getClassLoader());

            Object v = res.get(KEY_BINDER);
            if (v == null) {
                // 兜底：遍历所有 parcelable
                for (String k : res.keySet()) {
                    Object o = res.get(k);
                    if (o != null && o.getClass().getName().endsWith("BinderContainer")) {
                        v = o;
                        break;
                    }
                }
            }
            return extractBinder(v);
        } catch (Throwable t) {
            lastError = authority + " -> " + t;
            return null;
        }
    }

    /** 从 rikka.shizuku.Shizuku.getBinder() 读取（广播收到后会写入）。 */
    private static IBinder binderFromProviderClass() {
        try {
            Class<?> c = Class.forName("rikka.shizuku.Shizuku");
            java.lang.reflect.Method m = c.getMethod("getBinder");
            Object o = m.invoke(null);
            if (o instanceof IBinder && ((IBinder) o).pingBinder()) return (IBinder) o;
        } catch (Throwable t) {
            lastError = "Shizuku.getBinder -> " + t;
        }
        return null;
    }

    /**
     * 主动向 Shizuku 请求 binder（非 provider 进程路径）。
     * 调用官方 ShizukuProvider.requestBinderForNonProviderProcess(Context)，
     * 它内部会 sendBroadcast(moe.shizuku.api.action.BINDER_RECEIVED)。
     */
    public static boolean requestBinderFromShizuku() {
        try {
            Class<?> c = Class.forName("rikka.shizuku.ShizukuProvider");
            java.lang.reflect.Method m = c.getMethod("requestBinderForNonProviderProcess", android.content.Context.class);
            m.invoke(null, Shim.ctx());
            return true;
        } catch (Throwable t) {
            lastError = "requestBinder -> " + t;
            return false;
        }
    }

    /** 从 BinderContainer 或直接 IBinder 中取出 binder。 */
    private static IBinder extractBinder(Object v) {
        if (v == null) return null;
        if (v instanceof IBinder) return (IBinder) v;
        // BinderContainer.binder（反射，避免硬依赖该类）
        try {
            Field f = v.getClass().getField("binder");
            f.setAccessible(true);
            Object o = f.get(v);
            if (o instanceof IBinder) return (IBinder) o;
        } catch (Throwable ignore) {}
        return null;
    }

    // ---------------- 权限 ----------------

    public static boolean hasPermission() {
        IShizukuService s = service();
        if (s == null) return false;
        if (Boolean.TRUE.equals(sPermitted)) return true;
        try {
            boolean ok = s.checkSelfPermission();
            if (ok) sPermitted = Boolean.TRUE;
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void requestPermission(int code) {
        IShizukuService s = service();
        if (s == null) return;
        try { s.requestPermission(code); } catch (Throwable ignore) {}
    }

    /** 授权结果回来后清缓存，避免一直用旧的 false。 */
    public static void invalidatePermissionCache() { sPermitted = null; }

    public static int version() {
        IShizukuService s = service();
        if (s == null) return -1;
        try { return s.getVersion(); } catch (Throwable t) { return -1; }
    }

    public static String serverInfo() {
        IShizukuService s = service();
        if (s == null) return "Shizuku 服务未就绪";
        try {
            return "uid=" + s.getUid()
                 + " ver=" + s.getVersion()
                 + " selinux=" + s.getSELinuxContext();
        } catch (Throwable t) {
            return "读取失败: " + t;
        }
    }

    /** 详细诊断信息，用于界面排障。 */
    public static String diagnose() {
        StringBuilder sb = new StringBuilder();
        sb.append("binder(shizuku): ").append(serviceManagerGet("shizuku") != null).append('\n');

        boolean requested = requestBinderFromShizuku();
        sb.append("requestBinder: ").append(requested).append('\n');
        try { Thread.sleep(300); } catch (Throwable ignore) {}

        IBinder viaStatic = binderFromProviderClass();
        sb.append("binder(静态): ").append(viaStatic != null).append('\n');

        IBinder viaProvider = binderFromProvider(AUTHORITY);
        sb.append("provider(").append(AUTHORITY).append("): ")
          .append(viaProvider != null).append('\n');
        if (viaProvider != null) {
            try {
                sb.append("  descriptor: ").append(viaProvider.getInterfaceDescriptor()).append('\n');
            } catch (Throwable t) {
                sb.append("  descriptor 读取失败: ").append(t).append('\n');
            }
        }
        if (lastError != null) sb.append("lastError: ").append(lastError).append('\n');
        sb.append("service(): ").append(service() != null).append('\n');
        if (service() != null) {
            sb.append("  ").append(serverInfo()).append('\n');
            sb.append("  granted: ").append(hasPermission()).append('\n');
        }
        return sb.toString();
    }

    // ---------------- 执行命令 ----------------

    public static final class Exec {
        public int exitCode = -1;
        public String out = "";
        public boolean ok;
    }

    /** 以 shell 身份执行一条命令。 */
    public static Exec shell(String command) throws RemoteException {
        Exec e = new Exec();
        IShizukuService s = service();
        if (s == null) { e.out = "Shizuku 服务未就绪"; return e; }

        IRemoteProcess p = s.newProcess(new String[] { "sh", "-c", command }, null, null);
        if (p == null) { e.out = "newProcess 返回空"; return e; }

        StringBuilder sb = new StringBuilder();
        ParcelFileDescriptor outFd = null, errFd = null;
        try {
            outFd = p.getInputStream();
            errFd = p.getErrorStream();
            sb.append(readAll(outFd));
            sb.append(readAll(errFd));
            e.exitCode = p.waitFor();
            e.ok = true;
        } catch (Throwable t) {
            sb.append("读取输出失败: ").append(t);
        } finally {
            close(outFd);
            close(errFd);
            try { p.destroy(); } catch (Throwable ignore) {}
        }
        e.out = sb.toString().trim();
        return e;
    }

    private static String readAll(ParcelFileDescriptor fd) {
        if (fd == null) return "";
        InputStream is = null;
        try {
            is = new ParcelFileDescriptor.AutoCloseInputStream(fd);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (is != null) try { is.close(); } catch (Throwable ignore) {}
        }
    }

    private static void close(ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (Throwable ignore) {}
    }

    // ---------------- 安装 / 卸载 ----------------

    public static final class Result {
        public boolean ok;
        public String log = "";
        public String hint;
    }

    public static Result install(String apkPath) {
        Result r = new Result();
        StringBuilder sb = new StringBuilder();
        String remote = "/data/local/tmp/dsh_" + System.currentTimeMillis() + ".apk";

        try {
            if (!isAvailable()) {
                r.log = "Shizuku 服务未就绪\n" + diagnose();
                r.hint = "确认 Shizuku 已启动（应用内显示「服务运行中」）。";
                return r;
            }
            // binder 存在但服务已死时会永久阻塞，先做限时活性探测，快速失败好让上层切通道
            if (!probeAlive(1500)) {
                r.log = "Shizuku 服务无响应（binder 在但服务已停止）";
                r.hint = "请重新启动 Shizuku 服务，或改用 Root / ADB 通道。";
                return r;
            }
            if (!hasPermission()) {
                r.log = "未获得 Shizuku 授权";
                r.hint = "点「Shizuku 授权」，弹窗里选「始终允许」。";
                return r;
            }
            File apk = new File(apkPath);
            if (!apk.exists()) { r.log = "文件不存在: " + apkPath; return r; }

            // 优先直接用 shell 身份 cp。
            //
            // shell 有 sdcard_rw，cp 一个 130 MB 的包只要 0.2 秒；而下面那段
            // base64 分块推送实测只有约 400 KB/s，同样的包要 4 分钟以上。
            // 两者差三个数量级，所以不管本地能不能读，都先试 cp。
            // （以前只在「本地读不到」时才 cp，导致 /sdcard 里的包永远走慢路径。）
            boolean copied = false;
            {
                String staged = "/data/local/tmp/dsh_stage_" + System.currentTimeMillis() + ".apk";
                Exec cp = shell("cp '" + apkPath + "' " + staged + " 2>&1");
                Exec szc = shell("stat -c %s " + staged + " 2>/dev/null");
                String sd = szc.out.replaceAll("[^0-9]", "");
                long got = sd.isEmpty() ? -1 : Long.parseLong(sd);
                if (got == apk.length()) {
                    sb.append("cp 成功: ").append(got).append(" bytes\n");
                    remote = staged;
                    copied = true;
                } else {
                    sb.append("cp 未成功(size=").append(got).append(")，回退分块推送\n");
                    try { shell("rm -f " + staged); } catch (Throwable ignore) {}
                }
            }

            // 本地读不到（/sdcard 无权限）时，用 shell 权限复制到 shell 可读处
            boolean localReadable = apk.canRead();
            if (!copied && !localReadable) {
                sb.append("本地无读权限，改用 shell 身份读取\n");
                // shell 有 sdcard_rw，可以自己 cp
                String staged = "/data/local/tmp/dsh_stage_" + System.currentTimeMillis() + ".apk";
                Exec cp = shell("cp '" + apkPath + "' " + staged);
                if (!cp.out.isEmpty()) sb.append("cp: ").append(cp.out).append('\n');
                Exec sz2 = shell("stat -c %s " + staged + " 2>/dev/null");
                sb.append("staged size: ").append(sz2.out).append('\n');
                // 直接对 staged 文件执行安装，不再走本地读取
                String[] c2 = {
                        "pm install -r -d " + staged,
                        "pm install -r -d --user 0 " + staged,
                        "pm install -r -g " + staged
                };
                for (String c : c2) {
                    Exec e = shell(c);
                    sb.append("$ ").append(c).append('\n').append(e.out).append('\n');
                    if (e.out.contains("Success")) { r.ok = true; break; }
                    if (e.out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                            || e.out.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")
                            || e.out.contains("INSTALL_PARSE_FAILED")) break;
                }
                try { shell("rm -f " + staged); } catch (Throwable ignore) {}
                r.log = sb.toString().trim();
                if (!r.ok && r.hint == null) r.hint = "看 pm 报错详情。";
                return r;
            }

            // 分块写入远程文件：cp 已成功就不必再推一遍。
            // （曾经少了这个判断，cp 完成后又老老实实推了一份，白等 4 分钟）
            if (!copied) {
                FileInputStream fis = new FileInputStream(apk);
                byte[] buf = new byte[48 * 1024];
                int n;
                long total = 0;
                boolean first = true;
                while ((n = fis.read(buf)) > 0) {
                    byte[] part = new byte[n];
                    System.arraycopy(buf, 0, part, 0, n);
                    String b64 = android.util.Base64.encodeToString(part, android.util.Base64.NO_WRAP);
                    String redir = first ? ">" : ">>";
                    first = false;
                    Exec w = shell("echo '" + b64 + "' | base64 -d " + redir + " " + remote);
                    if (!w.ok) { sb.append("写入失败: ").append(w.out).append('\n'); break; }
                    total += n;
                }
                fis.close();
                sb.append("pushed ").append(total).append(" bytes\n");
            } else {
                sb.append("跳过分块推送（已用 cp 就位）\n");
            }

            Exec sz = shell("stat -c %s " + remote + " 2>/dev/null || wc -c < " + remote);
            sb.append("remote size: ").append(sz.out).append('\n');

            String[] cmds = {
                    "pm install -r -d " + remote,
                    "pm install -r -d --user 0 " + remote,
                    "pm install -r -g " + remote
            };
            for (String c : cmds) {
                Exec e = shell(c);
                sb.append("$ ").append(c).append('\n').append(e.out).append('\n');
                if (e.out.contains("Success")) { r.ok = true; break; }
                if (e.out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                        || e.out.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")
                        || e.out.contains("INSTALL_PARSE_FAILED")) break;
            }

            r.log = sb.toString().trim();
            if (!r.ok && r.hint == null) r.hint = "看 pm 报错详情；先点「测试 Shell」确认 uid=2000。";
            return r;
        } catch (Throwable t) {
            r.log = sb.append("异常: ").append(t).toString();
            return r;
        } finally {
            try { shell("rm -f " + remote); } catch (Throwable ignore) {}
        }
    }

    /**
     * 用 shell 身份把文件复制到「应用外部目录」。
     * 选这个位置的原因：shell(2000) 能写，应用自己也能读，
     * 而 /data/local/tmp 虽然 shell 可写但应用读不到。
     * 返回的复制结果放在 r.log（成功时是文件路径）。
     */
    public static Result stageFile(String srcPath) {
        Result r = new Result();
        try {
            if (!isAvailable() || !hasPermission()) {
                r.log = "需要 Shizuku 授权";
                return r;
            }
            String pkg = Shim.ctx().getPackageName();
            String dir = "/sdcard/Android/data/" + pkg + "/files";
            String dst = dir + "/probe_" + System.currentTimeMillis() + ".apk";

            Exec mk = shell("mkdir -p " + dir);
            Exec cp = shell("cp '" + srcPath + "' " + dst + " && echo __OK__");
            if (!cp.out.contains("__OK__")) {
                r.log = "cp 失败: " + cp.out;
                return r;
            }
            r.ok = true;
            r.log = dst;
            return r;
        } catch (Throwable t) {
            r.log = "异常: " + t;
            return r;
        }
    }

    // ---------------- 接管系统安装器 ----------------

    /**
     * 让"点 APK 默认走本应用"。
     *
     * 原理：华为/荣耀的文件管理器不通过 intent 找外部应用，而是自己拿
     * REQUEST_INSTALL_PACKAGES 直接调 PackageInstaller。所以改 manifest 抢不过来。
     * 唯一可靠做法是禁用系统的安装器组件，系统解析不到它就会回落到本应用。
     *
     * 需要 Shizuku 的 shell 权限（pm disable-user 是 shell 级操作）。
     */
    public static Result takeoverSystemInstaller(boolean enable) {
        Result r = new Result();
        StringBuilder sb = new StringBuilder();
        try {
            if (!isAvailable() || !hasPermission()) {
                r.log = "需要 Shizuku 授权";
                r.hint = "先点「Shizuku 授权」允许一次。";
                return r;
            }
            String pkg = "com.android.packageinstaller";
            String cmd = enable ? ("pm disable-user --user 0 " + pkg)
                                : ("pm enable " + pkg);
            Exec e = shell(cmd);
            sb.append("$ ").append(cmd).append('\n').append(e.out).append('\n');

            // 荣耀/华为某些版本用另一个包名
            String alt = "com.huawei.android.packageinstaller";
            Exec e2 = shell(cmd.replace(pkg, alt));
            sb.append("$ ").append(cmd.replace(pkg, alt)).append('\n')
              .append(e2.out).append('\n');

            // 校验当前状态
            Exec st = shell("pm list packages -d | grep -E 'packageinstaller'");
            sb.append("已禁用的安装器: ").append(st.out.isEmpty() ? "无（系统安装器生效中）" : st.out);

            r.ok = true;
            r.log = sb.toString().trim();
            return r;
        } catch (Throwable t) {
            r.log = "异常: " + t;
            return r;
        }
    }

    public static Result uninstall(String pkg) {
        Result r = new Result();
        try {
            if (!isAvailable() || !hasPermission()) {
                r.log = "Shizuku 未授权";
                return r;
            }
            Exec e = shell("pm uninstall --user 0 " + pkg);
            r.ok = e.out.contains("Success");
            r.log = e.out;
            return r;
        } catch (Throwable t) {
            r.log = "异常: " + t;
            return r;
        }
    }
}
