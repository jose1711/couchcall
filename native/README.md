# libecho – echo cancellation

A thin JNI wrapper around WebRTC AEC3 as packaged by
[webrtc-audio-processing](https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing).

- `deps.sh` – downloads and builds the dependencies into `third_party/` (once)
- `build.sh` – builds `libecho.so` and the on-device self test (called by `../build.sh`)
