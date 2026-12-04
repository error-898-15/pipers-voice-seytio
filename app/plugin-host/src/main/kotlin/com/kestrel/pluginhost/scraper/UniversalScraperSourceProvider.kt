// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.pluginhost.scraper

import com.kestrel.domain.model.CatalogRow
import com.kestrel.domain.model.MediaDetails
import com.kestrel.domain.model.MediaSummary
import com.kestrel.domain.model.MediaType
import com.kestrel.domain.model.RepoType
import com.kestrel.domain.model.ResolvedLinks
import com.kestrel.domain.model.UniversalScraperSite
import com.kestrel.domain.provider.SourceProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class UniversalScraperSourceProvider(
    val site: UniversalScraperSite,
    private val engine: UniversalHtmlHeuristicEngine,
    private val ioDispatcher: CoroutineDispatcher,
    private val streamResolver: UniversalEpisodeStreamResolver? = null
) : SourceProvider {

    override val providerId: String = site.id
    override val pluginId: String = site.id
    override val name: String = site.name
    override val language: String = site.language
    override val repoType: RepoType = RepoType.VEGA
    override val iconUrl: String? = site.iconUrl?.takeIf { it.isNotBlank() }
        ?: UniversalAdBlocker.fallbackFaviconUrl(site.baseUrl)

    override val supportedTypes: Set<MediaType> = buildSet {
        add(site.mediaTypeHint)
        val combined = "${site.name} ${site.baseUrl}".lowercase()
        val isAnimeFocused = site.mediaTypeHint == MediaType.ANIME ||
            combined.contains("anime") ||
            combined.contains("hentai") ||
            combined.contains("donghua") ||
            combined.contains("cartoon")
        if (isAnimeFocused) {
            add(MediaType.ANIME)
            add(MediaType.TV_SERIES)
            add(MediaType.MOVIE)
        } else if (combined.contains("youtube.com") || combined.contains("youtu.be")) {
            add(MediaType.OTHER)
        } else {
            add(MediaType.MOVIE)
            add(MediaType.TV_SERIES)
        }
    }

    override val hasCatalog: Boolean = true

    override suspend fun getCatalog(page: Int): Result<List<CatalogRow>> =
        withContext(ioDispatcher) {
            runCatching { engine.scrapeCatalog(site, page) }
        }

    override suspend fun search(query: String, page: Int): Result<List<MediaSummary>> =
        withContext(ioDispatcher) {
            runCatching { engine.search(site, query, page) }
        }

    override suspend fun load(url: String): Result<MediaDetails> =
        withContext(ioDispatcher) {
            runCatching { engine.loadDetails(site, url) }
        }

    override suspend fun getLinks(data: String): Result<ResolvedLinks> =
        getLinks(data, 28_000L)

    override suspend fun getLinks(data: String, timeoutMs: Long): Result<ResolvedLinks> =
        withContext(ioDispatcher) {
            runCatching {
                if (streamResolver != null) {
                    streamResolver.resolveEpisodeStreams(site, data, timeoutMs)
                } else {
                    engine.resolveCleanLinks(site, data, timeoutMs)
                }
            }
        }
}
