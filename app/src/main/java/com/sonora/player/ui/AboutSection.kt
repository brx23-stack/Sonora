package com.sonora.player.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private const val PROFILE = "https://github.com/brx23-stack"
private const val REPO = "$PROFILE/Sonora"
private const val DOWNLOAD = "$REPO/releases/tag/latest"

/** Version, the project's GitHub page and a way to pass the app on. */
@Composable
internal fun AboutSection() {
    val context = LocalContext.current
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull().orEmpty()

    Spacer(Modifier.height(24.dp))
    Text("About", color = Sonora.colors.accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
    Text(
        "Sonora $version • Free and open source (GPL-3.0)",
        color = Sonora.colors.textSecondary,
        style = MaterialTheme.typography.bodySmall
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { open(context, REPO) }) { Text("View on GitHub") }
        OutlinedButton(onClick = {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "Try Sonora, my offline music player: $DOWNLOAD")
            context.startActivity(Intent.createChooser(send, "Share Sonora"))
        }) { Text("Share Sonora") }
    }
    TextButton(onClick = { open(context, PROFILE) }) { Text("Made by brx23-stack") }
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Toast.makeText(context, "No browser to open that with", Toast.LENGTH_SHORT).show() }
}
