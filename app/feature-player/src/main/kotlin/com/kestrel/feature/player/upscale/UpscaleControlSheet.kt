// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player.upscale

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kestrel.core.designsystem.KestrelTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full real-time Picture & Kestrel 4K Upscale control panel rendered inside
 * Kestrel's existing player drawer / bottom sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpscaleControlSheetContent(
    scopeState: UpscaleScopeState,
    isHdrVideo: Boolean,
    glRenderFailed: Boolean,
    sourceWidth: Int,
    sourceHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    onToggleThisTitleOnly: (Boolean) -> Unit,
    onUpdateSettings: ((VideoUpscaleSettings) -> VideoUpscaleSettings) -> Unit,
    onResetAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = KestrelTheme.colors
    val accent = colors.accent
    val surfaceCard = colors.surface
    val inkPrimary = colors.textPrimary
    val inkSecondary = colors.textSecondary
    val settings = scopeState.settings

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp)
    ) {
        // ------------------------------------------------------------------
        // Header + Active Preset + Reset All
        // ------------------------------------------------------------------
        item(key = "upscale_header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoFixHigh,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = "Picture & Kestrel 4K",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = inkPrimary
                            )
                            Text(
                                text = "Now: ${settings.picturePreset.displayName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = inkSecondary
                            )
                        }
                    }

                    Text(
                        text = "Reset all",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onResetAll)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                // Scope toggle: This title only
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceCard)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "This title only",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = inkPrimary
                        )
                        Text(
                            text = if (scopeState.thisTitleOnly) {
                                "Changes apply only to this title"
                            } else {
                                "Changes apply to all videos"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = inkSecondary
                        )
                    }
                    Switch(
                        checked = scopeState.thisTitleOnly,
                        onCheckedChange = onToggleThisTitleOnly,
                        colors = upscaleSwitchColors(accent)
                    )
                }

                Text(
                    text = if (isHdrVideo) {
                        "HDR stream detected — showing mastered HDR picture; SDR controls are paused automatically."
                    } else {
                        "HDR videos are always shown as mastered; these settings apply to normal (SDR) videos."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isHdrVideo) accent else inkSecondary
                )

                if (glRenderFailed) {
                    Text(
                        text = "GPU shader fallback active on this device — playing via standard hardware surface without interrupting your server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFFB74D)
                    )
                }
            }
        }

        // ------------------------------------------------------------------
        // Picture Tone Presets
        // ------------------------------------------------------------------
        item(key = "picture_presets") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Preset")
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PictureTonePreset.entries.forEach { preset ->
                        UpscaleChoiceChip(
                            label = preset.displayName,
                            selected = settings.picturePreset == preset,
                            onClick = {
                                onUpdateSettings { it.applyPicturePreset(preset) }
                            }
                        )
                    }
                }
                Text(
                    text = settings.picturePreset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = inkSecondary
                )
            }
        }

        // ------------------------------------------------------------------
        // Picture Controls: Clarity + Light and color
        // ------------------------------------------------------------------
        item(key = "picture_controls") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = inkSecondary.copy(alpha = 0.16f))
                SectionTitle("Picture controls")
                SubSectionCaption("Clarity")

                UpscaleLabeledSlider(
                    title = "Depth",
                    valueLabel = "${settings.depthPercent}%",
                    helpText = "Boosts local micro-contrast and shadow/highlight separation for deeper 3D-like image pop.",
                    value = settings.depthPercent.toFloat(),
                    valueRange = 0f..100f,
                    onValueChange = { v ->
                        val pct = v.roundToInt().coerceIn(0, 100)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, depthPercent = pct)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, depthPercent = 0)
                        }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Contrast",
                    valueLabel = String.format(Locale.US, "%.2f×", settings.contrast),
                    helpText = "Adjusts the separation between dark shadows and bright highlights.",
                    value = settings.contrast,
                    valueRange = 0.50f..2.00f,
                    onValueChange = { v ->
                        val c = VideoUpscaleSettings.round2(v).coerceIn(0.50f, 2.00f)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, contrast = c)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, contrast = 1.00f)
                        }
                    }
                )

                SubSectionCaption("Light and color")

                UpscaleLabeledSlider(
                    title = "Brightness",
                    valueLabel = "${settings.brightness}",
                    helpText = "Shifts overall luminance up or down without clipping contrast.",
                    value = settings.brightness.toFloat(),
                    valueRange = -50f..50f,
                    onValueChange = { v ->
                        val b = v.roundToInt().coerceIn(-50, 50)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, brightness = b)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, brightness = 0)
                        }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Saturation",
                    valueLabel = String.format(Locale.US, "%.2f×", settings.saturation),
                    helpText = "Controls color richness from grayscale (0.00×) to vivid color (2.00×).",
                    value = settings.saturation,
                    valueRange = 0.00f..2.00f,
                    onValueChange = { v ->
                        val s = VideoUpscaleSettings.round2(v).coerceIn(0.00f, 2.00f)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, saturation = s)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, saturation = 1.00f)
                        }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Gamma",
                    valueLabel = String.format(Locale.US, "%.2f×", settings.gamma),
                    helpText = "Tunes midtone brightness curve while preserving pure black and white endpoints.",
                    value = settings.gamma,
                    valueRange = 0.50f..2.00f,
                    onValueChange = { v ->
                        val g = VideoUpscaleSettings.round2(v).coerceIn(0.50f, 2.00f)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, gamma = g)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, gamma = 1.00f)
                        }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Hue",
                    valueLabel = "${settings.hueDegrees}°",
                    helpText = "Rotates the color wheel across the entire image (-180° to +180°).",
                    value = settings.hueDegrees.toFloat(),
                    valueRange = -180f..180f,
                    onValueChange = { v ->
                        val h = v.roundToInt().coerceIn(-180, 180)
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, hueDegrees = h)
                        }
                    },
                    onReset = {
                        onUpdateSettings {
                            it.copy(picturePreset = PictureTonePreset.CUSTOM, hueDegrees = 0)
                        }
                    }
                )
            }
        }

        // ------------------------------------------------------------------
        // Video Filter
        // ------------------------------------------------------------------
        item(key = "video_filter") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = inkSecondary.copy(alpha = 0.16f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionTitle("Video filter")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = settings.colorFilter.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = inkSecondary
                        )
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onUpdateSettings { it.copy(colorFilter = ColorLookFilter.OFF) }
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ColorLookFilter.entries.forEach { filter ->
                        UpscaleChoiceChip(
                            label = filter.displayName,
                            selected = settings.colorFilter == filter,
                            onClick = {
                                onUpdateSettings { it.copy(colorFilter = filter) }
                            }
                        )
                    }
                }
            }
        }

        // ------------------------------------------------------------------
        // Kestrel 4K Upscale Master Section
        // ------------------------------------------------------------------
        item(key = "upscale_engine_header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HorizontalDivider(color = inkSecondary.copy(alpha = 0.16f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Kestrel 4K Engine",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = inkPrimary
                        )
                        Text(
                            text = settings.activeSummaryLine(
                                srcWidth = sourceWidth,
                                srcHeight = sourceHeight,
                                outWidth = outputWidth,
                                outHeight = outputHeight
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (settings.upscaleEnabled) accent else inkSecondary
                        )
                    }
                    Switch(
                        checked = settings.upscaleEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(upscaleEnabled = enabled) }
                        },
                        colors = upscaleSwitchColors(accent)
                    )
                }

                // Target Resolution Cap (Up to 4K UHD 3840x2160)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubSectionCaption("Max output resolution")
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MaxUpscaleResolution.entries.forEach { res ->
                            UpscaleChoiceChip(
                                label = res.displayName,
                                selected = settings.maxResolution == res,
                                onClick = {
                                    onUpdateSettings { it.copy(maxResolution = res) }
                                }
                            )
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------------
        // Visual Looks (V2)
        // ------------------------------------------------------------------
        item(key = "visual_looks") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Visual looks (V2)")
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StylizeLookPreset.entries.forEach { look ->
                        UpscaleChoiceChip(
                            label = look.displayName,
                            selected = settings.stylizeLook == look,
                            onClick = {
                                onUpdateSettings { it.copy(stylizeLook = look) }
                            }
                        )
                    }
                }
                Text(
                    text = settings.stylizeLook.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = inkSecondary
                )
                if (settings.stylizeLook.replacesRestorePass) {
                    Text(
                        text = "Used instead of the Kestrel 4K restore pass, so the picture is not sharpened twice.",
                        style = MaterialTheme.typography.bodySmall,
                        color = accent.copy(alpha = 0.88f)
                    )
                }

                AnimatedVisibility(visible = settings.stylizeLook == StylizeLookPreset.RETRO_PIXEL) {
                    UpscaleLabeledSlider(
                        title = "Block size",
                        valueLabel = "${settings.pixelBlockSizePx} px",
                        helpText = "Sets the pixel block size for the Retro Pixel look (2 px to 32 px).",
                        value = settings.pixelBlockSizePx.toFloat(),
                        valueRange = 2f..32f,
                        onValueChange = { v ->
                            val px = v.roundToInt().coerceIn(2, 32)
                            onUpdateSettings { it.copy(pixelBlockSizePx = px) }
                        },
                        onReset = {
                            onUpdateSettings { it.copy(pixelBlockSizePx = 12) }
                        }
                    )
                }
            }
        }

        // ------------------------------------------------------------------
        // Filter Sliders: Passes, Edge threshold, Detail range, Film grain
        // ------------------------------------------------------------------
        item(key = "filter_sliders") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = inkSecondary.copy(alpha = 0.16f))
                SectionTitle("Filter")

                UpscaleLabeledSlider(
                    title = "Passes",
                    valueLabel = "${settings.passes}",
                    helpText = "How many times the super-resolution restore pass runs per frame (1 is fastest; 2–4 adds stronger edge refinement).",
                    value = settings.passes.toFloat(),
                    valueRange = 1f..4f,
                    steps = 2,
                    onValueChange = { v ->
                        val p = v.roundToInt().coerceIn(1, 4)
                        onUpdateSettings { it.copy(passes = p) }
                    },
                    onReset = {
                        onUpdateSettings { it.copy(passes = 1) }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Edge threshold",
                    valueLabel = "${settings.edgeThresholdPercent}%",
                    helpText = "Minimum edge gradient before sharpening kicks in. Raise to avoid amplifying noise in smooth skies.",
                    value = settings.edgeThresholdPercent.toFloat(),
                    valueRange = 0f..100f,
                    onValueChange = { v ->
                        val pct = v.roundToInt().coerceIn(0, 100)
                        onUpdateSettings { it.copy(edgeThresholdPercent = pct) }
                    },
                    onReset = {
                        onUpdateSettings { it.copy(edgeThresholdPercent = 20) }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Detail range",
                    valueLabel = "${settings.detailRangePercent}%",
                    helpText = "Controls sampling radius for detail recovery. Higher values sharpen softer, lower-resolution streams.",
                    value = settings.detailRangePercent.toFloat(),
                    valueRange = 0f..100f,
                    onValueChange = { v ->
                        val pct = v.roundToInt().coerceIn(0, 100)
                        onUpdateSettings { it.copy(detailRangePercent = pct) }
                    },
                    onReset = {
                        onUpdateSettings { it.copy(detailRangePercent = 30) }
                    }
                )

                UpscaleLabeledSlider(
                    title = "Film grain",
                    valueLabel = "${settings.filmGrainPercent}%",
                    helpText = "Adds subtle animated organic grain to reduce color banding in dark scenes.",
                    value = settings.filmGrainPercent.toFloat(),
                    valueRange = 0f..100f,
                    onValueChange = { v ->
                        val pct = v.roundToInt().coerceIn(0, 100)
                        onUpdateSettings { it.copy(filmGrainPercent = pct) }
                    },
                    onReset = {
                        onUpdateSettings { it.copy(filmGrainPercent = 0) }
                    }
                )
            }
        }

        // ------------------------------------------------------------------
        // Engine Mode (Standard V1 vs Pro V2) + Profile / Style / Custom
        // ------------------------------------------------------------------
        item(key = "engine_section") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = inkSecondary.copy(alpha = 0.16f))
                SectionTitle("Engine")
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UpscaleEngineMode.entries.forEach { mode ->
                        UpscaleChoiceChip(
                            label = mode.displayName,
                            selected = settings.engineMode == mode,
                            onClick = {
                                onUpdateSettings { it.copy(engineMode = mode) }
                            }
                        )
                    }
                }

                if (settings.engineMode == UpscaleEngineMode.LEGACY_V1) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubSectionCaption("Hardware tier")
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HardwareTier.entries.forEach { tier ->
                                UpscaleChoiceChip(
                                    label = tier.displayName,
                                    selected = settings.hardwareTier == tier,
                                    onClick = {
                                        onUpdateSettings { it.copy(hardwareTier = tier) }
                                    }
                                )
                            }
                        }
                        Text(
                            text = settings.hardwareTier.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = inkSecondary
                        )
                    }
                } else {
                    // Pro V2 Profile
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubSectionCaption("Profile")
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            UpscaleQualityProfile.entries.forEach { profile ->
                                UpscaleChoiceChip(
                                    label = profile.displayName,
                                    selected = settings.qualityProfile == profile,
                                    onClick = {
                                        onUpdateSettings { it.copy(qualityProfile = profile) }
                                    }
                                )
                            }
                        }
                        Text(
                            text = settings.qualityProfile.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = inkSecondary
                        )
                    }

                    // Pro V2 Style
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubSectionCaption("Mode")
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            UpscaleEnhanceStyle.entries.forEach { style ->
                                UpscaleChoiceChip(
                                    label = style.displayName,
                                    selected = settings.enhanceStyle == style,
                                    onClick = {
                                        onUpdateSettings { it.copy(enhanceStyle = style) }
                                    }
                                )
                            }
                        }
                        Text(
                            text = settings.enhanceStyle.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = inkSecondary
                        )
                    }

                    // Pro V2 Custom manual controls
                    AnimatedVisibility(visible = settings.qualityProfile == UpscaleQualityProfile.CUSTOM) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(surfaceCard)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SectionTitle("Custom")

                            UpscaleLabeledSlider(
                                title = "Detail restore",
                                valueLabel = "${settings.customRestorePercent}%",
                                helpText = "Strength of the contrast-adaptive detail restoration kernel.",
                                value = settings.customRestorePercent.toFloat(),
                                valueRange = 0f..100f,
                                onValueChange = { v ->
                                    val pct = v.roundToInt().coerceIn(0, 100)
                                    onUpdateSettings { it.copy(customRestorePercent = pct) }
                                },
                                onReset = {
                                    onUpdateSettings { it.copy(customRestorePercent = 85) }
                                }
                            )

                            UpscaleLabeledSlider(
                                title = "Line darkening",
                                valueLabel = "${settings.customLineDarkeningPercent}%",
                                helpText = "Deepens dark outlines and fine strokes for crisp edges.",
                                value = settings.customLineDarkeningPercent.toFloat(),
                                valueRange = 0f..100f,
                                onValueChange = { v ->
                                    val pct = v.roundToInt().coerceIn(0, 100)
                                    onUpdateSettings { it.copy(customLineDarkeningPercent = pct) }
                                },
                                onReset = {
                                    onUpdateSettings { it.copy(customLineDarkeningPercent = 60) }
                                }
                            )

                            UpscaleLabeledSlider(
                                title = "Noise reduction",
                                valueLabel = "${settings.customDenoisePercent}%",
                                helpText = "Smooths compression blocks and grain while keeping edges intact.",
                                value = settings.customDenoisePercent.toFloat(),
                                valueRange = 0f..100f,
                                onValueChange = { v ->
                                    val pct = v.roundToInt().coerceIn(0, 100)
                                    onUpdateSettings { it.copy(customDenoisePercent = pct) }
                                },
                                onReset = {
                                    onUpdateSettings { it.copy(customDenoisePercent = 35) }
                                }
                            )

                            UpscaleToggleRow(
                                title = "Wide reach",
                                subtitle = "Restores softer, blurrier detail (samples 2 pixels away)",
                                checked = settings.customWideReach,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(customWideReach = checked) }
                                }
                            )

                            UpscaleToggleRow(
                                title = "Diagonal samples",
                                subtitle = "More precise lines: 9 samples per pixel instead of 5",
                                checked = settings.customDiagonalSamples,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(customDiagonalSamples = checked) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = KestrelTheme.colors.textPrimary
    )
}

@Composable
private fun SubSectionCaption(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = KestrelTheme.colors.textSecondary
    )
}

@Composable
private fun UpscaleChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = KestrelTheme.colors
    val bg = if (selected) colors.accent else colors.surface
    val borderColor = if (selected) colors.accent else colors.textSecondary.copy(alpha = 0.24f)
    val contentColor = if (selected) Color(0xFF111318) else colors.textPrimary

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun UpscaleLabeledSlider(
    title: String,
    valueLabel: String,
    helpText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
    onReset: () -> Unit
) {
    val colors = KestrelTheme.colors
    var showHelp by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colors.textSecondary.copy(alpha = 0.18f))
                        .clickable { showHelp = !showHelp },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = "Info for $title",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary
                )
                Text(
                    text = "Reset",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onReset)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        AnimatedVisibility(visible = showHelp) {
            Text(
                text = helpText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
            )
        }

        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.textSecondary.copy(alpha = 0.25f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
        )
    }
}

@Composable
private fun UpscaleToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = KestrelTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = upscaleSwitchColors(colors.accent)
        )
    }
}

@Composable
private fun upscaleSwitchColors(accent: Color) = SwitchDefaults.colors(
    checkedThumbColor = Color(0xFF111318),
    checkedTrackColor = accent,
    uncheckedThumbColor = Color.White.copy(alpha = 0.78f),
    uncheckedTrackColor = Color.White.copy(alpha = 0.16f)
)
