<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/banner-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="docs/banner-light.svg">
  <img alt="Couchlight: a calm home screen for your TV, set up in one go and undone just as easily." src="docs/banner-light.png" width="100%">
</picture>

# Couchlight

A calm home screen for the **NVIDIA SHIELD TV**, a cleaner Kodi player, and a Windows app that
sets it all up for you and can undo every change.

> **Unofficial.** Couchlight is not made by, affiliated with, or endorsed by NVIDIA, Google or the
> Kodi project. Use it at your own risk: some changes can stop features working, and a system
> update can undo some of them. There is no warranty (see [Disclaimer](#disclaimer)).

## What you get

- **Couchlight**, a home screen built around what you watch: *Continue watching* from your Kodi
  library first, then your shows and movies, then your apps. No ads, no suggestions, no tracking.
- **Kodi with the Couchlight player**: a quieter player bar, *Skip intro* and *Next episode*, and
  Back takes you straight home.
- **Aurora Store** (optional), to install and update apps without a Google account.
- **Fewer background services**: switch off NVIDIA and Google extras you don't use, each one
  explained, each one reversible.
- **Couchlight Setup**, a Windows app that does all of the above over your home network. You pick
  what changes, and *Undo everything* puts the TV back the way it was.

Made for the SHIELD TV and SHIELD TV Pro (Android TV 11). Other Android TV devices are untested.

## Download and install

1. Download the latest `Couchlight-Setup-x.y.z.zip` from [Releases](../../releases/latest) and
   check its SHA-256 against the one on the release page if you like.
2. Unzip it anywhere and run `CouchlightSetup.exe`. Nothing else needs installing.
3. Windows may say **"Windows protected your PC"**: the app isn't code-signed (that costs money
   every year). Choose **More info → Run anyway**. The release is built from this repository's
   code by GitHub, not on anyone's computer; see [How releases are made](#how-releases-are-made).

### Setting up the TV

The app walks you through it:

1. **On the TV**: Settings → Device Preferences → About → press **Build** 7 times. Then Device
   Preferences → Developer options → switch on **Network debugging**.
2. **In the app**: it finds the TV on your network (or type its address, shown under Network
   debugging). The TV asks **"Allow network debugging?"**: press **OK**. Leave *Always allow*
   unticked; the setup only needs it while it runs.
3. **Choose what to set up**. The app starts with *Light*: the home screen, Kodi and a few extras
   switched off. *Max* and *Everything* switch off more services; they are there if you want
   them, not a recommendation. Untick anything you don't want: each item says what it does and
   what it may break.
4. **Set up**. The TV's current state is saved on the TV first. Kodi restarts a few times.
5. **Afterwards**, switch Network debugging off again (unless you chose *Hands-free app updates*,
   which needs it).

## What it changes

| | Light | Max | Everything |
|---|:-:|:-:|:-:|
| Couchlight home screen (replaces Google's home screen) | ✓ | ✓ | ✓ |
| Kodi with the Couchlight player (installs Kodi 21 if missing) | ✓ | ✓ | ✓ |
| Aurora Store | | ✓ | ✓ |
| Hands-free app updates (Shizuku) | | | ✓ |
| Switched-off services | a few | most | all below |

**Couchlight home screen.** Installs Couchlight and makes it the home screen; Google's home screen
is switched off (only once Couchlight is in place).

**Kodi.** Installs Kodi 21 from kodi.tv if it's missing or older (an installed Kodi 21 is kept;
Kodi 22 or later is left alone). Adds the Couchlight player look and its keymap, keeps resume points from
the first second, and switches on Kodi's web server so the home screen can talk to it: with your
existing login if Kodi already has one, otherwise with a new random password. Your library and
files aren't touched; Kodi's own settings files are copied first so Undo can put them back.

**Aurora Store.** Installs Aurora Store from auroraoss.com (an Aurora you already have is kept)
and sets it to check for updates every 24 hours. Kodi is put on Aurora's blacklist so it is never
updated to a version the player look doesn't fit.

**Hands-free app updates** (only in *Everything*, or if you tick it). Installs Shizuku, so Aurora
can install updates without asking you each time. Couchlight starts Shizuku again after each
restart of the TV, which needs **Network debugging left on** and Couchlight allowed to use it
(the TV asks once; tick *Always allow* for Couchlight). Couchlight's key never leaves the TV, but
with Network debugging on, any device on your home network can *ask* the TV for access: only
press OK on requests you started yourself.

**Switched-off services.** Apps are switched off for your user (`pm disable-user`), never
removed, so they can always be switched on again.

<!-- The tables below are generated from windows/src/Couchlight.Setup.Core/Catalog.cs. -->

**Home screen and apps**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Recommendation rows | Light | Switches off the service that fills Google's home screen with suggested shows. | Nothing, once Couchlight is your home screen. |

**Screen**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Google's photo screensaver | Light | Switches off the ambient screensaver, which downloads photos and shows them when the TV is idle; a plain one is used instead. | No photo screensaver. |
| No screensaver | Max | The TV simply goes to sleep on its own timer, without a screensaver first. | No screensaver at all while idle. |
| Instant app switching | Max | Switches between apps at once, without the slide animation, so leaving a video is a clean cut. | No transition animations between apps. |

**Privacy**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Usage statistics and feedback | Light | Switches off NVIDIA's usage statistics and the NVIDIA and Google feedback apps. | Sending feedback to NVIDIA or Google from the TV. |
| Android's internet check | Everything | Stops Android contacting Google every few minutes to test the connection. Takes effect after the next restart. | Sign-in pages of hotel and public Wi-Fi are no longer detected. |

**NVIDIA extras**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Setup and registration leftovers | Max | Switches off NVIDIA's welcome, registration and customisation apps and the automatic install of partner apps. | Nothing after the TV's first setup. |
| Factory and diagnostic tools | Max | Switches off NVIDIA's factory tests, diagnostics, profiler and developer tools. | Diagnostics NVIDIA support might ask you to run. |
| NVIDIA messages and beta program | Max | Switches off NVIDIA's announcements and the beta-update program. | NVIDIA announcements and joining beta updates. |
| Games hub and game streaming | Everything | Switches off NVIDIA's games hub and its game-streaming service. | NVIDIA's games hub and streaming games to the TV. |
| Game controller helpers | Everything | Switches off the helpers for pairing and mapping game controllers. | Pairing new game controllers and remapping their buttons. |
| Find my remote | Everything | Switches off the service that makes the remote beep so you can find it. | Finding a lost remote by making it beep. |
| Accessory updates | Everything | Switches off battery warnings and firmware updates for the remote and controllers. | Battery warnings and firmware updates for the remote and controllers. |
| NVIDIA app shortcuts | Everything | Switches off NVIDIA's app selector and shortcut helpers. | Customising what some remote buttons open (not fully known). |
| NVIDIA system updates | Everything | Switches off NVIDIA's system updater. | No more system updates, including security fixes. Re-enable it to update. |

**Google services**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Live TV | Max | Switches off Google's Live Channels app for antennas and tuners. | Watching TV from an antenna or tuner app on the Shield. |
| Gallery and printing | Max | Switches off the photo gallery and the printing service. | Viewing photos in the gallery app and printing. |
| Calendar sync | Max | Switches off the calendar storage and Google calendar sync. | Apps that read a calendar (rare on a TV). |
| Google Assistant and voice search | Everything | Switches off Google Assistant, voice search and "Ok Google". | The remote's microphone button and voice search. |
| Chromecast built-in | Everything | Switches off casting from phones and computers. | Casting to the TV from apps on your phone. |
| Device connection helper | Everything | Switches off Google's helper for connecting nearby devices. | Setting up some devices from a phone (not fully known). |
| TalkBack screen reader | Everything | Switches off TalkBack. | The screen reader. Keep it if anyone in your home needs it. |
| Google Play Store and Play Services | Everything | Switches off Google Play and Google's background services. | Netflix and other apps that need Google stop working. Aurora Store still works. |

**Network**

| Change | Preset | What it does | What it may break |
|---|---|---|---|
| Public Wi-Fi sign-in | Everything | Switches off the sign-in pages for hotel and public Wi-Fi. | Joining Wi-Fi networks that need a sign-in page. |
| VPN prompts | Everything | Switches off the dialog VPN apps use to ask for permission. | Starting a VPN app. |

## Undo, re-apply and system updates

Run Couchlight Setup again at any time (switch Network debugging on first). It recognises a TV it
set up before and offers:

- **Check and re-apply**: shows what has changed back since (an NVIDIA system update can switch
  apps or settings on again, or reset the home screen) and applies the setup again.
- **Change what is set up**: pick a different plan; items you drop are put back as they were.
- **Undo everything**: switches every app back on that the setup switched off, puts every setting
  back to its old value, brings Google's home screen back, gives Kodi its own settings files back,
  removes the Couchlight player look, and (if you tick it) removes the apps the setup installed.
  Things that were already off before the setup stay off.

The record that makes this possible is kept on the TV itself
(`/data/local/tmp/couchlight-setup/backup.json`, and Kodi's original settings files in Kodi's
`userdata/couchlight-backup`), not on your computer. Undo deletes it.

## Privacy

- **Couchlight Setup** talks only to your TV, and to the official download sites of what your plan
  needs: Google (adb tools, only if you don't already have adb), auroraoss.com, mirrors.kodi.tv
  and github.com (Shizuku). Every download is checked against a fixed SHA-256 and signing
  certificate. It sends nothing else anywhere, keeps no copy of your data, and has no analytics.
- **Couchlight** on the TV talks to Kodi on the same TV, and to The Movie Database only if you use
  *Change artwork* with your own API key. No analytics, no ads.

## Manual setup (Mac, Linux, or to see every step)

Everything the app does can be done by hand with [adb](https://developer.android.com/tools/releases/platform-tools).
Files come from the release zip (`payload/`) or this repository (`kodi/`). Replace `TV` with the
TV's address.

**Connect.** Switch on Network debugging (see above), then:

```sh
adb connect TV:5555          # press OK on the TV
```

**Couchlight as the home screen.**

```sh
adb install payload/couchlight.apk
adb shell appops set io.github.sudocsmith.couchlight SYSTEM_ALERT_WINDOW allow
adb shell cmd package set-home-activity io.github.sudocsmith.couchlight/.MainActivity
adb shell pm disable-user --user 0 com.google.android.tvlauncher      # Google's home screen
```

**Kodi and the Couchlight player.** Install Kodi 21 and open it once, then close it:

```sh
adb shell am force-stop org.xbmc.kodi
K=/sdcard/Android/data/org.xbmc.kodi/files/.kodi
adb shell mkdir -p $K/userdata/couchlight-backup                       # keep copies for later
adb shell cp $K/userdata/guisettings.xml $K/userdata/couchlight-backup/
adb push kodi/skin.estuary.couchlight $K/addons/
adb push kodi/keymaps/couchlight.xml $K/userdata/keymaps/couchlight.xml
```

If Kodi has no `userdata/advancedsettings.xml` yet, push `kodi/advancedsettings.xml` there;
otherwise add `<video><ignoresecondsatstart>1</ignoresecondsatstart></video>` to yours. Then in
Kodi: *Settings → Add-ons → My add-ons → Look and feel → Skin → Estuary (Couchlight player) →
Enable*, then *Settings → Interface → Skin* → choose it. Under *Settings → Services → Control*,
switch on *Allow remote control via HTTP* and set a username and password. Enter the same port,
username and password in Couchlight's settings (the gear on the home screen).

**Aurora Store.** Install it from [auroraoss.com](https://auroraoss.com/), open it, and set
*Settings → Updates* to install updates automatically every 24 hours. In *More → Blacklist
manager*, tick Kodi.

**Hands-free app updates** (optional; needs Network debugging left on). Install
[Shizuku](https://github.com/RikkaApps/Shizuku/releases), start it, and in Aurora choose
*Settings → Installation → Installation method → Shizuku installer*:

```sh
adb shell 'p=$(pm path moe.shizuku.privileged.api | cut -d: -f2); $(dirname $p)/lib/arm64/libshizuku.so'
```

**Switching services off.** Before you change a setting, write down its current value
(`adb shell settings get secure screensaver_enabled`) so you can put it back.

```sh
# Recommendation rows (Light)
adb shell pm disable-user --user 0 com.google.android.tvrecommendations
# Google's photo screensaver (Light)
adb shell pm disable-user --user 0 com.google.android.backdrop
adb shell settings put secure screensaver_components com.android.dreams.basic/com.android.dreams.basic.Colors
# No screensaver (Max)
adb shell settings put secure screensaver_enabled 0
adb shell settings put secure screensaver_activate_on_sleep 0
# Instant app switching (Max)
adb shell settings put global transition_animation_scale 0
# Usage statistics and feedback (Light)
adb shell pm disable-user --user 0 com.nvidia.stats
adb shell pm disable-user --user 0 com.nvidia.feedback
adb shell pm disable-user --user 0 com.google.android.feedback
# Android's internet check (Everything)
adb shell settings put global captive_portal_mode 0
# Setup and registration leftovers (Max)
adb shell pm disable-user --user 0 com.nvidia.shield.welcome
adb shell pm disable-user --user 0 com.nvidia.shield.registration
adb shell pm disable-user --user 0 com.nvidia.shield.nvcustomize
adb shell pm disable-user --user 0 android.autoinstalls.config.nvidia
adb shell pm disable-user --user 0 com.google.android.partnersetup
adb shell pm disable-user --user 0 com.google.android.onetimeinitializer
# Factory and diagnostic tools (Max)
adb shell pm disable-user --user 0 com.nvidia.factory
adb shell pm disable-user --user 0 com.nvidia.factorybundling
adb shell pm disable-user --user 0 com.nvidia.factorysyschecker
adb shell pm disable-user --user 0 com.nvidia.diagtools
adb shell pm disable-user --user 0 com.nvidia.developerwidget
adb shell pm disable-user --user 0 com.nvidia.inputviewer
adb shell pm disable-user --user 0 com.nvidia.tegraprofiler.security
adb shell pm disable-user --user 0 com.nvidia.benchmarkblocker
# NVIDIA messages and beta program (Max)
adb shell pm disable-user --user 0 com.nvidia.app.messaging
adb shell pm disable-user --user 0 com.nvidia.shield.beta
adb shell pm disable-user --user 0 com.nvidia.shieldbeta
# Games hub and game streaming (Everything)
adb shell pm disable-user --user 0 com.nvidia.tegrazone3
adb shell pm disable-user --user 0 com.nvidia.nvgamecast
# Game controller helpers (Everything)
adb shell pm disable-user --user 0 com.nvidia.ControllerMapper
adb shell pm disable-user --user 0 com.nvidia.blakepairing
adb shell pm disable-user --user 0 com.nvidia.bluetooth.ps3usbpairer
# Find my remote (Everything)
adb shell pm disable-user --user 0 com.nvidia.remotelocator
# Accessory updates (Everything)
adb shell pm disable-user --user 0 com.nvidia.shieldtech.accessoryui
# NVIDIA app shortcuts (Everything)
adb shell pm disable-user --user 0 com.nvidia.shield.ask
adb shell pm disable-user --user 0 com.nvidia.shield.appselector
# NVIDIA system updates (Everything)
adb shell pm disable-user --user 0 com.nvidia.ota
adb shell pm disable-user --user 0 com.nvidia.NvCPLUpdater
# Live TV (Max)
adb shell pm disable-user --user 0 com.google.android.tv
# Gallery and printing (Max)
adb shell pm disable-user --user 0 com.android.gallery3d
adb shell pm disable-user --user 0 com.android.printspooler
# Calendar sync (Max)
adb shell pm disable-user --user 0 com.android.providers.calendar
adb shell pm disable-user --user 0 com.google.android.syncadapters.calendar
# Google Assistant and voice search (Everything)
adb shell pm disable-user --user 0 com.google.android.katniss
adb shell pm disable-user --user 0 com.google.android.speech.pumpkin
adb shell pm disable-user --user 0 com.android.hotwordenrollment.okgoogle
adb shell pm disable-user --user 0 com.android.hotwordenrollment.xgoogle
adb shell pm disable-user --user 0 com.nvidia.hotwordsetup
# Chromecast built-in (Everything)
adb shell pm disable-user --user 0 com.google.android.apps.mediashell
# Device connection helper (Everything)
adb shell pm disable-user --user 0 com.google.android.apps.nbu.smartconnect.tv
# TalkBack screen reader (Everything)
adb shell pm disable-user --user 0 com.google.android.marvin.talkback
# Google Play Store and Play Services (Everything)
adb shell pm disable-user --user 0 com.android.vending
adb shell pm disable-user --user 0 com.google.android.gms
adb shell pm disable-user --user 0 com.google.android.gsf
# Public Wi-Fi sign-in (Everything)
adb shell pm disable-user --user 0 com.android.captiveportallogin
adb shell pm disable-user --user 0 com.android.hotspot2.osulogin
# VPN prompts (Everything)
adb shell pm disable-user --user 0 com.android.vpndialogs
```

**Undoing it by hand.**

```sh
adb shell pm enable com.google.android.tvlauncher                      # and any other package you switched off
adb shell settings put secure screensaver_enabled 1                    # each setting back to the value you wrote down
adb uninstall io.github.sudocsmith.couchlight                          # Home goes back to Google's home screen
adb shell am force-stop org.xbmc.kodi
adb shell cp $K/userdata/couchlight-backup/guisettings.xml $K/userdata/guisettings.xml
adb shell rm -rf $K/addons/skin.estuary.couchlight $K/userdata/addon_data/skin.estuary.couchlight $K/userdata/keymaps/couchlight.xml
```

## Building from source

- **Couchlight (Android)**: JDK 17 and the Android SDK; in `android/`, run `./gradlew assembleRelease`.
  A local build is signed with your computer's Android debug key and is only for testing.
- **Couchlight Setup (Windows)**: the .NET 10 SDK; in `windows/`, run `dotnet test`, then
  `dotnet publish src/Couchlight.Setup -c Release -o out`.
- **The banner**: `pip install fonttools skia-python`, then `python tools/make-banner.py`.

### How releases are made

Releases are built only by GitHub Actions (`.github/workflows/release.yml`) when a version tag is
pushed, never on a personal computer. The workflow builds and tests everything on GitHub's
machines, signs Couchlight with the project's release key, packs `Couchlight-Setup-x.y.z.zip` and
attaches it with its SHA-256 to the release.

## License

MIT (see [LICENSE](LICENSE)), except the Couchlight player look in `kodi/skin.estuary.couchlight`,
which is based on Kodi's Estuary skin and keeps its licenses (GPL-2.0 and CC BY-SA 4.0). Third-party
components and their licenses are listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
Security problems: please see [SECURITY.md](SECURITY.md).

## Disclaimer

Couchlight is an unofficial project. It is not made by, affiliated with, sponsored or endorsed by
NVIDIA, Google or the Kodi project. NVIDIA and SHIELD are trademarks of NVIDIA Corporation; Android,
Android TV and Google Play are trademarks of Google LLC; Kodi is a trademark of the XBMC Foundation.
They are used only to say what Couchlight works with.

Use it at your own risk. Switching services off can stop features working, and a system update can
undo changes. The software is provided "as is", without warranty of any kind (see [LICENSE](LICENSE)).
