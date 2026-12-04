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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.kestrel.core.designsystem.tvFocusable
import com.kestrel.domain.model.Episode
import com.kestrel.domain.model.StreamSource
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class TvPlayerPopup {
    NONE,
    QUALITY,
    SPEED,
    RESIZE,
    LANGUAGE,
    AUDIO,
    SUBTITLES,
    EPISODES
}

private enum class TvLanguageTab { AUDIO, SUBTITLE }

/**
 * TV Remote-First Player HUD matching the reference Video layout:
 * - Top-left: Title + Episode ("Assassination Classroom • S01 E01")
 * - Center: Translucent Play / Pause or Buffering circle (prominent when paused/buffering/focused)
 * - Bottom bar: Thin sleek white seekbar with timestamps underneath,
 *   "Press v down button to change settings" hint (or back hint when popup open),
 *   and right-aligned pills: |<, >|, Quality (1080P), Speed (1.0x), Resize (Fit), Language
 * - Floating popups above the pills for Quality, Speed, Fit/Fill/Stretch, and Audio/Subtitle tracks
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun TvPlayerHudOverlay(
    visible: Boolean,
    title: String,
    episodeLabel: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    durationMs: Long,
    currentSource: StreamSource,
    allSources: List<StreamSource>,
    playbackSpeed: Float,
    resizeMode: Int,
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
    onSelectAudio: (TrackOption) -> Unit,
    onResetAudioDefault: () -> Unit,
    onSelectSubtitle: (TrackOption) -> Unit,
    onDisableSubtitles: () -> Unit,
    formatTimeFn: (Long) -> String,
    buttonScale: Float = 1.0f,
    showOsdClock: Boolean = true,
    showSizeBadges: Boolean = true,
    showAddonLogos: Boolean = true,
    upscaleActive: Boolean = false,
    onOpenUpscale: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scale = buttonScale.coerceIn(0.75f, 1.60f)
    val greenActive = Color(0xFF16A34A)
    var langTab by remember { mutableStateOf(TvLanguageTab.AUDIO) }
    var centerFocused by remember { mutableStateOf(false) }

    val qualityPillFocus = remember { FocusRequester() }
    val speedPillFocus = remember { FocusRequester() }
    val resizePillFocus = remember { FocusRequester() }
    val episodesPillFocus = remember { FocusRequester() }
    val languagePillFocus = remember { FocusRequester() }
    val popupFirstFocus = remember { FocusRequester() }
    var previousPopup by remember { mutableStateOf(TvPlayerPopup.NONE) }

    LaunchedEffect(visible, activePopup) {
        if (visible && activePopup == TvPlayerPopup.NONE) {
            val targetFocus = when (previousPopup) {
                TvPlayerPopup.EPISODES -> if (episodes.isNotEmpty()) episodesPillFocus else qualityPillFocus
                TvPlayerPopup.SPEED -> speedPillFocus
                TvPlayerPopup.RESIZE -> resizePillFocus
                TvPlayerPopup.LANGUAGE -> languagePillFocus
                else -> qualityPillFocus
            }
            delay(40)
            runCatching { targetFocus.requestFocus() }
        } else if (activePopup != TvPlayerPopup.NONE && activePopup != TvPlayerPopup.EPISODES) {
            runCatching { popupFirstFocus.requestFocus() }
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
            // Top & Bottom Cinema Gradients
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent))
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f)))
                    )
            )

            // Top-Left Title • S01 E01
            Text(
                text = if (!episodeLabel.isNullOrBlank()) "$title • $episodeLabel" else title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 36.dp, end = 180.dp, top = 26.dp, bottom = 26.dp)
            )

            // Top-Right OSD Clock & Ends-At time (controlled by TV Playback -> Show Clock in OSD)
            if (showOsdClock) {
                var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(visible) {
                    while (visible) {
                        nowMs = System.currentTimeMillis()
                        delay(1000L)
                    }
                }
                val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                val nowText = remember(nowMs) { timeFmt.format(Date(nowMs)) }
                val remMs = if (durationMs > positionMs && playbackSpeed > 0f) {
                    ((durationMs - positionMs) / playbackSpeed).toLong()
                } else {
                    0L
                }
                val endsText = remember(nowMs, remMs) { timeFmt.format(Date(nowMs + remMs)) }
                Column(
                    horizontalAlignment = Alignment.End,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 22.dp, end = 36.dp)
                ) {
                    Text(
                        text = nowText,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    if (durationMs > 0L) {
                        Text(
                            text = "Ends at $endsText",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                    }
                }
            }

            // Center Play/Pause Badge (always interactive; visibly translucent when paused, buffering, or focused)
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(76.dp * scale)
                    .onFocusChanged { centerFocused = it.isFocused }
                    .tvFocusable(
                        shape = CircleShape,
                        focusedScale = 1.08f,
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = Color.Transparent,
                        focusedBackground = Color.Black.copy(alpha = 0.62f),
                        unfocusedBackground = if (!isPlaying || isBuffering) Color.Black.copy(alpha = 0.45f) else Color.Transparent,
                        onClick = onTogglePlayPause
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isBuffering -> {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp * scale.coerceAtMost(1.3f),
                            modifier = Modifier.size(38.dp * scale)
                        )
                    }
                    !isPlaying || centerFocused -> {
                        Icon(
                            imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(44.dp * scale)
                        )
                    }
                }
            }

            // Floating Popup Menus above the Bottom Action Pills
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 36.dp, bottom = 100.dp + (18.dp * scale))
            ) {
                when (activePopup) {
                    TvPlayerPopup.QUALITY -> {
                        val sourcesList = allSources.ifEmpty { listOf(currentSource) }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xEB151821))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                .padding(8.dp)
                        ) {
                            itemsIndexed(sourcesList, key = { idx, s -> "${s.id}_$idx" }) { idx, src ->
                                val selected = src.id == currentSource.id
                                var focused by remember { mutableStateOf(false) }
                                Row(
                                    modifier = Modifier
                                        .onFocusChanged { focused = it.isFocused }
                                        .tvFocusable(
                                            shape = RoundedCornerShape(10.dp),
                                            focusedScale = 1.05f,
                                            focusedBorderColor = Color.White,
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedBackground = Color.White,
                                            unfocusedBackground = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                                            focusRequester = if (selected || (idx == 0 && sourcesList.none { it.id == currentSource.id })) popupFirstFocus else null,
                                            onClick = {
                                                onSelectSource(src)
                                                onChangePopup(TvPlayerPopup.NONE)
                                            }
                                        )
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val labelParts = buildList {
                                        if (showSizeBadges && src.qualityLabel.isNotBlank()) add(src.qualityLabel)
                                        if (showAddonLogos && src.extractorName.isNotBlank()) add(src.extractorName)
                                        if (isEmpty()) add(src.qualityLabel.ifBlank { src.providerName })
                                    }
                                    Text(
                                        text = labelParts.joinToString(" • "),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (focused) Color.Black else Color.White
                                    )
                                    if (selected) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = null,
                                            tint = if (focused) Color.Black else greenActive,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    TvPlayerPopup.SPEED -> {
                        val speeds = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xEB151821))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                .padding(8.dp)
                        ) {
                            speeds.forEach { spd ->
                                val selected = kotlin.math.abs(playbackSpeed - spd) < 0.05f
                                var focused by remember { mutableStateOf(false) }
                                Row(
                                    modifier = Modifier
                                        .onFocusChanged { focused = it.isFocused }
                                        .tvFocusable(
                                            shape = RoundedCornerShape(10.dp),
                                            focusedScale = 1.05f,
                                            focusedBorderColor = Color.White,
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedBackground = Color.White,
                                            unfocusedBackground = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                                            focusRequester = if (selected) popupFirstFocus else null,
                                            onClick = {
                                                onSelectSpeed(spd)
                                                onChangePopup(TvPlayerPopup.NONE)
                                            }
                                        )
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "${spd}x",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (focused) Color.Black else Color.White
                                    )
                                    if (selected) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = null,
                                            tint = if (focused) Color.Black else greenActive,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    TvPlayerPopup.RESIZE -> {
                        val modes = listOf(
                            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
                            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Stretch"
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xEB151821))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                .padding(8.dp)
                        ) {
                            modes.forEach { (mode, label) ->
                                val selected = resizeMode == mode
                                var focused by remember { mutableStateOf(false) }
                                Row(
                                    modifier = Modifier
                                        .onFocusChanged { focused = it.isFocused }
                                        .tvFocusable(
                                            shape = RoundedCornerShape(10.dp),
                                            focusedScale = 1.05f,
                                            focusedBorderColor = Color.White,
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedBackground = Color.White,
                                            unfocusedBackground = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                                            focusRequester = if (selected) popupFirstFocus else null,
                                            onClick = {
                                                onSelectResizeMode(mode)
                                                onChangePopup(TvPlayerPopup.NONE)
                                            }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (focused) Color.Black else Color.White
                                    )
                                    if (selected) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = null,
                                            tint = if (focused) Color.Black else greenActive,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    TvPlayerPopup.LANGUAGE -> {
                        Column(
                            modifier = Modifier
                                .width(290.dp)
                                .height(310.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xEB151821))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = if (langTab == TvLanguageTab.AUDIO) "Audio" else "Subtitle",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 6.dp)
                            )

                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (langTab == TvLanguageTab.AUDIO) {
                                    item(key = "audio_default") {
                                        val selected = !hasCustomAudioOverride
                                        TvLanguageTrackRow(
                                            label = "Original Audio (Default)",
                                            selected = selected,
                                            greenActive = greenActive,
                                            focusRequester = popupFirstFocus,
                                            onClick = onResetAudioDefault
                                        )
                                    }
                                    itemsIndexed(audioTracks, key = { idx, t -> "aud_${t.id}_$idx" }) { _, track ->
                                        val selected = hasCustomAudioOverride && track.isSelected
                                        val richLabel = buildList {
                                            add(track.label)
                                            track.channelTag?.let { add(it) }
                                        }.joinToString(" • ")
                                        TvLanguageTrackRow(
                                            label = richLabel,
                                            selected = selected,
                                            greenActive = greenActive,
                                            onClick = { onSelectAudio(track) }
                                        )
                                    }
                                } else {
                                    item(key = "sub_off") {
                                        TvLanguageTrackRow(
                                            label = "Off",
                                            selected = disableSubtitles,
                                            greenActive = greenActive,
                                            focusRequester = popupFirstFocus,
                                            onClick = onDisableSubtitles
                                        )
                                    }
                                    itemsIndexed(subtitleTracks, key = { idx, t -> "sub_${t.id}_$idx" }) { _, track ->
                                        val selected = !disableSubtitles && track.isSelected
                                        TvLanguageTrackRow(
                                            label = track.label,
                                            selected = selected,
                                            greenActive = greenActive,
                                            onClick = { onSelectSubtitle(track) }
                                        )
                                    }
                                }
                            }

                            // Audio | Subtitle switcher at bottom of popup
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                listOf(TvLanguageTab.AUDIO to "Audio", TvLanguageTab.SUBTITLE to "Subtitle").forEach { (tab, label) ->
                                    val selected = langTab == tab
                                    var focused by remember { mutableStateOf(false) }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .onFocusChanged { focused = it.isFocused }
                                            .tvFocusable(
                                                shape = RoundedCornerShape(10.dp),
                                                focusedBorderColor = Color.White,
                                                focusedBackground = if (selected) greenActive else Color.White,
                                                unfocusedBackground = if (selected) greenActive else Color.White.copy(alpha = 0.08f),
                                                onClick = { langTab = tab }
                                            )
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (focused && !selected) Color.Black else Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> Unit
                }
            }

            // Bottom HUD: Hint + Right-Aligned Pill Controls + Thin Seekbar + Timestamps below
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 36.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (activePopup != TvPlayerPopup.NONE) {
                            Text(
                                text = "Press",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.80f)
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.22f))
                                    .padding(2.dp)
                            )
                            Text(
                                text = "back button to close settings",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.80f)
                            )
                        } else {
                            Text(
                                text = "Press",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.80f)
                            )
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.22f))
                            )
                            Text(
                                text = "down button to change settings",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.80f)
                            )
                        }
                    }

                    // Right-aligned Pill Controls: |<  >|  1080P  1.0x  Fit  Language
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp * scale),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasPrevEpisode) {
                            TvHudIconPill(
                                icon = Icons.Outlined.SkipPrevious,
                                contentDescription = "Previous Episode",
                                scale = scale,
                                onClick = onPreviousEpisode
                            )
                        }
                        if (nextEpisode != null) {
                            TvHudIconPill(
                                icon = Icons.Outlined.SkipNext,
                                contentDescription = "Next Episode",
                                scale = scale,
                                onClick = onNextEpisode
                            )
                        }

                        TvHudPill(
                            text = currentSource.qualityLabel,
                            active = activePopup == TvPlayerPopup.QUALITY,
                            scale = scale,
                            focusRequester = qualityPillFocus,
                            onClick = {
                                onChangePopup(if (activePopup == TvPlayerPopup.QUALITY) TvPlayerPopup.NONE else TvPlayerPopup.QUALITY)
                            }
                        )

                        TvHudPill(
                            text = if (upscaleActive) "Upscale • ON" else "Upscale",
                            active = upscaleActive,
                            scale = scale,
                            onClick = onOpenUpscale
                        )

                        TvHudPill(
                            text = String.format(Locale.US, "%.1fx", playbackSpeed),
                            active = activePopup == TvPlayerPopup.SPEED,
                            scale = scale,
                            focusRequester = speedPillFocus,
                            onClick = {
                                onChangePopup(if (activePopup == TvPlayerPopup.SPEED) TvPlayerPopup.NONE else TvPlayerPopup.SPEED)
                            }
                        )

                        val resizeLabel = when (resizeMode) {
                            AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Stretch"
                            else -> "Fit"
                        }
                        TvHudPill(
                            text = resizeLabel,
                            active = activePopup == TvPlayerPopup.RESIZE,
                            scale = scale,
                            focusRequester = resizePillFocus,
                            onClick = {
                                onChangePopup(if (activePopup == TvPlayerPopup.RESIZE) TvPlayerPopup.NONE else TvPlayerPopup.RESIZE)
                            }
                        )

                        if (episodes.isNotEmpty()) {
                            TvHudPill(
                                text = "Episodes",
                                active = activePopup == TvPlayerPopup.EPISODES,
                                scale = scale,
                                focusRequester = episodesPillFocus,
                                onClick = {
                                    onChangePopup(
                                        if (activePopup == TvPlayerPopup.EPISODES) TvPlayerPopup.NONE else TvPlayerPopup.EPISODES
                                    )
                                }
                            )
                        }

                        TvHudPill(
                            text = "Language",
                            active = activePopup == TvPlayerPopup.LANGUAGE,
                            scale = scale,
                            focusRequester = languagePillFocus,
                            onClick = {
                                onChangePopup(if (activePopup == TvPlayerPopup.LANGUAGE) TvPlayerPopup.NONE else TvPlayerPopup.LANGUAGE)
                            }
                        )
                    }
                }

                // Thin Sleek Seekbar + Timestamps underneath (matching Reference Video)
                val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                var seekFocused by remember { mutableStateOf(false) }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp)
                            .onFocusChanged { seekFocused = it.isFocused }
                            .tvFocusable(
                                shape = CircleShape,
                                focusedScale = 1f,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                onClick = onTogglePlayPause
                            )
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyUp) {
                                    when (ev.key) {
                                        Key.DirectionLeft -> if (durationMs > 0L) {
                                            onSeekTo((positionMs - 10_000L).coerceAtLeast(0L))
                                            true
                                        } else {
                                            false
                                        }
                                        Key.DirectionRight -> if (durationMs > 0L) {
                                            onSeekTo((positionMs + 10_000L).coerceAtMost(durationMs))
                                            true
                                        } else {
                                            false
                                        }
                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val trackHeight = if (seekFocused) 5.dp else 3.dp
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
                        val thumbSize = if (seekFocused) 14.dp else 10.dp
                        val maxOffsetPx = (constraints.maxWidth - with(androidx.compose.ui.platform.LocalDensity.current) { thumbSize.toPx() }).coerceAtLeast(0f)
                        Box(
                            modifier = Modifier
                                .offset { IntOffset((maxOffsetPx * progress).roundToInt(), 0) }
                                .size(thumbSize)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatTimeFn(positionMs),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.90f)
                        )
                        Text(
                            text = formatTimeFn(durationMs),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.90f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvLanguageTrackRow(
    label: String,
    selected: Boolean,
    greenActive: Color,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .tvFocusable(
                shape = RoundedCornerShape(10.dp),
                focusedScale = 1.02f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.Transparent,
                focusedBackground = Color.White,
                unfocusedBackground = if (selected) greenActive else Color.Transparent,
                focusRequester = focusRequester,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = if (focused) Color.Black else Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = if (focused) Color.Black else Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun TvHudIconPill(
    icon: ImageVector,
    contentDescription: String,
    scale: Float = 1.0f,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .tvFocusable(
                shape = RoundedCornerShape(10.dp * scale),
                focusedScale = 1.06f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.Transparent,
                focusedBackground = Color.White,
                unfocusedBackground = Color.White.copy(alpha = 0.16f),
                onClick = onClick
            )
            .padding(horizontal = 11.dp * scale, vertical = 7.dp * scale),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(18.dp * scale)
        )
    }
}

@Composable
private fun TvHudPill(
    text: String,
    active: Boolean,
    scale: Float = 1.0f,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val lightBg = focused || active
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .tvFocusable(
                shape = RoundedCornerShape(10.dp * scale),
                focusedScale = 1.06f,
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Color.Transparent,
                focusedBackground = Color.White,
                unfocusedBackground = if (active) Color.White else Color.White.copy(alpha = 0.16f),
                focusRequester = focusRequester,
                onClick = onClick
            )
            .padding(horizontal = 14.dp * scale, vertical = 7.dp * scale)
    ) {
        Text(
            text = text,
            fontSize = (12f * scale).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            color = if (lightBg) Color.Black else Color.White
        )
    }
}
