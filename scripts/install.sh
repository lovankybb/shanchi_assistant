#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"
APP_ID="com.shanchi.assistant"
MAIN_ACTIVITY="$APP_ID/.ui.MainActivity"

DO_BUILD=false
DO_LAUNCH=true
SHOW_LOGS=false
DEVICE_SERIAL=""

usage() {
    cat <<EOF
Cách dùng: $(basename "$0") [tùy chọn]

Tùy chọn:
  -b, --build            Build lại APK debug (./gradlew assembleDebug) trước khi cài
  -d, --device SERIAL    Chỉ định serial thiết bị adb (mặc định: tự chọn nếu có 1 máy)
      --no-launch        Chỉ cài APK, không tự mở ứng dụng
  -l, --logs             Theo dõi logcat của app sau khi khởi chạy
  -h, --help             Hiển thị hướng dẫn này

Ví dụ:
  ./scripts/install.sh
  ./scripts/install.sh --build --logs
  ./scripts/install.sh --device 5f0211d5
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -b|--build)
            DO_BUILD=true
            shift
            ;;
        -d|--device)
            if [[ $# -lt 2 ]]; then
                echo "Lỗi: --device cần truyền serial thiết bị." >&2
                exit 1
            fi
            DEVICE_SERIAL="$2"
            shift 2
            ;;
        --no-launch)
            DO_LAUNCH=false
            shift
            ;;
        -l|--logs)
            SHOW_LOGS=true
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Lỗi: tùy chọn không hợp lệ '$1'." >&2
            usage >&2
            exit 1
            ;;
    esac
done

# Tìm adb
if command -v adb >/dev/null 2>&1; then
    ADB="adb"
elif [[ -x "$HOME/Android/Sdk/platform-tools/adb" ]]; then
    ADB="$HOME/Android/Sdk/platform-tools/adb"
elif [[ -n "${ANDROID_HOME:-}" && -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
else
    echo "Lỗi: không tìm thấy 'adb'. Hãy thêm Android platform-tools vào PATH." >&2
    exit 1
fi

# Build nếu được yêu cầu hoặc chưa có APK
if [[ "$DO_BUILD" == true || ! -f "$APK_PATH" ]]; then
    if [[ ! -f "$APK_PATH" && "$DO_BUILD" == false ]]; then
        echo "Chưa tìm thấy APK debug, tiến hành build..."
    fi
    (cd "$ROOT_DIR" && ./gradlew assembleDebug)
fi

if [[ ! -f "$APK_PATH" ]]; then
    echo "Lỗi: không tìm thấy file APK tại $APK_PATH" >&2
    exit 1
fi

# Chọn thiết bị adb
if [[ -z "$DEVICE_SERIAL" ]]; then
    mapfile -t DEVICES < <("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')
    if [[ ${#DEVICES[@]} -eq 0 ]]; then
        echo "Lỗi: không có thiết bị Android nào đang kết nối ở trạng thái 'device'." >&2
        "$ADB" devices -l >&2 || true
        exit 1
    elif [[ ${#DEVICES[@]} -eq 1 ]]; then
        DEVICE_SERIAL="${DEVICES[0]}"
    else
        echo "Phát hiện nhiều thiết bị đang kết nối, vui lòng chọn bằng --device <SERIAL>:" >&2
        "$ADB" devices -l >&2
        exit 1
    fi
fi

echo "==> Đang cài $APK_PATH lên thiết bị $DEVICE_SERIAL ..."
if ! "$ADB" -s "$DEVICE_SERIAL" install -r "$APK_PATH"; then
    cat >&2 <<EOF

Cài đặt thất bại.
Nếu dùng điện thoại Xiaomi / HyperOS / MIUI và gặp lỗi INSTALL_FAILED_USER_RESTRICTED:
  1. Vào Cài đặt -> Tùy chọn nhà phát triển (Developer options)
  2. Bật "Cài đặt qua USB" (Install via USB)
  3. Chạy lại script này.
EOF
    exit 1
fi

echo "==> Cài đặt thành công!"

if [[ "$DO_LAUNCH" == true ]]; then
    echo "==> Đang mở $MAIN_ACTIVITY ..."
    "$ADB" -s "$DEVICE_SERIAL" shell am start -n "$MAIN_ACTIVITY" >/dev/null
fi

if [[ "$SHOW_LOGS" == true ]]; then
    echo "==> Đang theo dõi logcat cho $APP_ID (Ctrl+C để thoát) ..."
    APP_PID="$("$ADB" -s "$DEVICE_SERIAL" shell pidof "$APP_ID" | tr -d '\r' || true)"
    if [[ -n "$APP_PID" ]]; then
        exec "$ADB" -s "$DEVICE_SERIAL" logcat --pid="$APP_PID"
    else
        exec "$ADB" -s "$DEVICE_SERIAL" logcat | grep --line-buffered "$APP_ID"
    fi
fi
