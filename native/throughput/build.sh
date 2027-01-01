#!/usr/bin/env bash
# Build without external Cargo dependencies. The Android linker is the pinned NDK's
# API 26 clang; host mode uses the CI's JDK to test the actual Kotlin/JNI bridge.
set -euo pipefail
cd "$(dirname "$0")"
mode="${1:?host or android}"
out="${2:?absolute output directory}"
target_dir="${3:?absolute Cargo target directory}"
pin=1.101.0
export CARGO_TARGET_DIR="$target_dir"
mkdir -p "$out"
if [[ "$mode" == host ]]; then
    [[ -n "${JAVA_HOME:-}" && -f "$JAVA_HOME/include/jni.h" ]] || {
        echo "JAVA_HOME must point to a JDK, not a JRE" >&2; exit 1;
    }
    cargo +"$pin" test --locked --offline
    cargo +"$pin" build --release --locked --offline
    # The host test library is not included in any APK.
    cc -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared \
        -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" bridge.c \
        "$CARGO_TARGET_DIR/release/libspeedtester_throughput.a" \
        -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined \
        -ldl -lpthread -lm -lrt -lutil -o "$out/libspeedtester_throughput.so"
    exit
fi
[[ "$mode" == android ]] || { echo "Unknown build mode: $mode" >&2; exit 1; }
sdk="${4:?Android SDK directory}"
ndk="$sdk/ndk/28.2.13676358"
case "$(uname -s)" in
    Linux*) host=linux-x86_64 ;;
    Darwin*) host=darwin-x86_64 ;;
    MINGW*|MSYS*|CYGWIN*) host=windows-x86_64 ;;
    *) echo "Unsupported NDK host; use Linux, macOS or Git Bash" >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
[[ -d "$bin" ]] || { echo "Install NDK 28.2.13676358 from SDK Manager" >&2; exit 1; }
build_abi() {
    local abi="$1" target="$2" clang_target="$3"
    local clang="$bin/${clang_target}26-clang"
    if [[ "$host" == windows-x86_64 ]]; then clang="$clang.cmd"; fi
    mkdir -p "$out/$abi"
    cargo +"$pin" build --target "$target" --release --locked --offline
    "$clang" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared bridge.c \
        "$CARGO_TARGET_DIR/$target/release/libspeedtester_throughput.a" \
        -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined \
        -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 \
        -ldl -llog -lm -o "$out/$abi/libspeedtester_throughput.so"
    # Ship only the small stripped library; Cargo keeps the Rust archive for host/debug investigations.
    "$bin/llvm-strip" --strip-unneeded "$out/$abi/libspeedtester_throughput.so"
    # Fail the build if an architecture or linker doesn't emit compatible segments.
    "$bin/llvm-readelf" -lW "$out/$abi/libspeedtester_throughput.so" |
        awk '$1=="LOAD" { found=1; if ($NF !~ /^0x(4000|8000|[1-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]+)$/) bad=1 }
             END { exit(!found || bad) }'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |
        grep 'Java_com_speedtester_app_NativeThroughput_summarizeNative$'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |
        grep 'Java_com_speedtester_app_NativeThroughput_adaptivePlanNative$'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |
        grep 'Java_com_speedtester_app_NativeThroughput_qualityNative$'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |
        grep 'Java_com_speedtester_app_NativeThroughput_overallQualityNative$'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |
        grep 'Java_com_speedtester_app_NativeThroughput_wifiSurveyNative$'
    "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" |\
        grep 'Java_com_speedtester_app_NativeThroughput_historyInsightNative$'
    for symbol in latencyMetricsNative gaugeNative uploadPolicyNative; do
        "$bin/llvm-nm" -D "$out/$abi/libspeedtester_throughput.so" | grep "Java_com_speedtester_app_NativeThroughput_${symbol}$"
    done
}
# Preserve the previous universal APK's Android ABI coverage, including 32-bit.
build_abi arm64-v8a aarch64-linux-android aarch64-linux-android
build_abi armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi
build_abi x86_64 x86_64-linux-android x86_64-linux-android
build_abi x86 i686-linux-android i686-linux-android
