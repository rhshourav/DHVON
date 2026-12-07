// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.media

import java.util.Locale

/**
 * Which files an auto-generated playlist (the Short Mix) may contain: at least 35 seconds long, and not from camera / screen-capture,
 * system-sound, messaging-app or hidden folders. The library itself is NOT filtered by this — those folders stay browsable under Folders.
 *
 * Folders are matched by whole path segments, never by substring ("Guitar", "Quiet" or "Primo" are not "ui" or "imo"), and only the
 * directory part of a path is looked at, so a song called "Imo Remix.mp3" is not mistaken for the imo app's folder.
 * Also matches the extra-folder form the library uses ("saf:Movies/Camera").
 */
object PlaylistMediaFilter {

    const val MIN_PLAYLIST_DURATION_MS = 35_000L // 35 seconds

    val EXCLUDED_FOLDER_KEYWORDS = setOf(
        // Camera & screen captures
        "camera", "dcim", "screenshots", "screenrecorder", "screen recordings",
        // System & alert sounds
        "ringtones", "notifications", "alarms", "ui",
        // Messaging & social apps (also "WhatsApp Audio", "WhatsApp Voice Notes", "WhatsApp Video", "Telegram Video" …)
        "whatsapp", "imo", "telegram", "messenger", "viber", "snapchat", "tiktok",
        // System / cache directories
        "android/data", "android/media", ".thumbnails",
    )

    /**
     * [durationMs] null or under 35 s → false. The three path arguments are FOLDER paths (a MediaStore RELATIVE_PATH, the folder of a file's
     * DATA path, the bucket name) — pass any that are known; a file whose folders are all unknown is eligible.
     */
    fun isEligibleForAutoPlaylist(
        durationMs: Long?,
        relativePath: String?,
        dataPath: String?,
        bucketDisplayName: String? = null,
    ): Boolean {
        if (durationMs == null || durationMs < MIN_PLAYLIST_DURATION_MS) return false

        val segments = listOfNotNull(relativePath, dataPath, bucketDisplayName)
            .joinToString("/")
            .replace('\\', '/')
            .replace("saf:", "")
            .lowercase(Locale.ROOT)
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.isEmpty()) return true

        // a hidden directory anywhere in the path (".thumbnails", ".trash", ".cache" …)
        if (segments.any { it.startsWith(".") }) return false

        val padded = "/" + segments.joinToString("/") + "/"
        return EXCLUDED_FOLDER_KEYWORDS.none { keyword ->
            if ('/' in keyword) {
                padded.contains("/$keyword/")        // "android/data": consecutive segments, not "android/database"
            } else {
                segments.any { it == keyword || it.startsWith("$keyword ") || it.endsWith(" $keyword") }
            }
        }
    }
}
