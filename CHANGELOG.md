# 更新日志

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [9.0] - 2025-12-20

### 修复
- **安装大 APK 卡住不动（小包正常）**，实测 128 MB 的包从 4 分钟以上降到 **1 秒**。
  三个独立缺陷叠加造成，缺一不可：

  1. **`AdbClient.writeStream()` 大文件必死锁**（最致命）
     - 发 `WRTE` 时用 `nextLocalId` 现分配 id，而不是本通道的 localId，
       adbd 认不出通道，数据被丢进未知通道
     - 每发一包 `WRTE` 从不读回对端 `OKAY`，adbd 流控窗口被占满后
       双方一个等数据、一个等确认，永久互等
     - 小包刚好塞进缓冲看不出来，包一大就必然卡住 —— 正是「小包装得了、
       大包卡死」的直接原因
     - 新增 `awaitWriteAck()` 逐包等回执，忽略其它通道的 `OKAY`，
       遇到 `CLSE` 立即抛出
     - `push` 分块从 64 KB 提到 `MAX_DATA`（256 KB），减少往返次数

  2. **Shizuku / ADB 通道绕远路把包又推了一遍**
     - Shizuku 有 shell 身份，`cp` 一个 130 MB 的包实测 **0.2 秒**；
       原来的 base64 分块推送实测只有 **409 KB/s**，同一个包要 4 分钟以上，差三个数量级
     - 原来只在「本地读不到」时才 `cp`，`/sdcard` 里的包永远走慢路径；
       改为**无条件先试 `cp`**，校验字节数一致就直接用，失败才回退分块
     - ADB 通道同样改为先 `cp`、`cp` 不到才 `adb push`
     - 补上 `copied` 守卫：以前 `cp` 成功后仍会老实再推一遍

  3. **超时与取消**
     - `CHANNEL_TIMEOUT_MS` 固定 90 秒对几百 MB 的包不够（dex2oat 本身就要几分钟），
       改为按体积估算：基础 90 秒 + 每 MB 1.5 秒，上限 30 分钟
       （`channelTimeoutMs()`，291 MB 约 527 秒）
     - 取消按钮原来在安装开始时被 `setEnabled(false)`，点了没反应；
       现在保持可用，点击置 `cancelRequested` 立即中断，等待循环改为 500 ms 分段醒来

### 实测数据（HUAWEI JEF-AN00 / Android 11）
| 操作 | 修复前 | 修复后 |
|---|---|---|
| 128 MB 包安装 | 4 分 20 秒以上，常失败 | **1 秒** |
| 291 MB 包推送 | 未完成 | 0.98 秒 |
| `pm install` 134 MB | — | 1.7 秒 |

## [8.6] - 2025-12-13

### 新增
- 安装界面加入「用 MT 管理器安装」按钮，一键把 APK 交给 MT 管理器
  （`bin.mt.plus`），静默通道全部失败时也有可用出路
- 自写 `ApkFileProvider`（不依赖 AndroidX），以 `content://` 形式把 APK
  临时授权给其它应用读取，只按登记过的 token 反查，不接受路径拼接

### 修复
- **安装卡在「正在安装…」不动**：`InstallActivity` 原来只走 Shizuku 单通道，
  Shizuku 服务被杀后 binder 仍在、调用永久阻塞，界面永不结束
  - 新增 `ShizukuSupport.probeAlive()`，限时线程里发一次 `getVersion()` 探测活性
  - 新增 `isUsable()` = 有 binder + 活性探测通过 + 有授权
  - `InstallActivity` 改为 Shizuku → Root → ADB 三通道回退，每通道 90 秒看门狗
- **「无法解析 APK（文件损坏）」**：`targetSdk=30` 进分区存储后
  `READ_EXTERNAL_STORAGE` 读不到 `/sdcard` 任意 APK
  - 声明 `MANAGE_EXTERNAL_STORAGE`，解析失败时自动跳授权页
- **MT 按钮变灰点不动**：Android 11 包可见性限制导致 `getPackageInfo` 抛
  `NameNotFound`，误判成「没装 MT」
  - manifest 加 `<queries>` 声明 `bin.mt.plus`
- `/sdcard` 上的 APK 直接 `pm install` 必失败（`system_server` 对 fuse 无读权限），
  统一先 `cp` 到 `/data/local/tmp` 再装

### 说明
签名沿用 `keys/dsh.keystore`，可直接覆盖安装升级，无需卸载。

## [8.3] - 2025-12-05

### 说明
与 7.3 同源，版本号对齐 dist 发布节奏。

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
