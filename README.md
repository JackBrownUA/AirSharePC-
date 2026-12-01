# AirShare PC

**AirShare PC** is a fast, native Android app (v2.0.0, Kotlin + Jetpack Compose, Android 16 / SDK 36) for wireless file transfer between your phone and any PC over local Wi-Fi — no cables, cloud uploads, or desktop software required.

## Key Features

- **Instant Wi-Fi Access** — open your phone's files in any PC browser over the local network with one tap.
- **Biometric & 8-Digit PIN Sign-In** — confirm PC connections directly on your phone via biometrics, a 2-digit verification code, or an 8-digit PIN, with brute-force lockout and security alerts.
- **Trusted & Guest Modes** — grant full read/write access to your own PC or read-only guest access to other devices, and disconnect any client anytime.
- **Phone-Controlled Folder Switching** — switch shared folders (`Downloads`, `Camera Roll`, `Documents`, or `All Storage`) strictly from your phone for enhanced security.
- **Full Media Gallery** — browse your entire photo and video library by date and albums with video thumbnails and built-in media preview.
- **Smart File Manager** — drag-and-drop uploads with streaming SHA-256 verification in 8 MB chunks, streaming ZIP downloads, search, favorites, rename, move/copy, and a safe Trash bin with manual deletion and automatic metadata restoration.
- **Themes, Parallax & 6 Languages** — Dark and Light themes, 2-column view, 3D Parallax sky, background auto-off timer, and full localization in English, Russian, Ukrainian, Spanish, German, and Lithuanian.

## Quick Start

1. Connect your phone and PC to the same Wi-Fi network (or enable a mobile hotspot).
2. Open **AirShare PC** and tap **Connect**.
3. Open the shown `http://...` address in your PC browser and approve the sign-in on your phone.

## Build

Pushes to `main` automatically run automated tests (JUnit + Node.js SHA-256) and build a Debug APK via GitHub Actions (`.github/workflows/build-apk.yml`). When release keystore secrets are configured, signed Release AAB and APK artifacts are built as well.

Crafted by JackBrownUA • Powered by Gemini
