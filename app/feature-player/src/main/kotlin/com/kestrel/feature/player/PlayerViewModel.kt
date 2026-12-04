// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kestrel.domain.model.AppCustomizeSettings
import com.kestrel.domain.model.Episode
import com.kestrel.domain.model.LibraryEntry
import com.kestrel.domain.model.PlayerOrientationMode
import com.kestrel.domain.model.ResolvedLinks
import com.kestrel.domain.model.ServerSearchTarget
import com.kestrel.domain.model.StreamSource
import com.kestrel.domain.playback.PlaybackSession
import com.kestrel.domain.playback.PlaybackSessionManager
import com.kestrel.domain.repository.CatalogRepository
import com.kestrel.domain.repository.LibraryRepository
import com.kestrel.domain.repository.SettingsRepository
import com.kestrel.feature.player.upscale.UpscalePreferencesStore
import com.kestrel.feature.player.upscale.UpscaleScopeState
import com.kestrel.feature.player.upscale.VideoUpscaleSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.os.SystemClock
import okhttp3.OkHttpClient
import javax.inject.Inject

data class TrackOption(
    val id: String,
    val label: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val isSelected: Boolean,
    val subLabel: String? = null,
    val channelTag: String? = null
)

data class PlayerUiState(
    val session: PlaybackSession? = null,
    val playbackSpeed: Float = 1.0f,
    val orientationMode: PlayerOrientationMode = PlayerOrientationMode.LANDSCAPE,
    val isResolvingNextEpisode: Boolean = false,
    val errorMessage: String? = null,
    val skipSegments: List<SkipSegment> = emptyList()
)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val playbackSessionManager: PlaybackSessionManager,
    private val catalogRepository: CatalogRepository,
    private val libraryRepository: LibraryRepository,
    private val settingsRepository: SettingsRepository,
    val okHttpClient: OkHttpClient,
    val tvServerManager: TvServerManager,
    private val upscaleStore: UpscalePreferencesStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlayerUiState(session = playbackSessionManager.session.value))
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    val appCustomize: StateFlow<AppCustomizeSettings> = settingsRepository.appCustomizeSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppCustomizeSettings())

    val upscaleState: StateFlow<UpscaleScopeState> = upscaleStore.state

    private val failedSourceIds = mutableSetOf<String>()
    private var lastEpisodeKey: String? = null
    private var nextEpisodeJob: Job? = null
    private var skipSegmentsJob: Job? = null
    private var userOverrodeSpeed = false
    private var lastTvProgressSaveElapsedMs = 0L

    init {
        playbackSessionManager.session.value?.details?.id?.let { upscaleStore.bindMedia(it) }
        viewModelScope.launch {
            playbackSessionManager.session.collect { s ->
                s?.details?.id?.let { upscaleStore.bindMedia(it) }
                val epKey = "${s?.details?.id.orEmpty()}|${s?.selectedEpisode?.id.orEmpty()}"
                if (epKey != lastEpisodeKey) {
                    lastEpisodeKey = epKey
                    failedSourceIds.clear()
                    _uiState.update { it.copy(session = s, skipSegments = emptyList()) }
                    if (s != null) {
                        loadSkipSegments(s)
                    }
                } else {
                    _uiState.update { it.copy(session = s) }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.defaultPlaybackSpeed.collect { speed ->
                if (!userOverrodeSpeed) {
                    _uiState.update { it.copy(playbackSpeed = speed.coerceIn(0.5f, 2.5f)) }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.playerOrientationMode.collect { mode ->
                _uiState.update { it.copy(orientationMode = mode) }
            }
        }
    }

    fun selectStreamSource(source: StreamSource, currentPositionMs: Long) {
        failedSourceIds.clear()
        tvServerManager.clearSourceQuarantine(source)
        playbackSessionManager.updateSession { current ->
            current.copy(
                selectedSource = source,
                resumePositionMs = currentPositionMs.coerceAtLeast(0L)
            )
        }
    }

    private fun loadSkipSegments(session: PlaybackSession) {
        skipSegmentsJob?.cancel()
        val ep = session.selectedEpisode ?: return
        val epId = ep.id
        val details = session.details
        skipSegmentsJob = viewModelScope.launch {
            val segments = runCatching {
                SkipSegmentsClient.fetchSegments(
                    okHttpClient = okHttpClient,
                    details = details,
                    episode = ep,
                    durationHintMs = (ep.runtimeMinutes?.toLong() ?: 0L) * 60_000L
                )
            }.getOrDefault(emptyList())
            _uiState.update { cur ->
                if (cur.session?.selectedEpisode?.id == epId) {
                    cur.copy(skipSegments = segments)
                } else {
                    cur
                }
            }
        }
    }

    fun tryNextStreamSource(currentPositionMs: Long): StreamSource? {
        val session = _uiState.value.session ?: return null
        failedSourceIds.add(session.selectedSource.id)
        val next = session.links.streams.firstOrNull { it.id !in failedSourceIds } ?: return null
        playbackSessionManager.updateSession { current ->
            current.copy(
                selectedSource = next,
                resumePositionMs = currentPositionMs
            )
        }
        return next
    }

    /**
     * TV-only smart failover: uses [TvServerManager]'s real-time health & lag scoring to
     * pick the healthiest non-quarantined backup server at [currentPositionMs].
     */
    fun tryNextHealthyStreamSourceForTv(
        currentPositionMs: Long,
        markCurrentFailed: Boolean = true
    ): StreamSource? {
        val session = _uiState.value.session ?: return null
        if (markCurrentFailed) {
            failedSourceIds.add(session.selectedSource.id)
        }
        val next = tvServerManager.pickBestBackupSource(
            currentSource = session.selectedSource,
            allSources = session.links.streams,
            excludedIds = failedSourceIds
        ) ?: return null
        playbackSessionManager.updateSession { current ->
            current.copy(
                selectedSource = next,
                resumePositionMs = currentPositionMs.coerceAtLeast(0L)
            )
        }
        return next
    }

    /**
     * TV-only DNS pre-warming for top backup servers so failover & manual switches start fast.
     */
    fun prewarmTvBackupServers() {
        val session = _uiState.value.session ?: return
        tvServerManager.prewarmBackupServers(
            sources = session.links.streams,
            currentSourceId = session.selectedSource.id,
            scope = viewModelScope
        )
    }

    /**
     * TV-only throttled watch-progress persistence: writes to Room at most once every 15s
     * during playback (or immediately when [force] is true on pause / seek / switch / exit),
     * avoiding the 1-second SQLite write & app-wide Flow emission storm on low-RAM TVs.
     */
    fun saveProgressThrottledForTv(positionMs: Long, durationMs: Long, force: Boolean = false) {
        if (positionMs <= 2_000L && !force) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastTvProgressSaveElapsedMs < 15_000L) return
        lastTvProgressSaveElapsedMs = now
        saveProgress(positionMs, durationMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        userOverrodeSpeed = true
        _uiState.update { it.copy(playbackSpeed = speed) }
    }

    fun setUpscaleThisTitleOnly(enabled: Boolean) {
        upscaleStore.setThisTitleOnly(enabled)
    }

    fun updateUpscaleSettings(transform: (VideoUpscaleSettings) -> VideoUpscaleSettings) {
        upscaleStore.updateSettings(transform)
    }

    fun resetUpscaleSettings() {
        upscaleStore.resetAll()
    }

    fun saveProgress(positionMs: Long, durationMs: Long) {
        val session = _uiState.value.session ?: return
        if (positionMs <= 0L) return
        val details = session.details
        val ep = session.selectedEpisode
        val epLabel = ep?.let {
            if (it.season != null && it.episodeNumber != null) {
                "S${it.season}E${it.episodeNumber} • ${it.name}"
            } else {
                it.name
            }
        }
        viewModelScope.launch {
            libraryRepository.saveProgress(
                LibraryEntry(
                    mediaId = details.id,
                    providerId = details.providerId,
                    providerName = details.providerName,
                    title = details.title,
                    url = details.url,
                    type = details.type,
                    posterUrl = details.posterUrl,
                    lastPositionMs = positionMs,
                    durationMs = durationMs,
                    lastEpisodeId = ep?.id,
                    lastEpisodeLabel = epLabel
                )
            )
        }
    }

    fun playEpisode(episode: Episode) {
        val session = _uiState.value.session ?: return
        val details = session.details
        nextEpisodeJob?.cancel()
        nextEpisodeJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolvingNextEpisode = true, errorMessage = null) }
            val settings = settingsRepository.serverSearchSettings.first()
            val target = ServerSearchTarget(
                originProviderId = details.providerId,
                originDataUrl = episode.dataUrl,
                title = details.title,
                mediaType = details.type,
                year = details.year,
                season = episode.season,
                episode = episode.episodeNumber,
                rawMediaUrl = details.url
            )
            var startedEpisodeSession = false
            catalogRepository.resolveLinksMultiServer(target = target, settings = settings)
                .catch { err ->
                    _uiState.update {
                        it.copy(
                            isResolvingNextEpisode = false,
                            errorMessage = err.message ?: "Failed to load episode"
                        )
                    }
                }
                .collect { update ->
                    val links = ResolvedLinks(
                        streams = update.allStreams,
                        subtitles = update.allSubtitles
                    )
                    if (!startedEpisodeSession && update.allStreams.isNotEmpty()) {
                        startedEpisodeSession = true
                        failedSourceIds.clear()
                        playbackSessionManager.startSession(
                            session.copy(
                                selectedEpisode = episode,
                                selectedSource = update.allStreams.first(),
                                links = links,
                                resumePositionMs = 0L
                            )
                        )
                        _uiState.update { it.copy(isResolvingNextEpisode = false) }
                    } else if (startedEpisodeSession && update.allStreams.isNotEmpty()) {
                        playbackSessionManager.updateSession { current ->
                            if (current.selectedEpisode?.id == episode.id) {
                                current.copy(links = links)
                            } else {
                                current
                            }
                        }
                    } else if (update.isComplete && !startedEpisodeSession) {
                        _uiState.update {
                            it.copy(
                                isResolvingNextEpisode = false,
                                errorMessage = "No streams found for ${episode.name}"
                            )
                        }
                    }
                }
        }
    }

    fun previousEpisode(): Episode? {
        val session = _uiState.value.session ?: return null
        val episodes = session.details.episodes
        val currentId = session.selectedEpisode?.id ?: return null
        val idx = episodes.indexOfFirst { it.id == currentId }
        return if (idx > 0) episodes[idx - 1] else null
    }

    fun nextEpisode(): Episode? {
        val session = _uiState.value.session ?: return null
        val episodes = session.details.episodes
        val currentId = session.selectedEpisode?.id ?: return null
        val idx = episodes.indexOfFirst { it.id == currentId }
        return if (idx >= 0 && idx + 1 < episodes.size) episodes[idx + 1] else null
    }

    override fun onCleared() {
        nextEpisodeJob?.cancel()
        skipSegmentsJob?.cancel()
        super.onCleared()
    }
}
