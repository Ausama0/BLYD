# BLYD

**Android Auto on your BYD's screen, over USB or wirelessly.**

**Download on the car: [ausama0.github.io/BLYD](https://ausama0.github.io/BLYD/)** — open it in the car's browser and tap the big button.

BLYD is an app you install **on the car's head unit** (BYD DiLink). Your phone then connects
with its own built-in Android Auto — no phone app, dongle or root needed.

BLYD is a fork of [DiAuto](https://github.com/shihabal3amri/DiAuto), which is itself based on
[Open Headunit](https://github.com/andreknieriem/open-headunit) and Michael Reid's original
[headunit](https://github.com/mikereidis/headunit). It exists to make **wireless** Android Auto
work on BYD models where DiAuto only connects over USB, starting with the **Sealion 06 / Seal 6
(DiLink 5.0, Android 12)**.

> **Status: experimental.** USB works on the Sealion 06. The wireless fixes below are built from
> logs taken in that car but have not been confirmed in a car yet. Reports are very welcome.

## What BLYD adds to DiAuto

**Wireless fixes**
- Switching the network route (Wi-Fi Direct / car hotspot / app hotspot) now restarts wireless on
  the new route. Before, Wi-Fi Direct was never started after switching to it, and every attempt
  ended with "no Wi-Fi credentials".
- Wi-Fi Direct is sturdier: it rebuilds a network that something else removed, falls back from
  5 GHz when a group never forms, no longer mistakes its own group for another app's, and keeps
  the same network name and key every drive so the phone rejoins faster.
- Network names are English letters and digits only (a car named in Chinese produced a name some
  phones could not join).
- On Android 10–12, Wi-Fi Direct keeps working while the app is in the background.
- **App hotspot**: a new route where BLYD starts its own private Wi-Fi network, for cars whose
  hotspot switch is locked. On 2.4 GHz the picture is capped at 720p / 30 fps.
- Pressing Connect can no longer be cancelled by the app itself; the wake-up loop no longer dies
  after one failed attempt; the listeners open as soon as the car's Bluetooth turns on.
- No second "hands-free" Bluetooth record next to the car's own (from Open Headunit).
- One version request over Wi-Fi instead of three, and late replies kept out of the encrypted
  handshake (from Open Headunit).
- A phone that joined the hotspot but never connected is woken again after 8 s (from Open Headunit).

**Seeing what happens**
- A **live checklist** on the home screen: Bluetooth ready → Wi-Fi network ready → phone answered →
  phone joined → Android Auto connected, with the reason and a **Fix** button when a step fails
  (Location off, a missing permission, Wi-Fi off, another app using Wi-Fi Direct…).
- A much fuller diagnostic report (Settings → Diagnostics), including a "Wireless setup" section
  and a one-line summary of every connection attempt.

English and Arabic are complete; the new texts are also in Spanish, Russian and Simplified Chinese.

## Install

1. On the car, open **[ausama0.github.io/BLYD](https://ausama0.github.io/BLYD/)** and tap **Download BLYD**
   (older versions are under [Releases](https://github.com/Ausama0/BLYD/releases)), or build it (below).
2. Park the car and install the APK on the head unit, using the method your firmware allows
   (USB drive, file manager, or ADB).
3. Open BLYD and allow every permission it asks for — **Nearby devices** and **Location** are
   required for wireless.
4. If you also have DiAuto installed, force-stop it before connecting: both answer the same
   Bluetooth service.

## Connect wirelessly

1. Pair your phone in the car's Bluetooth settings.
2. In BLYD's **Connection setup**, pick a route:
   - **Wi-Fi Direct** (try first): keep the car's Wi-Fi **on** and its hotspot **off**, and Location on.
   - **App hotspot**: when Wi-Fi Direct doesn't connect, or the car's hotspot is locked.
   - **Car hotspot**: switch on the car's hotspot (WPA2, English name) and enter its name and
     password in Connection setup.
3. Keep BLYD on screen and press **Connect**. Watch the checklist.
4. If it fails: **Settings → Diagnostics → Save diagnostic report**, and attach it to an
   [issue](https://github.com/Ausama0/BLYD/issues) with your car model and firmware.

## Build

Requires JDK 17, Android SDK 36, NDK `29.0.14206865` and CMake `3.22.1`. Set `ANDROID_HOME` or
create an untracked `local.properties` with `sdk.dir=...`.

```sh
./gradlew :app:testGithubDebugUnitTest :app:assembleGithubDebug :app:assembleGithubRelease
```

APKs land in `app/build/outputs/apk/github/`. The debug build installs as **BLYD Test**
(`com.blyd.auto.test`) beside the release (`com.blyd.auto`). Release builds are signed only when
an untracked `key.properties` provides `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.
Never commit signing keys or passwords.

## Credits and license

BLYD is free software under the [GNU AGPL-3.0](LICENSE). If you distribute a modified version,
you must publish its source too.

- [DiAuto](https://github.com/shihabal3amri/DiAuto) by shihabal3amri — BYD support, the home
  screen and most of the DiLink-specific work ([original README](docs/DIAUTO-README.md)).
- [Open Headunit](https://github.com/andreknieriem/open-headunit) by andreknieriem and contributors.
- [headunit](https://github.com/mikereidis/headunit) by Michael Reid
  ([copyright notice](COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt)).
- Third-party notices: [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).

Android Auto is a trademark of Google LLC. BLYD is not affiliated with or endorsed by Google,
BYD or the DiAuto and Open Headunit projects.
