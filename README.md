<div align="center">

# 📲 ADB Pusher

**Install APKs and send files to another Android device over Wi-Fi — straight from your phone.**
No PC, no root, no app on the receiving side.

![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)
![No root](https://img.shields.io/badge/root-not%20required-success)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

**English** · [Русский](README.ru.md)

</div>

---

ADB Pusher is a pure-Kotlin **ADB client** that runs on your phone. It speaks the ADB wire
protocol itself (handshake, RSA auth, sync, `exec:`), so it can talk to any device whose ADB
daemon listens on the network — a **TV box, Fire TV, Android TV, car head unit, kiosk or tablet**.

Perfect for sideloading apps onto a TV without fiddling with USB sticks and a remote-controlled
file manager.

## ✨ Features

| | |
|---|---|
| 📦 **Batch install** | Pick several APKs and files at once — they're processed as a queue over a single connection, each with its own progress and status. |
| 🔁 **Smart retries** | One failed file doesn't stop the rest. "Retry failed" re-runs only what didn't work. |
| 📤 **Push any file** | Non-APK files (or APKs, if you prefer) are copied to a folder of your choice, `/sdcard/Download/` by default. |
| 🔍 **Device discovery** | Fast subnet scan with an active ADB probe, plus automatic mDNS discovery (`_adb._tcp`). |
| 🔗 **Share to ADB Pusher** | Send files from any app via *Share*, or open an APK with ADB Pusher from your file manager. |
| 🛟 **Install fallback** | If a device ignores streamed installs, ADB Pusher falls back to push + `pm install`, like the official `adb` does. |
| 🎨 **Material You** | Jetpack Compose UI with dynamic colours, dark theme and a detailed, colour-coded log. |
| 🌍 **7 languages** | English, Русский, Deutsch, Español, Français, Português (Brasil), 简体中文 — switchable in-app or via Android's per-app language settings. |
| 🔒 **Minimal permissions** | Network access only. No storage, no location, no dangerous permissions. |

<!--
## 📸 Screenshots

| Device | Queue | Dark theme |
|---|---|---|
| ![](docs/screenshot-device.png) | ![](docs/screenshot-queue.png) | ![](docs/screenshot-dark.png) |
-->

## 🚀 Quick start

1. **Enable network ADB on the target device**
   - **Fire TV:** *Settings → My Fire TV → Developer options → ADB debugging*.
   - **Most Android TV boxes, head units:** *Developer options → Network/ADB debugging*.
   - **Phones and tablets:** run `adb tcpip 5555` once from a PC (or use a root/Shizuku app).
2. Connect both devices to the **same Wi-Fi network**.
3. Open ADB Pusher → tap **Find**, or type the device's `IP` / `IP:port`.
4. Tap **Check** and **allow the debugging prompt** on the target screen (first time only —
   the key is remembered).
5. **Add files**, choose whether APKs should be installed or just copied, and tap **Start**.

> [!TIP]
> On Xiaomi / Redmi / HyperOS targets, enable **"Install via USB"** in developer options,
> otherwise installs are silently blocked.

## ⚙️ How it works

```mermaid
sequenceDiagram
    participant P as 📱 ADB Pusher
    participant D as 📺 Target device (adbd)
    P->>D: CNXN
    D-->>P: AUTH (token)
    P->>D: AUTH (RSA signature / public key)
    Note over D: "Allow debugging?" — confirm once
    D-->>P: CNXN (device banner)
    rect rgb(230, 245, 235)
    Note over P,D: For each file in the queue
    P->>D: OPEN "exec:cmd package install -S size"
    P->>D: WRTE … APK bytes …
    D-->>P: "Success"
    P->>D: OPEN "sync:" → SEND / DATA / DONE
    D-->>P: OKAY
    end
```

- **Install** — `exec:cmd package install -r -t -S <size>`, APK streamed in `WRTE` packets.
  Fallback: push to `/data/local/tmp` + `cmd package install`.
- **Push** — sync protocol v1: `SEND "path,mode"` → `DATA` chunks ≤ 64 KB → `DONE(mtime)` → `OKAY`/`FAIL`.
- Packet formats are checked against AOSP sources (`packages/modules/adb`):
  `adb.h`, `file_sync_protocol.h`, `file_sync_client.cpp`, `adb_install.cpp`.

## 📋 Requirements

| | |
|---|---|
| **Your phone** | Android 8.0+ (API 26) |
| **Target device** | ADB debugging enabled and reachable over TCP (usually port `5555`) |
| **Network** | Both devices on the same LAN |

> [!IMPORTANT]
> Android 11+ **Wireless debugging** (`_adb-tls-connect._tcp`, TLS + pairing code) is **not
> supported yet** — such devices are shown with a 🔒 and can't be selected. Use classic
> `adb tcpip` mode for now. See the [roadmap](#-roadmap).

## 🛠 Build

```bash
git clone <this repo>
cd adb-pusher
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

Or open the folder in Android Studio and press **Run**. Requires JDK 17 and Android SDK 34.

## 🗂 Project structure

```
app/src/main/
├── java/com/adbpusher/app/
│   ├── MainActivity.kt        # Compose UI: device, file queue, log, language menu
│   ├── L10n.kt                # localized strings for non-UI layers
│   ├── ui/Theme.kt            # Material 3 theme (dynamic colour, dark mode)
│   ├── adb/
│   │   ├── AdbProtocol.kt     # protocol constants (verified against AOSP)
│   │   ├── AdbKeys.kt         # RSA key generation & storage
│   │   ├── AdbConnection.kt   # socket, CNXN/AUTH handshake, streams
│   │   └── AdbOps.kt          # push (sync) & install (exec:cmd package)
│   └── net/
│       ├── NetworkScanner.kt  # subnet sweep + active CNXN probe
│       └── MdnsDiscovery.kt   # mDNS discovery
└── res/values-*/strings.xml   # translations
```

## 🌍 Translations

| Language | Folder |
|---|---|
| English (default) | `values/` |
| Русский | `values-ru/` |
| Deutsch | `values-de/` |
| Español | `values-es/` |
| Français | `values-fr/` |
| Português (Brasil) | `values-pt-rBR/` |
| 简体中文 | `values-zh-rCN/` |

Want to add or improve a language? Copy `app/src/main/res/values/strings.xml` into
`values-<code>/`, translate it, add the language to `APP_LANGUAGES` in `MainActivity.kt` and
open a pull request. The Android 13+ language list is generated automatically.

## 🗺 Roadmap

- [ ] TLS + pairing for Android 11+ wireless debugging
- [ ] Install to several devices at once
- [ ] Device history with friendly names
- [ ] Split APKs (`.apks`, `.xapk`)
- [ ] Pull files from the device
- [ ] `shell` commands

## ⚠️ Limitations

- Subnet scan checks up to 512 addresses per subnet — on /16 and wider networks, enter the IP manually.
- `adbd` accepts one host at a time: disconnect your PC's `adb` from the target first.

## 📄 License

[MIT](LICENSE) © 2026 derrij