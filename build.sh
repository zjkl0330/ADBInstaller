#!/bin/bash
# ADB Installer — 一键构建脚本
#
# 环境要求（Linux arm64/x86_64 均可）：
#   openjdk 17+、aapt2、zipalign、apksigner、keytool、zip、curl
#
# 依赖获取：
#   - R8/D8（把 class 转 dex）会自动下载到 tools/r8.jar
#   - Android platform jar 会自动下载到 tools/platform-31/android.jar
#   - Shizuku AIDL stub 已随仓库提供（tools/lib/shizuku-aidl.jar）
#
# 用法：./build.sh
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJ"

# ---------------- 配置 ----------------
BT="${BT:-/usr/lib/android-sdk/build-tools/29.0.3}"
R8_VERSION="9.5.34"
R8_JAR="tools/r8.jar"
PLATFORM_DIR="tools/platform-31"
AJ="$PLATFORM_DIR/android.jar"
SHIZUKU_JAR="tools/lib/shizuku-aidl.jar"

# 签名密钥（首次运行自动生成；换成你自己的可以用自己的 keystore）
KS="keys/release.keystore"
KS_PASS="${KS_PASS:-dsh123456}"
KS_ALIAS="${KS_ALIAS:-dsh}"

mkdir -p build tools keys

# ---------------- 1. 准备工具 ----------------
echo "[0/7] 检查工具链"
command -v javac >/dev/null || { echo "缺少 javac（需 JDK）"; exit 1; }
if [ ! -x "$BT/aapt2" ]; then
  echo "找不到 aapt2：$BT"
  echo "请通过 apt 安装 android-sdk-build-tools，或设置 BT 环境变量指向你的 build-tools 目录"
  exit 1
fi

if [ ! -f "$R8_JAR" ]; then
  echo "  下载 R8 $R8_VERSION ..."
  curl -sL --max-time 300 -o "$R8_JAR" \
    "https://maven.aliyun.com/repository/google/com/android/tools/r8/$R8_VERSION/r8-$R8_VERSION.jar"
  [ -s "$R8_JAR" ] || { echo "R8 下载失败"; exit 1; }
fi

if [ ! -f "$AJ" ]; then
  echo "  下载 Android platform 31 ..."
  curl -sL --max-time 600 -o /tmp/platform-31.zip \
    "https://dl.google.com/android/repository/platform-31_r01.zip"
  rm -rf /tmp/p31 && mkdir -p /tmp/p31
  unzip -q /tmp/platform-31.zip -d /tmp/p31
  mkdir -p "$PLATFORM_DIR"
  found=$(find /tmp/p31 -name android.jar | head -1)
  [ -n "$found" ] || { echo "platform-31 解压后找不到 android.jar"; exit 1; }
  cp "$found" "$AJ"
  rm -rf /tmp/p31 /tmp/platform-31.zip
fi

[ -f "$SHIZUKU_JAR" ] || { echo "缺少 $SHIZUKU_JAR"; exit 1; }

# ---------------- 2. 资源 ----------------
echo "[1/7] 编译资源"
rm -rf build/res.zip
"$BT/aapt2" compile --dir app/res -o build/res.zip

echo "[2/7] 链接 manifest 与 assets"
rm -f build/base.apk
"$BT/aapt2" link -o build/base.apk -I "$AJ" \
  --manifest app/AndroidManifest.xml -A app/assets build/res.zip \
  --java build/gen \
  --min-sdk-version 21 --target-sdk-version 30 \
  --compile-sdk-version-code 30 --compile-sdk-version-name "11"

# ---------------- 3. Java ----------------
echo "[3/7] javac"
rm -rf build/classes && mkdir -p build/classes
javac -source 8 -target 8 -nowarn -bootclasspath "$AJ" \
  -cp "$SHIZUKU_JAR" \
  -d build/classes $(find app/src build/gen -name '*.java')

# ---------------- 4. dex ----------------
echo "[4/7] d8 (class -> dex)"
# Shizuku 的 AIDL stub（含 $Stub$Proxy）必须完整进 dex，
# 否则运行时 asInterface() 找不到 Proxy 类会崩。
rm -rf build/stubcls && mkdir -p build/stubcls
( cd build/stubcls && unzip -oq "$PROJ/$SHIZUKU_JAR" )
cp -r build/stubcls/moe build/classes/ 2>/dev/null || true

rm -rf build/dex && mkdir -p build/dex
java -cp "$R8_JAR" com.android.tools.r8.D8 --release --min-api 21 --lib "$AJ" \
  --classpath "$SHIZUKU_JAR" \
  --output build/dex $(find build/classes -name '*.class')

# ---------------- 5. 打包 ----------------
echo "[5/7] 打包 + 对齐"
rm -rf build/stage build/unsigned.apk build/aligned.apk
mkdir -p build/stage
(
  cd build/stage
  unzip -qo ../base.apk
  cp ../dex/classes.dex .
  # resources.arsc 必须是 STORED 且 4 字节对齐（Android 11+ 硬性要求）
  zip -q -0 ../unsigned.apk resources.arsc
  zip -q  ../unsigned.apk AndroidManifest.xml
  zip -q -r ../unsigned.apk res assets 2>/dev/null || true
  zip -q  ../unsigned.apk classes.dex
)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

# ---------------- 6. 签名 ----------------
echo "[6/7] 签名"
if [ ! -f "$KS" ]; then
  echo "  生成签名密钥 $KS"
  keytool -genkeypair -v -keystore "$KS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=ADB Installer, OU=DSH, O=DSH, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi
rm -f dist/ADBInstaller.apk 2>/dev/null
mkdir -p dist
"$BT/apksigner" sign --min-sdk-version 21 \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out dist/ADBInstaller.apk build/aligned.apk

# ---------------- 7. 校验 ----------------
echo "[7/7] 校验"
"$BT/apksigner" verify --min-sdk-version 21 dist/ADBInstaller.apk
"$BT/zipalign" -c -p 4 dist/ADBInstaller.apk

echo ""
echo "OK -> $PROJ/dist/ADBInstaller.apk"
ls -lh dist/ADBInstaller.apk
