# Third-party notices

Couchlight's own code is under the MIT license (see `LICENSE`). It includes or builds on the
following work by others, each under its own license.

## Included in this repository and in the release

### Kodi's Estuary skin (`kodi/skin.estuary.couchlight`)
Couchlight's player look is a modified copy of **Estuary**, Kodi's default skin, by phil65 and
Team Kodi (Kodi 21 "Omega"). <https://github.com/xbmc/xbmc/tree/master/addons/skin.estuary>

- Code (XML): **GNU General Public License, version 2** (`kodi/skin.estuary.couchlight/COPYING.txt`).
  Couchlight's changes to it are under the same license.
- Artwork: **Creative Commons Attribution-ShareAlike 4.0** (`kodi/skin.estuary.couchlight/LICENSE.txt`).
- `media/Textures.xbt`, `media/curial.xbt` and `media/flat.xbt` are Estuary's packed textures,
  unchanged; their sources are in the Kodi repository linked above (`media/` folder).
- Couchlight adds the files in `media/couch/` (drawn by `tools/make-buttons.py`) and the windows
  `Custom_1120_CouchCover.xml`, `Custom_1121_CouchSkipIntro.xml` and `Custom_1122_CouchNextEpisode.xml`.

### Fonts
- **Manrope** (Couchlight app and player look): SIL Open Font License 1.1,
  `android/app/src/main/assets/licenses/Manrope-OFL.txt` and `kodi/skin.estuary.couchlight/fonts/manrope_license.txt`.
- **Noto Sans, Noto Mono, Roboto** and the other fonts that come with Estuary: their licenses are
  next to them in `kodi/skin.estuary.couchlight/fonts/` (SIL Open Font License 1.1 or Apache License 2.0).

### Libraries inside the Couchlight app (Android)
Apache License 2.0 (<https://www.apache.org/licenses/LICENSE-2.0>):
AndroidX Jetpack Compose (foundation, ui, animation), AndroidX Activity, AndroidX Core,
AndroidX DataStore, AndroidX Palette, the Kotlin standard library and kotlinx.coroutines.

### .NET (inside `CouchlightSetup.exe`)
Couchlight Setup is a self-contained .NET app: the .NET runtime and Windows Forms are included in
the exe. They are under the MIT license; their license and third-party notices are in the release
zip as `licenses/dotnet-LICENSE.txt` and `licenses/dotnet-THIRD-PARTY-NOTICES.txt`.

## Not included: downloaded from the official source when you choose them

Couchlight Setup does not include these. It downloads them from their official sources only if
your plan needs them, and checks each file's SHA-256 and signing certificate before use.

| What | From | License |
|---|---|---|
| Android SDK Platform-Tools (adb) | dl.google.com | [Android SDK terms](https://developer.android.com/studio/terms), which you accept in the app |
| Aurora Store | auroraoss.com | GNU GPL 3.0 or later |
| Kodi | mirrors.kodi.tv | GNU GPL 2.0 or later |
| Shizuku | github.com/RikkaApps/Shizuku | Apache License 2.0 |

## The Movie Database
"Change artwork" in Couchlight uses your own TMDB API key. This product uses the TMDB API but is
not endorsed or certified by TMDB.

## Trademarks
NVIDIA and SHIELD are trademarks of NVIDIA Corporation. Android, Android TV, Google Play and
Chromecast are trademarks of Google LLC. Kodi is a trademark of the XBMC Foundation. They are used
only to say what Couchlight works with. Couchlight is not affiliated with, sponsored or endorsed
by any of them.
