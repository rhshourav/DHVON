// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.update

import com.rhshourav.dhvon.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateInfo(
    val latestVersion: String,
    val releaseUrl: String,
    val apkDownloadUrl: String?,
    val releaseNotes: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Error(val message: String) : UpdateState
}

/**
 * Asks GitHub for the latest release of DHVON and compares its tag with [BuildConfig.VERSION_NAME].
 * The only network use in the app: one anonymous GET, no account, nothing about the user or the library is sent.
 */
@Singleton
class AppUpdateChecker @Inject constructor() {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** Without [force] a check that is already running, or a newer version that is already known, is not repeated. */
    suspend fun checkForUpdates(force: Boolean = false) {
        if (!force && (_state.value is UpdateState.Checking || _state.value is UpdateState.Available)) return
        _state.value = UpdateState.Checking
        try {
            _state.value = withContext(Dispatchers.IO) {
                runCatching { fetchLatest() }.getOrElse { UpdateState.Error(it.message ?: "Unable to check for updates") }
            }
        } catch (e: CancellationException) {
            _state.value = UpdateState.Idle          // the caller went away mid-check: don't leave "Checking" behind forever
            throw e
        }
    }

    /** Blocking; always called on Dispatchers.IO. */
    private fun fetchLatest(): UpdateState {
        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "DHVON-Android/${BuildConfig.VERSION_NAME}")
            connectTimeout = 8_000
            readTimeout = 8_000
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("GitHub returned HTTP $code")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val remoteVersion = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
            val releaseUrl = json.optString("html_url").takeIf { it.isNotBlank() } ?: FALLBACK_RELEASE_URL
            val notes = json.optString("body").trim()

            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                        if (apkUrl != null) break
                    }
                }
            }

            return if (isNewerVersion(remoteVersion, BuildConfig.VERSION_NAME)) {
                UpdateState.Available(UpdateInfo(remoteVersion, releaseUrl, apkUrl, notes))
            } else {
                UpdateState.UpToDate
            }
        } finally {
            conn.disconnect()
        }
    }

    /** "4.1.0" > "4.0.0"; a pre-release suffix ("-beta") is ignored; a tag that isn't a version number is never "newer". */
    private fun isNewerVersion(remote: String, current: String): Boolean {
        val r = remote.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val c = current.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(r.size, c.size)) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private companion object {
        const val API_URL = "https://api.github.com/repos/rhshourav/dhvon/releases/latest"
        const val FALLBACK_RELEASE_URL = "https://github.com/rhshourav/dhvon/releases/latest"
    }
}
