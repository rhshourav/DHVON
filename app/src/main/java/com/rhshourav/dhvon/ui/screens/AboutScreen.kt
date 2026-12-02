// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.rhshourav.dhvon.BuildConfig
import com.rhshourav.dhvon.data.update.AppUpdateChecker
import com.rhshourav.dhvon.data.update.ReleaseEntry
import com.rhshourav.dhvon.data.update.ReleaseHistory
import com.rhshourav.dhvon.data.update.UpdateState
import com.rhshourav.dhvon.ui.components.DhvonLogo
import com.rhshourav.dhvon.ui.components.WaveGlow
import com.rhshourav.dhvon.ui.theme.LocalDhvon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AboutViewModel @Inject constructor(private val checker: AppUpdateChecker) : ViewModel() {
    val state: StateFlow<UpdateState> = checker.state
    fun check(force: Boolean) { viewModelScope.launch { checker.checkForUpdates(force) } }
}

@Composable
fun AboutScreen(onBack: () -> Unit, vm: AboutViewModel = hiltViewModel()) {
    val p = LocalDhvon.current
    val ctx = LocalContext.current
    val update by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.check(force = false) }
    val whatsNew = remember { ReleaseHistory.entries.firstOrNull { it.version == BuildConfig.VERSION_NAME } ?: ReleaseHistory.entries.firstOrNull() }
    Box(Modifier.fillMaxSize().background(p.background)) {
        WaveGlow(Modifier.fillMaxWidth().height(260.dp).align(Alignment.BottomCenter))
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = p.textPrimary) }
                Text("About DHVON", color = p.textPrimary, style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(16.dp))
                DhvonLogo(height = 96.dp)
                Spacer(Modifier.height(16.dp))
                Text("DHVON", color = p.textPrimary, style = MaterialTheme.typography.headlineMedium, letterSpacing = androidx.compose.ui.unit.TextUnit(6f, androidx.compose.ui.unit.TextUnitType.Sp))
                Text("Every Sound. Every Frame.", color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Text("Version ${BuildConfig.VERSION_NAME}", color = p.textSecondary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(16.dp))
                UpdateSection(
                    update, onCheck = { vm.check(force = true) },
                    onOpen = { url -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } },
                )
                Spacer(Modifier.height(24.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Created by", color = p.textSecondary, style = MaterialTheme.typography.labelMedium)
                    Text(BuildConfig.AUTHOR, color = p.textPrimary, style = MaterialTheme.typography.titleLarge)
                    Text("An offline-first, ad-free video and music player — no accounts, no tracking, no ads.", color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, BuildConfig.REPO_URL.toUri())) },
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = Color.White),
                ) { Text("github.com/${BuildConfig.AUTHOR}/DHVON") }
                Spacer(Modifier.height(24.dp))
                if (whatsNew != null) {
                    WhatsNewCard(whatsNew)
                    Spacer(Modifier.height(24.dp))
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Open-source credits", color = p.textPrimary, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "AndroidX Media3 / ExoPlayer · Jellyfin FFmpeg decoder for Media3 · LibVLC by VideoLAN (LGPL-2.1+, software video fallback) · Jetpack Compose · Hilt · Room · Coil · " +
                            "Calvin Reorderable.\n\nLicensed GPL-3.0-or-later (required by the bundled FFmpeg decoder). " +
                            "Source code is available at the link above.",
                        color = p.textSecondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Start,
                    )
                }
            }
        }
    }
}

/** Update result: a prominent button when a newer release exists, otherwise the current status and a manual "Check for updates". */
@Composable
private fun UpdateSection(state: UpdateState, onCheck: () -> Unit, onOpen: (String) -> Unit) {
    val p = LocalDhvon.current
    when (state) {
        is UpdateState.Available -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { onOpen(state.info.apkDownloadUrl ?: state.info.releaseUrl) },
                modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = Color.White),
            ) { Text("Update Available (v${state.info.latestVersion})") }
            if (state.info.releaseNotes.isNotBlank()) {
                Text(state.info.releaseNotes, color = p.textSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
        }
        UpdateState.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = p.textSecondary, strokeWidth = 2.dp)
            Text("Checking for updates…", color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            when (state) {
                UpdateState.UpToDate -> Text("You're on the latest version", color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
                is UpdateState.Error -> Text("Couldn't check for updates (${state.message})", color = p.textSecondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                else -> Unit
            }
            TextButton(onCheck) { Text("Check for updates", color = p.accent) }
        }
    }
}

/** The installed version's changes, split into new features and bug fixes (data: ReleaseHistory). */
@Composable
private fun WhatsNewCard(entry: ReleaseEntry) {
    val p = LocalDhvon.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("What's New in ${entry.version}", color = p.textPrimary, style = MaterialTheme.typography.titleSmall)
        ChangeGroup("New features", entry.newFeatures, p.accent)
        ChangeGroup("Bug fixes", entry.bugFixes, p.accentSecondary)
    }
}

@Composable
private fun ChangeGroup(label: String, items: List<String>, badge: Color) {
    if (items.isEmpty()) return
    val p = LocalDhvon.current
    Text(
        label.uppercase(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
        modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(badge).padding(horizontal = 8.dp, vertical = 2.dp),
    )
    items.forEach { line ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("•", color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
            Text(line, color = p.textSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }
    }
}
