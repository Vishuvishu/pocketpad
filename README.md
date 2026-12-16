<p align="center">
  <img src="assets/logo.png" alt="PocketPad Logo" width="128" />
</p>

<h1 align="center">PocketPad</h1>

<p align="center">
  Turn your smartphone into a low-latency wireless Xbox-style gamepad for your desktop over local Wi-Fi.
</p>

---

## Features

- **Zero-cloud local Wi-Fi (UDP)**: Runs strictly on your local network (UDP port `55888`)—no internet servers, no accounts, no telemetry.
- **Auto-Discovery**: One-tap **Auto-Find Desktop** over local Wi-Fi broadcast (or manual IP entry).
- **Multi-Touch Xbox Layout**: Simultaneous Left Stick (movement), Right Stick (smooth camera look), `LT` / `RT` triggers, `LB` / `RB` bumpers, `A / B / X / Y`, `Sprint`, `Sneak`, `Chat`, `Tab`, `F5`, and `Esc`.
- **100% Free & Open Source (MIT)**: No paid developer certificates or subscriptions required.

## Platform Support

| Component | Platform | Status |
| --- | --- | --- |
| Desktop Receiver | macOS (`arm64`) | Supported (`PocketPad-macOS-arm64.dmg`) |
| Desktop Receiver | Windows | Planned |
| Mobile Controller | Android (`API 24+`) | Supported (`PocketPad-Android.apk`) |
| Mobile Controller | iOS | Planned |

---

## Quick Start

### 1. Install Desktop Receiver (macOS)
1. Download `PocketPad-macOS-arm64.dmg` from Releases (or build it below).
2. Open the `.dmg` and drag **PocketPad** into **Applications**.
3. If macOS says *"Apple could not verify PocketPad is free of malware"* (Gatekeeper quarantine on ad-hoc signed apps), remove the quarantine flag in Terminal:
   ```bash
   xattr -cr "/Applications/PocketPad.app"
   ```
   Then open **PocketPad** normally from **Applications** (or allow it via **System Settings → Privacy & Security → Open Anyway**).
4. Click **Grant Permission** inside PocketPad to enable **Accessibility** in **System Settings → Privacy & Security** so it can send keyboard and mouse events to games.
   - **Updating from an older version?** Because the app is ad-hoc signed, macOS can keep a stale Accessibility entry after replacing `PocketPad.app` (packets arrive in the Mac window, but cursor/keys do not respond). Reset and re-grant it with:
     ```bash
     tccutil reset Accessibility com.pocketpad.app
     ```
     Then relaunch PocketPad and re-enable it in **System Settings → Privacy & Security → Accessibility**.

### 2. Install Mobile Controller (Android)
1. Transfer and install `PocketPad-Android.apk` on your Android phone (enable *Install unknown apps* if prompted).
2. Connect your phone and Mac to the **same Wi-Fi network**.
3. Open **PocketPad** on Android, tap **Auto-Find Desktop** (or type the Wi-Fi IP shown in the Mac app), and tap **Connect**.

---

## Default Controls (Minecraft & FPS/3D Games)

| Mobile Control | Desktop Action |
| --- | --- |
| Left Stick | `W A S D` (push far forward = Sprint) |
| Right Stick | Smooth Mouse Look (adjustable sensitivity on desktop) |
| `RT` / `LT` | Left Click (Mine/Attack) / Right Click (Use/Place) |
| `LB` / `RB` | Scroll Wheel Up / Down (Hotbar) |
| `A` / `B` / `X` / `Y` | `Space` (Jump) / `Q` (Drop) / `E` (Inventory) / `F` (Offhand) |
| `SPRINT` / `SNEAK` | `Control` / `Shift` |
| `ESC` / `F5` / `CHAT` / `TAB` | `Esc` / `F5` / `T` / `Tab` |

---

## Building from Source

### macOS Receiver (`.dmg`)
Requires Xcode Command Line Tools (`swiftc`, `hdiutil`):
```bash
./desktop/macos/build_dmg.sh
# Output: dist/PocketPad-macOS-arm64.dmg
```

### Android Controller (`.apk`)
Requires Android SDK (`ANDROID_HOME`, `build-tools/34.0.0`, `platforms/android-34`) and JDK 11+:
```bash
./mobile/android/build_apk.sh
# Output: dist/PocketPad-Android.apk
```

---

## Privacy & Security

- **No external network calls**: All traffic stays on your local Wi-Fi subnet over UDP port `55888`.
- **No analytics or telemetry**: Nothing is logged, uploaded, or shared.
- **Open-source**: Audit the entire codebase in `desktop/macos/` and `mobile/android/`.

## License

[MIT](LICENSE)
