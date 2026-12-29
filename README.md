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
- **Overlay-app link (optional)** – with the companion [`smart_glasses_overlay`](https://github.com/akthfdyd/smart_glasses_overlay) app installed on the glasses, InmoCustom can talk to it over its own Bluetooth channel (separate from the official connection):
  - **Calendar** – today's and tomorrow's events (calendars that are visible in your calendar app; declined events are skipped) are shown in the overlay's expanded panel.
  - **Notifications** – choose how forwarded notifications appear: the glasses' default notification, or a translucent banner drawn by the overlay app (up to 4 lines of body, wakes the screen). The expanded panel also lists the 4 latest notifications.
  - **Navigation** – choose between the glasses' navigation card and a small HUD on the right side of the screen (turn arrow, distance, guidance text) that hides itself when the signal stops, so the glasses stay usable while navigating. If the overlay app can't be reached, the default path is used for that message.
  - **Open links on the glasses** – share a link (e.g. from the YouTube app's share button) to "Open on glasses"; the overlay app opens it on the glasses using whichever app Android picks there (you get the usual app chooser for links that have no default).
  - **File manager** – browse the phone and the glasses side by side (toggle at the top), tick files and folders (or **Select all** in the current folder), switch to the other side to pick a destination folder, switch back and press the transfer button. Lists and thumbnails travel over Bluetooth; the files themselves go over Wi-Fi, so the phone and the glasses must be on the same network or the glasses must be connected to the phone's hotspot (otherwise the transfer just reports that it can't reach the glasses). Files are copied, never moved, and a name that already exists gets a ` (1)` suffix instead of being overwritten. The transfer keeps running when you rotate the screen, and the app switches to the destination side when it finishes.
- **Live conversation (optional, needs the overlay app)** – hold the overlay's home button for about a second to start talking with Gemini through the glasses' microphone and speaker; hold it again to end (the button glows red while a conversation is on). Ask it to look at something and it takes a photo with the glasses' camera; it can also search the web. The phone talks to the Gemini Live API with **your own API key**, entered in the LIVE settings, where you can also pick the model, turn photo/search off, send photos at an interval and read the chat history. The microphone is muted while the AI is speaking, so you can't interrupt it by voice.
  - **Current chat** – while a conversation is on, this screen shows it as it happens and lets you type instead of speak. Turn on **Quiet** (library, office) to stop sending the glasses' microphone and mute the AI voice, and read the replies on the phone. Photos are taken from here too, with the glasses' camera or the phone's (better for close-ups).
- **Translation (optional, needs the overlay app)** – three modes, started from the phone: translate what you hear into your language, translate what you say into the other person's language (played on the phone speaker), or both at once. The other person's speech can be picked up by the glasses' or the phone's microphone.
- **Glasses Wi-Fi** – shows which Wi-Fi the glasses are on, reconnects them to it with one button (the glasses use the network they already have saved, so no password is needed), or switches them to another network by picking it from the list of nearby Wi-Fi networks and typing the password (networks the glasses already know connect straight away) – the same Bluetooth messages the official app uses. The password is sent to the glasses only; it is never stored or logged on the phone. Password-protected (WPA/WPA2) networks only. Your phone can't scan its own hotspot, so under "Enter name" you can tick "save as my phone's tethering": only the name is stored (never the password), and it is then listed first whenever tethering is on.
- **Help** – a card at the bottom of the app with the steps to turn on developer mode (USB debugging) on the INMO Air, and links to the GitHub projects.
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
| Calendar (read, optional) | send today's/tomorrow's events to the overlay app on the glasses |
| All files access (optional) | browse the phone's storage and write received files in the file manager |
| Microphone (optional) | translation, when you pick the phone's microphone for the other person |
| Camera (optional) | taking a close-up photo with the phone during a live conversation |
| Network (`INTERNET`) | the file manager's Wi-Fi transfer to the glasses on the local network, and live conversation (Gemini API) |
| Wake lock | keep the phone working during a live conversation with the screen off |
| Location (optional) | only so Android lets the app list nearby Wi-Fi names when you pick a network for the glasses; the phone's location is never read or stored |
| Post notifications, foreground service | keep the connection alive and show its status |
| Run at boot, ignore battery optimization | restore the connection after reboot, avoid being killed |

Everything goes to your glasses: over Bluetooth, and – only while you transfer files in the file manager – over plain HTTP on the local network (same Wi-Fi or your phone's hotspot). The app declares `INTERNET` and allows cleartext traffic for that. The only internet service it talks to is Google's Gemini API, and only if you set up live conversation (see below). The glasses open a temporary server only for the duration of a transfer; every request needs a random one-time token that is handed over via Bluetooth, and the glasses only expose their internal storage. Don't run transfers on a network you don't trust.
Notification text you forward is shown on the glasses and is not stored. If you enable calendar sync, event titles and times are sent over Bluetooth to the overlay app on your glasses (which keeps the last list on the glasses so it can be shown while the phone is away).

**Live conversation sends data to Google.** While a conversation is on, the sound from the glasses' microphone and the photos taken by their camera are sent to the Gemini API with your key, as are web search queries, text you type and photos you take with the phone. Translation sends what the chosen microphones hear, including other people's speech. On a free-tier key Google may use that data to improve its products. The API key and the chat history (text and photos) are stored on the phone only.

The in-app event log shows the latest line on the main screen (tap it to open the full log) and is shown on screen only. If it lists an "unknown guidance phrase" from Naver Map it may contain place names, so check before pasting it into a public issue.

## Live link (protocol)

While a conversation is on, the glasses connect to a second RFCOMM service that the **phone** runs (only the configured glasses are accepted). Binary frames: 1 byte type, 4 bytes big-endian length, payload. Glasses → phone: `A` microphone PCM16 16 kHz, `P` photo JPEG (empty = failed), `S` stop. Phone → glasses: `R` ready (optional JSON `mute`/`mic`/`camera`, used by translation), `A` audio PCM16 24 kHz, `F` flush, `C` take a photo, `E` error text, `S` stop.

## Overlay link (protocol)

The overlay app listens on its own RFCOMM service UUID. The frame format is the same as the official channel (`00 00 00 00` + uint16 BE length + UTF-8 JSON). Messages are plain JSON with a `type`:

| `type` | Fields | Notes |
|---|---|---|
| `calendar` | `events: [{t, b, e, a}]` (title, begin ms, end ms, all-day) | replaces the list on the glasses |
| `notify` | `app`, `title`, `text` | one banner; the glasses also keep a short history |
| `open` | `url` | an `http(s)` link to open on the glasses |
| `live` | `action: start / stop` | start or end a live conversation from the phone |
| `navi` | `code`, `dist`, `next`, `title` / `end` | `code` is the official turn-type code; sent while guidance continues, the HUD hides itself after ~8 s of silence |
| `fs_list` | `id`, `path`, `off` | folder listing, paged to fit one frame; answered with `fs_r` (`entries`, `next`) |
| `fs_thumb` | `id`, `path`, `px` | small JPEG thumbnail as base64 in the `fs_r` reply |
| `fs_serve` / `fs_stop` | `id` | start / stop the glasses' temporary HTTP server; the reply carries `ips`, `port`, `token` |

The `fs_*` requests are request/response over a connection that stays open while the file manager is shown (replies are `fs_r` with the same `id`, and they are not acknowledged with `ack`). The files themselves use the glasses' temporary HTTP server: `GET /tree`, `GET /dl`, `GET /uniq`, `PUT /ul`, all with `?p=<path>&t=<token>`. The glasses are always the server and the phone always the client, so uploads and downloads use the same code path.

## Development

- The navigation-code capture tool (`NaviCapture`, triggered with `adb shell am start ... --ei navicap_from N --ei navicap_to M`) only works in debuggable builds.
- Link experiments: `adb shell am start -n kr.kro.evey.inmocustom/.MainActivity --es linktest TEXT | --es linknotify TEXT | --es linknavi "CODE,DIST,NEXT"` (use `-1` as the code to end the HUD). Debuggable builds only.
- Package name is `kr.kro.evey.inmocustom`.

## License

[MIT](LICENSE)
