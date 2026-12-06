# AirShare PC

**AirShare PC** is a fast, native Android app (v2.0.0, Kotlin + Jetpack Compose, Android 16 / SDK 36) for wireless file transfer between your phone and any PC over local Wi-Fi — no cables, cloud uploads, or desktop software required.

## Key Features

- **Instant Wi-Fi Access** — open your phone's files in any PC browser over the local network with one tap.
- **Biometric & 8-Digit PIN Sign-In** — confirm PC connections directly on your phone via biometrics, a 2-digit verification code, or an 8-digit PIN, with brute-force lockout and security alerts.
- **Trusted & Guest Modes** — grant full read/write access to your own PC or read-only guest access to other devices, and disconnect any client anytime.
- **Phone-Controlled Folder Switching** — switch shared folders (`Downloads`, `Camera Roll`, `Documents`, or `All Storage`) strictly from your phone for enhanced security.
- **Full Media Gallery** — browse your photo and video library by date and albums with video thumbnails and built-in media preview (scoped to the currently open folder for Guests, or full gallery for Trusted devices).
- **Smart File Manager** — drag-and-drop uploads up to 64 GB with streaming SHA-256 verification in 8 MB chunks, single-pass streaming ZIP downloads up to 4 GB, search, favorites, rename, move/copy, and a safe Trash bin with manual deletion (no 30-day auto-cleanup), automatic metadata restoration, and automatic phone gallery refresh.
- **Themes, Parallax & 6 Languages** — Dark and Light themes, 2-column view, 3D Parallax sky, background auto-off timer, and full localization in English, Russian, Ukrainian, Spanish, German, and Lithuanian.

## Quick Start

1. Connect your phone and PC to the same Wi-Fi network (or enable a mobile hotspot).
2. Open **AirShare PC** and tap **Connect**.
3. Open the shown `http://...` address in your PC browser and approve the sign-in on your phone.

## Security & Threat Model

- **Local HTTP Without TLS:** Traffic, PINs, and session cookies are transmitted over local HTTP without TLS encryption. Use **AirShare PC** only on a trusted local Wi-Fi network or via a personal mobile hotspot.
- **Sign-In & Access Model:**
  - **New Devices (Guest by Default):** Confirmed by matching a verification number on your phone, starting in read-only **Guest** mode by default.
  - **Trusted Devices:** Previously trusted devices can sign in quickly using strong biometrics (`BIOMETRIC_STRONG`).
  - **Gallery Scope:** Guest gallery access is limited to the currently open folder, whereas trusted devices can access the entire gallery.
  - **Phone-Only Folder Switching:** Changing the active shared folder is only available on the phone.
- **Limits & File Handling:**
  - **Uploads:** Up to **64 GB** per upload with streaming **SHA-256** verification in **8 MB** chunks.
  - **ZIP Downloads:** Single-pass streaming ZIP archives up to **4 GB**.
  - **Trash & Gallery Refresh:** Files moved to Trash require **manual deletion** (no 30-day auto-cleanup), with automatic phone gallery refresh on changes.

## Build & CI

Pushes to `main` automatically run 7 automated checks in GitHub Actions (`.github/workflows/build-apk.yml`):

1. `node --check` — JavaScript syntax validation.
2. `test-sha256.js` — streaming SHA-256 unit tests.
3. `smoke-web.js` — web UI smoke tests.
4. `ESLint (no-undef)` — undefined-symbol static analysis.
5. `check-locales.py` — localization consistency check across all **6 languages**.
6. **JUnit unit tests** — Android/Kotlin unit test suite.
7. **Debug APK build** — compiled for **Android 16 (SDK 36)**.

When release keystore secrets are configured, signed Release AAB and APK artifacts are built as well.

Crafted by JackBrownUA • Powered by Gemini
