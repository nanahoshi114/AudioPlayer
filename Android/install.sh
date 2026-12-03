#!/usr/bin/env bash
# 编译 Debug APK 并安装到已连接的 Android 设备，安装后自动启动应用。
# 用法：./install.sh [设备序列号]
# 设备序列号也可通过环境变量 ANDROID_SERIAL 指定。
set -euo pipefail

cd "$(dirname "$0")"

export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"

APP_ID="com.nanahoshi.audioplayer"
APK="app/build/outputs/apk/debug/app-debug.apk"

# 定位 adb：按 PATH、local.properties 的 sdk.dir、ANDROID_HOME、ANDROID_SDK_ROOT 的顺序查找。
resolve_adb() {
    if command -v adb >/dev/null 2>&1; then
        command -v adb
        return
    fi
    local sdk=""
    if [ -f local.properties ]; then
        sdk=$(sed -n 's/^sdk\.dir=//p' local.properties | head -n 1)
    fi
    for sdk in "$sdk" "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
        if [ -n "$sdk" ] && [ -f "$sdk/platform-tools/adb" ] && [ -x "$sdk/platform-tools/adb" ]; then
            printf '%s\n' "$sdk/platform-tools/adb"
            return
        fi
    done
    echo "错误：找不到 adb，请安装 Android SDK Platform-Tools 或设置 ANDROID_HOME / ANDROID_SDK_ROOT。" >&2
    exit 1
}
ADB=$(resolve_adb)

# 设备选择：命令行参数 > ANDROID_SERIAL > 唯一在线设备。
serial="${1:-${ANDROID_SERIAL:-}}"
if [ -z "$serial" ]; then
    devices=$("$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }')
    count=$(printf '%s\n' "$devices" | grep -c . || true)
    if [ "$count" -eq 0 ]; then
        echo "错误：没有已连接并授权的设备，请先连接手机或启动模拟器并允许 USB 调试。" >&2
        exit 1
    elif [ "$count" -gt 1 ]; then
        echo "错误：检测到多台设备，请指定序列号（./install.sh <序列号> 或设置 ANDROID_SERIAL）：" >&2
        printf '%s\n' "$devices" >&2
        exit 1
    fi
    serial=$devices
fi

echo "==> 编译 Debug APK"
./gradlew :app:assembleDebug --no-configuration-cache

echo "==> 安装到 $serial"
if ! "$ADB" -s "$serial" install -r "$APK"; then
    echo "错误：安装失败。若是签名不一致（如已安装非本机 debug keystore 签名的正式包），需先卸载旧包再试；卸载会清除应用数据。" >&2
    exit 1
fi

echo "==> 启动应用"
"$ADB" -s "$serial" shell am start -n "$APP_ID/.MainActivity" >/dev/null

echo "==> 完成"
