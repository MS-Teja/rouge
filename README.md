# Rouge

Cast any video from your Android phone to your TV (built for a TCL Google TV, works with any Android TV / Chromecast) without buffering.

- **Phone videos:** gallery, file manager, MKV, AVI, plus external `.srt` / `.vtt` subtitles.
- **Web videos:** browse inside the app, or **Share → Rouge** from Firefox / Chrome. The app finds the video stream on the page and sends it to the TV.

Two pieces:

| App | Install on | What it does |
| --- | --- | --- |
| `phone` | Android phone, 8.0+ | Browser + stream finder, local file server, remote control |
| `tv` | TCL / Android TV, 8.0+ | Receiver with a tuned ExoPlayer that plays nearly any format |

No TV app installed (e.g. at a friend's place)? Tap the **Cast** icon and the phone uses the TV's built-in Chromecast instead, with fewer formats supported.

## Download

Both apps are on the [releases page](https://github.com/MS-Teja/rouge/releases/latest):

- **`Rouge-phone-2.0.apk`** for the phone: open it there and allow the install when Android asks.
- **`Rouge-tv-2.0.apk`** for the TV: see [TCL / Google TV](#tcl--google-tv-one-time-setup) below, with this file in place of the one you'd build.

They aren't on the Play Store, so Android may warn about an unknown developer.

## Features

- **Browser that finds the video:**
  - Tabs, bookmarks, history, desktop mode and find-in-page.
  - A script in every frame (embedded players included) spots HLS/DASH/MP4 streams, even links without a file extension.
  - Each stream is labelled with quality, length and whether it's live. Pre-roll ads go to the bottom. Tap **Play**, or **Queue** for later.
- **Ad blocker:** about 78k ad/tracker domains (StevenBlack list, refreshed weekly), plus pop-up, pop-under, redirect and invisible-overlay blocking. Toggle it per site with the shield in the address bar.
- **Live streams:** LIVE badge, *Go live*, rewind within the live window, automatic recovery when the stream falls behind.
- **Remote** (tap the mini player):
  - seek, ±10 s, volume, playback speed
  - audio track, quality (Auto / fixed), subtitles on/off
  - subtitle size and timing
- **Subtitles:** pick a `.srt`/`.vtt` file, use one the browser found, or **Find subtitles** online through OpenSubtitles. Online search matches local files exactly by file hash.
- **Queue:** *Add to queue* and *Play next* on found videos, phone videos, history and shared links; drag to reorder. The queue lives on the TV, so it carries on without the phone, with a 10 s "Up next" countdown.
- **Playlists:** save a series under a name. Both apps remember which episodes were watched and carry on from the next one.
- **Home screen shelf (TV):** the companion home screen app (`com.gathin.tvhome`, signed with the same key) shows what to *continue*, the next episode of each playlist and *Up next*, with a still from each video, and plays one with a single press. No other app can read that list.
- **Series:** season and episode are read from the page's address (`protocol/Shows.kt`, no site-specific rules). Continue shows one entry per series, and *Rename* names every episode at once.
- **Names:** taken from the page's heading and title, without the site's own name and slogans (`protocol/PageNames.kt`). When a page never says more than which site it is, but its address has a public film number (IMDb or TMDB), Rouge asks [Wikidata](https://www.wikidata.org) for the name. It sends that number and nothing else.
- **History and resume:** everything you cast is listed in **History** with progress. Re-casting asks "Resume from 23:10?". Web videos re-open their page and start automatically, since stream links expire. *Clear history* also forgets how far you got, on the phone and on the TV; only videos in a playlist keep their place.

## Why it doesn't buffer

- **Direct play, never transcode.** The TV always gets the original video bytes.
  - **Web videos:** the TV pulls the stream straight from the website. The phone only hands over the link plus the `Referer` / `Origin` / `Cookie` / `User-Agent` headers the site expects. The phone isn't in the data path.
  - **Phone videos:** served over your LAN with HTTP Range requests, so seeking is instant and nothing is uploaded anywhere.
- **TV player tuning:**
  - Playback starts after 1.5 s of buffer, then fills up to 60 s ahead.
  - The buffer is capped to a third of the app's memory so 4K doesn't crash 2 GB TVs.
  - The TV's refresh rate switches to match the video, so 24p films don't judder.
  - FFmpeg audio decoders (DTS, TrueHD…) kick in only when the TV lacks hardware support. Video is never software-decoded.
- **Phone side:**
  - A low-latency Wi-Fi lock and wake lock stay on while casting, so throughput doesn't drop with the screen off.
  - The app warns you if the phone is on 2.4 GHz Wi-Fi.

## Network: same Wi-Fi or phone hotspot?

Both work for the TV app:

- **Same Wi-Fi router (phone and TV on one network):** the normal setup. 5 GHz is best.
- **TV connected to your phone's hotspot:** the phone and TV talk directly, which is great for large local 4K files. Web videos then use your mobile data, on the TV side.

The **Chromecast fallback** needs a shared Wi-Fi router; Google Cast generally doesn't work when the phone is the hotspot.

## Build

Requirements: Android SDK (platform 37, build-tools), JDK 17+. The Gradle wrapper is included.

```bash
# local.properties (not committed) must point at your SDK, e.g.
# sdk.dir=/opt/homebrew/share/android-commandlinetools

./gradlew :protocol:test        # unit tests: ranges, HLS rewriting, subtitles, stream detection
./gradlew assembleDebug         # builds both APKs
# phone/build/outputs/apk/debug/phone-debug.apk
# tv/build/outputs/apk/debug/tv-debug.apk
```

Or open the folder in Android Studio and run the `phone` / `tv` configurations.

Release builds (`assembleRelease`) are signed with this computer's debug key, `~/.android/debug.keystore`. Android only updates an installed app when the key is the same, so keep a copy of that file: with another key the old app has to be deleted first, history included. Never commit it.

## Install

### Phone

Connect the phone with USB debugging on, then:

```bash
adb install -r phone/build/outputs/apk/debug/phone-debug.apk
```

Allow notifications when asked; the notification holds the remote controls.

### TCL / Google TV (one-time setup)

1. On the TV, go to **Settings → System → About** and click **Android TV OS build** 7 times to enable Developer options.
2. Go to **Settings → System → Developer options** and turn on **USB debugging** (on some models also **Network debugging** / **Wireless debugging**).
3. Find the TV's IP under **Settings → Network & Internet**.
4. From your computer:

```bash
adb connect <tv-ip>:5555          # newer Google TV with "Wireless debugging": first `adb pair <ip>:<pair-port>` with the code on screen
                                  # (accept the "Allow USB debugging?" prompt on the TV)
adb -s <tv-ip>:5555 install -r tv/build/outputs/apk/debug/tv-debug.apk

# Let the TV app open itself when you cast (one time):
adb -s <tv-ip>:5555 shell appops set com.zerobuffer.cast.tv SYSTEM_ALERT_WINDOW allow
```

5. Open **Rouge** once from the TV's app list. It shows the TV's name and IP and starts listening.

Without the `appops` command everything still works, but you have to open Rouge on the TV yourself before casting. The TV home screen tells you if auto-open is off.

## Use

**Online subtitles (one-time):** create a free account on [opensubtitles.com](https://www.opensubtitles.com), open your profile → *API consumers*, create a key, and paste it into **Settings → Subtitles**. Your username and password are optional; logging in raises the daily download limit.

1. Open **Rouge** on the phone. The TV button at the top of **Watch** finds your TV automatically (green dot = connected) and remembers it.
2. Then either:
   - **Phone videos:** open **Library → Phone** and tap one, and it starts playing on the TV.
   - **Web videos:** type a link or search in **Browse**, or in Firefox tap **Share → Rouge**. Start the video on the page; when Rouge finds it, tap **Play**. The page's own player is paused automatically.
   - **Open with / Share** a video file from any app casts it right away.
3. Optional subtitles: the **Subtitles** button while a video plays, or **Find subtitles** in a video's "…" menu.
4. Control playback from the bar at the bottom, from the notification, or with the TV remote. The phone's volume keys change the TV volume.

If nothing is connected when you tap Play, the app waits and starts the video as soon as the TV app or a Chromecast connects.

## Troubleshooting

- **The phone can't find the TV.**
  - Open Rouge on the TV; it shows its IP.
  - Tap the TV button on the phone → enter that IP.
  - Some routers block device discovery ("AP / client isolation"); manual IP or the phone hotspot avoids that.
- **The TV doesn't open by itself when I cast:** run the `appops` command above.
- **Casting stops working after a TV reboot:** some Android versions don't allow apps to start at boot. Open Rouge once.
- **A website video fails ("bad http status" / 403):**
  - Play it in the in-app browser first so the app captures fresh cookies, then cast again.
  - Some links expire after a few minutes.
- **"Chromecast couldn't play this video":** the built-in Cast receiver doesn't support MKV, AC3/DTS audio or some codecs. Install the TV app for those.
- **Stutter on big local files:** put the phone on 5 GHz Wi-Fi or use the phone's hotspot.

## Limitations

- DRM-protected services (Netflix, Prime Video, Disney+…) can't be cast this way. Use their own TV apps.
- Videos that only exist as `blob:` media in the page with no fetchable manifest or segment URL can't be detected.
- The phone sends a queued web video when its turn comes. Links that expire quickly may need to be found again.
- Changing the subtitle timing makes the TV reload the video at the same spot (about a second of buffering).
- The TV receiver accepts commands from any device on your local network; there's no pairing yet. Only use it on networks you trust.

## How it fits together

```
phone/                                   tv/
  ui/            Compose screens           ReceiverService  foreground service: HTTP :8765 + mDNS, starts the player
  browser/       WebView stream sniffer    PlayerHub        the single ExoPlayer, status for the phone
  tv/            discovery, TV-app client, PlayerActivity   full-screen video, refresh-rate matching
                 Chromecast client, router HomeActivity     Continue, Up next, Playlists
  server/        media server :8766        BootReceiver     start at boot
                 (Range, Chromecast proxy, SRT→VTT)
protocol/        shared Kotlin: messages, Range parsing, HLS rewriter, SRT→VTT, stream collector (unit-tested)
```

| Endpoint | Where | Purpose |
| --- | --- | --- |
| `GET /ping`, `GET /status` | TV :8765 | Health check, current player state |
| `POST /play` | TV :8765 | `PlayRequest` JSON: url, mime, headers, subtitle |
| `POST /control` | TV :8765 | play / pause / toggle / seek / seekBy / stop / subtitles / volume / selectTrack / speed / subtitleSize / subtitleDelay / goLive / upNext |
| `GET/POST /queue`, `POST /playlists`, `GET /continue`, `/marks`, `/still/<name>` | TV :8765 | Queue, playlists, progress and pictures |
| `WS /events` | TV :8765 | Player status pushed every 500 ms |
| `GET /media/<id>/<name>` | Phone :8766 | Local file with Range support |
| `GET /proxy/<id>?u=<url>` | Phone :8766 | Web stream relay for Chromecast (adds headers + CORS, rewrites HLS) |
| `GET /sub/<id>.vtt[?offset=ms]` | Phone :8766 | Subtitle as WebVTT, optionally re-timed |

Phone ids are random; the phone serves only what you chose to cast.

### Quick receiver test without the phone

```bash
adb -s <tv-ip>:5555 forward tcp:8765 tcp:8765
curl -X POST localhost:8765/play -H 'Content-Type: application/json' \
  -d '{"title":"Test","url":"https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"}'
curl localhost:8765/status
```

## Manual test checklist (real phone + TV)

- [ ] Local MP4 from Gallery
- [ ] MKV with DTS or AC3 audio from Files
- [ ] Web HLS page shared from Firefox
- [ ] External `.srt` subtitle, toggled on/off from the phone
- [ ] Chromecast fallback with the TV app force-stopped
- [ ] TV connected to the phone's hotspot
- [ ] Phone screen off for 10+ minutes during a local movie
- [ ] Phone volume keys change the TV volume
- [ ] Stop from the TV remote hides the phone's remote bar
- [ ] A live stream: LIVE badge, rewind, *Go live*
- [ ] Audio track and quality switching from the phone remote
- [ ] Subtitle size and timing (±0.25 s) from the phone
- [ ] Find subtitles online for a local file (needs your OpenSubtitles key)
- [ ] Select two episodes → second starts after the "Up next" countdown
- [ ] Add to queue and Play next from a found video, a phone video, history and a shared link; drag to reorder
- [ ] Save a playlist, watch one episode, carry on from the next one on the TV
- [ ] Stop mid-movie, re-cast → "Resume from…" prompt; History shows progress
- [ ] Ad shield count on a site with ads; toggle it off/on for that site

## License

Copyright (C) 2026 MS-Teja

Rouge is free software under the [GNU General Public License v3.0](LICENSE): you may use, change and share it, as long as your version stays open under the same license. It comes without any warranty. As an additional permission, the phone app may be combined and shared with the Google Cast SDK.

Rouge includes work by others:

| What | Where | License |
| --- | --- | --- |
| [Jellyfin's FFmpeg decoder for Media3](https://github.com/jellyfin/jellyfin-androidx-media) | TV app | GPL-3.0 |
| [StevenBlack/hosts](https://github.com/StevenBlack/hosts) ad and tracker list | phone app | [MIT](licenses/StevenBlack-hosts-MIT.txt) |
| [Outfit](https://github.com/Outfitio/Outfit-Fonts) typeface | both apps | [SIL OFL 1.1](licenses/Outfit-OFL.txt) |
| AndroidX, Media3, Jetpack Compose, Kotlin, Ktor, OkHttp | both apps | Apache 2.0 |
| Google Cast SDK | phone app | [Android SDK License](https://developer.android.com/studio/terms) |

Only cast videos you have the right to watch.
