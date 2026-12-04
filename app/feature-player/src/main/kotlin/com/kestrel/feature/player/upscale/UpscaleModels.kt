// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player.upscale

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Renamed picture tone presets providing full SDR color-grading looks.
 */
enum class PictureTonePreset(
    val displayName: String,
    val description: String,
    val depthPercent: Int,
    val contrast: Float,
    val brightness: Int,
    val saturation: Float,
    val gamma: Float,
    val hueDegrees: Int,
    val redGain: Float = 1.0f,
    val greenGain: Float = 1.0f,
    val blueGain: Float = 1.0f,
    val shadowLift: Float = 0.0f,
    val blackCrush: Float = 0.0f
) {
    STANDARD(
        displayName = "Standard",
        description = "The source picture, unchanged",
        depthPercent = 0,
        contrast = 1.00f,
        brightness = 0,
        saturation = 1.00f,
        gamma = 1.00f,
        hueDegrees = 0
    ),
    PUNCHY(
        displayName = "Punchy",
        description = "Richer color and a little more contrast",
        depthPercent = 22,
        contrast = 1.12f,
        brightness = 2,
        saturation = 1.24f,
        gamma = 0.98f,
        hueDegrees = 0
    ),
    GOLDEN_WARM(
        displayName = "Golden Warm",
        description = "Warmer whites and natural skin tones",
        depthPercent = 8,
        contrast = 1.03f,
        brightness = 2,
        saturation = 1.06f,
        gamma = 1.00f,
        hueDegrees = 0,
        redGain = 1.08f,
        greenGain = 1.01f,
        blueGain = 0.90f
    ),
    CRISP_COOL(
        displayName = "Crisp Cool",
        description = "Cooler, crisper whites and highlights",
        depthPercent = 10,
        contrast = 1.05f,
        brightness = 0,
        saturation = 1.02f,
        gamma = 0.99f,
        hueDegrees = 0,
        redGain = 0.92f,
        greenGain = 0.99f,
        blueGain = 1.09f
    ),
    SOFT_MATTE(
        displayName = "Soft Matte",
        description = "Softer contrast, lifted shadows, gentle color",
        depthPercent = 0,
        contrast = 0.90f,
        brightness = 6,
        saturation = 0.88f,
        gamma = 1.06f,
        hueDegrees = 0,
        redGain = 1.02f,
        greenGain = 1.00f,
        blueGain = 1.03f,
        shadowLift = 0.045f
    ),
    THEATER(
        displayName = "Theater",
        description = "Filmic contrast, rich shadows, subtle warmth",
        depthPercent = 18,
        contrast = 1.14f,
        brightness = -2,
        saturation = 0.96f,
        gamma = 1.04f,
        hueDegrees = 0,
        redGain = 1.04f,
        greenGain = 1.00f,
        blueGain = 0.94f,
        blackCrush = 0.02f
    ),
    DIM_NIGHT(
        displayName = "Dim Night",
        description = "Dimmer and warmer for dark rooms",
        depthPercent = 5,
        contrast = 0.96f,
        brightness = -12,
        saturation = 0.92f,
        gamma = 1.08f,
        hueDegrees = 0,
        redGain = 1.07f,
        greenGain = 0.97f,
        blueGain = 0.84f
    ),
    PAINTERLY(
        displayName = "Painterly",
        description = "Lush foliage, warm sunlit highlights, soft skies",
        depthPercent = 16,
        contrast = 1.06f,
        brightness = 4,
        saturation = 1.18f,
        gamma = 0.97f,
        hueDegrees = 2,
        redGain = 1.03f,
        greenGain = 1.06f,
        blueGain = 0.96f,
        shadowLift = 0.02f
    ),
    HYPER_GLOW(
        displayName = "Hyper Glow",
        description = "Bold color and strong contrast",
        depthPercent = 35,
        contrast = 1.22f,
        brightness = 3,
        saturation = 1.38f,
        gamma = 0.94f,
        hueDegrees = 0,
        redGain = 1.04f,
        greenGain = 0.98f,
        blueGain = 1.08f,
        blackCrush = 0.015f
    ),
    OLED_BLACK(
        displayName = "OLED Black",
        description = "Deep ink-black shadows for high-contrast screens",
        depthPercent = 28,
        contrast = 1.18f,
        brightness = -5,
        saturation = 1.08f,
        gamma = 1.06f,
        hueDegrees = 0,
        blackCrush = 0.045f
    ),
    CUSTOM(
        displayName = "Custom",
        description = "Your own picture controls",
        depthPercent = 0,
        contrast = 1.00f,
        brightness = 0,
        saturation = 1.00f,
        gamma = 1.00f,
        hueDegrees = 0
    )
}

/**
 * Color look filter applied after tone/color grading.
 */
enum class ColorLookFilter(val displayName: String, val shaderIndex: Int) {
    OFF("Off", 0),
    MONOCHROME("Monochrome", 1),
    AMBER_SEPIA("Amber Sepia", 2),
    RETRO_FILM("Retro Film", 3)
}

/**
 * Stylized visual looks for the Pro V2 pipeline.
 * When [replacesRestorePass] is true, the main multi-pass restore shader is skipped
 * so the picture is not double-sharpened or blurred unnecessarily.
 */
enum class StylizeLookPreset(
    val displayName: String,
    val description: String,
    val shaderIndex: Int,
    val replacesRestorePass: Boolean = false
) {
    CLEAN(
        displayName = "Clean",
        description = "The picture as it is, no look applied",
        shaderIndex = 0,
        replacesRestorePass = false
    ),
    EDGE_CLARITY(
        displayName = "Edge Clarity",
        description = "Sharper detail and crisper edges without halos",
        shaderIndex = 1,
        replacesRestorePass = true
    ),
    SHADOW_NOIR(
        displayName = "Shadow Noir",
        description = "Black and white, deep contrast, a soft vignette",
        shaderIndex = 2,
        replacesRestorePass = false
    ),
    CYBER_GLOW(
        displayName = "Cyber Glow",
        description = "Electric chroma highlights and luminous bloom",
        shaderIndex = 3,
        replacesRestorePass = false
    ),
    ANALOG_TAPE(
        displayName = "Analog Tape",
        description = "Tape look: color bleed, light noise and a drifting tracking line",
        shaderIndex = 4,
        replacesRestorePass = true
    ),
    SCANLINE_TUBE(
        displayName = "Scanline Tube",
        description = "Old TV: scanlines, a phosphor mask and a soft glow",
        shaderIndex = 5,
        replacesRestorePass = false
    ),
    RETRO_PIXEL(
        displayName = "Retro Pixel",
        description = "Big pixels and fewer colors, like an 8-bit game",
        shaderIndex = 6,
        replacesRestorePass = true
    )
}

/**
 * Engine architecture selector.
 */
enum class UpscaleEngineMode(val displayName: String) {
    LEGACY_V1("Standard V1"),
    PRO_V2("Pro V2")
}

/**
 * Hardware tier selector used when [UpscaleEngineMode.LEGACY_V1] is active.
 */
enum class HardwareTier(
    val displayName: String,
    val description: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val restoreStrength: Float,
    val lineDarkening: Float,
    val denoiseStrength: Float,
    val wideReach: Boolean,
    val diagonalSamples: Boolean
) {
    LITE(
        displayName = "Lite",
        description = "Low GPU usage (5 samples/px, up to 1080p)",
        maxWidth = 1920,
        maxHeight = 1080,
        restoreStrength = 0.45f,
        lineDarkening = 0.20f,
        denoiseStrength = 0.15f,
        wideReach = false,
        diagonalSamples = false
    ),
    STANDARD(
        displayName = "Standard",
        description = "Balanced clarity and speed (up to 1440p)",
        maxWidth = 2560,
        maxHeight = 1440,
        restoreStrength = 0.70f,
        lineDarkening = 0.42f,
        denoiseStrength = 0.25f,
        wideReach = false,
        diagonalSamples = false
    ),
    FLAGSHIP(
        displayName = "Flagship",
        description = "Full 9-sample 4K pipeline for high-end GPUs",
        maxWidth = 3840,
        maxHeight = 2160,
        restoreStrength = 0.92f,
        lineDarkening = 0.65f,
        denoiseStrength = 0.30f,
        wideReach = true,
        diagonalSamples = true
    )
}

/**
 * Quality profile selector used when [UpscaleEngineMode.PRO_V2] is active.
 */
enum class UpscaleQualityProfile(
    val displayName: String,
    val description: String,
    val defaultMaxWidth: Int,
    val defaultMaxHeight: Int,
    val restoreStrength: Float,
    val lineDarkening: Float,
    val denoiseStrength: Float,
    val wideReach: Boolean,
    val diagonalSamples: Boolean
) {
    FAST(
        displayName = "Fast",
        description = "Lightest: 5 samples per pixel, for older phones and TV boxes",
        defaultMaxWidth = 1920,
        defaultMaxHeight = 1080,
        restoreStrength = 0.45f,
        lineDarkening = 0.22f,
        denoiseStrength = 0.18f,
        wideReach = false,
        diagonalSamples = false
    ),
    BALANCED(
        displayName = "Balanced",
        description = "Clear lines at low cost; good on most phones",
        defaultMaxWidth = 2560,
        defaultMaxHeight = 1440,
        restoreStrength = 0.68f,
        lineDarkening = 0.42f,
        denoiseStrength = 0.28f,
        wideReach = false,
        diagonalSamples = false
    ),
    SHARP(
        displayName = "Sharp",
        description = "Stronger restore with diagonal samples (up to 4K)",
        defaultMaxWidth = 3840,
        defaultMaxHeight = 2160,
        restoreStrength = 0.82f,
        lineDarkening = 0.58f,
        denoiseStrength = 0.34f,
        wideReach = false,
        diagonalSamples = true
    ),
    ULTRA_4K(
        displayName = "Ultra 4K",
        description = "Strongest 4K restore and line darkening; needs a recent GPU",
        defaultMaxWidth = 3840,
        defaultMaxHeight = 2160,
        restoreStrength = 0.96f,
        lineDarkening = 0.78f,
        denoiseStrength = 0.40f,
        wideReach = true,
        diagonalSamples = true
    ),
    CUSTOM(
        displayName = "Custom",
        description = "Your own strength, lines, denoise and reach",
        defaultMaxWidth = 3840,
        defaultMaxHeight = 2160,
        restoreStrength = 0.80f,
        lineDarkening = 0.50f,
        denoiseStrength = 0.30f,
        wideReach = true,
        diagonalSamples = true
    )
}

/**
 * Enhancement style mode for the Pro V2 restore kernel.
 */
enum class UpscaleEnhanceStyle(
    val displayName: String,
    val description: String,
    val shaderIndex: Int
) {
    CRISP_EDGE(
        displayName = "Crisp Edge",
        description = "Restore detail. Best for clean sources",
        shaderIndex = 0
    ),
    DE_BLUR(
        displayName = "De-blur",
        description = "Tighten soft or blurry upscaled frames",
        shaderIndex = 1
    ),
    CLEAN_DENOISE(
        displayName = "Clean Denoise",
        description = "Smooth grain and blocks while keeping lines. For compressed sources",
        shaderIndex = 2
    )
}

/**
 * User-selectable maximum target upscaling resolution cap (up to full 4K UHD 3840x2160).
 */
enum class MaxUpscaleResolution(
    val displayName: String,
    val maxWidth: Int,
    val maxHeight: Int
) {
    FHD_1080P("1080p", 1920, 1080),
    QHD_1440P("1440p", 2560, 1440),
    UHD_4K("4K UHD", 3840, 2160)
}

/**
 * Resolved per-frame GPU parameters calculated from [VideoUpscaleSettings].
 */
data class EffectiveUpscaleParams(
    val upscaleEnabled: Boolean,
    val runRestorePass: Boolean,
    val restoreStrength: Float,
    val lineDarkening: Float,
    val denoiseStrength: Float,
    val wideReach: Boolean,
    val diagonalSamples: Boolean,
    val styleShaderIndex: Int,
    val iterations: Int,
    val edgeThreshold: Float,
    val detailRange: Float,
    val targetMaxWidth: Int,
    val targetMaxHeight: Int,
    val bicubicUpsample: Boolean,
    val samplesPerPixel: Int
)

/**
 * Complete persistent configuration for Picture Controls & Kestrel 4K Video Upscaling.
 */
data class VideoUpscaleSettings(
    // Picture preset & sliders
    val picturePreset: PictureTonePreset = PictureTonePreset.STANDARD,
    val depthPercent: Int = 0,           // 0..100
    val contrast: Float = 1.00f,         // 0.50..2.00
    val brightness: Int = 0,             // -50..50
    val saturation: Float = 1.00f,       // 0.00..2.00
    val gamma: Float = 1.00f,            // 0.50..2.00
    val hueDegrees: Int = 0,             // -180..180
    val colorFilter: ColorLookFilter = ColorLookFilter.OFF,

    // Kestrel 4K Upscale Engine
    val upscaleEnabled: Boolean = false,
    val maxResolution: MaxUpscaleResolution = MaxUpscaleResolution.UHD_4K,
    val stylizeLook: StylizeLookPreset = StylizeLookPreset.CLEAN,
    val pixelBlockSizePx: Int = 12,      // 2..32

    // Filter controls
    val passes: Int = 1,                 // 1..4
    val edgeThresholdPercent: Int = 20,  // 0..100
    val detailRangePercent: Int = 30,    // 0..100
    val filmGrainPercent: Int = 0,       // 0..100

    // Engine architecture & tuning
    val engineMode: UpscaleEngineMode = UpscaleEngineMode.PRO_V2,
    val hardwareTier: HardwareTier = HardwareTier.STANDARD,
    val qualityProfile: UpscaleQualityProfile = UpscaleQualityProfile.ULTRA_4K,
    val enhanceStyle: UpscaleEnhanceStyle = UpscaleEnhanceStyle.CRISP_EDGE,

    // Custom V2 parameters
    val customRestorePercent: Int = 85,      // 0..100
    val customLineDarkeningPercent: Int = 60,// 0..100
    val customDenoisePercent: Int = 35,      // 0..100
    val customWideReach: Boolean = true,
    val customDiagonalSamples: Boolean = true
) {
    /**
     * True when every single picture control, filter, grain, look, and upscale engine
     * is at neutral/default — allowing zero-overhead native PlayerView passthrough.
     */
    val isPassthrough: Boolean
        get() = !upscaleEnabled &&
            picturePreset == PictureTonePreset.STANDARD &&
            depthPercent == 0 &&
            abs(contrast - 1.0f) < 0.005f &&
            brightness == 0 &&
            abs(saturation - 1.0f) < 0.005f &&
            abs(gamma - 1.0f) < 0.005f &&
            hueDegrees == 0 &&
            colorFilter == ColorLookFilter.OFF &&
            filmGrainPercent == 0

    val needsContinuousAnimation: Boolean
        get() = filmGrainPercent > 0 ||
            (upscaleEnabled && stylizeLook == StylizeLookPreset.ANALOG_TAPE)

    fun effectiveParams(): EffectiveUpscaleParams {
        if (!upscaleEnabled) {
            return EffectiveUpscaleParams(
                upscaleEnabled = false,
                runRestorePass = false,
                restoreStrength = 0f,
                lineDarkening = 0f,
                denoiseStrength = 0f,
                wideReach = false,
                diagonalSamples = false,
                styleShaderIndex = 0,
                iterations = 0,
                edgeThreshold = edgeThresholdPercent / 100f,
                detailRange = detailRangePercent / 100f,
                targetMaxWidth = 0,
                targetMaxHeight = 0,
                bicubicUpsample = false,
                samplesPerPixel = 1
            )
        }

        val runRestore = !stylizeLook.replacesRestorePass
        val baseRestore: Float
        val baseLineDark: Float
        val baseDenoise: Float
        val baseWide: Boolean
        val baseDiag: Boolean
        val profileMaxW: Int
        val profileMaxH: Int

        if (engineMode == UpscaleEngineMode.LEGACY_V1) {
            baseRestore = hardwareTier.restoreStrength
            baseLineDark = hardwareTier.lineDarkening
            baseDenoise = hardwareTier.denoiseStrength
            baseWide = hardwareTier.wideReach
            baseDiag = hardwareTier.diagonalSamples
            profileMaxW = hardwareTier.maxWidth
            profileMaxH = hardwareTier.maxHeight
        } else {
            when (qualityProfile) {
                UpscaleQualityProfile.CUSTOM -> {
                    baseRestore = customRestorePercent / 100f
                    baseLineDark = customLineDarkeningPercent / 100f
                    baseDenoise = customDenoisePercent / 100f
                    baseWide = customWideReach
                    baseDiag = customDiagonalSamples
                    profileMaxW = maxResolution.maxWidth
                    profileMaxH = maxResolution.maxHeight
                }
                else -> {
                    baseRestore = qualityProfile.restoreStrength
                    baseLineDark = qualityProfile.lineDarkening
                    baseDenoise = qualityProfile.denoiseStrength
                    baseWide = qualityProfile.wideReach
                    baseDiag = qualityProfile.diagonalSamples
                    profileMaxW = qualityProfile.defaultMaxWidth
                    profileMaxH = qualityProfile.defaultMaxHeight
                }
            }
        }

        // Respect user's Max Upscale Resolution cap (up to 4K UHD 3840x2160)
        // If user chose Ultra 4K / Sharp / Custom / Flagship with 4K cap, full 3840x2160 is enabled.
        val resolvedMaxW = minOf(maxResolution.maxWidth, maxOf(profileMaxW, maxResolution.maxWidth.takeIf { qualityProfile == UpscaleQualityProfile.ULTRA_4K || qualityProfile == UpscaleQualityProfile.CUSTOM } ?: profileMaxW))
        val resolvedMaxH = minOf(maxResolution.maxHeight, maxOf(profileMaxH, maxResolution.maxHeight.takeIf { qualityProfile == UpscaleQualityProfile.ULTRA_4K || qualityProfile == UpscaleQualityProfile.CUSTOM } ?: profileMaxH))

        val bicubic = !(engineMode == UpscaleEngineMode.LEGACY_V1 && hardwareTier == HardwareTier.LITE) &&
            !(engineMode == UpscaleEngineMode.PRO_V2 && qualityProfile == UpscaleQualityProfile.FAST)

        return EffectiveUpscaleParams(
            upscaleEnabled = true,
            runRestorePass = runRestore,
            restoreStrength = baseRestore.coerceIn(0f, 1f),
            lineDarkening = baseLineDark.coerceIn(0f, 1f),
            denoiseStrength = baseDenoise.coerceIn(0f, 1f),
            wideReach = baseWide,
            diagonalSamples = baseDiag,
            styleShaderIndex = enhanceStyle.shaderIndex,
            iterations = passes.coerceIn(1, 4),
            edgeThreshold = (edgeThresholdPercent / 100f).coerceIn(0f, 1f),
            detailRange = (detailRangePercent / 100f).coerceIn(0.05f, 1f),
            targetMaxWidth = resolvedMaxW,
            targetMaxHeight = resolvedMaxH,
            bicubicUpsample = bicubic,
            samplesPerPixel = if (baseDiag) 9 else 5
        )
    }

    fun applyPicturePreset(preset: PictureTonePreset): VideoUpscaleSettings {
        if (preset == PictureTonePreset.CUSTOM) {
            return copy(picturePreset = PictureTonePreset.CUSTOM)
        }
        return copy(
            picturePreset = preset,
            depthPercent = preset.depthPercent,
            contrast = preset.contrast,
            brightness = preset.brightness,
            saturation = preset.saturation,
            gamma = preset.gamma,
            hueDegrees = preset.hueDegrees
        )
    }

    fun activeSummaryLine(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): String {
        if (!upscaleEnabled) return "Off"
        val eff = effectiveParams()
        val parts = mutableListOf<String>()
        if (engineMode == UpscaleEngineMode.LEGACY_V1) {
            parts += "Standard V1 · ${hardwareTier.displayName}"
        } else {
            parts += "${qualityProfile.displayName} · ${enhanceStyle.displayName}"
        }
        parts += "${eff.samplesPerPixel} samples/px"
        if (stylizeLook != StylizeLookPreset.CLEAN) {
            val lookTag = if (stylizeLook == StylizeLookPreset.RETRO_PIXEL) {
                "${stylizeLook.displayName} · ${pixelBlockSizePx} px"
            } else {
                stylizeLook.displayName
            }
            parts += lookTag
        }
        if (srcWidth > 0 && srcHeight > 0 && outWidth > 0 && outHeight > 0) {
            val outTag = when {
                outWidth >= 3800 || outHeight >= 2100 -> "4K"
                outWidth >= 2500 || outHeight >= 1400 -> "1440p"
                outWidth >= 1900 || outHeight >= 1060 -> "1080p"
                else -> "${outHeight}p"
            }
            parts += "${srcHeight}p → $outTag (${outWidth}×${outHeight})"
        } else {
            parts += "Up to ${maxResolution.displayName}"
        }
        return "Active: " + parts.joinToString(" · ")
    }

    fun shortControlBadge(): String {
        if (isPassthrough) return "Off"
        if (!upscaleEnabled) {
            return if (picturePreset != PictureTonePreset.STANDARD) picturePreset.displayName else "Tuned"
        }
        val tierLabel = if (engineMode == UpscaleEngineMode.LEGACY_V1) {
            hardwareTier.displayName
        } else {
            qualityProfile.displayName
        }
        return "$tierLabel · ${maxResolution.displayName}"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("picturePreset", picturePreset.name)
        put("depthPercent", depthPercent)
        put("contrast", contrast.toDouble())
        put("brightness", brightness)
        put("saturation", saturation.toDouble())
        put("gamma", gamma.toDouble())
        put("hueDegrees", hueDegrees)
        put("colorFilter", colorFilter.name)
        put("upscaleEnabled", upscaleEnabled)
        put("maxResolution", maxResolution.name)
        put("stylizeLook", stylizeLook.name)
        put("pixelBlockSizePx", pixelBlockSizePx)
        put("passes", passes)
        put("edgeThresholdPercent", edgeThresholdPercent)
        put("detailRangePercent", detailRangePercent)
        put("filmGrainPercent", filmGrainPercent)
        put("engineMode", engineMode.name)
        put("hardwareTier", hardwareTier.name)
        put("qualityProfile", qualityProfile.name)
        put("enhanceStyle", enhanceStyle.name)
        put("customRestorePercent", customRestorePercent)
        put("customLineDarkeningPercent", customLineDarkeningPercent)
        put("customDenoisePercent", customDenoisePercent)
        put("customWideReach", customWideReach)
        put("customDiagonalSamples", customDiagonalSamples)
    }

    companion object {
        val DEFAULT = VideoUpscaleSettings()

        fun fromJson(obj: JSONObject?): VideoUpscaleSettings {
            if (obj == null) return DEFAULT
            return VideoUpscaleSettings(
                picturePreset = enumOrDefault(obj.optString("picturePreset"), PictureTonePreset.STANDARD),
                depthPercent = obj.optInt("depthPercent", 0).coerceIn(0, 100),
                contrast = obj.optDouble("contrast", 1.0).toFloat().coerceIn(0.50f, 2.00f),
                brightness = obj.optInt("brightness", 0).coerceIn(-50, 50),
                saturation = obj.optDouble("saturation", 1.0).toFloat().coerceIn(0.00f, 2.00f),
                gamma = obj.optDouble("gamma", 1.0).toFloat().coerceIn(0.50f, 2.00f),
                hueDegrees = obj.optInt("hueDegrees", 0).coerceIn(-180, 180),
                colorFilter = enumOrDefault(obj.optString("colorFilter"), ColorLookFilter.OFF),
                upscaleEnabled = obj.optBoolean("upscaleEnabled", false),
                maxResolution = enumOrDefault(obj.optString("maxResolution"), MaxUpscaleResolution.UHD_4K),
                stylizeLook = enumOrDefault(obj.optString("stylizeLook"), StylizeLookPreset.CLEAN),
                pixelBlockSizePx = obj.optInt("pixelBlockSizePx", 12).coerceIn(2, 32),
                passes = obj.optInt("passes", 1).coerceIn(1, 4),
                edgeThresholdPercent = obj.optInt("edgeThresholdPercent", 20).coerceIn(0, 100),
                detailRangePercent = obj.optInt("detailRangePercent", 30).coerceIn(0, 100),
                filmGrainPercent = obj.optInt("filmGrainPercent", 0).coerceIn(0, 100),
                engineMode = enumOrDefault(obj.optString("engineMode"), UpscaleEngineMode.PRO_V2),
                hardwareTier = enumOrDefault(obj.optString("hardwareTier"), HardwareTier.STANDARD),
                qualityProfile = enumOrDefault(obj.optString("qualityProfile"), UpscaleQualityProfile.ULTRA_4K),
                enhanceStyle = enumOrDefault(obj.optString("enhanceStyle"), UpscaleEnhanceStyle.CRISP_EDGE),
                customRestorePercent = obj.optInt("customRestorePercent", 85).coerceIn(0, 100),
                customLineDarkeningPercent = obj.optInt("customLineDarkeningPercent", 60).coerceIn(0, 100),
                customDenoisePercent = obj.optInt("customDenoisePercent", 35).coerceIn(0, 100),
                customWideReach = obj.optBoolean("customWideReach", true),
                customDiagonalSamples = obj.optBoolean("customDiagonalSamples", true)
            )
        }

        private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T {
            if (name.isNullOrBlank()) return fallback
            return runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
        }

        fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f
    }
}

data class UpscaleScopeState(
    val mediaId: String = "",
    val thisTitleOnly: Boolean = false,
    val settings: VideoUpscaleSettings = VideoUpscaleSettings.DEFAULT
)
