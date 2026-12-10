#!/bin/sh
# Builds libecho.so from third_party (webrtc-audio-processing + abseil), see native/README.md.
set -e
cd "$(dirname "$0")/.."
ROOT=$PWD
. native/ndk.sh
CXX=$TOOLS/armv7a-linux-androideabi29-clang++
P=$ROOT/third_party/prefix
[ -f "$P/lib/libwebrtc-audio-processing-2.a" ] || { echo "run native/deps.sh first" >&2; exit 1; }
FLAGS="-std=c++17 -O2 -fPIC -static-libstdc++ -ffile-prefix-map=$ROOT=. -ffile-prefix-map=$NDK=ndk -DWEBRTC_POSIX -DWEBRTC_ANDROID -DWEBRTC_LIBRARY_IMPL"
CFLAGS=$(PKG_CONFIG_LIBDIR=$P/lib/pkgconfig pkg-config --cflags webrtc-audio-processing-2)
LDLIBS=$(PKG_CONFIG_LIBDIR=$P/lib/pkgconfig pkg-config --static --libs webrtc-audio-processing-2)
mkdir -p android/app/src/main/jniLibs/armeabi-v7a bin
$CXX $FLAGS $CFLAGS -shared native/echo_jni.cpp $LDLIBS -llog -s \
    -o android/app/src/main/jniLibs/armeabi-v7a/libecho.so
# On-device self test: adb push bin/echo_test-arm /data/local/tmp/ && adb shell /data/local/tmp/echo_test-arm
$CXX $FLAGS $CFLAGS native/echo_test.cpp $LDLIBS -llog -s -o bin/echo_test-arm
