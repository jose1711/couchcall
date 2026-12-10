# Sourced by the build scripts: sets NDK from $NDK, $ANDROID_NDK_HOME or the newest NDK of the SDK.
SDK=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' "$ROOT/android/local.properties" 2>/dev/null)}
NDK=${NDK:-${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}}
[ -d "$NDK" ] || { echo "Android NDK not found, set NDK=/path/to/ndk" >&2; exit 1; }
TOOLS=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
