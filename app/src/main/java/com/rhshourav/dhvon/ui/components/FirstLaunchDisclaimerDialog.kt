// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.rhshourav.dhvon.ui.theme.LocalDhvon

/**
 * Whether the first-launch notice was accepted. SharedPreferences on purpose: it is read synchronously, so a returning user never sees the
 * app (or the dialog) flash before the answer is known — DataStore would only answer a moment after the first frame.
 * The key carries a version, so a changed notice can be shown again by bumping it.
 */
object DisclaimerPreferences {
    private const val PREFS_NAME = "app_legal_prefs"
    private const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted_v1"

    fun isAccepted(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_DISCLAIMER_ACCEPTED, false)

    fun setAccepted(context: Context, accepted: Boolean = true) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, accepted).apply()
    }
}

/** Compose's LocalContext is often a ContextWrapper around the Activity, so a plain `as? Activity` can come back null. */
private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Blocking, non-dismissible: no back press, no tap outside. "I Understand & Agree" remembers the answer and continues;
 * "Exit" closes every DHVON screen (finishAffinity) — the notice is asked again next launch.
 */
@Composable
fun FirstLaunchDisclaimerDialog(onAccepted: () -> Unit) {
    val context = LocalContext.current
    val p = LocalDhvon.current

    AlertDialog(
        onDismissRequest = { /* not dismissible: the user has to choose */ },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = p.card, titleContentColor = p.textPrimary, textContentColor = p.textSecondary,
        title = { Text("User Responsibility Disclaimer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "This application is strictly an offline media player tool. You are solely responsible for the media files you choose to keep, view, or listen to on your device.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "If you watch, listen to, or engage with any obscene, vulgar, or sinful content using this app, the developer is not responsible, and you cannot hold the developer accountable or blame me in this life or in the afterlife.",
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { DisclaimerPreferences.setAccepted(context, true); onAccepted() },
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = Color.White),
            ) { Text("I Understand & Agree") }
        },
        dismissButton = {
            OutlinedButton(onClick = { context.findActivity()?.finishAffinity() }) { Text("Exit", color = p.textPrimary) }
        },
    )
}
