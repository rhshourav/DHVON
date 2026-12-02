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
            ),
            bugFixes = listOf(
                "Fixed the accent colour picker snapping back to red when you drag the Hue bar",
                "Tapping the media notification now reopens the active player as you left it (music Now Playing, video, or video in audio mode) instead of the library",
                "Opening a video no longer waits on the main thread: the player opens at once, rapid re-opens cancel the earlier one, and a start that stalls for 4 seconds switches to the VLC engine",
            ),
        ),
    )
}
