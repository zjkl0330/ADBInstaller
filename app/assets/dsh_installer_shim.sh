#!/system/bin/sh
# 由 ADB 安装器通过 sh -c "sh /data/local/tmp/dsh_installer_shim.sh install -r <apk>" 执行
# 作用：在当前 shell 进程中先放开「安装未知来源」与「验证应用」限制，再调用 pm install。
# 之所以有用：pm install 实际由当前同名 uid 的 PackageManager shell 会话执行，
# 它读的是 shell uid 的 appops / settings 覆盖值，普通应用直接调包安装器读的是自己的默认值。
set -u

PKG="${SHIM_PKG:-com.dsh.installer}"

# 1) 放开 shell 的安装权限（不依赖设备上"未知来源"开关的 UI 状态）
pm grant "$PKG" android.permission.REQUEST_INSTALL_PACKAGES 2>/dev/null
appops set "$PKG" REQUEST_INSTALL_PACKAGES allow 2>/dev/null
settings put global install_non_market_apps 1 2>/dev/null

# 2) 关掉包验证（Play Protect 在线校验常在没有账户密码时直接拦安装）
settings put global package_verifier_enable 0 2>/dev/null
settings put global verifier_verify_adb_installs 0 2>/dev/null

shift 0
exec pm "$@"
