// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kestrel.core.designsystem.auraVioletGlass
import com.kestrel.core.designsystem.transparentPlayerGlass
import com.kestrel.domain.model.KestrelUiPack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unified Kestrel Plug Phone Player HUD supporting:
 * 1) "Glass Transparent Player" (ultra-transparent crystal glass orbs, pills & settings popover)
 * 2) "Aura Violet Controls" (glowing neon violet scrubber & animated swirling violet flame aura)
 * 3) Both combined seamlessly when both packs are installed.
 * Strictly Phone-only; Android TV player never calls this composable.
 */
@Composable
internal fun PlugPhonePlayerHud(
    useGlassTransparentPlayer: Boolean,
    useAuraVioletControls: Boolean,
    activeBufferingPack: KestrelUiPack?,
    title: String,
    qualityLabel: String,
    speedLabel: String,
    subtitleLabel: String,
    audioLabel: String,
    aspectRatioLabel: String,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    durationMs: Long,
    hasPreviousEpisode: Boolean,
    hasNextEpisode: Boolean,
    hasEpisodes: Boolean,
    repeatEnabled: Boolean,
    autoPlayEnabled: Boolean,
    inMyList: Boolean,
    isLandscapeLayout: Boolean,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekToFraction: (Float) -> Unit,
    onSkipIntro: () -> Unit,
    onPreviousEpisode: () -> Unit,
    onNextEpisode: () -> Unit,
    onOpenQuality: () -> Unit,
    upscaleLabel: String = "Off",
    upscaleActive: Boolean = false,
    onOpenUpscale: () -> Unit = {},
    onOpenSubtitles: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onOpenMore: () -> Unit,
    onCycleAspectRatio: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleAutoPlay: () -> Unit,
    onToggleMyList: () -> Unit,
    onLockScreen: () -> Unit,
    onEnterPip: () -> Unit,
    onInteract: () -> Unit
) {
    var settingsPopoverOpen by remember { mutableStateOf(false) }
    val progressFraction = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.44f),
                    0.22f to Color.Transparent,
                    0.74f to Color.Transparent,
                    1f to Color.Black.copy(alpha = if (useAuraVioletControls) 0.64f else 0.52f)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = if (isLandscapeLayout) 20.dp else 14.dp, vertical = 10.dp)
    ) {
        // ==================== TOP BAR (Ultra-Transparent Glass Orbs & Quality Pill) ====================
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PlayerGlassOrb(
                    icon = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = "Back",
                    size = 42.dp,
                    iconSize = 24.dp,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = onBack
                )
                PlayerGlassPill(
                    label = qualityLabel.ifBlank { "1080p" },
                    trailingIcon = Icons.Outlined.KeyboardArrowDown,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenQuality()
                    }
                )
                if (!useGlassTransparentPlayer && title.isNotBlank()) {
                    Text(
                        text = title,
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PlayerGlassOrb(
                    icon = Icons.Outlined.ClosedCaption,
                    contentDescription = "Subtitles",
                    size = 40.dp,
                    iconSize = 20.dp,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenSubtitles()
                    }
                )
                if (isLandscapeLayout) {
                    PlayerGlassOrb(
                        icon = Icons.Outlined.Cast,
                        contentDescription = "Cast / Sources",
                        size = 40.dp,
                        iconSize = 19.dp,
                        violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                        onClick = {
                            settingsPopoverOpen = false
                            onOpenQuality()
                        }
                    )
                }
                PlayerGlassOrb(
                    icon = Icons.Outlined.PictureInPictureAlt,
                    contentDescription = "Picture in Picture",
                    size = 40.dp,
                    iconSize = 19.dp,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = {
                        settingsPopoverOpen = false
                        onEnterPip()
                    }
                )
                PlayerGlassOrb(
                    icon = Icons.Outlined.Settings,
                    contentDescription = "Player Settings",
                    size = 40.dp,
                    iconSize = 20.dp,
                    elevated = settingsPopoverOpen,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = {
                        settingsPopoverOpen = !settingsPopoverOpen
                        onInteract()
                    }
                )
                PlayerGlassOrb(
                    icon = Icons.Outlined.MoreVert,
                    contentDescription = "More",
                    size = 40.dp,
                    iconSize = 20.dp,
                    violetStyle = !useGlassTransparentPlayer && useAuraVioletControls,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenMore()
                    }
                )
            }
        }

        // ==================== CENTER CONTROLS (Shown for Glass Transparent Player UI) ====================
        if (!useAuraVioletControls) {
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isLandscapeLayout) 48.dp else 28.dp)
            ) {
                PlayerGlassOrb(
                    icon = Icons.Outlined.Replay10,
                    contentDescription = "Rewind 10 seconds",
                    size = 58.dp,
                    iconSize = 28.dp,
                    elevated = true,
                    onClick = {
                        onSeekBy(-10_000L)
                        onInteract()
                    }
                )

                if (isBuffering && activeBufferingPack != null) {
                    PlugAnimatedBufferingOverlay(
                        pack = activeBufferingPack,
                        compact = true
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(82.dp)
                            .clip(CircleShape)
                            .transparentPlayerGlass(cornerRadius = 41.dp, elevated = true)
                            .clickable {
                                onTogglePlayPause()
                                onInteract()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }

                PlayerGlassOrb(
                    icon = Icons.Outlined.Forward10,
                    contentDescription = "Forward 10 seconds",
                    size = 58.dp,
                    iconSize = 28.dp,
                    elevated = true,
                    onClick = {
                        onSeekBy(10_000L)
                        onInteract()
                    }
                )
            }
        } else if (isBuffering && activeBufferingPack != null) {
            Box(modifier = Modifier.align(Alignment.Center)) {
                PlugAnimatedBufferingOverlay(
                    pack = activeBufferingPack,
                    compact = false
                )
            }
        }

        // ==================== FLOATING GLASS SETTINGS POPOVER CARD ====================
        AnimatedVisibility(
            visible = settingsPopoverOpen,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.94f, animationSpec = tween(180)),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.94f, animationSpec = tween(150)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 52.dp)
        ) {
            Column(
                modifier = Modifier
                    .width(236.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .transparentPlayerGlass(cornerRadius = 22.dp, elevated = true)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.PlayArrow,
                    title = "Playback Speed",
                    value = speedLabel,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenSpeed()
                    }
                )
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.Tv,
                    title = "Quality",
                    value = qualityLabel.ifBlank { "1080p" },
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenQuality()
                    }
                )
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.AutoFixHigh,
                    title = "Upscale",
                    value = if (upscaleActive) upscaleLabel else "Off",
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenUpscale()
                    }
                )
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.ClosedCaption,
                    title = "Subtitles",
                    value = subtitleLabel,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenSubtitles()
                    }
                )
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.VolumeUp,
                    title = "Audio Track",
                    value = audioLabel,
                    onClick = {
                        settingsPopoverOpen = false
                        onOpenAudio()
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    thickness = 0.8.dp,
                    color = Color.White.copy(alpha = 0.16f)
                )

                SettingsPopoverNavRow(
                    icon = Icons.Outlined.AspectRatio,
                    title = "Aspect Ratio",
                    value = aspectRatioLabel,
                    onClick = {
                        onCycleAspectRatio()
                        onInteract()
                    }
                )
                SettingsPopoverToggleRow(
                    icon = Icons.Outlined.Repeat,
                    title = "Repeat",
                    checked = repeatEnabled,
                    glowViolet = false,
                    onToggle = {
                        onToggleRepeat()
                        onInteract()
                    }
                )
                SettingsPopoverToggleRow(
                    icon = Icons.Outlined.SkipNext,
                    title = "Auto Play",
                    checked = autoPlayEnabled,
                    glowViolet = true,
                    onToggle = {
                        onToggleAutoPlay()
                        onInteract()
                    }
                )
                SettingsPopoverNavRow(
                    icon = Icons.Outlined.Lock,
                    title = "Lock Screen",
                    value = null,
                    showChevron = false,
                    onClick = {
                        settingsPopoverOpen = false
                        onLockScreen()
                    }
                )
            }
        }

        // ==================== BOTTOM SCRUBBER & ACTION DOCK ====================
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(if (useAuraVioletControls) 12.dp else 10.dp)
        ) {
            if (useAuraVioletControls) {
                // Neon Violet Glowing Progress Scrubber (Exact Image 2)
                AuraVioletProgressScrubber(
                    progress = progressFraction,
                    onSeekFraction = { frac ->
                        onSeekToFraction(frac)
                        onInteract()
                    }
                )

                // Smoked-Violet Glass Dock with Animated Swirling Violet Flame Aura Center Sphere
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerGlassOrb(
                            icon = Icons.Outlined.Lock,
                            contentDescription = "Lock Screen",
                            size = 44.dp,
                            iconSize = 20.dp,
                            violetStyle = true,
                            onClick = onLockScreen
                        )
                        PlayerGlassPill(
                            icon = Icons.Outlined.FastForward,
                            label = "Skip Intro",
                            violetStyle = true,
                            onClick = {
                                onSkipIntro()
                                onInteract()
                            }
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    // Center Transport Group with Animated Violet Flame Aura
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PlayerGlassOrb(
                            icon = Icons.Outlined.SkipPrevious,
                            contentDescription = "Previous Episode",
                            size = 44.dp,
                            iconSize = 22.dp,
                            violetStyle = true,
                            enabled = hasPreviousEpisode,
                            onClick = {
                                if (hasPreviousEpisode) onPreviousEpisode() else onSeekBy(-10_000L)
                                onInteract()
                            }
                        )

                        AuraVioletFlamePlayButton(
                            isPlaying = isPlaying,
                            onClick = {
                                onTogglePlayPause()
                                onInteract()
                            }
                        )

                        PlayerGlassOrb(
                            icon = Icons.Outlined.SkipNext,
                            contentDescription = "Next Episode",
                            size = 44.dp,
                            iconSize = 22.dp,
                            violetStyle = true,
                            enabled = hasNextEpisode,
                            onClick = {
                                if (hasNextEpisode) onNextEpisode() else onSeekBy(10_000L)
                                onInteract()
                            }
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerGlassOrb(
                            icon = Icons.Outlined.Fullscreen,
                            contentDescription = "Resize",
                            size = 44.dp,
                            iconSize = 22.dp,
                            violetStyle = true,
                            onClick = {
                                onCycleAspectRatio()
                                onInteract()
                            }
                        )
                        if (hasEpisodes) {
                            PlayerGlassPill(
                                icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                label = "Episodes",
                                violetStyle = true,
                                onClick = onOpenEpisodes
                            )
                        }
                        PlayerGlassPill(
                            icon = if (inMyList) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            label = "My List",
                            violetStyle = true,
                            onClick = {
                                onToggleMyList()
                                onInteract()
                            }
                        )
                    }
                }
            } else {
                // Crisp Pure White Progress Scrubber (Exact Image 1)
                CrystalWhiteProgressScrubber(
                    progress = progressFraction,
                    onSeekFraction = { frac ->
                        onSeekToFraction(frac)
                        onInteract()
                    }
                )

                // Ultra-Transparent Frosted Glass Bottom Pills Row (Exact Image 1)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerGlassOrb(
                            icon = Icons.Outlined.Lock,
                            contentDescription = "Lock Screen",
                            size = 42.dp,
                            iconSize = 19.dp,
                            onClick = onLockScreen
                        )
                        PlayerGlassPill(
                            icon = Icons.Outlined.FastForward,
                            label = "Skip Intro",
                            onClick = {
                                onSkipIntro()
                                onInteract()
                            }
                        )
                        if (hasNextEpisode) {
                            PlayerGlassPill(
                                icon = Icons.Outlined.SkipNext,
                                label = "Next Episode",
                                onClick = onNextEpisode
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerGlassOrb(
                            icon = Icons.Outlined.Fullscreen,
                            contentDescription = "Aspect Ratio",
                            size = 42.dp,
                            iconSize = 20.dp,
                            onClick = {
                                onCycleAspectRatio()
                                onInteract()
                            }
                        )
                        if (hasEpisodes) {
                            PlayerGlassPill(
                                icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                label = "Episodes",
                                onClick = onOpenEpisodes
                            )
                        }
                        PlayerGlassPill(
                            icon = if (inMyList) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            label = "My List",
                            onClick = {
                                onToggleMyList()
                                onInteract()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerGlassOrb(
    icon: ImageVector,
    contentDescription: String,
    size: Dp,
    iconSize: Dp,
    elevated: Boolean = false,
    violetStyle: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (violetStyle) {
                    Modifier.auraVioletGlass(cornerRadius = size / 2, elevated = elevated)
                } else {
                    Modifier.transparentPlayerGlass(cornerRadius = size / 2, elevated = elevated)
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White.copy(alpha = if (enabled) 0.96f else 0.42f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
private fun PlayerGlassPill(
    label: String,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    violetStyle: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(42.dp)
            .clip(CircleShape)
            .then(
                if (violetStyle) {
                    Modifier.auraVioletGlass(cornerRadius = 21.dp, elevated = false)
                } else {
                    Modifier.transparentPlayerGlass(cornerRadius = 21.dp, elevated = false)
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.86f),
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

@Composable
private fun SettingsPopoverNavRow(
    icon: ImageVector,
    title: String,
    value: String?,
    showChevron: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (value != null || showChevron) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (value != null) {
                    Text(
                        text = value,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                if (showChevron) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsPopoverToggleRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    glowViolet: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }

        val trackBrush = when {
            checked && glowViolet -> Brush.horizontalGradient(
                listOf(Color(0xFF7C3AED), Color(0xFFA855F7))
            )
            checked -> Brush.horizontalGradient(
                listOf(Color.White.copy(alpha = 0.72f), Color.White.copy(alpha = 0.90f))
            )
            else -> Brush.horizontalGradient(
                listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.24f))
            )
        }

        Box(
            modifier = Modifier
                .width(38.dp)
                .height(21.dp)
                .clip(CircleShape)
                .background(trackBrush)
                .border(0.8.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

@Composable
private fun CrystalWhiteProgressScrubber(
    progress: Float,
    onSeekFraction: (Float) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
            val cy = size.height / 2f
            val trackH = 3.5.dp.toPx()
            val thumbR = 6.5.dp.toPx()
            val fillX = (size.width * progress).coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))

            // Inactive frosted track
            drawLine(
                color = Color.White.copy(alpha = 0.34f),
                start = Offset(0f, cy),
                end = Offset(size.width, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round
            )
            // Crisp white active progress
            drawLine(
                color = Color.White,
                start = Offset(0f, cy),
                end = Offset(fillX, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round
            )
            // Soft outer thumb halo
            drawCircle(
                color = Color.White.copy(alpha = 0.28f),
                radius = thumbR * 1.65f,
                center = Offset(fillX, cy)
            )
            // Solid pure white orb thumb
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(fillX, cy)
            )
        }
    }
}

@Composable
private fun AuraVioletProgressScrubber(
    progress: Float,
    onSeekFraction: (Float) -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "auraBar")
    val pulse by infinite.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "auraBarPulse"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
            val cy = size.height / 2f
            val trackH = 5.dp.toPx()
            val thumbR = 7.5.dp.toPx()
            val fillX = (size.width * progress).coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))

            // Smoked translucent remaining track
            drawLine(
                color = Color(0xFFCBD5E1).copy(alpha = 0.30f),
                start = Offset(0f, cy),
                end = Offset(size.width, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round
            )
            // Outer neon violet glow bloom
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFFD946EF).copy(alpha = 0.42f * pulse),
                        Color(0xFF8B5CF6).copy(alpha = 0.56f * pulse),
                        Color(0xFF6366F1).copy(alpha = 0.62f * pulse)
                    ),
                    startX = 0f,
                    endX = fillX.coerceAtLeast(1f)
                ),
                start = Offset(0f, cy),
                end = Offset(fillX, cy),
                strokeWidth = trackH * 2.7f,
                cap = StrokeCap.Round
            )
            // Core luminous violet-magenta progress bar
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFFE879F9),
                        Color(0xFFA855F7),
                        Color(0xFF818CF8),
                        Color.White
                    ),
                    startX = 0f,
                    endX = fillX.coerceAtLeast(1f)
                ),
                start = Offset(0f, cy),
                end = Offset(fillX, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round
            )
            // Radiant violet-white orb halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White,
                        Color(0xFFA855F7).copy(alpha = 0.85f * pulse),
                        Color.Transparent
                    ),
                    center = Offset(fillX, cy),
                    radius = thumbR * 2.4f
                ),
                radius = thumbR * 2.4f,
                center = Offset(fillX, cy)
            )
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(fillX, cy)
            )
        }
    }
}

/**
 * Animated Swirling Violet Flame & Smoke Aura Play/Pause Sphere (Exact Image 2).
 */
@Composable
private fun AuraVioletFlamePlayButton(
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "auraFlame")
    val swirlAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing)
        ),
        label = "swirlAngle"
    )
    val flameBreath by infinite.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "flameBreath"
    )

    Box(
        modifier = Modifier.size(94.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val baseR = 32.dp.toPx()

            // Outer ambient violet energy halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFA855F7).copy(alpha = 0.44f * flameBreath),
                        Color(0xFF6D28D9).copy(alpha = 0.22f),
                        Color.Transparent
                    ),
                    center = c,
                    radius = baseR * 1.65f * flameBreath
                ),
                radius = baseR * 1.65f * flameBreath,
                center = c
            )

            // Swirling flame wisps orbiting the transparent glass sphere
            rotate(degrees = swirlAngle, pivot = c) {
                for (i in 0 until 3) {
                    val startDeg = i * 120f
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFFD946EF).copy(alpha = 0.85f),
                                Color(0xFF8B5CF6).copy(alpha = 0.90f),
                                Color(0xFFC084FC).copy(alpha = 0.55f),
                                Color.Transparent
                            ),
                            center = c
                        ),
                        startAngle = startDeg,
                        sweepAngle = 78f,
                        useCenter = false,
                        topLeft = Offset(c.x - baseR * 1.18f, c.y - baseR * 1.06f),
                        size = Size(baseR * 2.36f, baseR * 2.12f),
                        style = Stroke(width = 5.5.dp.toPx() * flameBreath, cap = StrokeCap.Round)
                    )
                }
            }

            // Counter-rotating magenta-violet ember wisps
            rotate(degrees = -swirlAngle * 1.35f, pivot = c) {
                for (i in 0 until 4) {
                    val rad = (i * 90f + 24f) * (PI / 180.0)
                    val emberCenter = Offset(
                        x = c.x + (cos(rad) * baseR * 1.24f * flameBreath).toFloat(),
                        y = c.y + (sin(rad) * baseR * 1.10f).toFloat()
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFFF0ABFC),
                                Color(0xFF9333EA).copy(alpha = 0.6f),
                                Color.Transparent
                            ),
                            center = emberCenter,
                            radius = 6.dp.toPx()
                        ),
                        radius = 6.dp.toPx(),
                        center = emberCenter
                    )
                }
            }
        }

        // Transparent Glass Play/Pause Sphere inside the flame ring
        Box(
            modifier = Modifier
                .size(66.dp)
                .clip(CircleShape)
                .auraVioletGlass(cornerRadius = 33.dp, elevated = true)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                tint = Color.White,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

// =================================================================================================
// 4 ANIMATED BUFFERING UI PACKS (Exact Images 4 & 5 — Smooth 60fps Compose Canvas Animations)
// =================================================================================================

@Composable
internal fun PlugAnimatedBufferingOverlay(
    pack: KestrelUiPack,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    when (pack) {
        KestrelUiPack.BUFFERING_TORII_MIST -> ToriiMistBufferingAnimation(
            modifier = modifier,
            compact = compact
        )
        KestrelUiPack.BUFFERING_ANIME_STARLIGHT -> AnimeStarlightBufferingAnimation(
            modifier = modifier,
            compact = compact
        )
        KestrelUiPack.BUFFERING_SLEEPING_KITTY -> SleepingKittyBufferingAnimation(
            modifier = modifier,
            compact = compact
        )
        KestrelUiPack.BUFFERING_SAKURA_TORII -> SakuraToriiBufferingAnimation(
            modifier = modifier,
            compact = compact
        )
        else -> ToriiMistBufferingAnimation(modifier = modifier, compact = compact)
    }
}

/**
 * Buffering Style 1: Torii Mist Shrine (Image 4)
 * Rotating luminous silver-glass broken ring around misty Mt. Fuji & Torii gate over shimmering water.
 */
@Composable
private fun ToriiMistBufferingAnimation(
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val infinite = rememberInfiniteTransition(label = "toriiMist")
    val ringRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing)),
        label = "ringRot"
    )
    val drift by infinite.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mistDrift"
    )
    val petalPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing)),
        label = "petalPhase"
    )

    val canvasSize = if (compact) 118.dp else 188.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp)
    ) {
        Canvas(modifier = Modifier.size(canvasSize)) {
            val w = size.width
            val h = size.height
            val c = Offset(w / 2f, h / 2f)
            val ringR = w * 0.34f

            // Soft luminous mist aura behind scene
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFE2E8F0).copy(alpha = 0.24f),
                        Color(0xFF94A3B8).copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = c,
                    radius = ringR * 1.45f
                ),
                radius = ringR * 1.45f,
                center = c
            )

            // Rotating dual broken silver-glass arcs
            rotate(degrees = ringRotation, pivot = c) {
                val strokePx = w * 0.036f
                val arcTopLeft = Offset(c.x - ringR, c.y - ringR)
                val arcSize = Size(ringR * 2f, ringR * 2f)
                drawArc(
                    brush = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.92f), Color(0xFF94A3B8).copy(alpha = 0.52f))
                    ),
                    startAngle = -82f,
                    sweepAngle = 154f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
                drawArc(
                    brush = Brush.linearGradient(
                        listOf(Color(0xFFCBD5E1).copy(alpha = 0.56f), Color.White.copy(alpha = 0.94f))
                    ),
                    startAngle = 98f,
                    sweepAngle = 154f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }

            // Mt. Fuji silhouette inside circle
            val horizonY = c.y + ringR * 0.30f
            val fujiPath = Path().apply {
                moveTo(c.x - ringR * 0.64f, horizonY)
                lineTo(c.x - ringR * 0.14f, c.y - ringR * 0.08f)
                lineTo(c.x + ringR * 0.14f, c.y - ringR * 0.08f)
                lineTo(c.x + ringR * 0.64f, horizonY)
                close()
            }
            drawPath(fujiPath, color = Color(0xFFCBD5E1).copy(alpha = 0.45f))

            // Torii Gate silhouette
            drawToriiSilhouette(
                centerX = c.x,
                baseY = horizonY,
                scale = ringR * 0.56f,
                color = Color(0xFFE2E8F0).copy(alpha = 0.88f)
            )

            // Animated shimmering water reflection ripples below Torii
            for (i in 0 until 5) {
                val ry = horizonY + (i + 1) * (ringR * 0.095f)
                val halfSpan = ringR * (0.48f - i * 0.07f) + drift * w * 0.015f * if (i % 2 == 0) 1f else -1f
                drawLine(
                    color = Color(0xFFE2E8F0).copy(alpha = (0.55f - i * 0.09f).coerceAtLeast(0.12f)),
                    start = Offset(c.x - halfSpan, ry),
                    end = Offset(c.x + halfSpan, ry),
                    strokeWidth = (2.2f - i * 0.25f).dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Drifting swirling mist clouds (left & right)
            val cloudAlpha = 0.72f
            val leftCloudX = c.x - ringR * 0.78f + drift * w * 0.03f
            val leftCloudY = c.y + ringR * 0.34f
            drawMistCloud(Offset(leftCloudX, leftCloudY), ringR * 0.32f, Color.White.copy(alpha = cloudAlpha))

            val rightCloudX = c.x + ringR * 0.76f - drift * w * 0.035f
            val rightCloudY = c.y - ringR * 0.28f
            drawMistCloud(Offset(rightCloudX, rightCloudY), ringR * 0.36f, Color.White.copy(alpha = cloudAlpha))

            // Drifting sakura petals
            for (p in 0 until 6) {
                val t = (petalPhase + p * 0.17f) % 1f
                val px = c.x + cos((p * 62f + t * 140f) * PI / 180.0).toFloat() * ringR * 1.15f
                val py = (c.y - ringR * 1.1f) + t * ringR * 2.2f
                drawOval(
                    color = Color.White.copy(alpha = (1f - kotlin.math.abs(t - 0.5f) * 1.8f).coerceIn(0.15f, 0.85f)),
                    topLeft = Offset(px, py),
                    size = Size(w * 0.036f, w * 0.022f)
                )
            }
        }

        if (!compact) {
            Text(
                text = "Buffering...",
                color = Color(0xFFE2E8F0),
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.6.sp
            )
        }
    }
}

/**
 * Buffering Style 2: Anime Starlight Ring (Image 5 Left)
 * Dual-tone luminous silver & violet gradient rotating ring with orbiting stars & wind ribbons.
 */
@Composable
private fun AnimeStarlightBufferingAnimation(
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val infinite = rememberInfiniteTransition(label = "starlight")
    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "spin"
    )
    val twinkle by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "twinkle"
    )

    val canvasSize = if (compact) 114.dp else 182.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)
    ) {
        Canvas(modifier = Modifier.size(canvasSize)) {
            val w = size.width
            val h = size.height
            val c = Offset(w / 2f, h / 2f)
            val r = w * 0.34f

            // Inner soft starlight glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFC084FC).copy(alpha = 0.24f),
                        Color(0xFF94A3B8).copy(alpha = 0.10f),
                        Color.Transparent
                    ),
                    center = c,
                    radius = r * 1.4f
                ),
                radius = r * 1.4f,
                center = c
            )

            // Frosted base silver circle
            drawCircle(
                color = Color.White.copy(alpha = 0.24f),
                radius = r,
                center = c,
                style = Stroke(width = w * 0.032f)
            )

            // Rotating silver-to-violet glowing progress arc
            rotate(degrees = spin, pivot = c) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0xFFE2E8F0).copy(alpha = 0.85f),
                            Color(0xFFA78BFA),
                            Color(0xFFC084FC),
                            Color.White
                        ),
                        center = c
                    ),
                    startAngle = -90f,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = w * 0.044f, cap = StrokeCap.Round)
                )
            }

            // Counter-rotating swirling wind ribbons
            rotate(degrees = -spin * 0.55f, pivot = c) {
                drawArc(
                    color = Color(0xFFE9D5FF).copy(alpha = 0.42f),
                    startAngle = 20f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.24f, c.y - r * 0.88f),
                    size = Size(r * 2.48f, r * 1.76f),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = Color.White.copy(alpha = 0.34f),
                    startAngle = 200f,
                    sweepAngle = 95f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.18f, c.y - r * 0.94f),
                    size = Size(r * 2.36f, r * 1.88f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Stylized anime silhouette bust looking skyward inside ring
            drawCircle(
                color = Color(0xFFE2E8F0).copy(alpha = 0.74f),
                radius = r * 0.25f,
                center = Offset(c.x + r * 0.02f, c.y - r * 0.06f)
            )
            val shoulderPath = Path().apply {
                moveTo(c.x - r * 0.44f, c.y + r * 0.80f)
                quadraticTo(c.x - r * 0.28f, c.y + r * 0.24f, c.x + r * 0.04f, c.y + r * 0.24f)
                quadraticTo(c.x + r * 0.36f, c.y + r * 0.24f, c.x + r * 0.42f, c.y + r * 0.80f)
                close()
            }
            drawPath(
                path = shoulderPath,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFE2E8F0).copy(alpha = 0.65f), Color.Transparent),
                    startY = c.y + r * 0.18f,
                    endY = c.y + r * 0.92f
                )
            )

            // Swirling lower cloud tuft
            drawMistCloud(Offset(c.x + r * 0.56f, c.y + r * 0.52f), r * 0.34f, Color.White.copy(alpha = 0.72f))

            // Twinkling 4-point stars
            val starOffsets = listOf(
                Offset(c.x - r * 0.82f, c.y - r * 0.92f),
                Offset(c.x + r * 1.06f, c.y - r * 0.28f),
                Offset(c.x - r * 1.10f, c.y + r * 0.42f),
                Offset(c.x + r * 0.65f, c.y + r * 0.98f)
            )
            starOffsets.forEachIndexed { idx, pt ->
                val a = if (idx % 2 == 0) twinkle else 1.35f - twinkle
                drawFourPointStar(pt, w * 0.035f, Color(0xFFE9D5FF).copy(alpha = a.coerceIn(0.2f, 1f)))
            }
        }

        if (!compact) {
            BufferingOrnamentCaption(text = "Buffering...", glyph = "✦")
        }
    }
}

/**
 * Buffering Style 3: Sleeping Kitty Glass Bar (Image 5 Center)
 * Breathing white kitten resting atop a translucent glass capsule progress bar with rising Zzz & paws.
 */
@Composable
private fun SleepingKittyBufferingAnimation(
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val infinite = rememberInfiniteTransition(label = "kitty")
    val breath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "kittyBreath"
    )
    val barProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing)),
        label = "kittyBar"
    )

    val widthDp = if (compact) 144.dp else 212.dp
    val heightDp = if (compact) 96.dp else 138.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)
    ) {
        Canvas(modifier = Modifier.width(widthDp).height(heightDp)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f

            // Crystal white frosted glass capsule bar at bottom
            val barW = w * 0.86f
            val barH = h * 0.27f
            val barLeft = (w - barW) / 2f
            val barTop = h * 0.64f
            val barRadius = CornerRadius(barH / 2f, barH / 2f)

            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.34f),
                        Color(0xFFE2E8F0).copy(alpha = 0.16f),
                        Color.White.copy(alpha = 0.28f)
                    ),
                    startY = barTop,
                    endY = barTop + barH
                ),
                topLeft = Offset(barLeft, barTop),
                size = Size(barW, barH),
                cornerRadius = barRadius
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.72f),
                topLeft = Offset(barLeft, barTop),
                size = Size(barW, barH),
                cornerRadius = barRadius,
                style = Stroke(width = 1.4.dp.toPx())
            )

            // Animated filling glass segments inside the capsule
            val segCount = 8
            val activeSegs = ((barProgress * (segCount + 1)).toInt()).coerceIn(1, segCount)
            val segGap = barW * 0.036f
            val segW = barW * 0.052f
            val segH = barH * 0.50f
            val segStartX = barLeft + barW * 0.11f
            val segTop = barTop + (barH - segH) / 2f
            for (i in 0 until segCount) {
                val lit = i < activeSegs
                drawRoundRect(
                    color = if (lit) Color(0xFFC4B5FD).copy(alpha = 0.90f) else Color.White.copy(alpha = 0.18f),
                    topLeft = Offset(segStartX + i * (segW + segGap), segTop),
                    size = Size(segW, segH),
                    cornerRadius = CornerRadius(segW / 2f, segW / 2f)
                )
            }

            // Cute sleeping white kitten resting atop the glass bar (gentle breathing lift)
            val lift = -breath * h * 0.025f
            val catOutline = Color(0xFF94A3B8)
            val catFill = Color(0xFFF8FAFC)
            val bodyCenterY = barTop - h * 0.06f + lift

            // Curled tail swaying gently
            val tailPath = Path().apply {
                moveTo(cx + w * 0.18f, bodyCenterY + h * 0.02f)
                cubicTo(
                    cx + w * 0.30f, bodyCenterY - h * 0.04f + lift,
                    cx + w * 0.28f, bodyCenterY - h * 0.18f,
                    cx + w * 0.17f, bodyCenterY - h * 0.15f
                )
            }
            drawPath(tailPath, color = catFill, style = Stroke(width = w * 0.055f, cap = StrokeCap.Round))
            drawPath(tailPath, color = catOutline.copy(alpha = 0.7f), style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round))

            // Kitten rounded body
            drawOval(
                color = catFill,
                topLeft = Offset(cx - w * 0.02f, bodyCenterY - h * 0.14f),
                size = Size(w * 0.26f, h * 0.22f)
            )
            drawOval(
                color = catOutline.copy(alpha = 0.75f),
                topLeft = Offset(cx - w * 0.02f, bodyCenterY - h * 0.14f),
                size = Size(w * 0.26f, h * 0.22f),
                style = Stroke(width = 1.2.dp.toPx())
            )

            // Kitten ears
            val leftEar = Path().apply {
                moveTo(cx - w * 0.16f, bodyCenterY - h * 0.14f)
                lineTo(cx - w * 0.18f, bodyCenterY - h * 0.31f)
                lineTo(cx - w * 0.05f, bodyCenterY - h * 0.22f)
                close()
            }
            val rightEar = Path().apply {
                moveTo(cx + w * 0.01f, bodyCenterY - h * 0.22f)
                lineTo(cx + w * 0.12f, bodyCenterY - h * 0.32f)
                lineTo(cx + w * 0.12f, bodyCenterY - h * 0.14f)
                close()
            }
            drawPath(leftEar, color = catFill)
            drawPath(leftEar, color = catOutline.copy(alpha = 0.75f), style = Stroke(width = 1.2.dp.toPx()))
            drawPath(rightEar, color = catFill)
            drawPath(rightEar, color = catOutline.copy(alpha = 0.75f), style = Stroke(width = 1.2.dp.toPx()))

            // Kitten head resting gently on bar
            drawOval(
                color = catFill,
                topLeft = Offset(cx - w * 0.18f, bodyCenterY - h * 0.24f),
                size = Size(w * 0.30f, h * 0.30f)
            )
            drawOval(
                color = catOutline.copy(alpha = 0.75f),
                topLeft = Offset(cx - w * 0.18f, bodyCenterY - h * 0.24f),
                size = Size(w * 0.30f, h * 0.30f),
                style = Stroke(width = 1.2.dp.toPx())
            )

            // Sleeping closed eyes
            drawArc(
                color = Color(0xFF475569),
                startAngle = 15f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(cx - w * 0.13f, bodyCenterY - h * 0.08f),
                size = Size(w * 0.07f, h * 0.045f),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
            )
            drawArc(
                color = Color(0xFF475569),
                startAngle = 15f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(cx - w * 0.01f, bodyCenterY - h * 0.09f),
                size = Size(w * 0.07f, h * 0.045f),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
            )

            // Little resting front paw draped over the glass bar rim
            drawOval(
                color = catFill,
                topLeft = Offset(cx + w * 0.02f, barTop - h * 0.03f),
                size = Size(w * 0.085f, h * 0.09f)
            )
            drawOval(
                color = catOutline.copy(alpha = 0.75f),
                topLeft = Offset(cx + w * 0.02f, barTop - h * 0.03f),
                size = Size(w * 0.085f, h * 0.09f),
                style = Stroke(width = 1.2.dp.toPx())
            )

            // Floating paw prints on left side
            drawCircle(Color(0xFFCBD5E1).copy(alpha = 0.55f), w * 0.028f, Offset(cx - w * 0.31f, h * 0.42f))
            drawCircle(Color(0xFFCBD5E1).copy(alpha = 0.55f), w * 0.012f, Offset(cx - w * 0.34f, h * 0.36f))
            drawCircle(Color(0xFFCBD5E1).copy(alpha = 0.55f), w * 0.012f, Offset(cx - w * 0.31f, h * 0.34f))
            drawCircle(Color(0xFFCBD5E1).copy(alpha = 0.55f), w * 0.012f, Offset(cx - w * 0.28f, h * 0.36f))

            // Animated rising Z z Z sleep symbols
            for (z in 0 until 3) {
                val zPhase = (barProgress + z * 0.33f) % 1f
                val zx = cx + w * (0.14f + z * 0.07f)
                val zy = h * (0.34f - zPhase * 0.24f)
                val sz = w * (0.042f + z * 0.012f)
                val zAlpha = (1f - kotlin.math.abs(zPhase - 0.5f) * 1.9f).coerceIn(0.15f, 0.92f)
                val zPath = Path().apply {
                    moveTo(zx, zy)
                    lineTo(zx + sz, zy)
                    lineTo(zx, zy + sz)
                    lineTo(zx + sz, zy + sz)
                }
                drawPath(
                    path = zPath,
                    color = Color(0xFFE2E8F0).copy(alpha = zAlpha),
                    style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        if (!compact) {
            BufferingOrnamentCaption(text = "Buffering...", glyph = "🐾")
        }
    }
}

/**
 * Buffering Style 4: Sakura Torii Radiant Spinner (Image 5 Right)
 * Glowing 12-petal radial spinner inside a moonlit Torii gate framed by swaying cherry blossoms.
 */
@Composable
private fun SakuraToriiBufferingAnimation(
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val infinite = rememberInfiniteTransition(label = "sakuraTorii")
    val spokeIndex by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 12f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "spokeIdx"
    )
    val sway by infinite.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sakuraSway"
    )

    val canvasSize = if (compact) 118.dp else 192.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)
    ) {
        Canvas(modifier = Modifier.size(canvasSize)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val horizonY = h * 0.68f

            // Luminous moon disc behind Torii
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.32f),
                        Color(0xFFE2E8F0).copy(alpha = 0.12f),
                        Color.Transparent
                    ),
                    center = Offset(cx, h * 0.34f),
                    radius = w * 0.28f
                ),
                radius = w * 0.28f,
                center = Offset(cx, h * 0.34f)
            )

            // Torii gate silhouette
            drawToriiSilhouette(
                centerX = cx,
                baseY = horizonY,
                scale = w * 0.34f,
                color = Color(0xFFCBD5E1).copy(alpha = 0.72f)
            )

            // Overhanging sakura cherry blossom branch at top-right
            val branchPath = Path().apply {
                moveTo(w * 0.98f, h * 0.24f)
                quadraticTo(w * 0.80f, h * 0.22f + sway * h * 0.015f, w * 0.60f, h * 0.14f + sway * h * 0.02f)
            }
            drawPath(
                path = branchPath,
                color = Color(0xFF94A3B8).copy(alpha = 0.80f),
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
            )
            val blossomCenters = listOf(
                Offset(w * 0.66f, h * 0.16f + sway * 3f),
                Offset(w * 0.76f, h * 0.13f + sway * 2f),
                Offset(w * 0.84f, h * 0.22f + sway * 2f),
                Offset(w * 0.72f, h * 0.25f + sway * 3f),
                Offset(w * 0.90f, h * 0.16f + sway * 1.5f)
            )
            blossomCenters.forEach { bc ->
                drawCircle(Color(0xFFF5D0FE).copy(alpha = 0.82f), w * 0.032f, bc)
                drawCircle(Color.White.copy(alpha = 0.92f), w * 0.014f, bc)
            }

            // Shimmering water reflection below Torii
            for (i in 0 until 4) {
                val ry = horizonY + (i + 1) * (h * 0.055f)
                val span = w * (0.36f - i * 0.05f) + sway * w * 0.014f * if (i % 2 == 0) 1f else -1f
                drawLine(
                    color = Color(0xFFE2E8F0).copy(alpha = (0.48f - i * 0.09f).coerceAtLeast(0.12f)),
                    start = Offset(cx - span, ry),
                    end = Offset(cx + span, ry),
                    strokeWidth = (2.2f - i * 0.3f).dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Glowing 12-petal radiant spinner centered inside the Torii gate
            val spinnerCenter = Offset(cx, horizonY - h * 0.12f)
            val innerR = w * 0.068f
            val outerR = w * 0.135f
            val activeHead = spokeIndex.toInt() % 12

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFE9D5FF).copy(alpha = 0.45f),
                        Color(0xFFA855F7).copy(alpha = 0.18f),
                        Color.Transparent
                    ),
                    center = spinnerCenter,
                    radius = outerR * 1.6f
                ),
                radius = outerR * 1.6f,
                center = spinnerCenter
            )

            for (i in 0 until 12) {
                val dist = (activeHead - i + 12) % 12
                val alpha = (1f - dist / 12f).coerceIn(0.18f, 1f)
                val angleRad = (i * 30.0 - 90.0) * (PI / 180.0)
                val start = Offset(
                    spinnerCenter.x + (cos(angleRad) * innerR).toFloat(),
                    spinnerCenter.y + (sin(angleRad) * innerR).toFloat()
                )
                val end = Offset(
                    spinnerCenter.x + (cos(angleRad) * outerR).toFloat(),
                    spinnerCenter.y + (sin(angleRad) * outerR).toFloat()
                )
                drawLine(
                    color = Color.White.copy(alpha = alpha),
                    start = start,
                    end = end,
                    strokeWidth = w * 0.026f,
                    cap = StrokeCap.Round
                )
            }
        }

        if (!compact) {
            BufferingOrnamentCaption(text = "Buffering...", glyph = "⛩")
        }
    }
}

@Composable
private fun BufferingOrnamentCaption(
    text: String,
    glyph: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = text,
            color = Color(0xFFE2E8F0),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.5.sp
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.34f))
            )
            Text(
                text = glyph,
                color = Color(0xFFE2E8F0).copy(alpha = 0.90f),
                fontSize = 12.sp
            )
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.34f))
            )
        }
    }
}

private fun DrawScope.drawToriiSilhouette(
    centerX: Float,
    baseY: Float,
    scale: Float,
    color: Color
) {
    val pillarOffset = scale * 0.36f
    val pillarHeight = scale * 0.92f
    val pillarWidth = scale * 0.11f

    // Left & right vertical pillars
    drawLine(
        color = color,
        start = Offset(centerX - pillarOffset, baseY),
        end = Offset(centerX - pillarOffset * 0.92f, baseY - pillarHeight),
        strokeWidth = pillarWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(centerX + pillarOffset, baseY),
        end = Offset(centerX + pillarOffset * 0.92f, baseY - pillarHeight),
        strokeWidth = pillarWidth,
        cap = StrokeCap.Round
    )
    // Lower horizontal tie beam (Nuki)
    drawLine(
        color = color,
        start = Offset(centerX - pillarOffset * 1.42f, baseY - pillarHeight * 0.72f),
        end = Offset(centerX + pillarOffset * 1.42f, baseY - pillarHeight * 0.72f),
        strokeWidth = pillarWidth * 0.85f,
        cap = StrokeCap.Round
    )
    // Curved top lintel (Kasagi)
    val topArc = Path().apply {
        moveTo(centerX - pillarOffset * 1.72f, baseY - pillarHeight * 1.04f)
        quadraticTo(
            centerX, baseY - pillarHeight * 0.88f,
            centerX + pillarOffset * 1.72f, baseY - pillarHeight * 1.04f
        )
    }
    drawPath(topArc, color = color, style = Stroke(width = pillarWidth * 1.25f, cap = StrokeCap.Round))
    // Center tablet (Gakuzuka)
    drawLine(
        color = color,
        start = Offset(centerX, baseY - pillarHeight * 0.92f),
        end = Offset(centerX, baseY - pillarHeight * 0.72f),
        strokeWidth = pillarWidth * 0.85f
    )
}

private fun DrawScope.drawMistCloud(
    center: Offset,
    radius: Float,
    color: Color
) {
    drawCircle(color = color.copy(alpha = color.alpha * 0.85f), radius = radius * 0.56f, center = center)
    drawCircle(
        color = color.copy(alpha = color.alpha * 0.72f),
        radius = radius * 0.44f,
        center = Offset(center.x - radius * 0.46f, center.y + radius * 0.14f)
    )
    drawCircle(
        color = color.copy(alpha = color.alpha * 0.78f),
        radius = radius * 0.48f,
        center = Offset(center.x + radius * 0.46f, center.y + radius * 0.10f)
    )
}

private fun DrawScope.drawFourPointStar(
    center: Offset,
    radius: Float,
    color: Color
) {
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x, center.y, center.x + radius, center.y)
        quadraticTo(center.x, center.y, center.x, center.y + radius)
        quadraticTo(center.x, center.y, center.x - radius, center.y)
        quadraticTo(center.x, center.y, center.x, center.y - radius)
        close()
    }
    drawPath(path, color = color)
}
