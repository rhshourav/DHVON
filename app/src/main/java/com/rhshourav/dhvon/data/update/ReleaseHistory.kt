// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.update

data class ReleaseEntry(
    val version: String,
    val newFeatures: List<String>,
    val bugFixes: List<String>,
)

/**
 * Shown in About → "What's New". Keep it in sync with CHANGES-v<version>.md in the repository root:
 * every new feature or bug fix gets a line in BOTH, before building.
 */
object ReleaseHistory {
    val entries: List<ReleaseEntry> = listOf(
        ReleaseEntry(
            version = "4.0.0",
            newFeatures = listOf(
                "Update checker: DHVON asks GitHub Releases for a newer version and shows an Update button in About",
                "What's New card in About lists every change of the installed version",
                "Video thumbnails are saved to disk, so Folder view shows them straight away and scrolls smoothly",
                "A loading spinner shows the moment you tap a video, until its first frame appears",
                "APK files are named DHVON-4.0.0-…",
                "File-type pills (FLAC, MP3, MKV, MP4, OPUS, WAV, AVI…) colour-coded by format family on list rows, grid cards and carousel cards",
                "Smart Resume and resume points: videos over 6 minutes pick up where you left off, also inside folder queues and playlists, while videos of 6 minutes or less always start at 0:00; long videos also keep their last 3 spots as one-tap chips on the player and in its settings, saved before an accidental restart or big step back, on pause, and when you leave or switch videos",
                "Auto Short Mix playlist (shorter than 10 minutes by default) pinned in Playlists with Play and Shuffle; the limit and the content type (all, audio, video) are set in Settings",
                "Blocked folders (Do Not Track): hide a folder with one tap in Folders and manage the list in Settings; blocked files stay out of the library, NEW badges and the Short Mix and leave no history, resume point or checkpoint",
                "Smart episode & natural sort (toggleable in Settings) for ep, EP, e.p, Episode, Session, and S01E02 naming variants",
                "Loud Mode for the phone speaker: 150 Hz high-pass, 2.5 kHz dialogue boost and soft-clip overdrive for movies in noisy places, with a speaker-only button at the bottom of the audio and video players; it switches itself off whenever headphones, USB or Bluetooth audio are connected",
                "Smarter Short Mix: only files of 35 seconds or more, and nothing from Camera, DCIM, screenshots, ringtones, WhatsApp, Telegram and other messaging apps, or hidden folders",
                "Privacy & Data Policy card in Settings",
                "First-launch responsibility disclaimer that has to be accepted before the app opens",
            ),
            bugFixes = listOf(
                "Fixed the accent colour picker snapping back to red when you drag the Hue bar",
                "Tapping the media notification now reopens the active player as you left it (music Now Playing, video, or video in audio mode) instead of the library",
                "Opening a video no longer waits on the main thread: the player opens at once, rapid re-opens cancel the earlier one, and a start that stalls for 4 seconds switches to the VLC engine",
            ),
        ),
    )
}
