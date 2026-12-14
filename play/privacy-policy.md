# Privacy Policy — AirShare PC

Last updated: December 2026
Developer: JackBrownUA
Contact e-mail: [INSERT_EMAIL_HERE]

## Summary
AirShare PC does not collect, transmit to external servers, sell, or share personal data. The app has no user accounts, no advertising, no analytics, and no third-party tracking SDKs.

## How the App Works
AirShare PC runs a local HTTP web server directly on your Android device, reachable only inside your local network (Wi-Fi or personal hotspot). Files, photos, and videos transfer directly between your phone and your browser. The app does not send your files or metadata to the internet.

## Data Processed Locally on Your Device
- **Files and folders in device storage:** Read, listed, uploaded, moved, or deleted only when an authenticated browser on your local network explicitly requests the action.
- **App settings and trusted devices:** Server port, interface language, shared folder, PIN, favorites, hidden items, and SHA-256 hashes of trusted browser device IDs are stored locally in private Android app storage. Trusted devices can be revoked at any time from the Devices menu inside the app.
- **Connected device information:** Local IP address and browser OS label are displayed inside the app so you can approve, restrict, or disconnect connected browsers.

## Cookies & Local Browser Storage
When you open the local web interface in a browser on your network, AirShare PC sets only strictly necessary first-party local cookies:
- `airshare_auth` (HttpOnly session cookie, valid up to 12 hours or until logout/server stop) to keep your authenticated local session active.
- `airshare_dev` (HttpOnly random device identifier cookie, stored for up to 1 year) so your phone can recognize a browser you explicitly marked as Trusted.
- `airshare_lang` and `airshare_app_lang` (interface language cookies) to keep the web UI language synchronized with the phone app.

No tracking, advertising, or third-party cookies are used.

## Children's Privacy
AirShare PC is a general-purpose local file-transfer utility and is not directed to children under 13 (or the applicable age of digital consent in your jurisdiction). The app does not knowingly collect any personal information from children.

## Local Network Security Notice
Connections inside your local Wi-Fi or hotspot use plain HTTP without TLS encryption. Use AirShare PC only on trusted private networks such as home Wi-Fi or your personal mobile hotspot.

## Contact
For privacy questions or support, email [INSERT_EMAIL_HERE] or open an issue on the project repository: https://github.com/JackBrownUA/AirSharePC-/issues
