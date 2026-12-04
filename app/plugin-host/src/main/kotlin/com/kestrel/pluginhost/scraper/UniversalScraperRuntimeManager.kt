// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.pluginhost.scraper

import com.kestrel.core.di.IoDispatcher
import com.kestrel.domain.model.UniversalScraperSite
import com.kestrel.pluginhost.AdapterRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UniversalScraperRuntimeManager @Inject constructor(
    private val adapterRegistry: AdapterRegistry,
    private val engine: UniversalHtmlHeuristicEngine,
    private val streamResolver: UniversalEpisodeStreamResolver,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val _reloadRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val reloadRequests: SharedFlow<Unit> = _reloadRequests.asSharedFlow()

    fun syncSites(sites: List<UniversalScraperSite>, notifyHome: Boolean = false) {
        val currentIds = adapterRegistry.providers.value.values
            .filterIsInstance<UniversalScraperSourceProvider>()
            .mapTo(HashSet()) { it.pluginId }

        val targetEnabled = sites.filter { it.enabled }
        val targetIds = targetEnabled.mapTo(HashSet()) { it.id }

        (currentIds - targetIds).forEach { removedId ->
            adapterRegistry.unregisterByPlugin(removedId)
        }

        targetEnabled.forEach { site ->
            adapterRegistry.register(
                UniversalScraperSourceProvider(
                    site = site,
                    engine = engine,
                    ioDispatcher = ioDispatcher,
                    streamResolver = streamResolver
                )
            )
        }

        if (notifyHome) {
            _reloadRequests.tryEmit(Unit)
        }
    }
}
