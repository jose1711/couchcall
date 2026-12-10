#!/bin/sh
# Downloads (checksum verified) and builds Abseil and webrtc-audio-processing
# for 32-bit Android ARM into third_party/prefix. Needed once.
set -e
cd "$(dirname "$0")/.."
ROOT=$PWD
. native/ndk.sh
mkdir -p third_party/dl third_party/src
cd third_party

fetch() { # url sha256
    file=dl/${1##*/}
    [ -f "$file" ] || curl -fSL -o "$file" "$1"
    echo "$2  $file" | sha256sum -c -
}
fetch https://freedesktop.org/software/pulseaudio/webrtc-audio-processing/webrtc-audio-processing-2.1.tar.xz \
    ae9302824b2038d394f10213cab05312c564a038434269f11dbf68f511f9f9fe
fetch https://github.com/abseil/abseil-cpp/releases/download/20250814.1/abseil-cpp-20250814.1.tar.gz \
    1692f77d1739bacf3f94337188b78583cf09bab7e420d2dc6c5605a4f86785a1
rm -rf src build prefix
mkdir -p src
tar -C src -xf dl/webrtc-audio-processing-2.1.tar.xz
tar -C src -xf dl/abseil-cpp-20250814.1.tar.gz

# __FILE__ must not leak the local paths (and user name) into the binaries.
MAP="-ffile-prefix-map=$ROOT=. -ffile-prefix-map=$NDK=ndk"

cmake -S src/abseil-cpp-20250814.1 -B build/absl -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=armeabi-v7a \
    -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DANDROID_ARM_NEON=ON -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="$MAP" -DCMAKE_CXX_FLAGS="$MAP" \
    -DCMAKE_CXX_STANDARD=17 -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DABSL_PROPAGATE_CXX_STD=ON \
    -DABSL_BUILD_TESTING=OFF -DBUILD_TESTING=OFF -DCMAKE_INSTALL_PREFIX="$PWD/prefix" -DCMAKE_INSTALL_LIBDIR=lib
cmake --build build/absl
cmake --install build/absl

cat > android-arm.ini <<INI
[binaries]
c = '$TOOLS/armv7a-linux-androideabi29-clang'
cpp = '$TOOLS/armv7a-linux-androideabi29-clang++'
ar = '$TOOLS/llvm-ar'
strip = '$TOOLS/llvm-strip'
pkg-config = 'pkg-config'

[properties]
pkg_config_libdir = '$PWD/prefix/lib/pkgconfig'

[built-in options]
c_args = ['-ffile-prefix-map=$ROOT=.', '-ffile-prefix-map=$NDK=ndk']
cpp_args = ['-ffile-prefix-map=$ROOT=.', '-ffile-prefix-map=$NDK=ndk']

[host_machine]
system = 'android'
cpu_family = 'arm'
cpu = 'armv7a'
endian = 'little'
INI
# Newer Abseil no longer has the absl::Nullable/Nonnull annotations.
python3 -I ../native/strip-nullability.py src/webrtc-audio-processing-2.1
meson setup build/apm src/webrtc-audio-processing-2.1 --cross-file android-arm.ini --prefix="$PWD/prefix" \
    --libdir=lib --default-library=static --buildtype=release -Dneon=enabled --wrap-mode=nodownload
ninja -C build/apm install
