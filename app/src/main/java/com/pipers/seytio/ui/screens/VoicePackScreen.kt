package com.pipers.seytio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pipers.seytio.BuildConfig
import com.pipers.seytio.data.SeytioManifest
import com.pipers.seytio.data.SeytioVoiceManager
import com.pipers.seytio.ui.components.LiquidGlassSurface
import com.pipers.seytio.ui.theme.SeytioColors
import kotlinx.coroutines.launch

@Composable
fun VoicePackScreen(
    voiceManager: SeytioVoiceManager,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var owner by remember { mutableStateOf(BuildConfig.GITHUB_OWNER) }
    var repo by remember { mutableStateOf(BuildConfig.GITHUB_REPO) }
    var manifest by remember { mutableStateOf<SeytioManifest?>(voiceManager.loadLocalManifest()) }
    var status by remember { mutableStateOf("Connected to personal GitHub Voice/samples/ only.") }
    var progress by remember { mutableIntStateOf(0) }
    var downloading by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SeytioColors.Canvas)
            .statusBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = SeytioColors.TextPrimary)
            }
            Text(
                text = "Personal Hindi Voice Pack",
                style = MaterialTheme.typography.headlineMedium,
                color = SeytioColors.TextPrimary
            )
        }

        LiquidGlassSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = owner,
                    onValueChange = { owner = it },
                    label = { Text("GitHub Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = repo,
                    onValueChange = { repo = it },
                    label = { Text("Repository Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = SeytioColors.TextSecondary
                )
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = SeytioColors.AccentBlue
                    )
                }
                Button(
                    enabled = !downloading,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    onClick = {
                        scope.launch {
                            downloading = true
                            voiceManager.downloadAndSetupPersonalVoices(owner.trim(), repo.trim()) { pct, msg ->
                                progress = pct
                                status = msg
                            }.onSuccess { loaded ->
                                manifest = loaded
                            }.onFailure { err ->
                                status = err.message ?: "Failed to sync voices."
                            }
                            downloading = false
                        }
                    }
                ) {
                    Text("Download & Auto-Setup Offline Voices")
                }
            }
        }

        val voices = manifest?.voices.orEmpty()
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(voices, key = { it.id }) { voice ->
                LiquidGlassSurface(cornerRadius = 18.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(voice.displayName, style = MaterialTheme.typography.titleMedium, color = SeytioColors.TextPrimary)
                            Text(
                                "${voice.role.uppercase()} · ${voice.pitchHz.toInt()} Hz · Hindi Offline",
                                style = MaterialTheme.typography.labelMedium,
                                color = SeytioColors.TextSecondary
                            )
                        }
                        Text("Ready", color = SeytioColors.ReadyEmerald, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
