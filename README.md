# Couchcall

Voice and video calls on an Android TV, from the couch: pick a face with the TV remote and call.
A native client for WhatsApp calls only, without a browser and without chatting.

## Why

Shortly after I bought my Sony BRAVIA, Google's video calling stopped working on it. My €200
camera (BRAVIA CAM) was left sitting sadly on top of the TV, at most warning me that I was
sitting too close. Couchcall gives it something to do again.

The first attempt was a stripped down Firefox (GeckoView) running WhatsApp Web, with the page
reduced to calling only. The TV was not powerful enough for it – the browser decodes video in
software and used up the memory – so the idea was dropped. Couchcall is a native app instead:
video is encoded and decoded by the TV's hardware, and it is very light.

| | Browser based attempt | Couchcall |
|---|---|---|
| APK | ~160 MB | ~12 MB |
| Memory (measured on the BRAVIA) | ~1.4 GB | ~135 MB at start |
| Video | software | hardware H.264 |

> **Warning – read before using**
>
> - This is an **unofficial** client. It is not affiliated with, authorised or endorsed by WhatsApp
>   or Meta. "WhatsApp" is their trademark and is used here only to say what the app talks to.
> - Using unofficial clients **violates the WhatsApp Terms of Service. Your number can be banned**,
>   temporarily or permanently. Use a spare number if you cannot afford to lose yours.
> - It is built on reverse engineered protocol work. It can stop working at any time.
> - Experimental software with no warranty. See [SECURITY.md](SECURITY.md) before trusting it with
>   your account.
> - Check that using it is lawful where you live. Recording calls is not a feature.

## Features

- Video and voice calls, incoming and outgoing
- Everything works with the ordinary TV remote (arrows, OK, Back), no mouse or keyboard needed
- Hardware H.264 encoding and decoding, rotation follows the peer's phone
- Echo and noise cancellation (WebRTC AEC3), works with a USB camera/microphone and TV speakers
- Show only chosen contacts, rename them locally, use their profile picture or take your own
- Missed calls, last call (time, direction, duration), recently called first, the contact's "about" text
- English UI, Slovak when the TV is set to Slovak

## Limitations

- Calls are received **only while the app is on screen**.
- Outgoing calls to some accounts with several devices connect without incoming audio and video.
  Letting the other side call you works.
- No group calls, no chat.
- Only 32-bit ARM (`armeabi-v7a`) is built. Tested on one TV: Sony BRAVIA (Android 12) with a
  Sony BRAVIA CAM. Your TV needs a camera and a microphone that Android exposes to apps.
- Anyone who can call your number can make the TV ring.

## Building

### Requirements

Linux x86_64 with:

| Tool | Tested version |
|---|---|
| Go | 1.27 |
| JDK | 17 or newer |
| Gradle | 9.9 (there is no wrapper in the repository) |
| Android SDK platform | 37.2 (`platforms;android-37.2`) |
| Android NDK | 23.1.7779620 |
| CMake, Ninja, Meson, pkg-config, Python 3, curl | any recent |

### Steps

```sh
git clone <this repository> couchcall && cd couchcall

# 1. Tell Gradle where the SDK is
echo "sdk.dir=$HOME/Android/Sdk" > android/local.properties

# 2. Once: download (checksum verified) and build the echo canceller dependencies
native/deps.sh

# 3. Build the Go core, the JNI library and the APK
./build.sh
```

The APK is `android/app/build/outputs/apk/release/app-release.apk` (about 12 MB). The scripts use
the newest NDK found in the SDK; set `NDK=/path/to/ndk` to choose another one.

The release build is signed with your local **debug key**. Updates must be signed with the same
key, so keep `~/.android/debug.keystore`.

## Installing

Enable developer options and network debugging on the TV, then:

```sh
adb connect <TV address>:5555
adb install -r android/app/build/outputs/apk/release/app-release.apk
```

1. Start **Couchcall** and allow the camera and microphone.
2. Scan the QR code with your phone: WhatsApp → Linked devices → Link a device.
3. Choose which contacts to show, press Back.
4. Select a contact: video call, voice call, rename, or take a picture.

To unlink, remove the device in WhatsApp on the phone, or uninstall the app.

## Debugging

```sh
adb shell setprop log.tag.Couchcall DEBUG    # verbose core logging, restart the app
adb logcat -s Couchcall couchcore
```

Logs contain account identifiers. Check them before sharing.

### Test tools (on a PC)

```sh
go run ./cmd/pccall            # link as a device and wait for a call (needs ffmpeg, ffplay, headphones)
go run ./cmd/pccall -video -call +421900000000
go build -o bin/mlowbench ./cmd/mlowbench    # is the CPU fast enough for the audio codec?
```

`bin/echo_test-arm` (built by `build.sh`) measures echo suppression and CPU load on the device.

## How it works

| Part | What it does |
|---|---|
| `cmd/couchcore` (Go) | WhatsApp connection and call media via [meowcaller](https://github.com/purpshell/meowcaller), runs as a child process |
| `android/` (Java) | UI, microphone, speaker, camera, MediaCodec |
| `native/` (C++) | echo cancellation, [webrtc-audio-processing](https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing) |

The app and the core exchange length-prefixed frames over stdin/stdout (`cmd/couchcore/ipc.go`).

## License

[GPL-3.0](LICENSE). The binary links `libsignal-protocol-go` (GPL-3.0), so distributed APKs must
comply with the GPL. Other dependencies are under MIT, BSD, Apache-2.0, ISC or MPL-2.0 licenses.
