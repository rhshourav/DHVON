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

## Bug Fixes

- **Accent colour picker snapped back to red** when the Hue bar was dragged after picking a colour. The picker's hue was re-derived from the RGB
  value on every commit (RGB has no hue for white, black and greys), and its gesture handlers kept writing to state that had already been
  replaced. Hue, saturation and value are now independent state that is only re-synced from outside changes, and the handlers always use the
  latest callbacks.
- **Media notification tap landed on the library.** It now reopens the active player as you left it: the music Now Playing screen for music, or
  the video screen in whichever mode it was in (video or audio mode), without restarting the file.
- **Videos hung the app on open.** The video screen now opens immediately; the queue is prepared right behind it, the queue items are built off
  the main thread, "Open with" file lookups and LibVLC session creation run on `Dispatchers.IO`, and rapid re-opens cancel the earlier open.
  A video that is still idle or buffering with no picture after 4 seconds is handed to the VLC engine (or ends with a short notice) instead of
  hanging.

## Performance & Build

- `versionCode` 4 → 5, `versionName` 3.5.0 → 4.0.0; `base { archivesName }` produces the `DHVON-4.0.0-…` file names.
- `INTERNET` permission added — used only for the GitHub release check.
- Thumbnail generation is limited to three concurrent decodes; files are written atomically (`.tmp` + rename); keys are
  `SHA-256("<uri>_<dateModified>")`, so an edited file gets a new thumbnail.
- Video taps pass only the file's URI and title in the Intent; the queue stays in `PlaybackController`.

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

New files:

- `CHANGES-v4.0.0.md`
- `…/data/update/AppUpdateChecker.kt`
- `…/data/update/ReleaseHistory.kt`
- `…/data/media/ThumbnailCache.kt`
