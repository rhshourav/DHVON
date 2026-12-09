# DHVON 4.0.0

Version 4.0.0 (`versionCode` 5). Keep this file and `data/update/ReleaseHistory.kt` (the in-app "What's New" card) in sync: every new
feature or bug fix gets a line in both, before building.

## New Features

- **Update checker** — DHVON asks GitHub Releases (`rhshourav/dhvon`) whether a newer version exists. About shows **Update Available (vX.Y.Z)**
  with a release-notes preview; the button opens the release's `.apk` (or the release page when it has none). A "Check for updates" action
  appears when you're up to date or the check failed. One quiet check also runs at launch.
- **What's New card** in About lists the features and bug fixes of the installed version, straight from `ReleaseHistory`.
- **Saved video thumbnails** — Folder view shows 320 px JPEG thumbnails kept on disk (`filesDir/video_thumbs`), pre-saved in the background
  for every video in the opened folder, so rows and cards appear immediately and scrolling stays smooth.
- **Loading spinner** appears the moment a video is tapped and disappears on its first frame.
- **`DHVON-4.0.0-…` APK names** — debug and release builds are named `DHVON-<version>-<abi>-<buildType>.apk`
  (e.g. `DHVON-4.0.0-universal-release.apk`).
- **File-type pills** — a small colour-coded pill with the extension (`FLAC`, `MP3`, `MKV`, `MP4`, `OPUS`, `WAV`, `AVI`, …) on list rows,
  grid cards and carousel cards: lossless audio amber, lossy audio teal, modern video blue, legacy / broadcast video rose, other slate.
- **Smart Resume & 3-slot resume points** — videos longer than 6 minutes resume at their saved position (5 s in, at least 10 s before the
  end), also when picked from a folder queue or a playlist or reached by auto-advance / Next / Previous; videos of 6 minutes or less always
  start at 0:00. Long videos also keep their last three spots (`video_checkpoints`): saved before an accidental restart, a tap on 0:00 or a
  step back of more than 30 s, on pause, when you leave the player and when you switch videos. They show as one-tap `History` chips above the
  seek bar (for 6 seconds at the start of a long video if the controls are hidden) and under Quick settings → Resume points.
- **Auto Short Mix playlist** — a pinned smart playlist "Short Mix (< N min)" with an AUTO badge at the top of Playlists: Play, Shuffle, or open
  its track list; nothing is written to the playlists table. Settings → Auto short playlist sets the limit (3 / 5 / 10 / 15 / 20 / 30 min,
  default 10) and the content (all media / audio only / video only).
- **Blocked folders (Do Not Track)** — "Block & Hide Folder" in a folder's ⋮ menu (Folders tab) hides it in one tap; Settings → Blocked folders
  lists them with Unblock and an Add folder picker (a scanned folder, or Android's folder picker). Blocked files are left out of library scans,
  folders, search, NEW badges and the Short Mix, and no watch history, resume point, checkpoint, last-played entry or saved queue is kept for them.
- **Smart episode & natural sort (toggleable in Settings) for ep, EP, e.p, Episode, Session, and S01E02 naming variants** — file names compare in
  true number order, so `ep01 … ep09, ep10, ep11, ep12` no longer sort `ep01, ep10, ep11, ep12, ep02`. `ep`, `EP`, `e.p`, `e.p.`, `episode`, `episod`,
  `espsoid`, `eposide`, `session`, `season`, `S01E02`, `1x02`, `part`, `pt`, `chapter`, `ch` and `vol` are reduced to one form first, so different
  spellings interleave by number. Extensions (`.mp3`, `.m4a`, `.3gp`) never take part, and numbers of any length or with leading zeros are compared
  digit by digit (no parsing, no crash). Settings → Library → "Smart episode & natural sort" (on by default); off = plain A–Z. It orders the Name sort
  in folders, and because the queue is built from the displayed list, playback follows the same order.
- **Loud Mode (phone speaker)** — an optional overdrive for watching on the built-in speaker in noise, trading clarity for volume: 150 Hz one-pole
  high-pass (the speaker can't play it, and it frees headroom), +5.5 dB peaking boost at 2.5 kHz (Q 1.2) for dialogue, then `tanh` soft clipping
  and a hard clamp to the 16-bit range. A "Loud" button sits at the bottom of Now Playing, the video player and its audio mode, with a small pill
  "Loud Mode • Boosted volume at the expense of clarity" while it is on. It is shown only on the phone speaker at full media volume (see the next
  entry): a wired headset, USB DAC / headset, Bluetooth, LE Audio, HDMI or hearing aid switches it off (nothing overdriven can reach earphones) and
  the button disappears. Per session, like Lo-Fi. 16-bit PCM only; not applied on the VLC engine.
- **Loud button only at full volume, on the phone speaker** — the Loud button (Now Playing on phones and on tablets / PC, and the video player
  in portrait and landscape) is visible only while both hold at the same moment: media volume (`STREAM_MUSIC`) is at its maximum,
  and audio goes to the built-in speaker alone — no wired headset / headphones / line out, USB DAC / headset / accessory (or active USB DAC session),
  Bluetooth A2DP / SCO / LE Audio / hearing aid, HDMI, dock, and on Android 13+ Android's own media route must be the speaker (which also rules out
  casting and mirroring). The video player's 100–150 % boost gesture keeps the system volume pinned at maximum, so it counts as full volume.
  **Auto-off safety rule:** if Loud is on and the volume drops below maximum (Volume Down) or headphones, earbuds or a USB DAC connect, Loud is
  switched off immediately, at the same moment its button hides — it can never stay armed behind a hidden button, and it does not come back on
  its own when the conditions return (the button reappears off; tap it again). The button fades and expands / shrinks in and out, and hiding it
  moves nothing next to it: the portrait video row keeps a fixed-width slot for Lock + Loud, the phone Now Playing layout lets its spacer absorb
  the space, and the tablet / PC layout reserves the button's slot.
- **Smarter Short Mix** — files shorter than 35 seconds, and anything under Camera, DCIM, Screenshots, ScreenRecorder / Screen Recordings,
  Ringtones, Notifications, Alarms, UI, WhatsApp (and "WhatsApp Audio / Voice Notes / Video"), imo, Telegram, Messenger, Viber, Snapchat, TikTok,
  `Android/data`, `Android/media` or any folder starting with `.`, are left out. Folders are matched by whole path segment, never by substring.
  Folders and the library still list those files.
- **Privacy & Data Policy card** in Settings: free, no ads or subscriptions; no collection, storage, tracking or transmission of personal data,
  analytics, crash logs or playback history; everything on-device. It also names the one network request, the update check.
- **First-launch disclaimer** — a blocking dialog ("User Responsibility Disclaimer") before the app opens: "I Understand & Agree" is remembered,
  "Exit" closes the app. Existing installs see it once after updating.
- **Adaptive Phone, Tablet & PC workspace layouts** — DHVON adapts to window width across three form factors: Phone (bottom navigation bar),
  Tablet (left navigation rail and side-by-side split-pane browsing), and PC/desktop (224 dp navigation sidebar, split-pane browsing, a toggleable
  320 dp live Equalizer inspector panel, and `Ctrl+F` / `Ctrl+E` / `Ctrl+,` / `Esc` keyboard shortcuts). Playlists open in a two-pane master-detail
  view on Tablet and PC, and Settings → Appearance → **Interface layout** (`Auto`, `Phone`, `Tablet`, `PC`) lets you force any layout mode.

## Bug Fixes

- **Accent colour picker snapped back to red** when the Hue bar was dragged after picking a colour. The picker's hue was re-derived from the RGB
  value on every commit (RGB has no hue for white, black and greys), and its gesture handlers kept writing to state that had already been
  replaced. Hue, saturation and value are now independent state that is only re-synced from outside changes, and the handlers always use the
  latest callbacks.
- **Media notification tap landed on the library.** It now reopens the active player as you left it: the music Now Playing screen for music, or
  the video screen in whichever mode it was in (video or audio mode), without restarting the file.
- **Back from the player left the app.** After opening DHVON from the media notification, the Quick Settings media card, the lock screen or a
  widget, Back (or the ← arrow) dropped you on the launcher instead of in DHVON. Two causes: the video screen had a task of its own
  (`taskAffinity=""`), so nothing of DHVON could ever sit beneath it, and Now Playing's Back only ever led to a bare Home. The video screen now
  shares the app's task, and when it is the bottom of that task every way out of it (← arrow, audio-mode close, the error card's Close, the
  Back gesture) first starts the main screen underneath it, so Back lands on Home → the playlist or folder the queue was started from. A freshly
  started main screen opened from the notification builds that same stack behind Now Playing, and if Now Playing ever has nothing behind it,
  Back rebuilds the stack instead of closing the app. "Open with" from a file manager still goes back to the file manager when DHVON was not
  already running; when it was, Back lands in DHVON.
- **Videos hung the app on open.** The video screen now opens immediately; the queue is prepared right behind it, the queue items are built off
  the main thread, "Open with" file lookups and LibVLC session creation run on `Dispatchers.IO`, and rapid re-opens cancel the earlier open.
  A video that is still idle or buffering with no picture after 4 seconds is handed to the VLC engine (or ends with a short notice) instead of
  hanging.
- **Shuffling a mixed or video playlist opened the music Now Playing screen.** Tapping Shuffle inside a playlist unconditionally navigated to
  `NowPlayingScreen` even when the shuffled queue started with a video. Playlist playback now checks `playback.surface` (`PlayerSurface.MUSIC`),
  opening the video screen directly for videos and Now Playing only for audio.

## Performance & Build

- `versionCode` 4 → 5, `versionName` 3.5.0 → 4.0.0; `base { archivesName }` produces the `DHVON-4.0.0-…` file names.
- `INTERNET` permission added — used only for the GitHub release check.
- Thumbnail generation is limited to three concurrent decodes; files are written atomically (`.tmp` + rename); keys are
  `SHA-256("<uri>_<dateModified>")`, so an edited file gets a new thumbnail.
- Video taps pass only the file's URI and title in the Intent; the queue stays in `PlaybackController`.
- Room schema 3 → 4: new `video_checkpoints` table through an explicit, non-destructive migration.
- "Continue watching" on Home lists only videos longer than 6 minutes (shorter ones always restart), matching smart resume.
- The playback recorder no longer saves a position within the first 2 s of a video, so skipping to a video can't erase its resume point.
- `VideoPlayerActivity` lost `taskAffinity=""` and gained `parentActivityName=".MainActivity"`; it stays `singleTask`, so the notification still
  brings the existing player forward with its state intact. Recents now shows one DHVON card instead of two.
- Every outside entry into the player (media notification, Quick Settings / lock-screen media card, widgets) builds its intent in one place:
  `buildPlayerEntryIntent` / `buildPlayerPendingIntent` in `DhvonPlaybackService.kt`. Use them for any widget.
- `PlaybackUiState` carries `sourcePlaylistId` / `sourceFolderPath`, the playlist or folder the current queue was started from. They are set by
  `playMixed` / `playOrdered` (`playlistId`, `folderContext`) and `playFrom` / `playAudio` / `playVideo` (`folderContext`), and are null for
  queues started from Home, Search, "Open with" or a restored session.
- `SpeakerOutputMonitor` exposes `isLoudControlEligible` (speaker-only AND `getStreamVolume(STREAM_MUSIC) >= getStreamMaxVolume(STREAM_MUSIC)`) beside
  `userLoudModeEnabled` and `isExternalAudioConnected`, and owns the auto-off rule; the screens only read it. Volume is followed through the
  `android.media.VOLUME_CHANGED_ACTION` broadcast (registered in `start()`, removed in `stop()`, no permission), with a 500 ms watchdog that runs only
  while Loud is on, because that broadcast is not part of the public SDK. Device changes re-check once more after 600 ms, when Android has settled
  the route. `setLoudModeEnabled(true)` re-reads the state first and refuses unless eligible. It now also injects `UsbDacManager` and
  `@ApplicationScope CoroutineScope` (both already Hilt-provided; `AppModule` is unchanged).
- `LoudModeBottomControl` / `LoudModeCornerButton` animate their own visibility (fade + expand / shrink); `isSpeakerMode` keeps its name and now means
  "eligible". `LoudModeBottomControl` gained `reserveSpace`, and `LoudControlResumeSync` re-reads route and volume whenever a screen resumes.
- `ProvideAdaptiveLayout` and `SplitMasterDetail` drive responsive breakpoints and two-pane layouts from a single `LocalAdaptiveLayout`
  composition local, backed by `LayoutPreferences` (`SharedPreferences`) for zero-flash layout mode overrides.

## Files Modified

- `app/build.gradle.kts`
- `app/src/main/AndroidManifest.xml`
- `…/MainActivity.kt`
- `…/VideoPlayerActivity.kt`
- `…/player/DhvonPlaybackService.kt`
- `…/player/PlaybackController.kt`
- `…/ui/RootViewModel.kt`
- `…/ui/nav/DhvonNav.kt`
- `…/ui/components/ColorPicker.kt`
- `…/ui/components/Common.kt`
- `…/ui/screens/AboutScreen.kt`
- `…/ui/screens/FolderBrowserScreen.kt`
- `…/ui/screens/SettingsScreen.kt`
- `…/ui/screens/video/VideoPlayerScreen.kt`
- `…/ui/screens/video/VideoPlayerViewModel.kt`
- `…/ui/screens/video/LibVlcFallbackPlayer.kt`
- `…/data/local/Database.kt`
- `…/di/AppModule.kt`
- `…/data/settings/SettingsRepository.kt`
- `…/data/user/UserDataRepository.kt`
- `…/data/media/MediaRepository.kt`
- `…/ui/screens/PlaylistsScreen.kt`
- `…/ui/screens/LibraryScreen.kt`
- `…/ui/screens/video/VideoQuickSettings.kt`
- `…/player/PlayerHolder.kt`
- `…/player/AudioEffectsController.kt`
- `…/ui/screens/MusicPlayerScreen.kt`
- `…/ui/screens/video/VideoAudioMode.kt`

New files:

- `CHANGES-v4.0.0.md`
- `…/data/update/AppUpdateChecker.kt`
- `…/data/update/ReleaseHistory.kt`
- `…/data/media/ThumbnailCache.kt`
- `…/data/media/SmartMediaComparator.kt`
- `…/data/media/PlaylistMediaFilter.kt`
- `…/player/OverdriveLoudnessProcessor.kt`
- `…/player/SpeakerOutputMonitor.kt`
- `…/ui/components/LoudModeBottomControl.kt`
- `…/ui/components/PrivacyNotesSection.kt`
- `…/ui/components/FirstLaunchDisclaimerDialog.kt`
- `…/ui/components/SplitMasterDetail.kt`
- `…/ui/layout/AdaptiveLayout.kt`
- `…/ui/layout/LayoutPreferences.kt`