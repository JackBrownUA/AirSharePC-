# Foreground service declaration (dataSync)
Type: **dataSync** (`FOREGROUND_SERVICE_DATA_SYNC`), service `AirShareForegroundService`.
Description: Runs a local HTTP server while the user transfers files over Wi-Fi, even with screen off or app in background. Persistent notification shows address and Stop action. Handles Android 15 `onTimeout` and notifies the user.
Demo video steps: open app -> Connect -> show notification -> sign in on PC -> download large file with screen off -> tap Stop.
