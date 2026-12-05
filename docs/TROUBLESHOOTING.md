# 排障指南

## 先做这两步

1. 打开应用 → 点 **测试 Shell**
2. 看输出里是否含 `uid=2000(shell)`

如果**是** → shell 权限正常，安装链路可用，问题在别处。
如果**否** → 先解决 Shizuku 授权（见下）。

---

## Shizuku 相关

### 显示「Shizuku 未运行」

Shizuku 应用装了但服务端没启动。

```bash
# 有线启动
adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
```

确认服务在跑：

```bash
adb shell ps -A | grep shizuku_server
# 应看到：shell  28303  1  ...  shizuku_server
```

### 显示「未取得 Shizuku 服务 binder」

检查应用自己的 provider 是否注册：

```bash
adb shell dumpsys activity providers | grep "com.dsh.installer"
# 应看到：* ContentProviderRecord{... com.dsh.installer/rikka.shizuku.ShizukuProvider}
#           authority=com.dsh.installer.shizuku
```

如果 provider 存在但仍拿不到 binder，检查 manifest 里 provider **不要**带
`android:permission` —— Shizuku 服务端是 shell uid=2000，没有 `API_V23` 权限，
加了就会权限拒绝。

### 点「Shizuku 授权」没弹窗

权限状态：

```bash
adb shell dumpsys package com.dsh.installer | grep API_V23
# 期望：moe.shizuku.manager.permission.API_V23: granted=true
```

如果 `granted=false`，去 Shizuku 应用里手动给本应用授权
（Shizuku → 应用列表 → ADB 安装器 → 允许）。

---

## 安装相关

### 安装失败：`INSTALL_FAILED_INVALID_APK`

APK 本身有问题，或 `resources.arsc` 被压缩（自己构建时才会有这个问题）。

```bash
unzip -v app.apk | grep resources.arsc
# 需为 "Stored"，不能是 "Defl:N"
```

### 安装失败：`INSTALL_FAILED_UPDATE_INCOMPATIBLE`

签名冲突。目标应用已安装另一个签名的版本，先卸载：

```bash
adb shell pm uninstall <包名>
```

### 安装失败：`INSTALL_FAILED_INSUFFICIENT_STORAGE`

空间不足。

### 安装成功但应用找不到

部分 ROM 会隐藏刚装的应用，或需要重启桌面。

```bash
adb shell pm list packages | grep <包名>
```

有输出就是装上了。

### 报错 `Can't open file: /sdcard/xxx.apk`

SELinux 限制：`system_server` 读不到 fuse 分区。

本应用已自动处理（先 `cp` 到 `/data/local/tmp/`）。
如果手动测试遇到，同样处理：

```bash
adb shell cp /sdcard/Download/x.apk /data/local/tmp/x.apk
adb shell pm install -r -d /data/local/tmp/x.apk
```

---

## 点 APK 打开的是系统安装器

华为/荣耀文件管理器持有 `REQUEST_INSTALL_PACKAGES`，自己调 PackageInstaller，
**不发 intent**。manifest 抢不过来。

解决：应用内点 **接管安装器**（内部执行 `pm disable-user --user 0 com.android.packageinstaller`）。

恢复：

```bash
adb shell pm enable com.android.packageinstaller
```

或应用内点 **恢复安装器**。

---

## 界面显示「无法解析 APK」

APK 确实损坏，或应用读不到该路径。

先验证 APK 本身：

```bash
aapt2 dump badging your.apk
# 能输出 package: name=... 就说明 APK 是好的
```

如果 APK 正常但界面仍报错，检查应用是否有存储权限：

```bash
adb shell dumpsys package com.dsh.installer | grep READ_EXTERNAL
```

---

## ADB 备用通道

### 连不上

应用默认扫描本机监听端口。手动确认 adbd 端口：

```bash
cat /proc/net/tcp | awk '$4=="0A"'
```

或直接用应用内 **指定端口**，填 `3455`（dsh-go 插件默认）或 `5555`（`adb tcpip`）。

### 握手卡住（`Read timed out`）

手机上会弹「允许 USB 调试」，勾选**始终允许**再重试。

---

## 收集诊断信息

```bash
# 应用崩溃
adb logcat -d -b crash | tail -50

# Shizuku 相关
adb logcat -d | grep -iE 'shizuku|ShizukuProvider' | tail -20

# 安装过程
adb logcat -d | grep -iE 'INSTALL_|PackageInstallerSession' | tail -20
```
