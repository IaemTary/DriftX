# DriftX

Quick Share for Windows, made to be quick.

[![Build Status](https://github.com/IaemTary/DriftX/actions/workflows/android.yml/badge.svg)](https://github.com/IaemTary/DriftX/actions)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

> Fork of [dan-el-7/drift](https://github.com/dan-el-7/drift), with UI tweaks for the Android app.

DriftX sends files between your PC and any Android phone using Google's Quick Share protocol, so it works with the share sheet you already have. When both sides run Drift, it skips your Wi-Fi network and opens a direct link between the two devices instead, which in the original author's tests runs at whatever the radio can carry (50–60 MB/s on 5 GHz).

<p align="center"><img src="docs/drift.png" alt="Drift on Windows (choosing a device, receiving over a direct link) and on Android" width="900"></p>

## What's different in this fork

- **Dark mode stays dark when a transfer finishes.** The original floods the whole screen white after a file is sent or received, which is painful in dark mode. Here the screen stays dark and just shows the result. Light mode is unchanged.
- **Android builds on GitHub Actions.** Every push builds the APK, and version tags publish it to [Releases](https://github.com/IaemTary/DriftX/releases).

## Get it

- **Android 12 or newer (optional):** download `DriftX.apk` from [Releases](https://github.com/IaemTary/DriftX/releases/latest) and allow installs from your browser or file manager when asked. The app still shows up as **Drift** on your phone. You don't need it to receive from a phone, since stock Quick Share talks to Drift fine. It's what turns on the fast direct link.
- **Windows 10 or 11 (64-bit):** this fork doesn't publish a Windows installer yet. You can build it from source (see below), or use the original's `Drift-win-Setup.exe` from [dan-el-7/drift Releases](https://github.com/dan-el-7/drift/releases/latest), which doesn't include this fork's changes. It isn't code-signed, so SmartScreen will warn you. Click **More info → Run anyway**.

Every CI build is signed with a freshly generated key, and the app ID is the same as the original's (`app.drift`). To install a new build over an older one, or over the original Drift, uninstall the old version first.

## Using it

- **Receive.** Leave Drift open (or in the tray). On the phone, share something → Quick Share → pick your PC. Check the code matches, then accept.
- **Send.** Drop files onto the window, or click **Send files**, and tap a device.
- **Trust a device.** On a request from a Drift device, choose **Always accept** and it won't ask again.
- **On Android** there's a Quick Settings tile that makes you visible for 10 minutes, and Drift shows up in the share sheet and in "Open with".

If something gets stuck, Settings has **Restart Bluetooth** (on the PC) and a Wi-Fi Direct **Reset pairing** (on both). Turning Bluetooth off and on fixes most of the rest.

Quit Google's own Quick Share app on the PC while using Drift, or phones may find it instead.

## If something goes wrong

Grab the log right after it happens. Drift starts a fresh one each time it opens, so restarting first loses it.

**Windows** (PowerShell): copies it to your Desktop.

```powershell
Copy-Item "$env:APPDATA\Drift\core.log" "$HOME\Desktop\drift-pc.log"
```

**Android**: plug the phone in with USB debugging on, then:

```sh
adb shell run-as app.drift cat files/core.log > drift-phone.log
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

GitHub Actions does the Android build for you: every push to `main` produces `DriftX.apk` as an artifact on the run, and pushing a tag like `v1.0` publishes it to Releases.

`installer/release.ps1` builds the Windows installer with [Velopack](https://velopack.io). `cargo run -p drift` is a small command-line client that's handy for poking at the protocol.

## Thanks

DriftX is a fork of [Drift](https://github.com/dan-el-7/drift) by dan-el-7, who wrote the app and everything it runs on. Drift is its own implementation, but it wouldn't exist without the people who figured out Quick Share first:

- [NearDrop](https://github.com/grishka/NearDrop) by grishka, whose write-up of the protocol made all of this approachable.
- [rquickshare](https://github.com/Martichou/rquickshare) by Martichou, for showing a Rust take on it.
- The protocol definitions in `proto/` come from Google's [nearby](https://github.com/google/nearby) and [ukey2](https://github.com/google/ukey2) (Apache 2.0).
- [Geist](https://vercel.com/font) by Vercel for the type (OFL).

Not affiliated with Google. Quick Share is a trademark of Google LLC.

## License

[Apache 2.0](LICENSE). See [NOTICE](NOTICE) for third-party bits. Original work copyright dan-el-7; changes in this fork are released under the same license.
