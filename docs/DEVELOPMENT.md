# 研发过程

记录这个项目从零到可用的完整过程，包括走过的弯路。
按时间顺序，每个阶段都附**当时遇到的问题**和**定位方式**。

---

## 阶段 0：需求澄清

原始需求：「编写应用安装器，让他可以通过 adb 接管系统安装绕过不设置密码要求输入账户密码」

拆解成两件事：

1. **入口**：点 APK 时由本应用响应，而不是系统安装器
2. **执行**：安装动作本身不经过任何账户/密码校验

关键判断：第 2 点不能靠「接管 PackageInstaller」实现，因为校验就挂在那条链路上。
必须**绕过**它——用 shell 身份直接 `pm install`。

---

## 阶段 1：环境勘察

### 发现

```bash
$ adb version
Android Debug Bridge version 1.0.41
$ java -version
openjdk 21.0.13.1
$ which gradle
（无）
```

没有 Gradle，没有 Android SDK 完整包。只有 `platform-tools`。

### 决策：手写构建链

不引入 Gradle（体积大、依赖解析慢、arm64 上易出问题），改用底层工具直接拼：

```
aapt2 compile  →  aapt2 link  →  javac  →  d8  →  zip  →  zipalign  →  apksigner
```

### 遇到的问题

**缺少 d8**。apt 的 `android-sdk-build-tools（29.0.3）` 里没有 d8/dx。

解决：从 Maven 单独拉 R8（内含 D8）：

```bash
curl -O https://maven.aliyun.com/repository/google/com/android/tools/r8/9.5.34/r8-9.5.34.jar
java -cp r8.jar com.android.tools.r8.D8 ...
```

> Google Maven 直连超时，改用阿里云镜像。

**aapt2 是 arm64 版本**，apt 包已针对 `noble/arm64` 编译，可直接运行。

---

## 阶段 2：ADB 协议实现（第一版方案）

最初设想：应用内直连 adbd，用 `pm install` 安装。

### 手写 ADB 二进制协议

ADB 协议是 24 字节头的二进制包：

```c
struct message {
    uint32_t command;     // 'CNXN' 等
    uint32_t arg0;
    uint32_t arg1;
    uint32_t data_length;
    uint32_t data_check;  // 数据校验和
    uint32_t magic;       // command ^ 0xFFFFFFFF
};
```

流程：`CNXN` 握手 → `AUTH` 认证 → `OPEN` 通道 → `WRTE` 传数据 → `CLSE` 关闭。

### RSA 认证的实现难点

adbd 要求 `mincrypt` 格式的 RSA 公钥（不是标准 DER）：

```c
struct RSAPublicKey {
    uint32_t len;        // = 64 (表示 2048 位 / 32)
    uint32_t n0inv;      // -1 / N[0] mod 2^32
    uint8_t  n[256];     // 模数，小端
    uint8_t  rr[256];    // R^2 mod N，小端
    uint32_t exponent;   // 65537
};  // 共 524 字节
```

用 Python 先验证数学正确性：

```python
n0 = int.from_bytes(nLE[:4], 'little')
inv = pow(n0, -1, 1 << 32)
n0inv = ((1 << 32) - inv) & 0xFFFFFFFF
assert (n0 * -n0inv) % (1 << 32) == 1   # ✓
rr = (1 << 4096) % N
assert rr == R**2 % N                    # ✓
```

### 文件推送：sync 协议

不能用 shell 内 base64（大 APK 会慢到不可用）。实现标准 sync：

```
SEND <len> <path>,644\0
DATA <len> <bytes>
DONE 0
```

### 用假 adbd 做端到端测试

写了个 Python 模拟 adbd（`test/fake_adbd.py`），跑真实二进制协议：

- ✅ CNXN 握手
- ✅ AUTH token → 签名（256 字节）
- ✅ 公钥结构体（524 字节，`n0inv` 数学自洽）
- ✅ sync 推送 300KB
- ✅ shell 通道 WRTE/OKAY/CLSE

### 抓到的 bug

| bug | 现象 | 定位 |
|---|---|---|
| `OKAY` 字段序反了 | 握手后挂死 | 对照 AOSP `adb.h`，`arg0=remote-id, arg1=local-id` |
| sync 通道传了 local-id | 推送永久挂起 | 假 adbd 日志显示收到未知通道 id |
| 构建脚本删了 keystore | 每次签名都变，无法覆盖安装 | 密钥被 `rm -rf build` 带走 |

---

## 阶段 3：鸿蒙兼容

### 问题：「与操作系统不兼容」

用户设备是 HUAWEI JEF-AN00 / HarmonyOS 4。

### 根因（两个）

**1. targetSdkVersion 过高**

HarmonyOS 4 基线是 Android 12（API 31）。华为的包管理器比 AOSP 严格：
`targetSdkVersion > 设备 API` 时**直接拒绝安装**，而不是只给兼容性提示。

```xml
<!-- 改前 -->
<uses-sdk android:minSdkVersion="21" android:targetSdkVersion="33" />
<!-- 改后 -->
<uses-sdk android:minSdkVersion="21" android:targetSdkVersion="30" />
```

**2. 缺 Gradle 注入的构建元数据**

这是手工构建最容易踩的坑。Gradle 会往 `<manifest>` 写：

```xml
android:compileSdkVersion="30"
android:compileSdkVersionCodename="11"
platformBuildVersionCode="30"
platformBuildVersionName="11"
```

`aapt2` **不会**自动加这些。华为安装器会检查，缺失时判为非正规构建。

修复：

```bash
aapt2 link ... --compile-sdk-version-code 30 --compile-sdk-version-name "11"
```

⚠️ 该属性是 API 31 才引入的。用 API 23 的 `android.jar` 会报
`attribute android:compileSdkVersion not found`，必须换 API 31 平台包。

### 问题：还是装不上

排查 zipalign 输出：

```bash
$ zipalign -c -v -p 4 app.apk
      72 resources.arsc (OK - compressed)   ← 注意 "compressed"
```

**`resources.arsc` 被压缩了。**

Android 11+ 硬性要求它以 STORED（未压缩）方式存放且 4 字节对齐。
`zip -r` 默认压缩，必须单独用 `-0` 加入：

```bash
zip -q -0 unsigned.apk resources.arsc   # -0 = STORED
zip -q    unsigned.apk AndroidManifest.xml
zip -q -r unsigned.apk res assets
zip -q    unsigned.apk classes.dex
```

校验方法：`zipalign -c -v -p 4` 输出里 `resources.arsc` **不能**带 `(compressed)`。

---

## 阶段 4：引入 Shizuku

### 为什么需要

ADB 模式要维持 `adbd` TCP 连接，每次重启失效。Shizuku 授权一次永久有效，
且同样提供 shell uid。

### 连续踩了 6 个坑

全部通过**实机日志**定位，没有一个是猜的：

**1. `Shim.app` 为 null**

```java
// 崩在 getFilesDir()
Attempt to invoke virtual method 'java.io.File ...'
```

manifest 忘了注册 Application：

```xml
<application android:name=".Shim" ...>
```

**2. 找不到 Shizuku**

```bash
$ dumpsys activity providers | grep shizuku
  * ContentProviderRecord{... com.dsh.installer/rikka.shizuku.ShizukuProvider}
    authority=com.dsh.installer.shizuku
  * ContentProviderRecord{... io.github.ccch1mneyyy.dsh_app/rikka.shizuku.ShizukuProvider}
    authority=io.github.ccch1mneyyy.dsh_app.shizuku
```

看到规律：**每个用 Shizuku 的应用都声明的自己的 provider**，authority = `<包名>.shizuku`。
Shizuku 通过它推送 binder。不声明就永远找不到。

**3. 授权永远 false**

加好 provider 后仍失败，日志给出决定性线索：

```
Permission Denial: opening provider rikka.shizuku.ShizukuProvider
from (null) (pid=28303, uid=2000) requires moe.shizuku.manager.permission.API_V23
```

**Shizuku 服务端自己是 shell uid=2000，它没有 API_V23 权限。**
所以我在 provider 上声明 `android:permission` 等于「Shizuku 无权把 binder 推给你」的死锁。

删掉权限后立即弹出授权框。

**4. 三个连续崩溃**

```
ClassNotFoundException: rikka.shizuku.SystemServiceHelper
IllegalStateException: android:multiprocess must be false
BadParcelableException: ClassNotFoundException: moe.shizuku.api.BinderContainer
```

分别修复：合并完整 `rikka.*` 包、`multiprocess="false"`、补 `BinderContainer`。

**5. `asInterface()` 运行时崩**

第一次塞 stub 时只进了 `$Stub`，漏了 `$Stub$Proxy`：

```java
static IShizukuService asInterface(IBinder obj) {
    return new IShizukuService.Stub.Proxy(obj);   // ← 缺这个类直接 CNFE
}
```

修复：整个 stub jar 解包并入 `build/classes/`。

**6. 成功**

```
$ 测试 Shell
uid=2000(shell) gid=2000(shell) ... context=u:r:shell:s0
$ pm list packages
package:com.huawei.security.hsdr
...
shell 权限: 是（可直接静默安装）
```

---

## 阶段 5：接管系统安装器

### 问题：点 APK 还是打开系统安装器

即使用户已经授权 Shizuku 并能正常安装，点 APK 仍无反应。

### 根因

```bash
$ dumpsys package com.huawei.hifolder | grep REQUEST_INSTALL
      android.permission.REQUEST_INSTALL_PACKAGES: granted=true
```

**华为文件管理器自己持有安装权限，点 APK 时直接调 PackageInstaller，不发 intent。**
所以 manifest 里写多少 intent-filter 都抢不过来——它压根不发。

### 解法

系统解析不到 `com.android.packageinstaller` 时才会回落：

```bash
pm disable-user --user 0 com.android.packageinstaller
```

做成应用内两个按钮（接管 / 恢复），随时可逆。

---

## 阶段 6：仿官方安装界面

### 设计目标

和系统 PackageInstaller 视觉一致，但点「安装」后直接装完。

### 版式还原

- 64dp 圆角图标 + 名称（22sp）+ 版本（13sp 灰）
- 「要安装此应用吗？」
- 白色圆角卡片：包名 / 大小 / 来源 / 目标版本
- 「此应用将获得以下权限」+ 圆点列表
- 底部：「取消」描边胶囊 + 「安装」蓝色胶囊

### 问题：APK 信息读不出来

```
无法解析 APK（文件损坏或不是有效安装包）
```

但实际上这个 APK 是好的。

根因：**Android 11+ 对 `/sdcard` 路径调 `getPackageArchiveInfo()` 常返回 null**。

修复思路：先复制到可读位置再解析。

试过 `/data/local/tmp`——**不行**，应用读不到（shell 可写但应用无权）。

最终方案：复制到 `/sdcard/Android/data/<包名>/files/`，
这个位置 shell(2000) 能写、应用自己也能读。

```java
// 本地无权限时用 shell 身份 cp
String dir = "/sdcard/Android/data/" + pkg + "/files";
shell("cp '" + srcPath + "' " + dst);
```

### 问题：权限名是英文

`ACCESS_APPROXIMATELY_LOCATION` 这种直接显示给用户很不友好。

加了 40+ 条映射表：

```java
if (p.equals("INTERNET"))  return "访问网络";
if (p.equals("CAMERA"))    return "拍摄照片和视频";
if (p.equals("READ_EXTERNAL_STORAGE")) return "读取存储内容";
```

### 问题：权限重复

华为自定义权限 `ACCESS_APPROXIMATELY_LOCATION` 和标准 `ACCESS_COARSE_LOCATION`
映射成了同一个中文描述，列表里出现两个「大致位置」。

修复：按中文描述去重。

```java
Set<String> seen = new HashSet<>();
for (String p : permissions) {
    String desc = describe(p);
    if (!seen.add(desc)) continue;
    ...
}
```

---

## 阶段 7：最终验证

### 环境

| 项目 | 值 |
|---|---|
| 设备 | HUAWEI JEF-AN00 |
| 系统 | HarmonyOS 4（Android 12 / API 31） |
| Shizuku | 13.6.0 |

### 完整流程

```
1. 构造独立测试包 com.test.uiapp（带图标、6 个权限）
2. adb push 到 /sdcard/Download/ui.apk
3. am start -a VIEW -d file:///... -t application/vnd.android.package-archive
4. 界面显示：示例应用 / 版本 3.4.1 / com.test.uiapp / 8.5 KB / 权限 9 项
5. 点击「安装」
6. 界面显示：正在安装… → 安装成功 → 自动关闭
7. pm list packages | grep uiapp
   package:com.test.uiapp          ← 成功
```

全程**没有出现系统安装确认页**，**没有任何账户密码提示**。

---

## 总结：哪些是通用经验

如果以后再做类似项目，这几点可以直接复用：

1. **`resources.arsc` 必须 STORED + 4 字节对齐**（Android 11+），用 `zipalign -c -v` 检查
2. **手工构建要补 Gradle 注入的 manifest 属性**（`compileSdkVersion` / `platformBuildVersionCode`）
3. **华为 ROM 对 targetSdkVersion 更严格**，高于设备 API 直接拒装
4. **SELinux 不让 system_server 读 `/sdcard`**，`pm install` 前先 `cp` 到 `/data/local/tmp`
5. **Shizuku 的 provider 不能加 `android:permission`**——服务端是 shell uid，没有该权限
6. **Shizuku stub 必须完整进 dex**，漏 `$Stub$Proxy` 会在 `asInterface()` 处崩溃
7. **华为文件管理器不发 intent**，只能靠禁用系统安装器组件来抢入口
8. **`getPackageArchiveInfo` 读 `/sdcard` 可能返回 null**，先复制到应用私有目录
