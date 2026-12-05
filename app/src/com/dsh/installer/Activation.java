package com.dsh.installer;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * 统一的「激活状态」检测。
 *
 * 三种可选激活方式，优先级从高到低：
 *   1. Shizuku —— 授权一次后长期有效，最省事
 *   2. Root    —— 有 su 就能直接跑 pm，无需额外应用
 *   3. ADB     —— 需要 adbd 在 TCP 上可连（重启后失效）
 *
 * 只要任意一种可用，就能静默安装。
 */
public final class Activation {

    public enum Mode { SHIZUKU, ROOT, ADB }

    /** 单个方式的检测结果。 */
    public static final class State {
        public Mode mode;
        public boolean available;   // 该通道技术上存在
        public boolean usable;      // 可直接用于安装
        public String detail = "";  // 一行说明（显示在卡片上）
        public String action = "";  // 不可用时的下一步建议
    }

    public static final class Snapshot {
        public State shizuku = new State();
        public State root = new State();
        public State adb = new State();
        public boolean anyUsable;
        public State best;
    }

    private Activation() {}

    /** 完整探测。会尝试连接 adbd，可能耗时，请放到子线程。 */
    public static Snapshot probe(boolean connectAdb) {
        Snapshot s = new Snapshot();

        s.shizuku.mode = Mode.SHIZUKU;
        s.root.mode = Mode.ROOT;
        s.adb.mode = Mode.ADB;

        probeShizuku(s.shizuku);
        probeRoot(s.root);
        probeAdb(s.adb, connectAdb);

        if (s.shizuku.usable) {
            s.anyUsable = true;
            s.best = s.shizuku;
        } else if (s.root.usable) {
            s.anyUsable = true;
            s.best = s.root;
        } else if (s.adb.usable) {
            s.anyUsable = true;
            s.best = s.adb;
        }
        return s;
    }

    /** 快速判断 root 是否真的可用（会执行 su -c id，约几十毫秒）。 */
    public static boolean probeRootUsable() {
        String out = exec("su -c id");
        return out != null && out.contains("uid=0");
    }

    // ---------------- Shizuku ----------------

    private static void probeShizuku(State st) {
        try {
            if (!ShizukuSupport.isAvailable()) {
                st.available = false;
                st.usable = false;
                st.detail = "未检测到 Shizuku 服务";
                st.action = "安装并启动 Shizuku 后回来授权";
                return;
            }
            st.available = true;

            if (ShizukuSupport.hasPermission()) {
                int ver = ShizukuSupport.version();
                st.usable = true;
                st.detail = "已授权 · uid=2000(shell) · v" + (ver > 0 ? ver : "?");
                st.action = "";
            } else {
                st.usable = false;
                st.detail = "服务在运行，但本应用未获授权";
                st.action = "点「授权」允许一次";
            }
        } catch (Throwable t) {
            st.available = false;
            st.usable = false;
            st.detail = "检测异常";
            st.action = String.valueOf(t.getMessage());
        }
    }

    // ---------------- Root ----------------

    private static void probeRoot(State st) {
        // 1) 常见 su 路径是否可执行
        String[] suPaths = {
                "/system/bin/su", "/system/xbin/su", "/sbin/su",
                "/su/bin/su", "/system/sd/xbin/su", "/data/local/xbin/su",
                "/data/local/bin/su", "/system/bin/failsafe/su", "/magisk/.core/bin/su"
        };
        boolean found = false;
        for (String p : suPaths) {
            try {
                if (new File(p).exists()) { found = true; break; }
            } catch (Throwable ignore) {}
        }

        // 2) 直接尝试 `su -c id`（最可靠）
        String out = exec("su -c id");
        boolean idOk = out != null && out.contains("uid=0");

        if (!idOk) {
            // 再试一次不同写法（部分 ROM 用 su 0 id / su root id）
            out = exec("su 0 id");
            idOk = out != null && out.contains("uid=0");
        }

        if (idOk) {
            st.available = true;
            st.usable = true;
            st.detail = "已获取 root · uid=0";
            st.action = "";
        } else if (found) {
            st.available = true;
            st.usable = false;
            st.detail = "发现 su，但当前未授权 root";
            st.action = "在 root 管理器里允许本应用";
        } else {
            st.available = false;
            st.usable = false;
            st.detail = "设备未 root";
            st.action = "可选：用 Shizuku 或 ADB 代替";
        }
    }

    // ---------------- ADB ----------------

    private static void probeAdb(State st, boolean connect) {
        try {
            if (Shim.adb != null && Shim.adb.isConnected()) {
                st.available = true;
                st.usable = true;
                st.detail = "已连接 adbd" + (Shim.lastPort > 0 ? (" · 端口 " + Shim.lastPort) : "");
                st.action = "";
                return;
            }
            if (!connect) {
                st.available = false;
                st.usable = false;
                st.detail = "未连接（未检测）";
                st.action = "点「连接 ADB」探测";
                return;
            }

            Shim.Conn c = Shim.connectLocal(6000);
            if (c.ok) {
                st.available = true;
                st.usable = true;
                st.detail = c.msg;
                st.action = "";
                return;
            }

            // 端口在监听但握手失败：通常是 adbd 正忙于另一条连接
            java.util.List<Integer> listening = AdbClient.listenPorts();
            boolean hasAdbPort = listening.contains(3455) || listening.contains(5555)
                    || listening.contains(5556) || listening.contains(5557);
            if (hasAdbPort) {
                st.available = true;
                st.usable = false;
                st.detail = "adbd 端口在监听，但握手未完成";
                st.action = "稍等几秒点「连接」重试（可能被其他连接占用）";
            } else {
                st.available = false;
                st.usable = false;
                st.detail = "未找到 adbd";
                st.action = "电脑执行 adb tcpip 5555，或点「指定端口」";
            }
        } catch (Throwable t) {
            st.available = false;
            st.usable = false;
            st.detail = "检测异常";
            st.action = String.valueOf(t.getMessage());
        }
    }

    // ---------------- 工具 ----------------

    /** 执行命令并返回 stdout，失败返回 null。 */
    public static String exec(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[] { "sh", "-c", cmd });
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignore) {}
        }
    }

    public static String modeName(Mode m) {
        switch (m) {
            case SHIZUKU: return "Shizuku";
            case ROOT: return "Root";
            default: return "ADB";
        }
    }
}
