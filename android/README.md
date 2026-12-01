# Couchlight

A fast Android TV launcher for the Shield with a Kodi "Continue watching" row, in a
frosted-glass style. No analytics and no ads. It talks to exactly two places:
Kodi on this same device (`http://127.0.0.1:<port>/jsonrpc`), and The Movie Database (TMDB) over
HTTPS, only when you use "Change artwork" and only with your own API key. Plain HTTP is blocked
for every address except this device by `res/xml/network.xml`.

## Kodi settings

In Kodi: **Settings > Services > Control**

1. **Allow remote control via HTTP**: on
2. **Port**: 8080 (or anything; match it in the launcher)
3. **Username** / **Password**: set both
4. "Allow remote control from applications on other systems" can stay **off**.

Then open **Launcher settings** on the home screen, enter the same port, username and
password, and press **Test connection**.

Kodi only answers while it is running. If it isn't, the row keeps showing the last cached
tiles plus a "Kodi isn't running" tile that starts it.

## Using it

| Remote | Action |
|---|---|
| OK on a show | Plays the next episode (or resumes) and brings Kodi to the front |
| Hold OK (or Menu) on a show | Sheet with seasons, episodes, Mark watched, Open in Kodi, Hide |
| Hold OK on an episode in the sheet | Toggle watched / unwatched |
| Hold OK (or Menu) on an app | Sheet with Hide, App info, Uninstall |
| Up from the top row | Three icons: Settings (Android settings plus this launcher's options), Aurora Store, Kodi (green dot = reachable) |
| Settings button on a controller | Opens Android settings directly |
| Home | Back to the main screen |

The row lists shows you have started and not finished, plus movies with a resume point,
most recently played first. It refreshes when the launcher comes to the front and every
60 seconds.

## How the look works

- **Per-item colour.** When a show's art or an app's banner is first fetched, the Palette
  library picks a vibrant and a muted colour from it. The vibrant one is clamped (enough
  saturation and brightness to glow) and used for that tile's glow, border and progress
  bar; the muted one tints the background. If no usable colour is found the accent is used.
- **Resolution.** The Shield draws all UI at 1920x1080 and stretches it to 4K itself, so
  images are cached at about tile size (640x360); larger sources would not look sharper.
- **Background.** Focusing a show uses its fanart, shrunk to 320 px, blurred once, capped
  in brightness and cached on disk. Nothing is blurred per frame. Focusing an app (or
  nothing) shows three slow colour blobs in that app's muted tone.
- **Tile art.** With a clearlogo: clean fanart plus the logo, no text title. Without one:
  landscape art (which already has the title on it), else fanart plus a text title, else
  the poster centred on a blurred copy of itself.
- **Focus.** One treatment for every tile, in `HeroTile` (`Ui.kt`).
- **Settings.** Accent preset, background blur, background dim, reduce motion.

Everything is cached (`cacheDir/images`, plus `apps.json` and `kodi_row.json`), so the
home screen draws from disk at launch and refreshes in the background.

## Set as the default home

    adb shell cmd package set-home-activity io.github.sudocsmith.couchlight/.MainActivity

## Build and install

Needs JDK 17 and the Android SDK (path in `local.properties`).

    $env:JAVA_HOME = "$env:LOCALAPPDATA\Android\buildtools\jdk\jdk-17.0.21.1+2"
    .\gradlew assembleDebug assembleRelease
    adb install -r app\build\outputs\apk\release\app-release.apk

`release` is signed with the debug key so it installs directly; it is about 2 MB and
starts in roughly 0.3 s on the Shield. `debug` works too but is larger and slower.

## Code map (`app/src/main/java/app/couchlight`)

| File | What it holds |
|---|---|
| `MainActivity.kt` | Activity, home screen layout, app tiles, app sheet. Sizes are constants at the top |
| `KodiUi.kt` | Show tile and the episode sheet |
| `Kodi.kt` | JSON-RPC client, playing and following a video (`playAndShow`, `watch`), next episode, which art is used, row cache |
| `Intros.kt` | Finds each episode's opening titles and closing credits from the chapter marks in the video files (for "Skip intro" and "Next episode") |
| `Tracks.kt` | Remembers the audio track and subtitles chosen for each show (`files/tracks.json`) |
| `Curtain.kt` | The black sheet shown while Kodi starts or leaves a video |
| `Images.kt` | Image cache (memory + disk), blur, brightness cap, colour picking |
| `Backdrop.kt` | Full-screen background and its crossfade |
| `Ui.kt` | Shared pieces: `HeroTile`, pill, glass row, chip, bottom sheet, clock, remote key handling |
| `Theme.kt` | Colours, accent presets, shapes, font, colour clamping |
| `Apps.kt` | Listing, launching and watching installed apps; app tile images |
| `Prefs.kt` | Settings stored in DataStore |
| `SettingsScreen.kt` | Launcher settings |
| `ShizukuStarter.kt` | Starts Shizuku over the Shield's own adb when it isn't running, so Aurora can install updates without asking |

## Permissions

- `INTERNET`: required by Android even for 127.0.0.1.
- `REQUEST_DELETE_PACKAGES`: lets "Uninstall" open the system uninstall dialog.

The Kodi password is stored unencrypted in the app's private storage.

## Starting Shizuku

Aurora Store installs app updates through Shizuku, which spares the "Install?" question each time.
Shizuku's service has to be started over adb, and it stops when the Shield restarts. Without root it
can't start itself. `ShizukuStarter` does it from the Shield itself:
- The Shield keeps its network adb on across restarts (Developer options, Network debugging, port 5555).
- Whenever the home screen shows (at most once an hour), the launcher connects to that adb at
  127.0.0.1. If `shizuku_server` isn't running, it runs Shizuku's starter, the command a computer
  would run. Nothing leaves the Shield.

The launcher has a small adb client of its own: connect, sign adb's token, open `shell:`.
- Its key is RSA 2048, made in the Android keystore (`couchlight_adb`). It can't be read out of the
  keystore.
- The first connection makes the TV ask "Allow network debugging?". Tick "Always allow".
- Android forgets an approved key that goes unused for 7 days. The hourly check keeps it in use.
- If the key isn't approved, the launcher offers it at most once a day, and gives up on each try after
  60 s.

adbd shows one prompt at a time. If Android never displays one, every later prompt is skipped
(`adbd_auth: prompt currently pending, skipping` in the log) until adbd restarts. This happened on
2026-11-30: the first prompt never appeared.

## Credits

Font: Manrope (SIL Open Font License 1.1), `res/font/manrope.ttf`.

## Small behaviours worth knowing

- Settings, Aurora Store and Kodi are top-bar icons and are left out of the Apps row (`TOP_BAR_PACKAGES` in `Apps.kt`).
- Hidden apps come back with Settings > Unhide all apps.
- Artwork already in memory is drawn on a tile's first frame (`Kodi.cachedTile`, `cachedPosterTile`,
  `cachedLogo`, `cachedThumb`); loading it in the background first showed an empty box for a frame
  or two. The Library posters of both tabs are fetched shortly after the launcher starts, so the
  first switch to Movies does not show a row of empty boxes.
- The two Library tabs keep their own scroll positions. With one shared, switching back showed the
  other tab's list scrolled to the wrong place, cut off at the left edge.
- The rows are refreshed from Kodi every minute while the home screen shows (and on coming back
  from a video). That work is done off the main thread: Kodi's answers for a long-running show are
  large, and reading them on it once held the screen still for 1.5 s (2026-11-30).

## Home screen layout

1. **Continue watching**: started shows and movies. OK plays the next episode.
2. **Library**: every TV show or movie in Kodi, with a TV shows / Movies switch above the
   row. OK on a show opens its seasons and episodes; OK on a movie plays it. Kodi only
   appears as the player.
3. **Apps**: one row along the bottom edge. If the photos folder has pictures, the first tile is a photo.

The three rows are spread over the full screen height (no scrolling), so sizes in
`MainActivity.kt` and `KodiUi.kt` have to add up to at most 540 dp.

## Photo tile

Pictures live on the Shield in `/sdcard/Android/data/io.github.sudocsmith.couchlight/files/photos`
(.jpg, .png, .webp). One is picked at random each time the launcher starts, so it changes
after every boot; OK on the tile steps to the next one. With an empty folder there is no
tile. From the PC: put pictures in `..\photos` and run `..\add-photos.ps1`.

"Show tiles" in settings switches the Continue watching row between wide art and posters.

## Library updates

Kodi scans the two folders on the USB drive, `Library/TV Shows` and `Library/Movies`. The
launcher asks Kodi to rescan (and drop entries whose files are gone) about every 10 minutes
while the home screen is showing; `..\update-library.ps1` does the same immediately from the
PC. Removal is skipped if a folder can't be read, so an unplugged drive doesn't empty the library.

## Change artwork

Hold OK on a show or movie, choose **Change artwork**, pick a poster or backdrop. Posters set
Kodi's `poster` (Library tiles); backdrops set `fanart` (wide Continue watching tiles). Needs a
TMDB API key in Settings > Artwork; the key is stored on the Shield, never in the code.

## Other behaviours added later

- Every app opened from the Apps row starts muted for 8 seconds (`MUTE_ON_LAUNCH_MS` in `Apps.kt`).
- The remote's Netflix key (BUTTON_12) is ignored while the launcher is showing.

## Playing without seeing Kodi

A black curtain (drawn by the launcher, `Curtain.kt`) covers the screen while Kodi comes forward
and starts the video, and lifts once the picture is moving. When a video ends, the launcher comes
back by itself, which needs `adb shell appops set io.github.sudocsmith.couchlight SYSTEM_ALERT_WINDOW allow` once
after a fresh install. While a video plays, its position is saved to Kodi's library about every
10 seconds, so the resume point survives the TV or Shield being switched off. After boot the
launcher starts Kodi once and returns, so the first video doesn't wait for Kodi to load.

### Back, and why the video is stopped inside Kodi

Most films and shows run at 24 pictures a second. Kodi switches the TV to 24 Hz for them and back
to 60 Hz afterwards, and it can only switch back while it is still on screen. If a video is
stopped after Kodi has been hidden, Kodi is left confused about the display: the next video
starts with 10 to 20 seconds of black, and now and then Kodi locks up. (This was the "very long
black screen" before 2026-11-29, when Back showed the launcher first and stopped the video second.)

So Back works in this order:

1. Kodi keymap (`userdata/keymaps/couchlight.xml`, copy in `..\kodi-keymap-couchlight.xml`): Back in
   the player, with or without its controls showing, switches the skin setting `couch_leave` on.
2. Player look: a timer stops the video at once (`Timers.xml`, `couchleave`) and a black sheet covers
   the screen (`Custom_1120_CouchCover.xml`).
3. Launcher (`watch` in `Kodi.kt`): sees the player close, waits until Kodi has left its
   full-screen window (the display is back at 60 Hz by then), comes to the front and switches
   `couch_leave` off. Without the launcher the skin switches it off itself after a second.

About one second of black between pressing Back and the home screen.

Two cases still stop the video with Kodi hidden: the Home button, and the Shield going to sleep
with a video open (a paused video does not keep it awake). For those the launcher first switches
Kodi's "Adjust display refresh rate" setting (`videoplayer.adjustrefreshrate`) from "On start /
stop" (2) to "On start" (3), so Kodi does not try to switch back, and Android puts the display
right by itself when the home screen is in front (`leaveRateAtStop` in `Kodi.kt`). The setting goes
back to 2 when the next video starts. The launcher only touches the setting while it is 2 or 3:
set it to Off or Always in Kodi and it is left alone.

Should Kodi stop answering altogether, the launcher asks it to quit and starts it fresh before it
is next shown (`displayLeftWrong`, `bringToFront`); that start takes about 10 seconds. Until
2026-11-29 (evening) this restart was also done after every Home or sleep during a video, which
made the next video slow to start.

While the launcher is running a video it keeps the skin setting `couch_watching` on, and the skin
then shows black instead of Kodi's menus whenever no video is on screen (`Custom_1120_CouchCover.xml`;
for at most 15 seconds, timer `couchwatching`). Without it Kodi's home menu shows for a moment each
time a video reaches its end.

### Next episode

An episode that reaches its end is followed by the show's next one: about 2 seconds of black.
The launcher waits for the real end (many files end a second or so before the length they state),
lets Kodi close the file, then opens the next one and checks that Kodi took it (`openNext`). For
the last 20 seconds of an episode that has a next one (`KEEP_RATE_MS`), Kodi is told to leave the
refresh rate alone as above; otherwise the TV would be switched to 60 Hz and back to 24 Hz within a
second, which blanks it twice and took Kodi six seconds or more to recover from.

During the closing credits a button shows bottom right (`Custom_1122_CouchNextEpisode.xml`), from
the moment they begin (the launcher switches it on at that moment, see "Buttons on time" below):

- "Next episode", when the episode is over where its credits start, under a card for the next
  episode: its still, "S01E06 · 24 min" and its title (skin strings `couch_next_thumb`, `_code`,
  `_title`, filled in by `showNextPrompt`; the still's round corners come from
  `media/couch/thumbmask.png` used as a diffuse mask, the card from `card.png`). OK fades the credits to black
  and starts the next episode (about 2 seconds of black) and counts the one being left as watched.
  The skin switches `couch_next` on and the launcher's `watch` sees it.
- "Skip", when more of the episode follows the credits (a closing scene, or the last part of a
  season finale). OK asks for the jump to that part (skin string `couch_jump`), which
  the launcher makes behind a dip to black (see "Jumps" below).

Where the credits were found for certain, the button counts down: it opens pale and fills with
white from the left over 2 seconds (`NEXT_COUNTDOWN`; a half disc, a bar stretched by a zoom
animation and a half disc, so the round ends never squash), then acts as OK would: the skin's
`couchcount`, `couchcountnext` and `couchcountskip` timers, armed by the skin setting
`couch_next_auto`. Any button other than OK while it is up (pause, seeking, also seeking into the
credits) calls the countdown off for that viewing (`couchnextcancel`); the fill goes, the button
stays and OK still works. An episode resumed inside its credits gets the button without a
countdown.

Where the credits are comes from the chapter marks, like the opening titles (`Intros.credits`):

- named: the chapter called "Credits" in files with named chapters (see below). If there is
  none, the episode gets no pill, and nothing is guessed. What follows the credits is
  judged as below;
- for certain: a chapter near the end that has the same length in most of a season's episodes
  (the ending song or credit roll). What comes after it decides between the two pills: nothing,
  or a piece that is the same length in most of the season's episodes (a look at next week), and
  the episode is over; anything else is taken to be more of the episode;
- a guess: otherwise the chapter in the place the credits usually have, or the last chapter if it
  is short. These get "Next episode" without a countdown.

Episodes without chapter marks get no pill.

After `AUTO_NEXT_UNTOUCHED` (4) episodes in a row have finished without a button being pressed,
the next one is not started. The home screen comes back and asks "Are you still watching?" with the
next episode's still and title (`StillWatching`, `StillWatchingSheet`): "Continue watching" plays it,
"Not now" or Back closes the question. Unanswered, it stays, and the Shield goes to sleep on its own
timer; coming back to it more than an hour later, it is gone. The episode that would be the fourth
gets no countdown: its credits play out first.

### Skip intro

While an episode's opening titles play, a "Skip intro" button shows bottom right
(`Custom_1121_CouchSkipIntro.xml`). OK skips to the end of the titles. The button takes no keys
itself: OK opens the player controls as always, and `VideoOSD.xml` (its `onload` lines) turns that
into a request for the jump (`couch_jump` = `intro`) while the button is showing; the launcher
makes it behind a dip to black. So during the titles OK means skip; pause with the remote's
play/pause button. The seek bar stays hidden for 5 seconds after the jump (timer `couchskipped`,
used in `DialogSeekBar.xml`).

The buttons are white capsules with an icon (`media/couch/skip.png`, `next.png`, made by `kodi-skin/make-buttons.py`:
rounded triangles, drawn large and reduced) and Manrope 600 at 27 (`couch_button` in `Font.xml`).

Once a show's first episode has been watched, its opening titles are skipped without asking
(`Plan.introByItself` in `Kodi.kt`), and no pill shows. "Always play intro" in the show's gear
menu (episode sheet) turns that off for the show; the pill is then offered as before
(`Settings.playIntros`). Only titles found by the exact rule below are skipped unasked; where the
start is an estimate the pill stays.

- Titles that open the episode: the episode is started just after them (`Plan.startPast`), also
  when it follows another one.
- Titles after a first scene: the launcher follows the player's clock (`waitForPlayerTime`: Kodi
  only moves the clock it reports five times a second, so it waits for it to move and counts from
  there) and makes the jump so that the picture fades to black just before the titles' first
  picture (`jumpPast`). The skin asks for the jump itself a second or two late if the launcher has
  not made it (`couchintroauto` timer, skin setting `couch_intro_auto`).
- It happens once per viewing: going back into the titles plays them.

#### Jumps

Every jump inside an episode (past the titles, by itself or asked for, and "Skip" in the credits)
is made by the launcher behind a short dip to black drawn by its own black sheet (`Kodi.jump`,
`Curtain.fadeDown` / `lift`). Kodi's skin cannot do it: black drawn by the skin over a playing
video is not seen on this Shield (a control in `VideoFullScreen.xml`), and a dialog of its own
opens a quarter of a second late. Measured on a 24 Hz episode:

- the picture fades out over 4 frames; the black sheet takes `SCREEN_LAG_MS` (0.21 s) to reach the
  screen, so the fade starts `DIP_SEEK_AFTER_MS` before the order to jump, and Kodi plays on for
  `JUMP_LEAD_MS` after it: black lands a frame or two before the titles' first picture;
- black while Kodi finds the new place: 0.5 to 1 s depending on the file. Kodi cannot land
  exactly; it shows a few pictures from just before the place asked for (for opening titles their
  last picture, the show's name), so the sheet stays until Kodi's clock reads past the end of what
  is skipped and has moved on (`awaitPlayingFrom`);
- the picture fades back in over 7 frames.

The Shield runs animations at double speed (its animator duration scale is 0.5); the black sheet
corrects for that (`Curtain.real`), or every fade would be half as long. While a button is up the
sheet is kept attached, invisible (`Curtain.prepare`): a window put up only when needed reaches the
screen a few frames late, already half faded in. "Next episode" fades the credits the same way,
and Kodi is told to change files only once the fade is on screen. (`Custom_1120_CouchCover.xml` no
longer shows for `couch_next`: cutting in at once, it turned the fade into a cut.)

#### Buttons on time

The skin compares its numbers with the player's clock in whole seconds, so on its own a button
shows up to a second late (the "Next episode" button used to come 1.6 to 2.9 s into the credits).
The launcher switches each button on at the moment itself (`showButtonAt`): just before the titles
or credits begin it follows the player's clock and lowers the skin's start second to the one the
player is in, `PROMPT_LEAD_MS` early because Kodi takes about that long to open the button.
Measured: the button starts to fade in with the credits' first frame. While a button is up the
launcher looks at the video every `FAST_TICK_MS` (60 ms), so OK on it is acted on at once.

Where the titles are comes from the chapter marks in the MKV files (`Intros.kt`); nothing is
looked up online. The launcher reads a few kilobytes of each file through Kodi's web server. It
keeps the result in `files/chapters.json`, together with the file's size and modified time from
Kodi's folder listing (`Files.GetDirectory`).
- A file is read again when either of them changes. Entries saved without them count as out of date.
- The home screen lists each folder at most every half hour, or sooner when a new file appears.
- An episode about to play has its season's folder listed at once.

The rules:

- named: a chapter called "Intro" is the opening titles and one called "Credits" the closing
  credits (some tools and releases name chapters this way).
  - A file with such names but no "Intro" has no opening titles, and the rules below are not tried.
  - Generic names such as "Chapter 01" don't count;
- exact: within a season, the early chapter that has the same length in most episodes;
- estimate: where a file only marks the end of the titles (common with some anime and
  cartoons), the titles are taken to be the end of the first chapter.

Shows whose files have no chapter marks get no pill. The launcher passes
the times to the skin in four skin strings (`couch_intro_id`, `_from`, `_to`, `_pct`); the skin
compares them with the player's own clock (`CouchIntroNow` in `Includes.xml`). The credits button
has its own (`couch_next_id`, `_from`, `_to`, `_pct`; `CouchNextNow`). A jump that is asked for
goes through `couch_jump` (`intro` or `credits`); if no launcher takes it within a second, the
skin's `couchjumpintro` / `couchjumpcredits` timers jump without the dip. Skin timers cannot use
the expressions from `Includes.xml`, so `Timers.xml` spells the same conditions out.

Kodi lets outside programs change skin settings but not create them, and only sees the ones that
were in its settings file when it started. `Startup.xml` creates them (`couch_leave`, `couch_next`,
`couch_watching`, `couch_intro_auto`, `couch_next_auto`, `couch_skipping`, `couch_jump` and the
strings above),
so after the skin's settings are reset, on a fresh Kodi,
or when a new one is added, Kodi has to be started twice before Back, "Skip intro" and "Next
episode" work. Quit Kodi properly in between (JSON-RPC `Application.Quit`): a force-stop does not
save the settings.

### Audio and subtitles per show

Whatever audio track and subtitles were last chosen in a show, its next episodes start with
(`Tracks.kt`), as on the streaming services. While an episode plays the launcher looks at the tracks in
use every 2 seconds (`watch`); a change made in Kodi's menus is stored for the show in
`files/tracks.json`. When one of the show's episodes starts, they are switched to match
(`applyTracks`), behind the curtain where possible, since switching the audio makes Kodi restart its
sound. A show nobody has changed anything in is left as Kodi plays it.

A track is recognised by its name (the title in the file, e.g. "Surround 5.1 - AC3 5.1"), then by
its place in the list if the list is as long, then by its language: these files call every track
"eng", the Japanese ones too, so the language alone says little. Movies are not touched.

## Kodi's player look

The bar shown while paused or seeking comes from a private copy of Kodi's default skin,
`..\kodi-skin\skin.estuary.couchlight` (only the playback screens are changed). To change it, edit the
files there, copy the folder to the Shield's `.kodi/addons/`, and restart Kodi. The skin and the
keymap belong together with the launcher: Back in the player relies on all three.

The controls opened with OK during a video close by themselves 3 seconds after the last button
press (`xml/Timers.xml`, timer `autoclosevideoosd`; the number in its `<stop>` line is the wait).
They stay up while the video is paused, so OK always resumes.
