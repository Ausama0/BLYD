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

> **Status: experimental.** On the Sealion 06, USB works, and wireless connects over the
> **app hotspot** route and, with 1.0.7, over **Wi-Fi Direct**. Both ran on 2.4 GHz in that car,
> where the picture stutters at times; 5 GHz has not been seen on it yet. The car hotspot
> route cannot work where BYD locks the car's hotspot switch. New versions are tested on an
> emulator with a stand-in phone before they are released, and each
> [release note](https://github.com/Ausama0/BLYD/releases) says how that version was tested.
> Reports are very welcome.

## What BLYD adds to DiAuto

**Wireless**
- **App hotspot**: a route where BLYD starts its own private Wi-Fi network, for cars whose
  hotspot switch is locked. It is the route that works on DiLink 5.0. The network runs on
  2.4 GHz there, so the picture is 720p. From 1.0.7 the phone is offered it at 60 or 30 fps and
  BLYD connects about 3 seconds sooner; one switch, **Faster app hotspot**, goes back to how
  1.0.6 did it.
- Switching the network route (Wi-Fi Direct / car hotspot / app hotspot) now restarts wireless on
  the new route. Before, Wi-Fi Direct was never started after switching to it, and every attempt
  ended with "no Wi-Fi credentials".
- Wi-Fi Direct is sturdier: it rebuilds a network that something else removed, falls back from
  5 GHz when a group never forms, no longer mistakes its own group for another app's, replaces a
  leftover group that nobody is using, and keeps the same network name and key every drive so the
  phone rejoins faster. On a 2.4 GHz group it asks for 720p at 30 fps.
- From 1.0.8, the home screen says so when the car's own Wi-Fi, joined to a 2.4 GHz network,
  holds BLYD's network to 2.4 GHz, with a button to the car's Wi-Fi settings. Once the car's
  Wi-Fi has left 2.4 GHz, BLYD asks for a 5 GHz Wi-Fi Direct network again by itself.
- From 1.0.8, a wireless picture no longer stays broken for seconds after a still screen: BLYD
  used to restart a healthy video decoder there.
- Network names are English letters and digits only (a car named in Chinese produced a name some
  phones could not join).
- On Android 10–12, Wi-Fi Direct keeps working while the app is in the background.
- Pressing Connect can no longer be cancelled by the app itself; the wake-up loop no longer dies
  after one failed attempt; the listeners open as soon as the car's Bluetooth turns on.
- No second "hands-free" Bluetooth record next to the car's own (from Open Headunit).
- One version request over Wi-Fi instead of three, and late replies kept out of the encrypted
  handshake (from Open Headunit).
- A phone that joined the hotspot but never connected is woken again after 8 s (from Open Headunit).

**Everyday use**
- **Connect automatically**: a switch on the home screen. BLYD connects to the last phone when
  it opens.
- **Updates inside the app**: About → Check for updates downloads the new version and checks its
  checksum and signing key before it installs. BLYD also looks by itself and shows a button on
  the home screen when a new version is out.
- **Map behind the wheel** (experimental): DiAuto's dashboard map, the map of Google Maps or Waze
  on the display behind the steering wheel, with a switch on the home screen and a page of its
  own in Settings. It applies to USB and to every wireless route. Not yet confirmed on DiLink 5.0.
  From 1.0.8 a **Test picture** on that page shows, with no phone connected, whether your car
  draws what BLYD puts on that display.
- **Car data for Android Auto** (experimental, off by default): tells Android Auto the car's
  speed and gear, so it knows when the car is parked.

**Seeing what happens**
- A **live checklist** on the home screen: Bluetooth ready → Wi-Fi network ready → phone answered →
  phone joined → Android Auto connected, with the reason and a **Fix** button when a step fails
  (Location off, a missing permission, Wi-Fi off, another app using Wi-Fi Direct…).
- A much fuller diagnostic report (Settings → Diagnostics), including a "Wireless setup" section
  and a one-line summary of every connection attempt and every session.
- **Send to GitHub**: you sign in once on your phone and the report is uploaded as a secret gist
  on your own GitHub account. With no internet in the car, **Show as QR** shows a short summary
  as a QR code that opens an issue on your phone.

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

To update later, use **About → Check for updates** (from 1.0.4 on) or download again from the
same page. Updating keeps your settings.

## Connect wirelessly

1. Pair your phone in the car's Bluetooth settings.
2. In BLYD's **Connection setup**, pick a route:
   - **App hotspot** (start here on DiLink 5.0; from 1.0.8 a new install there starts on it):
     allow Location and Nearby devices, keep Location on, and keep BLYD on screen while the
     phone connects. For a smoother picture, disconnect the car from other Wi-Fi networks:
     BLYD's hotspot shares the car's Wi-Fi radio.
   - **Wi-Fi Direct**: keep the car's Wi-Fi **on** and its hotspot **off**, and Location on.
     It connects on the Sealion 06 with 1.0.7. The car's own Wi-Fi decides the band: while it
     is joined to a 2.4 GHz network, the Wi-Fi Direct network runs on 2.4 GHz too.
   - **Car hotspot**: only where the car lets you switch its hotspot on. Switch it on (WPA2,
     English name) and enter its name and password in Connection setup.
3. Keep BLYD on screen and press **Connect phone**. Watch the checklist.
4. If it fails: **Settings → Diagnostics → Send to GitHub**, or **Show as QR** when the car has
   no internet. You can also use **Save diagnostic report** and attach the file to an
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
