// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rhshourav.dhvon.ui.theme.LocalDhvon

/**
 * "Privacy & Data Policy" card (Settings). The last point is deliberate: the About-screen update check is the one thing in the app that
 * touches the internet, so the card says so instead of claiming something that isn't true.
 */
@Composable
fun PrivacyNotesSection(modifier: Modifier = Modifier) {
    val p = LocalDhvon.current
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Privacy & Data Policy", color = p.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        PrivacyPoint(
            "100% Free & Offline",
            "This app is completely free to use—no ads, no subscriptions, and no hidden paywalls. Everything works without an internet connection.",
        )
        PrivacyPoint(
            "Zero Data Collection",
            "This app does not collect, store, track, share, or transmit any personal data, usage analytics, crash logs, or playback history whatsoever.",
        )
        PrivacyPoint(
            "Strictly On-Device",
            "All media scanning, auto-playlists, and audio processing run locally on your device.",
        )
        PrivacyPoint(
            "The one exception: update check",
            "The app can ask GitHub whether a newer version exists. That request names only the app's own version — nothing about you, your files or what you play " +
                "(like any web request, it shows your IP address to GitHub).",
        )
    }
}

@Composable
private fun PrivacyPoint(title: String, body: String) {
    val p = LocalDhvon.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("• $title", color = p.textPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(body, color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
    }
}
