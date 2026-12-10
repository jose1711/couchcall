#!/bin/sh
# Builds the Go core, the echo canceller and the APK (32-bit ARM).
# Run native/deps.sh once first.
set -e
cd "$(dirname "$0")"
ROOT=$PWD
. native/ndk.sh
LIBS=android/app/src/main/jniLibs/armeabi-v7a
mkdir -p "$LIBS"
CC=$TOOLS/armv7a-linux-androideabi29-clang CGO_ENABLED=1 GOOS=android GOARCH=arm GOARM=7 \
    go build -trimpath -ldflags='-s -w' -o "$LIBS/libcouchcore.so" ./cmd/couchcore
native/build.sh
cd android && gradle assembleRelease -q
ls -l app/build/outputs/apk/release/app-release.apk
