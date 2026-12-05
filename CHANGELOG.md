# 更新日志

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [7.3] - 2025-12-05

### 新增
- 仿官方 PackageInstaller 的安装确认界面（`InstallActivity`）
- 权限名中文映射（40+ 条）
- 安装失败中文诊断 + 可复制原始日志 + 重试按钮
- 安装进度条与状态提示，成功后自动关闭

### 修复
- Android 11+ 对 `/sdcard` 路径 `getPackageArchiveInfo()` 返回 null
- 华为自定义权限与标准权限重复显示

## [6.1] - 2025-12-05

### 新增
- 「接管安装器」/「恢复安装器」按钮（`pm disable-user` 系统安装器）

### 说明
华为文件管理器持有 `REQUEST_INSTALL_PACKAGES` 直接调用 PackageInstaller，
不发 intent，因此无法通过 manifest 抢占，只能禁用系统组件。

## [5.1] - 2025-12-05

### 新增
- 点 APK 自动安装（接管后无需点按钮）

## [4.1] - 2025-12-05

### 新增
- APK 打开请求接管（`file://` / `content://` / 裸路径 / EXTRA_STREAM）

### 修复
- `file://` URI 在鸿蒙上 contentResolver 打不开
- 应用无存储权限导致读不到 `/sdcard` 文件
- 无读权限时自动改用 Shizuku shell 身份复制

## [3.6] - 2025-11-29

### 修复
- `Shim.app` 为 null（manifest 未注册 Application）
- adbd 端口硬编码错误，改为扫描 `/proc/net/tcp`
- 找不到 Shizuku（缺 `.shizuku` provider）
- 授权永远 false（provider 误加 `android:permission`）
- 三个 Shizuku 相关崩溃（缺类 / multiprocess / BinderContainer）
- `$Stub$Proxy` 未进 dex 导致 `asInterface()` 崩溃

### 验证
实机（HarmonyOS 4）首次跑通：`uid=2000(shell)`，`pm install` → `Success`

## [2.0] - 2025-11-29

### 新增
- Shizuku 授权模式（`IRemoteProcess.newProcess` 拿 shell 身份）
- Shizuku 授权 / 测试 Shell 按钮

## [1.2] - 2025-11-29

### 修复
- `resources.arsc` 未压缩对齐（Android 11+ 硬性要求）

## [1.1] - 2025-11-29

### 修复
- HarmonyOS 4「与操作系统不兼容」：`targetSdkVersion` 33 → 30
- 补齐 `compileSdkVersion` / `platformBuildVersionCode` 属性

## [1.0] - 2025-11-29

### 新增
- 手写 ADB 二进制协议（CNXN/AUTH/OPEN/WRTE/CLSE）
- RSA 2048 `mincrypt` 公钥编码
- sync 协议文件推送
- 多级安装回退链
