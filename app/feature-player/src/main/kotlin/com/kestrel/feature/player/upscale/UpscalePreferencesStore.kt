// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player.upscale

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistent storage for global and per-title ("This title only") video upscale & picture controls.
 * Stored independently via SharedPreferences so toggling or tuning upscale never triggers
 * app-wide DataStore recompositions or ExoPlayer session reloads.
 */
@Singleton
class UpscalePreferencesStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var activeMediaId: String = ""
    private val _state = MutableStateFlow(UpscaleScopeState())
    val state: StateFlow<UpscaleScopeState> = _state.asStateFlow()

    @Synchronized
    fun bindMedia(mediaId: String) {
        if (mediaId == activeMediaId && _state.value.mediaId == mediaId) return
        activeMediaId = mediaId
        val titleOverride = readTitleSettings(mediaId)
        if (titleOverride != null) {
            _state.value = UpscaleScopeState(
                mediaId = mediaId,
                thisTitleOnly = true,
                settings = titleOverride
            )
        } else {
            _state.value = UpscaleScopeState(
                mediaId = mediaId,
                thisTitleOnly = false,
                settings = readGlobalSettings()
            )
        }
    }

    @Synchronized
    fun setThisTitleOnly(enabled: Boolean) {
        val current = _state.value
        val mediaId = activeMediaId
        if (mediaId.isBlank()) return
        if (enabled) {
            val titleExisting = readTitleSettings(mediaId) ?: current.settings
            writeTitleSettings(mediaId, titleExisting)
            _state.value = current.copy(
                thisTitleOnly = true,
                settings = titleExisting
            )
        } else {
            removeTitleSettings(mediaId)
            val global = readGlobalSettings()
            _state.value = current.copy(
                thisTitleOnly = false,
                settings = global
            )
        }
    }

    @Synchronized
    fun updateSettings(transform: (VideoUpscaleSettings) -> VideoUpscaleSettings) {
        val current = _state.value
        val updated = transform(current.settings)
        if (current.thisTitleOnly && activeMediaId.isNotBlank()) {
            writeTitleSettings(activeMediaId, updated)
        } else {
            writeGlobalSettings(updated)
        }
        _state.value = current.copy(settings = updated)
    }

    @Synchronized
    fun resetAll() {
        val current = _state.value
        if (current.thisTitleOnly && activeMediaId.isNotBlank()) {
            writeTitleSettings(activeMediaId, VideoUpscaleSettings.DEFAULT)
        } else {
            writeGlobalSettings(VideoUpscaleSettings.DEFAULT)
        }
        _state.value = current.copy(settings = VideoUpscaleSettings.DEFAULT)
    }

    private fun readGlobalSettings(): VideoUpscaleSettings {
        val raw = prefs.getString(KEY_GLOBAL, null) ?: return VideoUpscaleSettings.DEFAULT
        return runCatching {
            VideoUpscaleSettings.fromJson(JSONObject(raw))
        }.getOrDefault(VideoUpscaleSettings.DEFAULT)
    }

    private fun writeGlobalSettings(settings: VideoUpscaleSettings) {
        prefs.edit().putString(KEY_GLOBAL, settings.toJson().toString()).apply()
    }

    private fun readTitleSettings(mediaId: String): VideoUpscaleSettings? {
        if (mediaId.isBlank()) return null
        val raw = prefs.getString(titleKey(mediaId), null) ?: return null
        return runCatching {
            VideoUpscaleSettings.fromJson(JSONObject(raw))
        }.getOrNull()
    }

    private fun writeTitleSettings(mediaId: String, settings: VideoUpscaleSettings) {
        if (mediaId.isBlank()) return
        prefs.edit().putString(titleKey(mediaId), settings.toJson().toString()).apply()
    }

    private fun removeTitleSettings(mediaId: String) {
        if (mediaId.isBlank()) return
        prefs.edit().remove(titleKey(mediaId)).apply()
    }

    private fun titleKey(mediaId: String): String = "title_override_${mediaId.hashCode()}"

    companion object {
        private const val PREFS_NAME = "kestrel_video_upscale_prefs"
        private const val KEY_GLOBAL = "global_upscale_settings_v1"
    }
}
