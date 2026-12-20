# ADB Installer

[![Android](https://img.shields.io/badge/Android-5.0%2B-3DDC84?logo=android&logoColor=white)](#)
[![API](https://img.shields.io/badge/minSdk-21-blue)](#)
[![Shizuku](https://img.shields.io/badge/Shizuku-13.x-6C5CE7)](#)
[![License](https://img.shields.io/badge/license-MIT-green)](LICENSE)

一个可以**绕过系统安装确认**的 Android 安装器。界面仿系统 PackageInstaller，点「安装」后直接装完——不弹确认、不要求输入账户密码。

> 仅用于你自己的设备与你有权操作的设备。

---

## 它能做什么

| 场景 | 普通安装器 | 本项目 |
|---|---|---|
| 点 APK 安装 | 弹系统确认页 | 弹出**本应用的**安装页 |
| 点「安装」后 | 再确认 / 可能要求账户密码 | **直接装完**，无二次确认 |
| 换机 / 批量部署 | 每次都要手点 | 授权一次后全自动 |
| 安装失败原因 | `INSTALL_FAILED_xxx` 英文码 | 中文摘要 + 原始日志 |
| 静默通道全挂了 | 只能换工具手动装 | 一键「用 MT 管理器安装」转交 |

---

## 为什么系统会要「输入账户密码」

Android 的第三方应用安装走 `PackageInstaller` 会话流程，这条链路里有校验点：

- **包验证器**（`package_verifier_enable`）——联网校验 APK 来源
- **未知来源限制**（`REQUEST_INSTALL_PACKAGES` appops）
- 部分 ROM 额外叠加的**账户/家长控制**校验

本项目**不走这条链路**。它通过 [Shizuku](https://shizuku.rikka.app/) 拿到 shell uid（2000），
直接在 shell 身份下执行：

```sh
pm install -r -d /data/local/tmp/xxx.apk
```

`pm install` 由 `PackageManagerShellCommand` 处理，以 shell uid 直连 `PackageManagerService`，
**不经过任何 UI 会话**，所以上面那些校验点根本不存在。

> 这也是为什么本项目选择「绕过」而非「接管」系统安装器：
> 真去接管 PackageInstaller 再让它装，反而会把校验带回来。

---

## 工作原理

```
┌──────────────────────────────────────────────────────────┐
│  用户点 APK  (file:// 或 content://)                      │
└────────────────────────┬─────────────────────────────────┘
                         │ intent-filter (VIEW / INSTALL_PACKAGE)
                         ▼
┌──────────────────────────────────────────────────────────┐
│  InstallActivity  —  仿官方安装确认页                      │
│  · 读 APK 元信息（图标 / 名称 / 版本 / 包名 / 权限）        │
│  · 权限名中文映射 + 去重                                   │
└────────────────────────┬─────────────────────────────────┘
                         │ 点「安装」
                         ▼
┌──────────────────────────────────────────────────────────┐
│  ShizukuSupport                                          │
│  1. ContentProvider.call("getBinder") 拿 Shizuku binder   │
│  2. IShizukuService.newProcess(["sh","-c",...])           │
│  3. 以 shell uid 执行 pm install                          │
└────────────────────────┬─────────────────────────────────┘
                         ▼
              INSTALL_SUCCEEDED  ← 无任何 UI 拦截
```

### 关键技术点

**1. 用 Shizuku 的 `newProcess` 拿 shell 身份**

`moe.shizuku.server.IShizukuService` 暴露：

```java
IRemoteProcess newProcess(String[] cmd, String[] env, String dir)
```

它 fork 一个 shell uid 的进程。我们在这里跑 `pm install`，等价于 `adb shell pm install`。

**2. 拿 binder 的正确顺序**

```
1. ServiceManager.getService("shizuku")
2. ContentResolver.call("moe.shizuku.privileged.api.shizuku", "getBinder")
   bundle key: moe.shizuku.privileged.api.intent.extra.BINDER
   值类型:     moe.shizuku.api.BinderContainer (Parcelable)
3. rikka.shizuku.Shizuku.getBinder()          ← 广播推送后写入
4. ShizukuProvider.requestBinderForNonProviderProcess(ctx)
   → sendBroadcast("moe.shizuku.api.action.BINDER_RECEIVED")
```

**3. 应用必须自己声明 provider**

```xml
<provider
    android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:multiprocess="false"
    android:exported="true"
    android:enabled="true" />
```

⚠️ **千万不要加 `android:permission`**。Shizuku 服务端自己是 shell uid=2000，
它没有 `moe.shizuku.manager.permission.API_V23`，加了权限就变成"Shizuku 无权把自己推给你"的死锁。

---

## 安装与使用

### 前置条件

1. Android 5.0+（API 21+）
2. 安装 [Shizuku](https://shizuku.rikka.app/)，并启动其服务端
   - 有线：`adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`
   - 或通过无线调试启动
3. 本应用

### 步骤

1. 安装 `ADBInstaller.apk`
2. 打开应用 → 点 **Shizuku 授权** → 弹窗选 **始终允许**
3. 点 **测试 Shell**，确认输出 `uid=2000(shell)` ← 这是拿到权限的铁证
4. 在文件管理器/浏览器点任何 APK，会弹出本应用的安装页，点「安装」即完成

### 界面

| 按钮 | 作用 |
|---|---|
| Shizuku 授权 | 检测服务、显示 uid/版本/SELinux，未授权时发起请求 |
| 测试 Shell | 执行 `id` / `pm list packages`，验证 shell 权限 |
| 连接 ADB | 备用通道：扫描本机 adbd 端口（默认 3455 / 5555） |
| 指定端口 | 手填 adbd 端口 |
| 接管安装器 | 禁用系统安装器，让点 APK 无需二次确认（可逆） |
| 恢复安装器 | `pm enable` 还原系统安装器 |
| 加固设置 | 关闭包验证器、放行未知来源 |
| 设备信息 | 打印校验开关当前值 |

---

## 构建

### 依赖

- JDK 17+
- `aapt2` / `zipalign` / `apksigner` / `keytool` / `zip` / `curl`
  ```bash
  # Debian/Ubuntu
  sudo apt install android-sdk-build-tools zip curl openjdk-17-jdk
  ```

R8 与 Android platform jar 会在首次构建时**自动下载**，无需手动准备。

### 编译

```bash
git clone <this-repo>
cd ADBInstaller
./build.sh
# 产物：dist/ADBInstaller.apk
```

自定义签名密钥：

```bash
KS=path/to/my.keystore KS_PASS=mypass KS_ALIAS=mykey ./build.sh
```

自定义 build-tools 路径：

```bash
BT=/path/to/build-tools/34.0.0 ./build.sh
```

---

## 项目结构

```
.
├── build.sh                    # 一键构建
├── app/
│   ├── AndroidManifest.xml
│   ├── assets/
│   │   └── dsh_installer_shim.sh
│   ├── res/                    # 卡片/按钮/图标 drawable
│   └── src/com/dsh/installer/
│       ├── AdbClient.java      # 手写 ADB 二进制协议（备用通道）
│       ├── ApkInfo.java        # 读 APK 元信息 + 权限中文化
│       ├── InstallActivity.java# 仿官方安装确认页
│       ├── MainActivity.java   # 主界面
│       ├── ShellActivity.java  # adb 控制台
│       ├── Shim.java           # Application + 安装回退链
│       └── ShizukuSupport.java # Shizuku 集成
├── tools/
│   └── lib/shizuku-aidl.jar    # Shizuku AIDL stub（编译期 + 运行时都需要）
└── test/
    ├── fake_adbd.py            # 模拟 adbd（真实二进制协议）
    ├── Harness.java            # JVM 端到端测试
    └── run_test.sh
```

---

## 踩过的坑

这些都是**实测定位**的，不是推测：

### 打包

| 现象 | 原因 | 修复 |
|---|---|---|
| `INSTALL_FAILED_INVALID_APK` | `resources.arsc` 被 zip 压缩了 | 用 `zip -0` 存为 STORED，Android 11+ 硬性要求 |
| 覆盖安装失败 | 每次构建 keystore 都重新生成 | 密钥固定在 `keys/`，不放进 `build/` |
| 编译报 `attribute android:compileSdkVersion not found` | 用了 API 23 的 android.jar | 换 API 31 platform，并传 `--compile-sdk-version-code` |

### 鸿蒙 / 华为

| 现象 | 原因 | 修复 |
|---|---|---|
| 「与操作系统不兼容」 | HarmonyOS 4 基线 API 31，`targetSdkVersion=33` 被判过高 | 降到 30 |
| 同上 | 手工构建缺 Gradle 注入的 `compileSdkVersion` / `platformBuildVersionCode` | `aapt2 link` 补上 |
| `pm install /sdcard/x.apk` 失败 | SELinux 不让 system_server 读 fuse 分区 | 先 `cp` 到 `/data/local/tmp/` |
| 点 APK 仍打开系统安装器 | 华为文件管理器持有 `REQUEST_INSTALL_PACKAGES`，自己调 PackageInstaller，**不发 intent** | 禁用系统安装器组件（应用内「接管安装器」） |
| `getPackageArchiveInfo` 返回 null | Android 11+ 对 `/sdcard` 路径受限 | 复制到应用私有目录再解析 |

### Shizuku

| 现象 | 原因 | 修复 |
|---|---|---|
| 完全找不到 Shizuku | 应用没声明 `.shizuku` provider | 补 `<provider>`，authority = `<pkg>.shizuku` |
| 授权永远 `false` | provider 上加了 `android:permission` | 删掉（shell 无权推送） |
| `ClassNotFoundException: SystemServiceHelper` | 只拷了部分类 | 合并完整 `rikka.*` 包 |
| `IllegalStateException: multiprocess must be false` | `ShizukuProvider` 强制要求 | 设 `false` |
| `BadParcelableException: BinderContainer` | 缺 `moe.shizuku.api.BinderContainer` | 补进 dex |
| `asInterface()` 运行时崩 | 只打了 `$Stub`，漏了 `$Stub$Proxy` | 整个 stub jar 解包并入 `classes/` |

### 安装卡死 / 按钮失效（v8.6 实测）

| 现象 | 原因 | 修复 |
|---|---|---|
| 点「安装」后进度条停在 35%，一直「正在安装…」，永不结束 | `InstallActivity` 只走 Shizuku 单通道；服务被杀后 binder 仍在（App 自己注册的 `ShizukuProvider` 还能拿到），对着死 binder 调用**永久阻塞** | 加 `probeAlive()` 限时活性探测 + `isUsable()`；改为 Shizuku → Root → ADB 三通道回退，每通道 90 秒看门狗 |
| 界面显示「无法解析 APK（文件损坏）」，但文件是好的 | `targetSdk=30` 进分区存储，`READ_EXTERNAL_STORAGE` 读不到 `/sdcard` 任意 APK | 声明并申请 `MANAGE_EXTERNAL_STORAGE`，解析失败自动跳授权页 |
| 「用 MT 管理器安装」按钮是灰色，点了没反应 | Android 11 包可见性：`getPackageInfo("bin.mt.plus")` 抛 `NameNotFound`，被误判成「没装 MT」 | manifest 加 `<queries>` 声明 `bin.mt.plus` |
| `content://` 交给 MT 时读取被拒 | 缓存目录里的文件外部读不到 | 自写 `ApkFileProvider`（不依赖 AndroidX），一次性 token 登记，只读打开 |

### 大 APK 卡住（v9.0 实测，128 MB 从 4 分钟降到 1 秒）

| 现象 | 原因 | 修复 |
|---|---|---|
| 小包能装，几十 MB 以上的包卡死不动 | `writeStream()` 发 `WRTE` 用 `nextLocalId` 现分配 id（不是本通道 localId），且**从不读回对端 `OKAY`**；adbd 流控窗口占满后双向永久互等 | 新增 `awaitWriteAck()` 逐包等回执，忽略其它通道 `OKAY`，遇 `CLSE` 抛出；分块提到 `MAX_DATA` |
| Shizuku/ADB 通道装大包要几分钟 | 明明能 `cp`（shell 身份 130 MB 仅 0.2 秒），却走 base64 分块（实测 409 KB/s），同一个包 4 分钟以上 | 无条件先试 `cp` 并校验字节数，一致就直接用；失败才回退分块 |
| `cp` 完成后还继续推一遍 | 少了 `copied` 守卫 | 补 `if (!copied)` |
| 几百 MB 的包被当成「无响应」切走 | 超时固定 90 秒，dex2oat 就要几分钟 | `channelTimeoutMs()`：基础 90 秒 + 每 MB 1.5 秒，上限 30 分钟 |
| 安装中「取消」点了没反应 | 开始安装时 `setEnabled(false)`，且只调 `finish()` | 保持可用，置 `cancelRequested` 立即中断，等待循环 500 ms 分段醒 |

### ADB 协议（备用通道）

| 现象 | 原因 |
|---|---|
| 握手后挂死 | `OKAY` 包 `arg0`/`arg1` 顺序搞反 |
| 推送大文件卡住 | sync 通道的 `remote-id` 传成了 `local-id` |
| 连不上 | 硬编码端口 5555，实际是 3455 |

---

## 已验证环境

| 项目 | 值 |
|---|---|
| 设备 | HUAWEI JEF-AN00 |
| 系统 | HarmonyOS 4（Android 12 / API 31） |
| Shizuku | 13.6.0 |
| 结果 | `uid=2000(shell)`，`INSTALL_SUCCEEDED`，全程无确认页 |

---

## 路线图

- [x] Shizuku 授权安装
- [x] 仿官方安装界面
- [x] 权限列表中文化
- [x] 安装失败中文诊断
- [x] ADB TCP 备用通道（手写协议）
- [x] 接管/恢复系统安装器
- [ ] 批量安装队列
- [ ] 安装历史记录
- [ ] 深色主题

---

## 免责声明

本项目用于**设备所有者在自己设备上进行自动化部署**。请勿用于未经授权的设备。
使用者需自行承担因使用本工具产生的一切后果。

## 许可

[MIT](LICENSE)
