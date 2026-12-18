# DriftX

Quick Share for Android & Windows, made to be quick.

[![Build Status](https://github.com/IaemTary/DriftX/actions/workflows/android.yml/badge.svg)](https://github.com/IaemTary/DriftX/actions)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

DriftX sends files between your PC and any Android phone using Google's Quick Share protocol, so it works with the share sheet you already have. When both sides run Drift, it skips your Wi-Fi network and opens a direct link between the two devices instead, which in the original author's tests runs at whatever the radio can carry (50–60 MB/s on 5 GHz).

## Screenshots

<table>
  <tr>
    <td align="center" width="50%"><img src="docs/screenshots/1.png" width="340" alt="Pick a device" /></td>
    <td align="center" width="50%"><img src="docs/screenshots/2.png" width="340" alt="Transfer progress" /></td>
  </tr>
  <tr>
    <td align="center" width="50%"><img src="docs/screenshots/3.png" width="340" alt="Cancelled and per-file results" /></td>
    <td align="center" width="50%"><img src="docs/screenshots/4.png" width="340" alt="History" /></td>
  </tr>
  <tr>
    <td align="center" width="50%"><img src="docs/screenshots/5.png" width="340" alt="Apps picker search with live filtering" /></td>
    <td align="center" width="50%"><img src="docs/screenshots/6.png" width="340" alt="Release notes and updater" /></td>
  </tr>
</table>

## What's different in Drift X

- **UI Adjustment:** Removed the white flashy background when a transfer completes - it stays black (white hurts the eyes dawg).
- **Better Selection:** Send **Folders**, **Media from Gallery**, and **Installed Apps** (why wasn't this there in the first place?)
- **Visibility reliability:** Re-announces presence when returning Home or after Done, so nearby devices show up without toggling visibility again.
- **Per-file results:** If a transfer fails or is cancelled partway, it shows exactly which files went through (`✓`), which got cut off (`✗`), and which were never sent (`○`).
- **History details:** History keeps each transfer's file list with the same `✓` / `✗` / `○` markers.
- **Updater:** with release notes popup and manual check in Settings.
- **Saving Folder:** choose where received files go under **Settings → Saving to**: `Download`, `Download/DriftX`, `Download/Quick Share`, or any folder you add.
- **32-bit support:** Works on budget phones (`armeabi-v7a`).

## Get it

- **Android 12 or newer (optional):** download the APK for your phone from [Releases](https://github.com/IaemTary/DriftX/releases/latest): `arm64-v8a` for most phones, `armeabi-v7a` for older 32-bit ones, or `universal` (works on both, but it is the biggest download) and allow installs from your browser or file manager when asked. You don't need it to receive from a phone, since stock Quick Share talks to Drift X fine. It's what turns on the fast direct link.
- **Windows 10 or 11 (64-bit):** this fork doesn't publish a Windows installer yet. You can build it from source (see below), or use the original's `Drift-win-Setup.exe` from [dan-el-7/drift Releases](https://github.com/dan-el-7/drift/releases/latest), which doesn't include this fork's changes. It isn't code-signed, so SmartScreen will warn you. Click **More info → Run anyway**.

## Using it

- **Receive.** Leave Drift X open (or in the tray). On the phone, share something → Quick Share → pick your PC. Check the code matches, then accept.
- **Send.** Drop files onto the window, or click **Send files**, and tap a device.
- **Trust a device.** On a request from a Drift X device, choose **Always accept** and it won't ask again.
- **On Android** there's a Quick Settings tile that makes you visible for 10 minutes, and Drift X shows up in the share sheet and in "Open with".

If something gets stuck, Settings has **Restart Bluetooth** (on the PC) and a Wi-Fi Direct **Reset pairing** (on both). Turning Bluetooth off and on fixes most of the rest.

Quit Google's own Quick Share app on the PC while using Drift X, or phones may find it instead.

## If something goes wrong

Grab the log right after it happens. Drift X starts a fresh one each time it opens, so restarting first loses it.

**Windows** (PowerShell): copies it to your Desktop.

```powershell
Copy-Item "$env:APPDATA\Drift\core.log" "$HOME\Desktop\drift-pc.log"
```

**Android**: plug the phone in with USB debugging on, then:

```sh
adb shell run-as app.driftx cat files/core.log > drift-phone.log
```

Open an [issue](https://github.com/IaemTary/DriftX/issues) with what you did and attach the logs. They include your device names and local IP addresses, so look them over before posting.

<sub>(You can tap the button on the bottom left to share logs on the Android client with ease, desktop logs live in %APPDATA%\Drift\core.log for Windows)</sub>

## Building

You'll need Rust (stable), the .NET 10 SDK and, for the phone app, Android Studio's SDK + NDK and [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk) (`rustup target add aarch64-linux-android`).

```sh
cargo build --release -p drift-ffi                     # the core
dotnet build ui/windows -c Release -p:Platform=x64      # the Windows app; copy target/release/drift_ffi.dll next to Drift.exe
cd android && ./gradlew assembleDebug                   # the Android app (builds the core through cargo-ndk)
```

GitHub Actions does the Android build for you: every push to `main` builds the APKs (`arm64-v8a`, `armeabi-v7a` and `universal`) and attaches them to the run, and pushing a tag like `v1.4` publishes them to Releases.

`installer/release.ps1` builds the Windows installer with [Velopack](https://velopack.io). `cargo run -p drift` is a small command-line client that's handy for poking at the protocol.

## Thanks

Drift X is a fork of [Drift](https://github.com/dan-el-7/drift) by dan-el-7, who wrote the app and everything it runs on. Drift is its own implementation, but it wouldn't exist without the people who figured out Quick Share first:

- [NearDrop](https://github.com/grishka/NearDrop) by grishka, whose write-up of the protocol made all of this approachable.
- [rquickshare](https://github.com/Martichou/rquickshare) by Martichou, for showing a Rust take on it.
- The protocol definitions in `proto/` come from Google's [nearby](https://github.com/google/nearby) and [ukey2](https://github.com/google/ukey2) (Apache 2.0).
- [Geist](https://vercel.com/font) by Vercel for the type (OFL).

Not affiliated with Google. Quick Share is a trademark of Google LLC.

## License

[Apache 2.0](LICENSE). See [NOTICE](NOTICE) for third-party bits. Original work copyright dan-el-7; changes in this fork are released under the same license.
