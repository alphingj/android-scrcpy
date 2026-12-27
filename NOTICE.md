# Third-party notices

- scrcpy-server v5.2, from https://github.com/Genymobile/scrcpy — Apache License 2.0.
  The bundled binary is `app/src/main/assets/scrcpy-server.jar`; the licence text is in
  `app/src/main/assets/LICENSE-scrcpy.txt`.
- Conscrypt (`org.conscrypt:conscrypt-android` 2.10.0), https://github.com/google/conscrypt —
  Apache License 2.0. Used for TLS 1.3 and keying-material export in ADB pairing.
- ZXing Core (`com.google.zxing:core` 3.6.0), https://github.com/zxing/zxing —
  Apache License 2.0. Used to render the wireless-debugging pairing QR code.
- Android wireless-debugging pairing protocol: the pure-Kotlin SPAKE2 implementation follows
  AOSP/BoringSSL `spake25519` and an Apache-2.0 reference client (`Spake2.java`); the pairing
  frame, HKDF and AES-GCM helpers are a Kotlin port of the same Apache-2.0 reference flow.
