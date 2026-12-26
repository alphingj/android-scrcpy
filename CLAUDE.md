# Android-to-Android scrcpy controller

## Goal

Build an Android app (the controller) that shows and controls the screen of a second Android phone (the target) with no PC in normal use. The target display is faulty and only blurrily visible, touch works, USB debugging is already on. Both phones belong to the user.

Connections, in priority order:

1. USB OTG cable
2. Same Wi-Fi network
3. Controller Wi-Fi hotspot with the target joined to it

## Hard constraints

- Kotlin, Jetpack Compose, coroutines, Gradle Kotlin DSL.
- Single `:app` Android module plus a pure-Kotlin `:adb` module.
- `minSdk 26`, `compileSdk 37.2`, `targetSdk 37`, AGP 9.5.3, current stable library versions.
- Video: MediaCodec H.264 decode to a SurfaceView.
- USB: Android USB Host API (`UsbManager`, bulk transfers).
- Server: official `scrcpy-server` binary from `github.com/Genymobile/scrcpy` (Apache 2.0), bundled in assets. Pin the latest release, verify its published checksum, include its licence (Apache 2.0).
- Storage: DataStore for saved devices.
- ADB private key: app-private storage, encrypted with an Android Keystore key, excluded from backup. App has `allowBackup=false` and backup/data-extraction rules that exclude everything.
- Architecture:
  - `AdbTransport` interface with `UsbTransport` and `TcpTransport` implementations.
  - `AdbConnection`: CNXN, AUTH, OPEN, OKAY, WRTE, CLSE, stream multiplexing, flow control, shell and sync push. Both transports share it.
  - `ScrcpySession`: pushes/starts server, opens sockets, reads video, writes control messages.
  - `VideoDecoder`, `InputMapper`, UI screens for device list and mirror view.

## Protocol constraints

- USB ADB interface: class `0xFF`, subclass `0x42`, protocol `0x01`. Send each packet header and payload as separate bulk transfers.
- Auth: sign the 20-byte token as a prehashed SHA-1 digest with RSA-2048 PKCS#1 v1.5. If rejected, send the public key in Android ADB format and wait for the user to tap Allow on the target.
- Scrcpy protocol is internal and changes between versions. Always read `doc/develop.md`, server source, and client source at the pinned tag before changing `ScrcpySession`. Do not rely on memory for argument names, handshake bytes, or message layouts.
- Pinned server: scrcpy `v5.2`, `scrcpy-server-v5.2`, SHA-256 `24c077cb675b72adfa759e9d46a561585201a999fba172e196de85c71aae7e56`. Server version argument must be `5.2`.
- Forward tunnelling to server local abstract socket `scrcpy_<scid>`. Server path `/data/local/tmp/scrcpy-server.jar`. Started with `app_process / com.genymobile.scrcpy.Server 5.2 ...`.

## UX requirements

- Keep video aspect ratio, map touches into target coordinates including after rotation and with black bars.
- Support multi-touch.
- Defaults: 1280 px max size, 4 Mbps video bitrate; both adjustable.
- Clear errors: no USB permission, target unauthorised, cable removed, server version mismatch, decoder failure.
- Close streams and release decoder on disconnect. Reconnect without restarting the app.
- Port 5555 gives full control to authorised hosts. Offer a Disable wireless button (`usb:` service) and warn user on shared networks.

## Testing constraints

- Unit-test packet encoding, public key format, control messages, coordinate mapping without a device.
- No physical phones are visible to the agent. After each phase, give short manual test steps and ask for `adb logcat` output on failure.
- Controller USB port is busy during OTG tests, so install/read logs over wireless debugging from the PC.

## Phases (finish, test, commit each before next)

1. ADB core and USB transport: `getprop ro.product.model` shows on controller.
2. Server push, start, video: live target screen appears over cable.
3. Touch and keys: taps, swipes, Back, Home, Recents, Power, volume.
4. TCP transport: button runs `tcpip:5555`; session continues after cable removed.
5. Hotspot and discovery: find target on local subnet, manual IP fallback.
6. Extras: text input, file backup from target, screen-off mirroring, audio (Android 11+ target).
7. Optional: Android 11+ wireless debugging pairing via maintained library (check licence first).

## Build commands

```bash
JAVA_HOME="$HOME/.jdks/jdk-17.0.20.1+1" ./gradlew assembleDebug
JAVA_HOME="$HOME/.jdks/jdk-17.0.20.1+1" ./gradlew test
```

Android SDK is at `/home/gj/Android/Sdk` (local-only `local.properties`).
