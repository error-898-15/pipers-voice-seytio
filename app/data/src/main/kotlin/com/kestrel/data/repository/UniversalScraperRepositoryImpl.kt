// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.data.repository

import com.kestrel.core.di.IoDispatcher
import com.kestrel.data.preferences.UniversalScraperStore
import com.kestrel.domain.model.UniversalScraperInspectResult
import com.kestrel.domain.model.UniversalScraperSite
import com.kestrel.domain.model.UniversalScraperTestResult
import com.kestrel.domain.repository.UniversalScraperRepository
import com.kestrel.pluginhost.scraper.UniversalAdBlocker
import com.kestrel.pluginhost.scraper.UniversalEpisodeStreamResolver
import com.kestrel.pluginhost.scraper.UniversalHtmlHeuristicEngine
import com.kestrel.pluginhost.scraper.UniversalScraperRuntimeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UniversalScraperRepositoryImpl @Inject constructor(
    private val store: UniversalScraperStore,
    private val engine: UniversalHtmlHeuristicEngine,
    private val streamResolver: UniversalEpisodeStreamResolver,
    private val runtimeManager: UniversalScraperRuntimeManager,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : UniversalScraperRepository {

    override val sites: Flow<List<UniversalScraperSite>> = store.sites

    override suspend fun syncActiveScrapers() = withContext(ioDispatcher) {
        val existing = store.getAll()
        val migrated = existing.map { site ->
            if (site.iconUrl.isNullOrBlank()) {
                val fallback = UniversalAdBlocker.fallbackFaviconUrl(site.baseUrl)
                if (fallback.isNotBlank()) {
                    val updated = site.copy(iconUrl = fallback)
                    runCatching { store.upsert(updated) }
                    updated
                } else {
                    site
                }
            } else {
                site
            }
        }
        runtimeManager.syncSites(migrated, notifyHome = false)
    }

    override suspend fun inspectAndAddSite(
        rawUrl: String,
        customHeaders: Map<String, String>
    ): Result<UniversalScraperInspectResult> = withContext(ioDispatcher) {
        runCatching {
            val inspected = engine.inspectSite(rawUrl, customHeaders)
            store.upsert(inspected.site)
            runtimeManager.syncSites(store.getAll(), notifyHome = true)
            inspected
        }
    }

    override suspend fun saveSite(site: UniversalScraperSite): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val normalized = if (site.iconUrl.isNullOrBlank()) {
                site.copy(iconUrl = UniversalAdBlocker.fallbackFaviconUrl(site.baseUrl))
            } else {
                site
            }
            store.upsert(normalized)
            runtimeManager.syncSites(store.getAll(), notifyHome = true)
        }
    }

    override suspend fun setSiteEnabled(siteId: String, enabled: Boolean): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            store.setEnabled(siteId, enabled)
            runtimeManager.syncSites(store.getAll(), notifyHome = true)
        }
    }

    override suspend fun removeSite(siteId: String): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            store.delete(siteId)
            runtimeManager.syncSites(store.getAll(), notifyHome = true)
        }
    }

    override suspend fun testSite(siteId: String): Result<UniversalScraperTestResult> = withContext(ioDispatcher) {
        runCatching {
            val site = store.getAll().firstOrNull { it.id == siteId }
                ?: error("Scraper site not found")
            val start = System.currentTimeMillis()
            val notes = mutableListOf<String>()

            val result = runCatching {
                val rows = engine.scrapeCatalog(site, 1)
                val allItems = rows.flatMap { it.items }.distinctBy { it.url }
                notes.add("Catalog extracted ${allItems.size} item(s) across ${rows.size} row(s).")

                val first = allItems.firstOrNull()
                var searchCount = 0
                var detailsOk = false
                var streamsCount = 0
                var sampleStreamUrl: String? = null

                if (first != null) {
                    val query = first.title.split(" ").filter { it.length > 2 }.take(2).joinToString(" ")
                        .ifBlank { first.title.take(12) }
                    val searchRes = engine.search(site, query, 1)
                    searchCount = searchRes.size
                    notes.add("Search for \"$query\" matched $searchCount item(s).")

                    val details = engine.loadDetails(site, first.url)
                    detailsOk = details.title.isNotBlank()
                    if (details.episodes.isNotEmpty()) {
                        notes.add("Details loaded ${details.episodes.size} episode(s) across ${details.seasons.size.coerceAtLeast(1)} season(s).")
                    }
                    val playTarget = details.episodes.firstOrNull()?.dataUrl ?: details.playDataUrl ?: first.url

                    val links = streamResolver.resolveEpisodeStreams(site, playTarget, 24_000L)
                    streamsCount = links.streams.size
                    sampleStreamUrl = links.streams.firstOrNull()?.url
                    notes.add("All-server resolver found $streamsCount playable stream(s).")
                }

                UniversalScraperTestResult(
                    ok = allItems.isNotEmpty(),
                    catalogCount = allItems.size,
                    searchCount = searchCount,
                    detailsOk = detailsOk,
                    streamsCount = streamsCount,
                    blockedAdsCount = 0,
                    sampleTitle = first?.title,
                    sampleStreamUrl = sampleStreamUrl,
                    durationMs = System.currentTimeMillis() - start,
                    notes = notes
                )
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                UniversalScraperTestResult(
                    ok = false,
                    durationMs = System.currentTimeMillis() - start,
                    notes = listOf(err.message ?: "Diagnostic test failed")
                )
            }

            store.upsert(
                site.copy(
                    iconUrl = site.iconUrl?.takeIf { it.isNotBlank() }
                        ?: UniversalAdBlocker.fallbackFaviconUrl(site.baseUrl),
                    lastTestedEpochMs = System.currentTimeMillis(),
                    lastItemCount = result.catalogCount
                )
            )
            runtimeManager.syncSites(store.getAll(), notifyHome = false)
            result
        }
    }
}
