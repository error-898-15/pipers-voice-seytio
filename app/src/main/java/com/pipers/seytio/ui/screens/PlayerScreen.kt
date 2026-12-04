package com.pipers.seytio.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.pipers.seytio.data.GalleryVideoItem
import com.pipers.seytio.data.SeytioVoiceManager
import com.pipers.seytio.engine.AudioAnalysisResult
import com.pipers.seytio.engine.AudioAnalyzer
import com.pipers.seytio.engine.FastVideoDubPipeline
import com.pipers.seytio.ui.components.LiquidGlassSurface
import com.pipers.seytio.ui.theme.SeytioColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    video: GalleryVideoItem,
    voiceManager: SeytioVoiceManager,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeUri by remember { mutableStateOf<Uri>(video.uri) }
    var isDubbedPlaying by remember { mutableStateOf(false) }
    var dubbedUri by remember { mutableStateOf<Uri?>(null) }
    var isFirstLoad by remember { mutableStateOf(true) }
    var resetToStart by remember { mutableStateOf(false) }

    var showDubSheet by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(video.durationMs.coerceAtLeast(1L)) }

    var analysisResult by remember { mutableStateOf<AudioAnalysisResult?>(null) }
    var progressPercent by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf("Tap Auto Detect Audio to transcribe speech & translate to Hindi.") }
    var busy by remember { mutableStateOf(false) }
    var voicesReady by remember { mutableStateOf(voiceManager.isInstalledOffline()) }
    var loudnessBoost by remember { mutableFloatStateOf(1.55f) }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(video.uri))
            prepare()
            volume = 1.0f
            playWhenReady = true
        }
    }

    LaunchedEffect(activeUri) {
        if (isFirstLoad) {
            isFirstLoad = false
            return@LaunchedEffect
        }
        val targetPos = if (resetToStart) 0L else exoPlayer.currentPosition
        resetToStart = false
        exoPlayer.setMediaItem(MediaItem.fromUri(activeUri))
        exoPlayer.prepare()
        exoPlayer.seekTo(targetPos)
        exoPlayer.volume = 1.0f
        exoPlayer.playWhenReady = true
    }

    LaunchedEffect(exoPlayer) {
        while (true) {
            positionMs = exoPlayer.currentPosition
            if (exoPlayer.duration > 0) durationMs = exoPlayer.duration
            isPlaying = exoPlayer.isPlaying
            delay(250)
        }
    }

    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Top Liquid Glass Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(16.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassSurface(
                cornerRadius = 18.dp,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = if (dubbedUri != null) 10.dp else 0.dp)
                    .clickable { onBack() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = video.title,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            if (dubbedUri != null) {
                LiquidGlassSurface(
                    cornerRadius = 18.dp,
                    modifier = Modifier.clickable {
                        isDubbedPlaying = !isDubbedPlaying
                        activeUri = if (isDubbedPlaying) dubbedUri!! else video.uri
                    }
                ) {
                    Text(
                        text = if (isDubbedPlaying) "Hindi Dub" else "Original",
                        color = SeytioColors.AccentIce,
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Bottom Liquid Glass Player Controls + Dub Audio trigger
        LiquidGlassSurface(
            cornerRadius = 28.dp,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp)
                .align(Alignment.BottomCenter)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Slider(
                    value = positionMs.toFloat(),
                    onValueChange = { exoPlayer.seekTo(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = SeytioColors.AccentBlue
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { exoPlayer.seekTo((positionMs - 10_000L).coerceAtLeast(0L)) }) {
                            Icon(Icons.Rounded.Replay10, "Back 10s", tint = Color.White)
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(SeytioColors.AccentBlue)
                                .clickable {
                                    if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play Pause",
                                tint = Color.White
                            )
                        }
                        IconButton(onClick = { exoPlayer.seekTo((positionMs + 10_000L).coerceAtMost(durationMs)) }) {
                            Icon(Icons.Rounded.Forward10, "Forward 10s", tint = Color.White)
                        }
                    }

                    Button(
                        onClick = { showDubSheet = true },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SeytioColors.AccentBlue)
                    ) {
                        Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Dub Audio")
                    }
                }
            }
        }
    }

    if (showDubSheet) {
        ModalBottomSheet(
            onDismissRequest = { if (!busy) showDubSheet = false },
            containerColor = Color(0xFF141821),
            contentColor = SeytioColors.TextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Pipers Voice Seytio — Offline Hindi Dub",
                    style = MaterialTheme.typography.titleMedium
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 120.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SeytioColors.TextSecondary
                    )
                }

                if (busy) {
                    LinearProgressIndicator(
                        progress = { progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = SeytioColors.AccentBlue
                    )
                }

                // Step 1: Auto Detect Audio + Offline Speech-to-Text + Offline Hindi Translation
                Button(
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    onClick = {
                        scope.launch {
                            busy = true
                            runCatching {
                                val analyzer = AudioAnalyzer(context, voiceManager)
                                analyzer.detectAudioAndDiarize(video.uri) { pct, msg ->
                                    progressPercent = pct
                                    statusMessage = msg
                                }
                            }.onSuccess { result ->
                                analysisResult = result
                                val preview = result.segments.firstOrNull()?.hindiText?.take(48).orEmpty()
                                val previewSuffix = if (preview.isNotBlank()) " · Hindi: $preview" else ""
                                statusMessage = "Detected ${result.detectedSourceLang.uppercase()} · ${result.segments.size} lines (${result.femaleSegments} Female, ${result.maleSegments} Male, ${result.multiSpeakerSegments} Multi)$previewSuffix"
                            }.onFailure { err ->
                                statusMessage = "Detection failed: ${err.message}"
                            }
                            busy = false
                        }
                    }
                ) {
                    Text(
                        text = "1. Auto Detect Audio",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Step 2: Select Hindi & Download Personal Voice Pack + Offline Speech Model
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = voiceManager.downloadAndSetupPersonalVoices { pct, msg ->
                                progressPercent = pct
                                statusMessage = msg
                            }
                            result.onSuccess {
                                voicesReady = true
                            }.onFailure { err ->
                                statusMessage = err.message ?: "Download failed."
                            }
                            busy = false
                        }
                    }
                ) {
                    Text(
                        text = if (voicesReady) "2. Re-Sync Hindi Voices (GitHub)"
                        else "2. Download Hindi Voices (GitHub)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Loudness boost slider for punchy, crystal-clear Piper Hindi voice
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Piper Hindi Voice Loudness",
                            style = MaterialTheme.typography.labelMedium,
                            color = SeytioColors.TextSecondary
                        )
                        Text(
                            text = "${(loudnessBoost * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = SeytioColors.AccentIce
                        )
                    }
                    Slider(
                        value = loudnessBoost,
                        onValueChange = { loudnessBoost = it },
                        valueRange = 1.0f..2.0f,
                        enabled = !busy,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SeytioColors.AccentBlue
                        )
                    )
                }

                // Step 3: Start Fast Hindi Dubbing
                Button(
                    enabled = !busy && analysisResult != null && voicesReady,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SeytioColors.AccentBlue),
                    onClick = {
                        val report = analysisResult ?: return@Button
                        scope.launch {
                            busy = true
                            runCatching {
                                val pipeline = FastVideoDubPipeline(context, voiceManager)
                                pipeline.dubVideoToHindi(
                                    sourceVideoUri = video.uri,
                                    analysis = report,
                                    outputTitle = video.title,
                                    loudnessBoost = loudnessBoost
                                ) { pct, msg ->
                                    progressPercent = pct
                                    statusMessage = msg
                                }
                            }.onSuccess { res ->
                                val uri = Uri.fromFile(res.outputFile)
                                resetToStart = true
                                dubbedUri = uri
                                isDubbedPlaying = true
                                activeUri = uri
                                statusMessage = "Done in ${res.elapsedMs / 1000}s! Playing loud Hindi dubbed video."
                                showDubSheet = false
                            }.onFailure { err ->
                                statusMessage = "Dubbing failed: ${err.message}"
                            }
                            busy = false
                        }
                    }
                ) {
                    Text(
                        text = "3. Start Hindi Dubbing (Fast Offline)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
