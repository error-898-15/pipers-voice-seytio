// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.kestrel.core.designsystem.TvModalFocusScope
import com.kestrel.core.designsystem.tvFocusable
import com.kestrel.domain.model.Episode
import com.kestrel.domain.model.StreamSource
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Second selectable TV Player UI ("Cinema Minimal Dock"):
 * - Top-right live clock & dynamically calculated "Ends at HH:mm"
 * - Bottom-left bold Title + year/episode subtitle
 * - Full-width sleek white seekbar
 * - Row of 6 circular white-focus icon buttons (Play/Pause, CC, Audio, Cloud Sources, Tune, Next)
 * - Right-aligned elapsed / total runtime
 * - Full-screen dark frosted overlays (especially Audio overlay with PCM amplification & speed)
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun TvCinemaPlayerHudOverlay(
    visible: Boolean,
    title: String,
    subtitleLabel: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    durationMs: Long,
    currentSource: StreamSource,
    allSources: List<StreamSource>,
    playbackSpeed: Float,
    resizeMode: Int,
    audioGainDb: Int,
    hasPrevEpisode: Boolean,
    nextEpisode: Episode?,
    episodes: List<Episode> = emptyList(),
    audioTracks: List<TrackOption>,
    subtitleTracks: List<TrackOption>,
    disableSubtitles: Boolean,
    hasCustomAudioOverride: Boolean,
    activePopup: TvPlayerPopup,
    onChangePopup: (TvPlayerPopup) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPreviousEpisode: () -> Unit,
    onNextEpisode: () -> Unit,
    onSelectSource: (StreamSource) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectResizeMode: (Int) -> Unit,
    onChangeAudioGainDb: (Int) -> Unit,
    onSelectAudio: (TrackOption) -> Unit,
    onResetAudioDefault: () -> Unit,
    onSelectSubtitle: (TrackOption) -> Unit,
    onDisableSubtitles: () -> Unit,
    formatTimeFn: (Long) -> String,
    uiScale: Float = 1.0f,
    showOsdClock: Boolean = true,
    showSizeBadges: Boolean = true,
    showAddonLogos: Boolean = true,
    upscaleActive: Boolean = false,
    onOpenUpscale: () -> Unit = {},
    onUserInteraction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scale = uiScale.coerceIn(0.75f, 1.60f)
    val playPauseFocus = remember { FocusRequester() }
    val episodesFocus = remember { FocusRequester() }
    val overlayInitialFocus = remember { FocusRequester() }
    var previousPopup by remember { mutableStateOf(TvPlayerPopup.NONE) }

    LaunchedEffect(visible, activePopup) {
        if (visible && activePopup == TvPlayerPopup.NONE) {
            delay(60)
            val targetFocus = if (previousPopup == TvPlayerPopup.EPISODES && episodes.isNotEmpty()) {
                episodesFocus
            } else {
                playPauseFocus
            }
            runCatching { targetFocus.requestFocus() }
        }
        previousPopup = activePopup
    }

    AnimatedVisibility(
        visible = (visible || activePopup != TvPlayerPopup.NONE) && activePopup != TvPlayerPopup.EPISODES,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (activePopup == TvPlayerPopup.NONE) {
                var currentClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(visible) {
                    while (visible) {
                        currentClockMs = System.currentTimeMillis()
                        delay(1000L)
                    }
                }
                val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                val clockText = remember(currentClockMs) { timeFormatter.format(Date(currentClockMs)) }
                val remainingScaledMs = if (durationMs > positionMs && playbackSpeed > 0f) {
                    ((durationMs - positionMs) / playbackSpeed).toLong()
                } else {
                    0L
                }
                val endsAtText = remember(currentClockMs, remainingScaledMs) {
                    timeFormatter.format(Date(currentClockMs + remainingScaledMs))
                }

                // Soft bottom cinema vignette + subtle top-right legibility scrim
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .width(240.dp)
                        .height(110.dp)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(250.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f))
                            )
                        )
                )

                // Subtle center buffering indicator (only while buffering)
                if (isBuffering) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(64.dp * scale)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp * scale.coerceAtMost(1.3f),
                            modifier = Modifier.size(30.dp * scale)
                        )
                    }
                }

                // Top-right Live Clock & "Ends at HH:mm" (controlled by TV Playback -> Show Clock in OSD)
                if (showOsdClock) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(2.dp * scale),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 24.dp, end = 34.dp)
                    ) {
                        Text(
                            text = clockText,
                            fontSize = (18f * scale).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        if (durationMs > 0L) {
                            Text(
                                text = "Ends at $endsAtText",
                                fontSize = (12f * scale).sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                        }
                    }
                }

                // Bottom-anchored Nuvio-style minimal dock
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 36.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp * scale.coerceAtMost(1.3f))
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp * scale.coerceAtMost(1.3f))) {
                        Text(
                            text = title,
                            fontSize = (23f * scale).sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!subtitleLabel.isNullOrBlank()) {
                            Text(
                                text = subtitleLabel,
                                fontSize = (13f * scale).sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Full-width thin white seekbar
                    val progress = if (durationMs > 0L) {
                        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    var seekFocused by remember { mutableStateOf(false) }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp * scale.coerceAtMost(1.3f))
                            .onFocusChanged {
                                seekFocused = it.isFocused || it.hasFocus
                                if (seekFocused) onUserInteraction()
                            }
                            .tvFocusable(
                                shape = CircleShape,
                                focusedScale = 1f,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                onClick = onTogglePlayPause
                            )
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyUp && durationMs > 0L) {
                                    when (ev.key) {
                                        Key.DirectionLeft -> {
                                            onSeekTo((positionMs - 10_000L).coerceAtLeast(0L))
                                            true
                                        }
                                        Key.DirectionRight -> {
                                            onSeekTo((positionMs + 10_000L).coerceAtMost(durationMs))
                                            true
                                        }
                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val trackHeight = (if (seekFocused) 5.dp else 3.dp) * scale.coerceAtMost(1.3f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(trackHeight)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.28f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progress)
                                    .height(trackHeight)
                                    .clip(CircleShape)
                                    .background(Color.White)
                            )
                        }
                        val thumbSize = (if (seekFocused) 13.dp else 9.dp) * scale.coerceAtMost(1.35f)
                        val maxOffsetPx = (
                            constraints.maxWidth - with(LocalDensity.current) { thumbSize.toPx() }
                        ).coerceAtLeast(0f)
                        Box(
                            modifier = Modifier
                                .offset { IntOffset((maxOffsetPx * progress).roundToInt(), 0) }
                                .size(thumbSize)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }

                    // Row of Action Controls + Dedicated Episodes Option + Elapsed/Total Runtime
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp * scale),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TvCinemaDockIconButton(
                                icon = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                scale = scale,
                                focusRequester = playPauseFocus,
                                onFocused = onUserInteraction,
                                onClick = onTogglePlayPause
                            )
                            TvCinemaDockIconButton(
                                icon = Icons.Outlined.ClosedCaption,
                                contentDescription = "Subtitles",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = { onChangePopup(TvPlayerPopup.SUBTITLES) }
                            )
                            TvCinemaDockIconButton(
                                icon = Icons.Outlined.VolumeUp,
                                contentDescription = "Audio",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = { onChangePopup(TvPlayerPopup.AUDIO) }
                            )
                            TvCinemaDockIconButton(
                                icon = Icons.Outlined.Cloud,
                                contentDescription = "Sources",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = { onChangePopup(TvPlayerPopup.QUALITY) }
                            )
                            TvCinemaDockIconButton(
                                icon = Icons.Outlined.AutoFixHigh,
                                contentDescription = if (upscaleActive) "Upscale (Active)" else "Upscale",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = onOpenUpscale
                            )
                            TvCinemaDockIconButton(
                                icon = Icons.Outlined.Tune,
                                contentDescription = "Display & Speed",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = { onChangePopup(TvPlayerPopup.RESIZE) }
                            )
                            if (episodes.isNotEmpty()) {
                                TvCinemaDockEpisodesButton(
                                    scale = scale,
                                    focusRequester = episodesFocus,
                                    onFocused = onUserInteraction,
                                    onClick = { onChangePopup(TvPlayerPopup.EPISODES) }
                                )
                            }
                            TvCinemaDockIconButton(
                                icon = if (nextEpisode != null) Icons.Outlined.SkipNext else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = if (nextEpisode != null) "Next Episode" else "Skip Forward 30s",
                                scale = scale,
                                onFocused = onUserInteraction,
                                onClick = {
                                    if (nextEpisode != null) {
                                        onNextEpisode()
                                    } else if (durationMs > 0L) {
                                        onSeekTo((positionMs + 30_000L).coerceAtMost(durationMs))
                                    }
                                }
                            )
                        }

                        Text(
                            text = "${formatTimeFn(positionMs)} / ${formatTimeFn(durationMs)}",
                            fontSize = (13f * scale).sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.88f)
                        )
                    }
                }
            } else {
                // Full-screen frosted modal panel with isolated focus (matches Screenshot 2)
                val padFactor = if (scale > 1f) (2f - scale).coerceIn(0.65f, 1f) else 1f
                TvModalFocusScope(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xEB090B10))
                        .padding(horizontal = 48.dp * padFactor, vertical = 34.dp * padFactor),
                    initialFocus = overlayInitialFocus,
                    useDialogWindow = false
                ) {
                    when (activePopup) {
                        TvPlayerPopup.AUDIO -> {
                            TvCinemaAudioOverlay(
                                audioTracks = audioTracks,
                                hasCustomAudioOverride = hasCustomAudioOverride,
                                audioGainDb = audioGainDb,
                                playbackSpeed = playbackSpeed,
                                scale = scale,
                                initialFocus = overlayInitialFocus,
                                onChangeAudioGainDb = {
                                    onChangeAudioGainDb(it)
                                    onUserInteraction()
                                },
                                onSelectSpeed = {
                                    onSelectSpeed(it)
                                    onUserInteraction()
                                },
                                onSelectAudio = {
                                    onSelectAudio(it)
                                    onUserInteraction()
                                },
                                onResetAudioDefault = {
                                    onResetAudioDefault()
                                    onChangeAudioGainDb(0)
                                    onUserInteraction()
                                },
                                onClose = { onChangePopup(TvPlayerPopup.NONE) }
                            )
                        }

                        TvPlayerPopup.SUBTITLES -> {
                            TvCinemaSubtitlesOverlay(
                                subtitleTracks = subtitleTracks,
                                disableSubtitles = disableSubtitles,
                                scale = scale,
                                initialFocus = overlayInitialFocus,
                                onDisableSubtitles = {
                                    onDisableSubtitles()
                                    onChangePopup(TvPlayerPopup.NONE)
                                },
                                onSelectSubtitle = {
                                    onSelectSubtitle(it)
                                    onChangePopup(TvPlayerPopup.NONE)
                                },
                                onClose = { onChangePopup(TvPlayerPopup.NONE) }
                            )
                        }

                        TvPlayerPopup.QUALITY -> {
                            TvCinemaSourcesOverlay(
                                currentSource = currentSource,
                                allSources = allSources,
                                scale = scale,
                                showSizeBadges = showSizeBadges,
                                showAddonLogos = showAddonLogos,
                                initialFocus = overlayInitialFocus,
                                onSelectSource = {
                                    onSelectSource(it)
                                    onChangePopup(TvPlayerPopup.NONE)
                                },
                                onClose = { onChangePopup(TvPlayerPopup.NONE) }
                            )
                        }

                        TvPlayerPopup.RESIZE, TvPlayerPopup.SPEED, TvPlayerPopup.LANGUAGE -> {
                            TvCinemaDisplayAndSpeedOverlay(
                                resizeMode = resizeMode,
                                playbackSpeed = playbackSpeed,
                                hasPrevEpisode = hasPrevEpisode,
                                nextEpisode = nextEpisode,
                                scale = scale,
                                initialFocus = overlayInitialFocus,
                                onSelectResizeMode = {
                                    onSelectResizeMode(it)
                                    onUserInteraction()
                                },
                                onSelectSpeed = {
                                    onSelectSpeed(it)
                                    onUserInteraction()
                                },
                                onPreviousEpisode = {
                                    onPreviousEpisode()
                                    onChangePopup(TvPlayerPopup.NONE)
                                },
                                onNextEpisode = {
                                    onNextEpisode()
                                    onChangePopup(TvPlayerPopup.NONE)
                                },
                                onClose = { onChangePopup(TvPlayerPopup.NONE) }
                            )
                        }

                        TvPlayerPopup.NONE, TvPlayerPopup.EPISODES -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun TvCinemaDockIconButton(
    icon: ImageVector,
    contentDescription: String,
    scale: Float = 1.0f,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(38.dp * scale)
            .onFocusChanged {
                focused = it.isFocused || it.hasFocus
                if (focused) onFocused()
            }
            .tvFocusable(
                shape = CircleShape,
                focusedScale = 1.12f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.Transparent,
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.14f),
                focusRequester = focusRequester,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(20.dp * scale)
        )
    }
}

@Composable
private fun TvCinemaAudioOverlay(
    audioTracks: List<TrackOption>,
    hasCustomAudioOverride: Boolean,
    audioGainDb: Int,
    playbackSpeed: Float,
    scale: Float = 1.0f,
    initialFocus: FocusRequester,
    onChangeAudioGainDb: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAudio: (TrackOption) -> Unit,
    onResetAudioDefault: () -> Unit,
    onClose: () -> Unit
) {
    val speedSteps = remember { listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f) }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp * scale.coerceAtMost(1.25f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Audio",
                fontSize = (24f * scale).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            TvCinemaBackPill(scale = scale, onClick = onClose)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(36.dp * scale.coerceAtMost(1.25f))
        ) {
            // Left Column: Audio Tracks list
            LazyColumn(
                modifier = Modifier
                    .weight(0.54f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp * scale),
                contentPadding = PaddingValues(bottom = 16.dp * scale)
            ) {
                item(key = "cinema_audio_default") {
                    TvCinemaTrackCard(
                        title = "Auto (Original Audio)",
                        subtitle = "Default stream audio track",
                        selected = !hasCustomAudioOverride,
                        scale = scale,
                        focusRequester = initialFocus,
                        onClick = onResetAudioDefault
                    )
                }
                itemsIndexed(audioTracks, key = { idx, t -> "aud_${t.id}_$idx" }) { _, track ->
                    val meta = listOfNotNull(
                        track.subLabel?.takeIf { it.isNotBlank() },
                        track.channelTag?.takeIf { it.isNotBlank() }
                    ).joinToString(" | ")
                    TvCinemaTrackCard(
                        title = track.label,
                        subtitle = meta.ifBlank { "Audio Stream" },
                        selected = hasCustomAudioOverride && track.isSelected,
                        scale = scale,
                        onClick = { onSelectAudio(track) }
                    )
                }
            }

            // Right Column: Amplification (PCM), Playback Speed, Reset
            Column(
                modifier = Modifier
                    .weight(0.46f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp * scale)
            ) {
                TvCinemaStepperBlock(
                    label = "Amplification (PCM)",
                    valueText = "$audioGainDb dB",
                    helperText = "Range: 0 dB to 10 dB",
                    scale = scale,
                    onDecrement = { onChangeAudioGainDb((audioGainDb - 1).coerceIn(0, 10)) },
                    onIncrement = { onChangeAudioGainDb((audioGainDb + 1).coerceIn(0, 10)) }
                )

                val currentIdx = speedSteps.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.05f }
                    .let { if (it < 0) 2 else it }
                TvCinemaStepperBlock(
                    label = "Playback Speed",
                    valueText = String.format(Locale.US, "%.2fx", playbackSpeed),
                    helperText = "Range: 0.50x to 2.00x",
                    scale = scale,
                    onDecrement = {
                        val prev = speedSteps[(currentIdx - 1).coerceAtLeast(0)]
                        onSelectSpeed(prev)
                    },
                    onIncrement = {
                        val next = speedSteps[(currentIdx + 1).coerceAtMost(speedSteps.lastIndex)]
                        onSelectSpeed(next)
                    }
                )

                var resetFocused by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .onFocusChanged { resetFocused = it.isFocused || it.hasFocus }
                        .tvFocusable(
                            shape = RoundedCornerShape(12.dp * scale),
                            focusedScale = 1.03f,
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
                            focusedBackground = Color.White,
                            unfocusedBackground = Color.White.copy(alpha = 0.08f),
                            onClick = onResetAudioDefault
                        )
                        .padding(horizontal = 18.dp * scale, vertical = 12.dp * scale),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp * scale)
                ) {
                    Text(
                        text = "Reset Audio Defaults",
                        fontSize = (13f * scale).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (resetFocused) Color.Black else Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun TvCinemaStepperBlock(
    label: String,
    valueText: String,
    helperText: String,
    scale: Float = 1.0f,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
        Text(
            text = label,
            fontSize = (14f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.90f)
        )
        Text(
            text = valueText,
            fontSize = (16f * scale).sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp * scale),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvCinemaCircleStepButton(
                icon = Icons.Outlined.Remove,
                contentDescription = "Decrease",
                scale = scale,
                onClick = onDecrement
            )
            TvCinemaCircleStepButton(
                icon = Icons.Outlined.Add,
                contentDescription = "Increase",
                scale = scale,
                onClick = onIncrement
            )
        }
        Text(
            text = helperText,
            fontSize = (11f * scale).sp,
            color = Color.White.copy(alpha = 0.56f)
        )
    }
}

@Composable
private fun TvCinemaCircleStepButton(
    icon: ImageVector,
    contentDescription: String,
    scale: Float = 1.0f,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(46.dp * scale)
            .height(32.dp * scale)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .tvFocusable(
                shape = CircleShape,
                focusedScale = 1.08f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.14f),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(16.dp * scale)
        )
    }
}

@Composable
private fun TvCinemaTrackCard(
    title: String,
    subtitle: String?,
    selected: Boolean,
    scale: Float = 1.0f,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .tvFocusable(
                shape = RoundedCornerShape(14.dp * scale),
                focusedScale = 1.015f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = if (selected) Color.White.copy(alpha = 0.35f) else Color.Transparent,
                focusedBackground = Color.White,
                unfocusedBackground = if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent,
                focusRequester = focusRequester,
                onClick = onClick
            )
            .padding(horizontal = 18.dp * scale, vertical = 14.dp * scale),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp * scale)
        ) {
            Text(
                text = title,
                fontSize = (15f * scale).sp,
                fontWeight = FontWeight.Bold,
                color = if (focused) Color.Black else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = (12f * scale).sp,
                    color = if (focused) Color.Black.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "Selected",
                tint = if (focused) Color.Black else Color.White,
                modifier = Modifier.size(18.dp * scale)
            )
        }
    }
}

@Composable
private fun TvCinemaSubtitlesOverlay(
    subtitleTracks: List<TrackOption>,
    disableSubtitles: Boolean,
    scale: Float = 1.0f,
    initialFocus: FocusRequester,
    onDisableSubtitles: () -> Unit,
    onSelectSubtitle: (TrackOption) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(18.dp * scale.coerceAtMost(1.25f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Subtitles", fontSize = (24f * scale).sp, fontWeight = FontWeight.Bold, color = Color.White)
            TvCinemaBackPill(scale = scale, onClick = onClose)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth(if (scale > 1.2f) 0.78f else 0.62f)
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp * scale),
            contentPadding = PaddingValues(bottom = 16.dp * scale)
        ) {
            item(key = "cinema_sub_off") {
                TvCinemaTrackCard(
                    title = "Off",
                    subtitle = "Hide subtitles",
                    selected = disableSubtitles,
                    scale = scale,
                    focusRequester = initialFocus,
                    onClick = onDisableSubtitles
                )
            }
            itemsIndexed(subtitleTracks, key = { idx, t -> "sub_${t.id}_$idx" }) { _, track ->
                TvCinemaTrackCard(
                    title = track.label,
                    subtitle = track.subLabel ?: "Subtitle Track",
                    selected = !disableSubtitles && track.isSelected,
                    scale = scale,
                    onClick = { onSelectSubtitle(track) }
                )
            }
        }
    }
}

@Composable
private fun TvCinemaSourcesOverlay(
    currentSource: StreamSource,
    allSources: List<StreamSource>,
    scale: Float = 1.0f,
    showSizeBadges: Boolean = true,
    showAddonLogos: Boolean = true,
    initialFocus: FocusRequester,
    onSelectSource: (StreamSource) -> Unit,
    onClose: () -> Unit
) {
    val sourcesList = allSources.ifEmpty { listOf(currentSource) }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(18.dp * scale.coerceAtMost(1.25f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Sources (${sourcesList.size})",
                fontSize = (24f * scale).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            TvCinemaBackPill(scale = scale, onClick = onClose)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth(if (scale > 1.2f) 0.86f else 0.72f)
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp * scale),
            contentPadding = PaddingValues(bottom = 16.dp * scale)
        ) {
            itemsIndexed(sourcesList, key = { idx, src -> "${src.id}_$idx" }) { idx, src ->
                val selected = src.id == currentSource.id
                val targetFirst = selected || (idx == 0 && sourcesList.none { it.id == currentSource.id })
                val srcTitle = buildList {
                    if (showSizeBadges && src.qualityLabel.isNotBlank()) add(src.qualityLabel)
                    add(src.extractorName.ifBlank { src.providerName })
                }.joinToString(" • ")
                val srcSubtitle = buildList {
                    if (showAddonLogos && src.providerName.isNotBlank()) add(src.providerName)
                    add(src.format.name)
                }.joinToString(" • ")
                TvCinemaTrackCard(
                    title = srcTitle,
                    subtitle = srcSubtitle,
                    selected = selected,
                    scale = scale,
                    focusRequester = if (targetFirst) initialFocus else null,
                    onClick = { onSelectSource(src) }
                )
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun TvCinemaDisplayAndSpeedOverlay(
    resizeMode: Int,
    playbackSpeed: Float,
    hasPrevEpisode: Boolean,
    nextEpisode: Episode?,
    scale: Float = 1.0f,
    initialFocus: FocusRequester,
    onSelectResizeMode: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onPreviousEpisode: () -> Unit,
    onNextEpisode: () -> Unit,
    onClose: () -> Unit
) {
    val modes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit (Original Aspect)",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill Screen",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom / Crop"
    )
    val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp * scale.coerceAtMost(1.25f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Display & Playback",
                fontSize = (24f * scale).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            TvCinemaBackPill(scale = scale, onClick = onClose)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(32.dp * scale.coerceAtMost(1.25f))
        ) {
            Column(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp * scale)
            ) {
                Text(
                    text = "Aspect Ratio",
                    fontSize = (14f * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.76f)
                )
                modes.forEachIndexed { idx, (mode, label) ->
                    val selected = resizeMode == mode
                    TvCinemaTrackCard(
                        title = label,
                        subtitle = null,
                        selected = selected,
                        scale = scale,
                        focusRequester = if (idx == 0) initialFocus else null,
                        onClick = { onSelectResizeMode(mode) }
                    )
                }

                if (hasPrevEpisode || nextEpisode != null) {
                    Spacer(modifier = Modifier.height(10.dp * scale))
                    Text(
                        text = "Episodes",
                        fontSize = (14f * scale).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.76f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
                        if (hasPrevEpisode) {
                            TvCinemaActionChip(
                                icon = Icons.Outlined.SkipPrevious,
                                label = "Previous",
                                scale = scale,
                                onClick = onPreviousEpisode
                            )
                        }
                        if (nextEpisode != null) {
                            TvCinemaActionChip(
                                icon = Icons.Outlined.SkipNext,
                                label = "Next Episode",
                                scale = scale,
                                onClick = onNextEpisode
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp * scale)
            ) {
                Text(
                    text = "Playback Speed",
                    fontSize = (14f * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.76f)
                )
                speeds.forEach { spd ->
                    val selected = kotlin.math.abs(playbackSpeed - spd) < 0.05f
                    TvCinemaTrackCard(
                        title = "${spd}x",
                        subtitle = null,
                        selected = selected,
                        scale = scale,
                        onClick = { onSelectSpeed(spd) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TvCinemaActionChip(
    icon: ImageVector,
    label: String,
    scale: Float = 1.0f,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .tvFocusable(
                shape = RoundedCornerShape(12.dp * scale),
                focusedScale = 1.04f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.10f),
                onClick = onClick
            )
            .padding(horizontal = 16.dp * scale, vertical = 10.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp * scale)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(18.dp * scale)
        )
        Text(
            text = label,
            fontSize = (13f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White
        )
    }
}

@Composable
private fun TvCinemaBackPill(
    scale: Float = 1.0f,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .tvFocusable(
                shape = CircleShape,
                focusedScale = 1.05f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.10f),
                onClick = onClick
            )
            .padding(horizontal = 16.dp * scale, vertical = 8.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp * scale)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = "Back",
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(16.dp * scale)
        )
        Text(
            text = "Close",
            fontSize = (13f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White
        )
    }
}

@Composable
private fun TvCinemaDockEpisodesButton(
    scale: Float = 1.0f,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .height(42.dp * scale)
            .onFocusChanged {
                focused = it.isFocused || it.hasFocus
                if (focused) onFocused()
            }
            .tvFocusable(
                shape = CircleShape,
                focusedScale = 1.08f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.White.copy(alpha = 0.24f),
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.12f),
                focusRequester = focusRequester,
                onClick = onClick
            )
            .padding(horizontal = 14.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp * scale)
    ) {
        Icon(
            imageVector = Icons.Outlined.VideoLibrary,
            contentDescription = "Episodes",
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(18.dp * scale)
        )
        Text(
            text = "Episodes",
            fontSize = (13f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White,
            maxLines = 1
        )
    }
}
