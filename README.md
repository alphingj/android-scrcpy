<p align="center">
  <img src="docs/logo.png" width="160" alt="Scrcpy Controller logo">
</p>

# Scrcpy Controller

Control a second Android phone from an Android phone. No PC needed.

The controller app talks ADB over USB OTG or Wi-Fi, pushes the pinned
`scrcpy-server` v5.2 binary, decodes H.264 video with MediaCodec, and sends
touch and key events to the target.

## Features

- USB OTG connection through Android USB Host API.
- Wi-Fi connection with IP/port entry, saved targets, and LAN discovery.
- Wireless debugging pairing with a 6-digit code or a QR code, then automatic
  connection to the paired target.
- Automatic reconnect after a dropped Wi-Fi session or when the last USB target
  is plugged in again.
- Multi-touch mirroring with aspect-ratio and rotation mapping.
- Back, Home, Recents, Power, volume, rotate, screen-off, text input, file
  backup, send file, APK install, and Wi-Fi switch controls.
- Two-way clipboard sync with the target.
- Diagnostics overlay: transport, resolution, FPS, bitrate, decoder, queue
  depth, and the pinned server checksum.
- Adjustable video settings: max size (default 1280 px), bitrate (default
  4 Mbps), and audio on Android 11+ targets.
- Light and dark Material 3 theme.

## QR pairing

1. Connect both phones to the same Wi-Fi network, or join the target to the
   controller hotspot.
2. On the controller, open **Pair** and tap **Show pairing QR code**.
3. On the target, open **Wireless debugging** and tap **Pair device with QR
   code**, then scan the controller screen.
4. After pairing succeeds, use **Scan network** or enter the target's
   wireless-debugging IP and port.

The manual 6-digit pairing code flow is available on the same screen.

## Screenshots

| USB | Wi-Fi |
| --- | --- |
| ![USB tab](docs/screenshots/01-usb.png) | ![Wi-Fi tab](docs/screenshots/02-wifi.png) |

| Pair | QR code |
| --- | --- |
| ![Pair tab](docs/screenshots/03-pair.png) | ![QR pairing](docs/screenshots/04-pair-qr.png) |

| Scan | Settings |
| --- | --- |
| ![Scan tab](docs/screenshots/05-scan.png) | ![Video settings](docs/screenshots/06-settings.png) |

## Requirements

- Controller: Android 8.0 (API 26) or newer.
- Target: Android with USB debugging enabled; wireless debugging pairing needs
  Android 11 or newer.
- USB OTG cable or a shared Wi-Fi network / controller hotspot.

## Build

```bash
JAVA_HOME="$HOME/.jdks/jdk-17.0.20.1+1" ./gradlew assembleDebug
JAVA_HOME="$HOME/.jdks/jdk-17.0.20.1+1" ./gradlew test
JAVA_HOME="$HOME/.jdks/jdk-17.0.20.1+1" ./gradlew assembleRelease
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
The release APK is written to `app/build/outputs/apk/release/app-release.apk`.
Release builds are signed with the local Android debug key for sideloading.

## Download

Download the latest APK from the
[GitHub Releases page](https://github.com/alphingj/android-scrcpy/releases/latest).

## Security notes

- The ADB private key is stored in app-private storage, encrypted with an
  Android Keystore key, and excluded from backup.
- Port 5555 gives full control to any authorised host on the network. Use it
  only on trusted networks.

## Third-party notices

See [NOTICE.md](NOTICE.md). The bundled `scrcpy-server` is Apache License 2.0;
its licence text is in `app/src/main/assets/LICENSE-scrcpy.txt`.
