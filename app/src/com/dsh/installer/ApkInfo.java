package com.dsh.installer;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 APK 文件本身读取信息（不安装就能拿到）。
 * 用于官方风格安装界面的展示：图标、名称、版本、包名、权限列表。
 */
public final class ApkInfo {

    public String label = "";
    public String packageName = "";
    public String versionName = "";
    public long versionCode = 0;
    public int sdkMin = 0;
    public int sdkTarget = 0;
    public Drawable icon;
    public long sizeBytes = 0;
    public List<String> permissions = new ArrayList<String>();
    public boolean parseFailed = false;
    public String error = "";

    public static ApkInfo from(Context ctx, String path) {
        ApkInfo info = new ApkInfo();
        File f = new File(path);
        info.sizeBytes = f.exists() ? f.length() : 0;

        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = null;

            // Android 11+ 对 /sdcard 等路径的 getPackageArchiveInfo 常直接返回 null，
            // 先把文件复制到应用私有目录再解析。
            String parsePath = path;
            if (pi == null) {
                String local = copyToPrivate(ctx, path);
                if (local != null) {
                    parsePath = local;
                    pi = pm.getPackageArchiveInfo(local, PackageManager.GET_PERMISSIONS);
                }
            }
            if (pi == null) {
                pi = pm.getPackageArchiveInfo(path, PackageManager.GET_PERMISSIONS);
            }
            if (pi == null) {
                info.parseFailed = true;
                info.error = "无法解析 APK（文件损坏或不是有效安装包）";
                info.label = f.getName();
                return info;
            }

            // 让 loadLabel / loadIcon 能读到资源
            ApplicationInfo ai = pi.applicationInfo;
            if (ai != null) {
                try {
                    ai.sourceDir = parsePath;
                    ai.publicSourceDir = parsePath;
                } catch (Throwable ignore) {}

                try {
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) info.label = cs.toString();
                } catch (Throwable ignore) {}

                try {
                    info.icon = pm.getApplicationIcon(ai);
                } catch (Throwable ignore) {}
            }

            info.packageName = pi.packageName;
            info.versionName = pi.versionName == null ? "" : pi.versionName;
            if (Build.VERSION.SDK_INT >= 28) {
                info.versionCode = pi.getLongVersionCode();
            } else {
                info.versionCode = pi.versionCode;
            }
            info.sdkMin = pi.applicationInfo != null ? pi.applicationInfo.minSdkVersion : 0;
            info.sdkTarget = pi.applicationInfo != null ? pi.applicationInfo.targetSdkVersion : 0;

            if (pi.requestedPermissions != null) {
                for (String p : pi.requestedPermissions) {
                    if (p != null) info.permissions.add(p);
                }
            }
        } catch (Throwable t) {
            info.parseFailed = true;
            info.error = "解析失败: " + t;
        }

        if (info.label == null || info.label.length() == 0) info.label = f.getName();
        return info;
    }

    /** 复制到应用私有目录，避免 Android 11+ 的路径限制导致解析失败。 */
    private static String copyToPrivate(Context ctx, String path) {
        java.io.InputStream is = null;
        java.io.OutputStream os = null;
        try {
            File src = new File(path);
            if (!src.canRead()) {
                // 用 Shizuku 的 shell 权限读一份出来
                ShizukuSupport.Result r = ShizukuSupport.stageFile(path);
                if (r == null || !r.ok || r.log == null) return null;
                src = new File(r.log.trim());
                if (!src.exists()) return null;
            }
            File dir = new File(ctx.getFilesDir(), "parse");
            if (!dir.exists()) dir.mkdirs();
            File dst = new File(dir, "probe_" + System.currentTimeMillis() + ".apk");

            is = new java.io.FileInputStream(src);
            os = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            os.close(); os = null;
            is.close(); is = null;
            return dst.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Throwable ignore) {}
            try { if (os != null) os.close(); } catch (Throwable ignore) {}
        }
    }

    /** 把权限名美化成中文短说明。 */
    public static String describe(String perm) {
        String p = perm.replace("android.permission.", "");
        if (p.equals("INTERNET")) return "访问网络";
        if (p.equals("ACCESS_NETWORK_STATE")) return "查看网络状态";
        if (p.equals("ACCESS_WIFI_STATE")) return "查看 Wi-Fi 状态";
        if (p.equals("WRITE_EXTERNAL_STORAGE")) return "修改/删除存储内容";
        if (p.equals("READ_EXTERNAL_STORAGE")) return "读取存储内容";
        if (p.equals("READ_MEDIA_IMAGES")) return "读取图片";
        if (p.equals("READ_MEDIA_VIDEO")) return "读取视频";
        if (p.equals("READ_MEDIA_AUDIO")) return "读取音频";
        if (p.equals("CAMERA")) return "拍摄照片和视频";
        if (p.equals("RECORD_AUDIO")) return "录音";
        if (p.equals("ACCESS_FINE_LOCATION")) return "精确位置";
        if (p.equals("ACCESS_COARSE_LOCATION")) return "大致位置";
        if (p.equals("READ_CONTACTS")) return "读取联系人";
        if (p.equals("WRITE_CONTACTS")) return "修改联系人";
        if (p.equals("READ_SMS")) return "读取短信";
        if (p.equals("SEND_SMS")) return "发送短信";
        if (p.equals("CALL_PHONE")) return "拨打电话";
        if (p.equals("READ_PHONE_STATE")) return "读取设备信息";
        if (p.equals("READ_CALENDAR")) return "读取日历";
        if (p.equals("WRITE_CALENDAR")) return "修改日历";
        if (p.equals("BODY_SENSORS")) return "身体传感器";
        if (p.equals("POST_NOTIFICATIONS")) return "发送通知";
        if (p.equals("VIBRATE")) return "控制振动";
        if (p.equals("WAKE_LOCK")) return "防止手机休眠";
        if (p.equals("BLUETOOTH")) return "蓝牙";
        if (p.equals("BLUETOOTH_CONNECT")) return "连接蓝牙设备";
        if (p.equals("NFC")) return "NFC";
        if (p.equals("SYSTEM_ALERT_WINDOW")) return "显示在其他应用上层";
        if (p.equals("REQUEST_INSTALL_PACKAGES")) return "安装应用";
        if (p.equals("QUERY_ALL_PACKAGES")) return "查看所有已安装应用";
        if (p.equals("FOREGROUND_SERVICE")) return "运行前台服务";
        if (p.equals("RECEIVE_BOOT_COMPLETED")) return "开机自启动";
        if (p.equals("GET_ACCOUNTS")) return "读取账户";
        if (p.equals("READ_CALL_LOG")) return "读取通话记录";
        if (p.contains("APPROXIMATELY_LOCATION")) return "大致位置";
        if (p.contains("BACKGROUND_LOCATION")) return "后台位置";
        if (p.contains("ACTIVITY_RECOGNITION")) return "识别身体活动";
        // 非 android.permission 开头的（厂商自定义）
        if (perm.contains(".")) {
            int i = perm.lastIndexOf('.');
            return perm.substring(i + 1);
        }
        return perm;
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }
}
