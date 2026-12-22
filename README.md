# InmoCustom

An unofficial, open-source companion app for **INMO Air** smart glasses, written in Kotlin / Jetpack Compose.
It exists because the official app often loses its connection to the glasses and never reconnects.

> **Disclaimer:** This is an independent community project. It is **not affiliated with, endorsed by, or supported by INMO**.
> "INMO" and "INMO Air" are trademarks of their respective owners and are used here only to describe compatibility.
> The glasses' protocol was worked out by observing the official app's traffic for interoperability; no code from the official app is included.
> Use at your own risk.

[한국어 README](README.ko.md)

## Features

- **Connect switch with auto-reconnect** – retries every 30 s for up to 5 min after a drop, and retries immediately when Bluetooth turns on or the glasses reappear. Runs as a foreground service.
- **Volume and brightness** sliders.
- **Notification forwarding** – phone notifications are sent to the glasses; ones that arrive while disconnected are kept for up to 10 minutes.
- **Remote** – the phone acts as a Bluetooth HID mouse and keyboard for the glasses (drag = move, tap = click, long press / two-finger tap = right click, two-finger drag = drag), with the glasses' screen shown as a background.
- **Screenshot** of the glasses' screen.
- **Navigation forwarding** – reads [Naver Map](https://map.naver.com/) turn-by-turn notifications and shows them on the glasses' navigation card (walking by default; other modes untested).
- Light / dark / system theme, and UI in Korean, English, Chinese, Japanese and Russian.

Not supported yet: Google Maps navigation (its notification format has not been captured), other map apps.

## Requirements

- Android 8.0 (API 26) or newer, with Bluetooth.
- INMO Air glasses, already paired with the phone.
- **Close or force-stop the official INMO app** – the glasses accept one app at a time, and the phone can register only one HID app.

## Build

```sh
./gradlew :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

JDK 17 and the Android SDK are required.

## Permissions and privacy

| Permission | Why |
|---|---|
| Bluetooth (connect) | talk to the glasses |
| Notification access | forward notifications / read Naver Map guidance |
| Post notifications, foreground service | keep the connection alive and show its status |
| Run at boot, ignore battery optimization | restore the connection after reboot, avoid being killed |

The app declares **no INTERNET permission**: nothing leaves your phone except what is sent over Bluetooth to your glasses.
Notification text you forward is shown on the glasses and is not stored.

The in-app event log is shown on screen only. If it lists an "unknown guidance phrase" from Naver Map it may contain place names, so check before pasting it into a public issue.

## Development

- The navigation-code capture tool (`NaviCapture`, triggered with `adb shell am start ... --ei navicap_from N --ei navicap_to M`) only works in debuggable builds.
- Package name is `kr.kro.evey.inmocustom`.

## License

[MIT](LICENSE)
