// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.pluginhost.scraper

import android.webkit.CookieManager
import com.kestrel.domain.model.ResolvedLinks
import com.kestrel.domain.model.StreamFormat
import com.kestrel.domain.model.StreamSource
import com.kestrel.domain.model.SubtitleTrack
import com.kestrel.domain.model.UniversalScraperSite
import com.kestrel.pluginhost.cloudstream.CloudStreamMappers
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-reliability All-Server Episode Stream Resolver for Kestrel's Universal Scraper.
 *
 * Pipeline:
 * - Phase 1A: Parallel Wave BFS across all server tabs/mirrors (ToroPlay trembed + data-tplayernv,
 *   DooPlay parallel AJAX + REST v2, Themesia base64 mirrors, GogoAnime multi-server buttons,
 *   HiAnime/AniWaves/9Anime SUB+DUB AJAX servers, AnimePahe/Kwik, FirePlayer/As-CDN/ZephyrFlick,
 *   DoodStream, StreamTape, VOE, OK.ru, PixelDrain, GoFile, Dailymotion, Vimeo, Mirror Hubs).
 *   Fast-exits immediately to Phase 2 on Cloudflare/403/empty-SPA challenges.
 * - Phase 1B: CloudStream 100+ built-in extractors run in parallel across all discovered embeds.
 * - Phase 2: Active Multi-Server Headless Chromium WebView Sniffer (clicks up to 12 server buttons)
 *   + direct inner-iframe sniffing for up to 6 unresolved episode servers.
 * - Phase 3: Zero-loss Parallel Stream Verifier & 5-Profile Header Auto-Negotiator (never sends
 *   `Range` on HLS manifests, handles UTF-8 BOM & disguised playlists, never drops partial results).
 */
@Singleton
class UniversalEpisodeStreamResolver @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val webViewSniffer: UniversalWebViewSniffer,
    private val heuristicEngine: UniversalHtmlHeuristicEngine
) {
    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }

    private val directStreamHostHints = listOf(
        "hubcloud", "vcloud", "hubdrive", "gdflix", "filepress", "fastdl",
        "fxlinks", "nexdrive", "gdirect", "pixeldrain", "buzzheavier",
        "gofile", "streamwish", "vidhide", "filemoon", "filelions",
        "lulustream", "luluvdo", "earnvids", "vidguard", "streamtape", "dood",
        "ds2play", "d000d", "d0o0d", "voe.sx", "voe.", "mixdrop", "mp4upload",
        "vidmoly", "streamhub", "vtube", "abyss.to", "abysscdn", "as-cdn", "zephyrflick",
        "watchx", "rpmhub", "rpmshare", "upns", "p2pplay", "streamp2p", "strp2p", "ok.ru",
        "dailymotion", "vimeo", "sibnet", "sendvid", "uqload", "vidoza",
        "streamsb", "upstream", "wolfstream", "supervideo", "dropload",
        "goodstream", "embedrise", "embedwish", "wishembed", "alions",
        "vidplay", "megacloud", "megavid", "rapid-cloud", "rabbitstream", "mcloud", "mycloud",
        "hydrax", "fembed", "gcloud", "drive.google", "mega.nz", "mediafire",
        "krakenfiles", "1fichier", "send.cm", "usersdrive", "racaty",
        "kwik", "pahe", "gogo", "embtaku", "gotaku", "s3taku", "playtaku", "awish", "dwish",
        "swish", "strwish", "flaswish", "mwish", "hlswish", "playerwish",
        "cybervynx", "dhtpre", "peytonepre", "vidhideplus", "vidhidepro",
        "vidhidevip", "movearnpre", "dingtezuni", "mivalyo", "ryderjet",
        "smoothpre", "callistanise", "minochinos", "premilkyway", "short.icu",
        "vidsrc", "embed.su", "2embed", "autoembed", "multiembed", "superembed",
        "vidlink", "vidbinge", "embedder", "bembed", "player.", "embed."
    )

    private data class FetchedPage(
        val finalUrl: String,
        val statusCode: Int,
        val contentType: String,
        val body: String
    )

    private data class FirePlayerResult(
        val url: String,
        val qualityLabel: String,
        val format: StreamFormat
    )

    private data class QueueNode(
        val url: String,
        val depth: Int,
        val referer: String,
        val label: String
    )

    private data class SingleProbeResult(
        val source: StreamSource,
        val verified: Boolean,
        val hardDead: Boolean
    )

    private data class HeaderProbeOutcome(
        val alive: Boolean,
        val isHtmlOrGone: Boolean = false,
        val detectedFormat: StreamFormat? = null,
        val detectedQuality: String? = null
    )

    suspend fun resolveEpisodeStreams(
        site: UniversalScraperSite,
        targetUrl: String,
        timeoutMs: Long = 28_000L
    ): ResolvedLinks {
        val normalizedTarget = normalizeInputUrl(targetUrl)
        if (isYouTubeHost(normalizedTarget)) {
            return heuristicEngine.resolveCleanLinks(site, normalizedTarget, timeoutMs)
        }

        val now = System.currentTimeMillis()
        val safeBudgetMs = (timeoutMs - 1_200L).coerceIn(10_000L, 60_000L)
        val hardDeadlineMs = now + safeBudgetMs

        // Proportional reserves so WebView & Verification ALWAYS get guaranteed time even on 12s-15s timeouts!
        val verifyReserveMs = (safeBudgetMs * 16 / 100).coerceIn(1_800L, 3_600L)
        val webViewReserveMs = if (webViewSniffer.isWebViewAvailable()) {
            (safeBudgetMs * 50 / 100).coerceIn(5_500L, 14_500L)
        } else {
            0L
        }
        val staticDeadlineMs = (hardDeadlineMs - webViewReserveMs - verifyReserveMs)
            .coerceAtLeast(now + 3_000L)

        val streams = Collections.synchronizedList(mutableListOf<StreamSource>())
        val subtitles = Collections.synchronizedList(mutableListOf<SubtitleTrack>())
        val seenStreamUrls = Collections.synchronizedSet(HashSet<String>())
        val seenSubUrls = Collections.synchronizedSet(HashSet<String>())
        val visitedPages = Collections.synchronizedSet(HashSet<String>())
        // Triple(embedUrl, referer, serverLabel)
        val externalEmbeds = Collections.synchronizedList(mutableListOf<Triple<String, String, String>>())
        val resolvedServerLabels = Collections.synchronizedSet(HashSet<String>())
        var rootChallengeOrEmpty = false
        var sawUnresolvedServerUi = false

        fun addStream(
            url: String,
            extractorName: String,
            referer: String,
            qualityHint: String? = null,
            explicitFormat: StreamFormat? = null,
            extraHeaders: Map<String, String> = emptyMap(),
            preserveExactHeaders: Boolean = false,
            serverKey: String = ""
        ) {
            val clean = url.trim().replace("\\/", "/").replace("&amp;", "&")
            if (clean.isBlank() || UniversalAdBlocker.isAdOrTrackerUrl(clean)) return
            if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
            if (!seenStreamUrls.add(clean)) return

            val format = explicitFormat ?: classifyFormat(clean)
            val quality = qualityHint?.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
                ?: inferQuality(clean)
                ?: "Auto"

            val headers = LinkedHashMap<String, String>()
            if (preserveExactHeaders && extraHeaders.isNotEmpty()) {
                headers.putAll(extraHeaders)
                if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    headers["User-Agent"] = site.customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
                }
            } else {
                headers["User-Agent"] = site.customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
                if (referer.isNotBlank()) {
                    headers["Referer"] = referer
                }
                headers.putAll(extraHeaders)
            }

            if (serverKey.isNotBlank()) {
                resolvedServerLabels.add(serverKey.lowercase())
            } else {
                resolvedServerLabels.add(hostOf(clean).lowercase())
            }

            streams.add(
                StreamSource(
                    id = sha1Short("$clean|$extractorName"),
                    providerId = site.id,
                    providerName = site.name,
                    extractorName = extractorName.take(48),
                    url = clean,
                    qualityLabel = quality,
                    qualityScore = scoreStream(clean, quality, format),
                    format = format,
                    headers = headers,
                    referer = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                        ?: referer.takeIf { it.isNotBlank() }
                )
            )
        }

        fun addSubtitle(url: String, lang: String = "en", label: String = "Subtitle", headers: Map<String, String> = emptyMap()) {
            val clean = url.trim().replace("\\/", "/").replace("&amp;", "&")
            if (clean.isBlank() || UniversalAdBlocker.isAdOrTrackerUrl(clean)) return
            if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
            if (!seenSubUrls.add(clean)) return
            subtitles.add(SubtitleTrack(url = clean, language = lang, label = label, headers = headers))
        }

        // ---- PHASE 1A: PARALLEL WAVE BFS + MULTI-SERVER EXTRACTORS ----
        var currentWave = listOf(QueueNode(normalizedTarget, 0, site.baseUrl, site.name))
        val waveSem = Semaphore(6)

        for (depth in 0..3) {
            if (currentWave.isEmpty() || System.currentTimeMillis() >= staticDeadlineMs || visitedPages.size >= 36) break
            val nextWaveRaw = Collections.synchronizedList(mutableListOf<QueueNode>())

            coroutineScope {
                currentWave.take(16).map { node ->
                    async {
                        waveSem.withPermit {
                            if (System.currentTimeMillis() >= staticDeadlineMs) return@withPermit
                            val cleanTarget = if (site.stripRedirects) {
                                UniversalAdBlocker.unwrapRedirectUrl(node.url, node.referer).url
                            } else {
                                UniversalAdBlocker.resolveAbsoluteUrl(node.url, node.referer) ?: node.url
                            }
                            if (!visitedPages.add(cleanTarget) || UniversalAdBlocker.isAdOrTrackerUrl(cleanTarget)) return@withPermit

                            // 1. Direct media URL shortcut
                            if (isDirectMediaUrl(cleanTarget)) {
                                addStream(cleanTarget, node.label, node.referer, serverKey = node.label)
                                return@withPermit
                            }

                            // 2. YouTube embed shortcut
                            if (isYouTubeHost(cleanTarget)) {
                                runCatching {
                                    val yt = heuristicEngine.resolveCleanLinks(site, cleanTarget, 6_000L)
                                    yt.streams.forEach { s -> if (seenStreamUrls.add(s.url)) streams.add(s) }
                                    yt.subtitles.forEach { sub -> if (seenSubUrls.add(sub.url)) subtitles.add(sub) }
                                }
                                return@withPermit
                            }

                            // 3. PixelDrain instant API
                            extractPixelDrainId(cleanTarget)?.let { pdId ->
                                addStream(
                                    url = "https://pixeldrain.com/api/file/$pdId?download",
                                    extractorName = "${node.label} · PixelDrain",
                                    referer = "https://pixeldrain.com/",
                                    qualityHint = inferQuality(node.label) ?: "HD",
                                    explicitFormat = StreamFormat.MP4,
                                    serverKey = node.label
                                )
                                return@withPermit
                            }

                            // 4. GoFile API
                            extractGoFileId(cleanTarget)?.let { gfId ->
                                val gfStreams = extractGoFileStreams(gfId)
                                gfStreams.forEach { (directUrl, q, token) ->
                                    addStream(
                                        url = directUrl,
                                        extractorName = "${node.label} · GoFile",
                                        referer = "https://gofile.io/",
                                        qualityHint = q,
                                        explicitFormat = StreamFormat.MP4,
                                        extraHeaders = if (token.isNotBlank()) mapOf("Cookie" to "accountToken=$token") else emptyMap(),
                                        serverKey = node.label
                                    )
                                }
                                if (gfStreams.isNotEmpty()) return@withPermit
                            }

                            // 5. Dailymotion / Vimeo
                            if (cleanTarget.contains("dailymotion.com", true) || cleanTarget.contains("dai.ly", true)) {
                                val dm = extractDailymotionStreams(cleanTarget)
                                dm.forEach { (u, q) ->
                                    addStream(u, "${node.label} · Dailymotion", "https://www.dailymotion.com/", q, StreamFormat.HLS, serverKey = node.label)
                                }
                                if (dm.isNotEmpty()) return@withPermit
                            }
                            if (cleanTarget.contains("vimeo.com", true)) {
                                val vm = extractVimeoStreams(cleanTarget, node.referer)
                                vm.forEach { (u, q, fmt) ->
                                    addStream(u, "${node.label} · Vimeo", "https://player.vimeo.com/", q, fmt, serverKey = node.label)
                                }
                                if (vm.isNotEmpty()) return@withPermit
                            }

                            val fetchBudget = (staticDeadlineMs - System.currentTimeMillis()).coerceIn(1_500L, 4_800L)
                            val fetched = runCatching {
                                fetchUrl(cleanTarget, site.customHeaders, referer = node.referer, timeoutMs = fetchBudget)
                            }.getOrNull() ?: return@withPermit

                            if (depth == 0 && looksLikeChallengeOrEmptySpa(fetched)) {
                                rootChallengeOrEmpty = true
                                return@withPermit
                            }

                            if (fetched.contentType.startsWith("video/", true) ||
                                fetched.contentType.contains("mpegurl", true) ||
                                fetched.contentType.contains("dash+xml", true) ||
                                fetched.body.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")
                            ) {
                                val fmt = when {
                                    fetched.body.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U") ||
                                        fetched.contentType.contains("mpegurl", true) -> StreamFormat.HLS
                                    fetched.contentType.contains("dash+xml", true) -> StreamFormat.DASH
                                    else -> StreamFormat.MP4
                                }
                                addStream(fetched.finalUrl, node.label, node.referer, explicitFormat = fmt, serverKey = node.label)
                                return@withPermit
                            }

                            if (fetched.statusCode !in 200..399 || fetched.body.length < 40) return@withPermit

                            val rawBody = fetched.body
                            val pageUrl = fetched.finalUrl

                            // 6. Scan raw HTML + unpacked Packer JS + JS escapes + decoded base64
                            val directScan = scanTextForDirectMediaUrls(
                                rawText = rawBody,
                                providerId = site.id,
                                providerName = site.name,
                                extractorName = node.label.ifBlank { hostOf(pageUrl) },
                                referer = pageUrl,
                                userAgent = site.customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
                            )
                            directScan.streams.forEach { st ->
                                addStream(
                                    url = st.url,
                                    extractorName = "${node.label} · ${hostOf(st.url)}",
                                    referer = pageUrl,
                                    qualityHint = st.qualityLabel,
                                    explicitFormat = st.format,
                                    extraHeaders = st.headers,
                                    serverKey = node.label
                                )
                            }
                            directScan.subtitles.forEach { sub ->
                                addSubtitle(sub.url, sub.language, sub.label ?: "Subtitle", sub.headers)
                            }

                            // 7. AnimePahe + Kwik.cx / Kwik.si
                            if (pageUrl.contains("kwik.", true)) {
                                tryExtractKwikStream(rawBody).forEach { u ->
                                    addStream(u, "Kwik · ${node.label}", pageUrl, inferQuality(node.label), StreamFormat.HLS, serverKey = node.label)
                                }
                            }

                            // 8. FIXED FirePlayer / As-CDN / ZephyrFlick AJAX extractor
                            if (rawBody.contains("FirePlayer", true) ||
                                pageUrl.contains("as-cdn", true) ||
                                pageUrl.contains("zephyrflick", true) ||
                                rawBody.contains("player/index.php?data=", true)
                            ) {
                                tryExtractFirePlayer(pageUrl, rawBody, node.referer, site.customHeaders).forEach { fp ->
                                    addStream(
                                        url = fp.url,
                                        extractorName = "${node.label} · ${hostOf(pageUrl)}",
                                        referer = pageUrl,
                                        qualityHint = fp.qualityLabel,
                                        explicitFormat = fp.format,
                                        extraHeaders = mapOf("Origin" to originOf(pageUrl)),
                                        serverKey = node.label
                                    )
                                }
                            }

                            // 9. DoodStream / StreamTape / VOE / OK.ru
                            if (rawBody.contains("/pass_md5/", true)) {
                                tryExtractDoodStream(pageUrl, rawBody, site.customHeaders)?.let { (u, ref) ->
                                    addStream(u, "${node.label} · DoodStream", ref, "HD", StreamFormat.MP4, serverKey = node.label)
                                }
                            }
                            if (pageUrl.contains("streamtape", true) || rawBody.contains("robotlink", true) || rawBody.contains("ideoolink", true)) {
                                tryExtractStreamTape(rawBody)?.let { u ->
                                    addStream(u, "${node.label} · StreamTape", pageUrl, "HD", StreamFormat.MP4, serverKey = node.label)
                                }
                            }
                            if (pageUrl.contains("voe.", true) || (rawBody.contains("prompt(", true) && rawBody.contains("'hls'", true))) {
                                tryExtractVoe(rawBody).forEach { u ->
                                    addStream(u, "${node.label} · VOE", pageUrl, "HD", StreamFormat.HLS, serverKey = node.label)
                                }
                            }
                            if (pageUrl.contains("ok.ru", true) || pageUrl.contains("odnoklassniki", true)) {
                                tryExtractOkRu(rawBody).forEach { (u, q) ->
                                    addStream(u, "${node.label} · OK.ru", "https://ok.ru/", q, StreamFormat.MP4, serverKey = node.label)
                                }
                            }

                            if (depth >= 3) return@withPermit

                            val doc = Jsoup.parse(rawBody, pageUrl)
                            val origin = originOf(pageUrl)

                            fun enqueue(rawUrl: String?, lbl: String = "") {
                                if (rawUrl.isNullOrBlank()) return
                                val resolved = UniversalAdBlocker.resolveAbsoluteUrl(rawUrl, pageUrl) ?: return
                                if (UniversalAdBlocker.isAdOrTrackerUrl(resolved)) return
                                if (resolved in visitedPages) return
                                val clean = if (site.stripRedirects) {
                                    UniversalAdBlocker.unwrapRedirectUrl(resolved, pageUrl).url
                                } else {
                                    resolved
                                }
                                val cleanLabel = lbl.ifBlank { hostOf(clean) }.take(28)
                                if (isDirectMediaUrl(clean)) {
                                    addStream(clean, cleanLabel, pageUrl, serverKey = cleanLabel)
                                    return
                                }
                                if (!sameHost(clean, pageUrl) || looksLikeEmbedOrMirrorHost(clean)) {
                                    externalEmbeds.add(Triple(clean, pageUrl, cleanLabel))
                                }
                                nextWaveRaw.add(QueueNode(clean, depth + 1, pageUrl, cleanLabel))
                            }

                            // 10. Direct <video>/<source>/<track>
                            doc.select("video source[src], video[src]").forEach { el ->
                                val s = UniversalAdBlocker.resolveAbsoluteUrl(el.attr("src"), pageUrl)
                                if (s != null) addStream(s, "${node.label} · Direct", pageUrl, serverKey = node.label)
                            }
                            doc.select("track[src]").forEach { tr ->
                                UniversalAdBlocker.resolveAbsoluteUrl(tr.attr("src"), pageUrl)?.let {
                                    addSubtitle(it, tr.attr("srclang").ifBlank { "en" }, tr.attr("label").ifBlank { "Subtitle" })
                                }
                            }

                            // 11. AnimePahe episode servers (#resolutionMenu button[data-src])
                            if (pageUrl.contains("animepahe", true) || doc.select("#resolutionMenu [data-src]").isNotEmpty()) {
                                doc.select("#resolutionMenu [data-src], #pickDownload a[href*='pahe.win'], #resolutionMenu button[data-src]").forEach { btn ->
                                    val src = btn.attr("data-src").ifBlank { btn.attr("href") }
                                    val lbl = cleanText(btn.text()).ifBlank { "Kwik" }
                                    if (src.isNotBlank()) enqueue(src, "AnimePahe · $lbl")
                                }
                            }

                            // 12. GogoAnime / AniKoto / multi-server buttons ([data-video], [data-embed], [data-player-url])
                            val multiServerEls = doc.select(
                                ".anime_muti_link ul li a[data-video], .anime_muti_link li a[data-video], [data-video], [data-embed], [data-player-url]"
                            )
                            if (multiServerEls.isNotEmpty()) sawUnresolvedServerUi = true
                            multiServerEls.forEach { el ->
                                val raw = el.attr("data-video")
                                    .ifBlank { el.attr("data-embed") }
                                    .ifBlank { el.attr("data-player-url") }
                                    .trim()
                                val lbl = cleanText(el.text()).ifBlank { "Server" }
                                when {
                                    raw.startsWith("http", true) || raw.startsWith("//") -> enqueue(raw, lbl)
                                    raw.length >= 12 -> {
                                        UniversalAdBlocker.tryDecodeBase64Text(raw)?.let { dec ->
                                            val decTrim = dec.trim()
                                            if (decTrim.startsWith("http", true) || decTrim.startsWith("//")) {
                                                enqueue(decTrim, lbl)
                                            } else if (decTrim.contains("<iframe", true)) {
                                                Jsoup.parseBodyFragment(decTrim, pageUrl).select("iframe").forEach { ifr ->
                                                    val src = ifr.attr("src").ifBlank { ifr.attr("data-src") }
                                                    if (src.isNotBlank()) enqueue(src, lbl)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 13. HiAnime / AniWaves / 9Anime / AniRex / FlixHQ AJAX Episode Servers (SUB + DUB)
                            val epIdParam = Regex("""[?&](?:ep|episode|episodeId)=([A-Za-z0-9_-]{1,32})""").find(pageUrl)?.groupValues?.getOrNull(1)
                                ?: doc.selectFirst(".ep-item.active[data-id], a.ssl-item.active[data-id], [data-ep-id], [data-episode-id]")?.let {
                                    it.attr("data-id").ifBlank { it.attr("data-ep-id") }.ifBlank { it.attr("data-episode-id") }
                                }
                            if (!epIdParam.isNullOrBlank()) {
                                sawUnresolvedServerUi = true
                                val ajaxSources = resolveModernAjaxEpisodeServers(site, origin, pageUrl, epIdParam)
                                ajaxSources.forEach { (embedUrl, srvLabel) ->
                                    enqueue(embedUrl, srvLabel)
                                }
                            }

                            // 14. Iframes (src, data-src, data-litespeed-src, data-lazy-src, data-url)
                            doc.select("iframe").forEach { iframe ->
                                val src = listOf("src", "data-src", "data-litespeed-src", "data-lazy-src", "data-url")
                                    .firstNotNullOfOrNull { a ->
                                        iframe.attr(a).trim().takeIf { it.isNotBlank() && !it.startsWith("about:") && !it.startsWith("javascript:") }
                                    }
                                if (src != null) {
                                    val parentOptId = iframe.closest("[id]")?.id().orEmpty()
                                    val tabLabel = if (parentOptId.isNotBlank()) {
                                        cleanText(doc.selectFirst("[data-tplayernv='$parentOptId']")?.text())
                                    } else ""
                                    enqueue(src, tabLabel.ifBlank { node.label.takeIf { depth > 0 } ?: "Embed · ${hostOf(src)}" })
                                }
                            }

                            // 15. FIXED ToroPlay / AnimeSalt trembed (handles BOTH & and HTML-encoded &amp;) & data-tplayernv
                            val trembedRegex = Regex("""[?&]trembed=\d+(?:&amp;|&)trid=\d+(?:(?:&amp;|&)trtype=\d+)?""", RegexOption.IGNORE_CASE)
                            var toroIdx = 1
                            trembedRegex.findAll(rawBody).map { it.value.replace("&amp;", "&") }.distinct().forEach { matchStr ->
                                val full = if (matchStr.startsWith("?")) "${origin.trimEnd('/')}/$matchStr" else "${origin.trimEnd('/')}/?${matchStr.trimStart('&')}"
                                enqueue(full, "Server ${toroIdx++}")
                            }
                            val toroTabs = doc.select("[data-tplayernv], [data-src*='trembed'], a[href*='trembed=']")
                            if (toroTabs.isNotEmpty()) sawUnresolvedServerUi = true
                            toroTabs.forEach { el ->
                                val tabLabel = cleanText(el.text()).ifBlank { "Server" }
                                val directAttr = el.attr("href").ifBlank { el.attr("data-src") }.trim()
                                if (directAttr.isNotBlank() && !directAttr.startsWith("#")) {
                                    enqueue(directAttr, tabLabel)
                                }
                                val targetId = el.attr("data-tplayernv").trim()
                                if (targetId.isNotBlank()) {
                                    doc.selectFirst("#$targetId iframe")?.let { ifr ->
                                        val src = listOf("src", "data-src", "data-lazy-src", "data-litespeed-src")
                                            .firstNotNullOfOrNull { a -> ifr.attr(a).trim().takeIf { it.isNotBlank() } }
                                        if (src != null) enqueue(src, tabLabel)
                                    }
                                }
                            }

                            // 16. Themesia / AnimeDekho <select class="mirror"> / base64 / url-encoded options
                            val mirrorOpts = doc.select("select.mirror option, select.mobius option, select[name*='server' i] option, select[name*='mirror' i] option, .mobius option, [data-em], [data-embed]")
                            if (mirrorOpts.isNotEmpty()) sawUnresolvedServerUi = true
                            mirrorOpts.forEach { opt ->
                                val rawVal = opt.attr("value").ifBlank { opt.attr("data-em") }.ifBlank { opt.attr("data-embed") }.trim()
                                if (rawVal.isBlank() || rawVal == "0") return@forEach
                                val lbl = cleanText(opt.text()).ifBlank { "Mirror" }
                                val decodedCandidates = buildList {
                                    add(rawVal)
                                    runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull()?.let { add(it) }
                                    UniversalAdBlocker.tryDecodeBase64Text(rawVal)?.let { add(it) }
                                }.distinct()
                                for (cand in decodedCandidates) {
                                    val t = cand.trim()
                                    if (t.startsWith("http://", true) || t.startsWith("https://", true) || t.startsWith("//")) {
                                        enqueue(t, lbl)
                                        break
                                    }
                                    if (t.contains("<iframe", true)) {
                                        Jsoup.parseBodyFragment(t, pageUrl).select("iframe").forEach { ifr ->
                                            val src = ifr.attr("src").ifBlank { ifr.attr("data-src") }
                                            if (src.isNotBlank()) enqueue(src, lbl)
                                        }
                                        break
                                    }
                                }
                            }

                            // 17. FIXED PARALLEL DooPlay admin-ajax.php + REST API v2 fallback
                            val dooOpts = doc.select(".dooplay_player_option[data-post], li.dooplay_player_option")
                            if (dooOpts.isNotEmpty() && depth == 0) {
                                sawUnresolvedServerUi = true
                                val ajaxUrl = "${origin.trimEnd('/')}/wp-admin/admin-ajax.php"
                                val dooSem = Semaphore(4)
                                coroutineScope {
                                    dooOpts.take(10).map { opt ->
                                        async {
                                            dooSem.withPermit {
                                                val post = opt.attr("data-post").trim()
                                                val nume = opt.attr("data-nume").trim()
                                                val type = opt.attr("data-type").trim().ifBlank { "movie" }
                                                if (post.isBlank() || nume.isBlank() || nume.equals("trailer", true)) return@withPermit
                                                val lbl = cleanText(opt.text()).ifBlank { "Server $nume" }
                                                var foundEmbed: String? = null
                                                runCatching {
                                                    val ajaxResp = postForm(
                                                        url = ajaxUrl,
                                                        fields = mapOf("action" to "doo_player_ajax", "post" to post, "nume" to nume, "type" to type),
                                                        customHeaders = site.customHeaders + ("X-Requested-With" to "XMLHttpRequest"),
                                                        referer = pageUrl,
                                                        timeoutMs = 3_800L
                                                    )
                                                    foundEmbed = extractEmbedUrlFromAjaxBody(ajaxResp.body, origin)
                                                }
                                                if (foundEmbed == null) {
                                                    runCatching {
                                                        val restUrl = "${origin.trimEnd('/')}/wp-json/dooplayer/v2/$post/$type/$nume"
                                                        val restResp = fetchUrl(
                                                            rawUrl = restUrl,
                                                            customHeaders = site.customHeaders + ("X-Requested-With" to "XMLHttpRequest"),
                                                            referer = pageUrl,
                                                            timeoutMs = 3_200L
                                                        )
                                                        foundEmbed = extractEmbedUrlFromAjaxBody(restResp.body, origin)
                                                    }
                                                }
                                                foundEmbed?.let { enqueue(it, lbl) }
                                            }
                                        }
                                    }.awaitAll()
                                }
                            }

                            // 18. HubCloud / VCloud / GDFlix / FastDL / MKVKing / BollyFlix / 4KHDHub mirror hops
                            if (depth <= 2) {
                                val hubButtons = doc.select(
                                    "a.btn[href], a.button[href], a.maxbutton[href], a.download-btn[href], .entry-content a[href], .download-links a[href], main a[href], .card a[href], form[action]"
                                )
                                for (a in hubButtons.take(50)) {
                                    if (a.tagName().equals("form", true)) {
                                        val action = a.attr("action").trim()
                                        if (action.startsWith("http", true) && looksLikeEmbedOrMirrorHost(action)) {
                                            enqueue(action, "Mirror")
                                        }
                                        continue
                                    }
                                    val rawHref = a.attr("href").trim()
                                    if (rawHref.isBlank() || rawHref.startsWith("#") || rawHref.startsWith("javascript:", true)) continue
                                    val resolved = UniversalAdBlocker.resolveAbsoluteUrl(rawHref, pageUrl) ?: continue
                                    if (UniversalAdBlocker.isAdOrTrackerUrl(resolved)) continue
                                    val txt = cleanText(a.text()).lowercase()
                                    val isDirectButton = Regex(
                                        """(generate\s*direct|download\s*here|instant\s*download|direct\s*download|watch\s*online|fast\s*cloud|fsl\s*server|pixelserver|10gbps|hubcloud|vcloud|gdflix|fastdl|watch\s*now|server\s*\d+)"""
                                    ).containsMatchIn(txt)
                                    val isKnownHost = looksLikeEmbedOrMirrorHost(resolved) ||
                                        Regex("""(hubcloud|hubdrive|hubcdn|vcloud|gdflix|fastdl|gdtot|filepress|pixeldrain|gofile|workers\.dev|r2\.dev|fsl\.|fxlinks|hblinks|ozolinks|nexdrive|mkvking)""", RegexOption.IGNORE_CASE)
                                            .containsMatchIn(resolved)

                                    if (resolved.contains("workers.dev", true) ||
                                        resolved.contains("r2.dev", true) ||
                                        resolved.contains("hubcdn.", true) ||
                                        resolved.contains("pixeldrain.com/api/file/", true) ||
                                        isDirectMediaUrl(resolved)
                                    ) {
                                        addStream(
                                            url = resolved,
                                            extractorName = cleanText(a.text()).ifBlank { hostOf(resolved) }.take(28),
                                            referer = pageUrl,
                                            qualityHint = inferQuality("$txt $resolved"),
                                            serverKey = cleanText(a.text()).ifBlank { hostOf(resolved) }
                                        )
                                    } else if (isDirectButton || (isKnownHost && (depth == 0 || txt.length in 2..60))) {
                                        enqueue(resolved, cleanText(a.text()).ifBlank { hostOf(resolved) }.take(28))
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }

            if (rootChallengeOrEmpty) break

            currentWave = nextWaveRaw
                .distinctBy { it.url }
                .filter { it.url !in visitedPages }
                .sortedByDescending { node ->
                    when {
                        node.url.contains("kwik.", true) -> 120L
                        node.url.contains("as-cdn", true) || node.url.contains("zephyrflick", true) -> 115L
                        node.url.contains("trembed=", true) -> 110L
                        looksLikeEmbedOrMirrorHost(node.url) -> 95L
                        node.url.contains("embed", true) || node.url.contains("player", true) -> 85L
                        else -> 40L
                    }
                }
                .take(16)
        }

        // ---- PHASE 1B: CLOUDSTREAM 100+ BUILT-IN EXTRACTORS IN PARALLEL ----
        val triedCloudStreamEmbeds = Collections.synchronizedSet(HashSet<String>())
        suspend fun runCloudStreamOnEmbeds(embeds: List<Triple<String, String, String>>, maxBudgetMs: Long) {
            val fresh = embeds.distinctBy { it.first }.filter { triedCloudStreamEmbeds.add(it.first) }.take(16)
            if (fresh.isEmpty() || maxBudgetMs < 1_000L) return
            withTimeoutOrNull(maxBudgetMs) {
                coroutineScope {
                    fresh.map { (embedUrl, ref, srvLabel) ->
                        async {
                            try {
                                loadExtractor(
                                    url = embedUrl,
                                    referer = ref,
                                    subtitleCallback = { sub ->
                                        val mapped = CloudStreamMappers.mapSubtitleFile(sub)
                                        if (seenSubUrls.add(mapped.url)) subtitles.add(mapped)
                                    },
                                    callback = { link ->
                                        val mapped = CloudStreamMappers.mapExtractorLink(link, site.id, site.name)
                                        val labeled = if (srvLabel.isNotBlank() && !mapped.extractorName.contains(srvLabel, true)) {
                                            mapped.copy(extractorName = "$srvLabel · ${mapped.extractorName}".take(48))
                                        } else {
                                            mapped
                                        }
                                        if (!UniversalAdBlocker.isAdOrTrackerUrl(labeled.url) && seenStreamUrls.add(labeled.url)) {
                                            if (srvLabel.isNotBlank()) resolvedServerLabels.add(srvLabel.lowercase())
                                            streams.add(labeled)
                                        }
                                    }
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                // Ignore unsupported host
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        if (externalEmbeds.isNotEmpty()) {
            val csBudget = (staticDeadlineMs + 1_500L - System.currentTimeMillis()).coerceIn(1_500L, 4_200L)
            runCloudStreamOnEmbeds(externalEmbeds.toList(), csBudget)
        }

        // ---- PHASE 2: ACTIVE ALL-SERVER HEADLESS CHROMIUM WEBVIEW SNIFFER ----
        val webViewDeadlineMs = hardDeadlineMs - verifyReserveMs
        val distinctResolvedServers = resolvedServerLabels.size
        val shouldRunWebView = webViewSniffer.isWebViewAvailable() &&
            System.currentTimeMillis() < webViewDeadlineMs - 1_500L &&
            (streams.isEmpty() || rootChallengeOrEmpty || distinctResolvedServers < 4 || (sawUnresolvedServerUi && streams.size < 6))

        if (shouldRunWebView) {
            val totalWvLeft = webViewDeadlineMs - System.currentTimeMillis()
            val primaryBudget = if (externalEmbeds.isNotEmpty() && !rootChallengeOrEmpty) {
                (totalWvLeft * 55 / 100).coerceIn(4_000L, 9_500L)
            } else {
                (totalWvLeft * 65 / 100).coerceIn(4_500L, 11_000L)
            }

            val mainSniff = webViewSniffer.sniffMediaStreams(
                targetUrl = normalizedTarget,
                referer = site.baseUrl,
                customHeaders = site.customHeaders,
                timeoutMs = primaryBudget,
                maxStreams = 16,
                cycleServers = true,
                maxServersToTry = 12
            )

            mainSniff.media.forEach { cand ->
                val srvPrefix = cand.serverLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                val fmt = when (cand.formatHint) {
                    "HLS" -> StreamFormat.HLS
                    "DASH" -> StreamFormat.DASH
                    "MP4" -> StreamFormat.MP4
                    else -> classifyFormat(cand.url).takeIf { it != StreamFormat.OTHER } ?: StreamFormat.HLS
                }
                addStream(
                    url = cand.url,
                    extractorName = "${srvPrefix}${hostOf(cand.url)}",
                    referer = cand.referer,
                    explicitFormat = fmt,
                    extraHeaders = cand.headers,
                    preserveExactHeaders = cand.fromNetworkIntercept,
                    serverKey = cand.serverLabel
                )
            }
            mainSniff.subtitles.forEach { sub ->
                addSubtitle(sub.url, "en", sub.serverLabel.ifBlank { "Subtitle" }, sub.headers)
            }

            // Feed ALL WebView-discovered server iframes into CloudStream extractors in parallel!
            val newWebViewEmbeds = mainSniff.iframeCandidates
                .filter { !UniversalAdBlocker.isAdOrTrackerUrl(it.url) && !it.url.equals(normalizedTarget, true) }
                .map { Triple(it.url, it.pageUrl.ifBlank { mainSniff.finalUrl.ifBlank { normalizedTarget } }, it.serverLabel) }

            if (newWebViewEmbeds.isNotEmpty()) {
                val leftForCs = (webViewDeadlineMs - System.currentTimeMillis()).coerceAtMost(2_600L)
                if (leftForCs >= 1_000L) {
                    runCloudStreamOnEmbeds(newWebViewEmbeds, leftForCs)
                }
            }

            // Sniff up to 6 UNRESOLVED server embed iframes directly inside Chromium so ALL servers load!
            val iframeTargets = (newWebViewEmbeds + externalEmbeds.toList())
                .distinctBy { it.first }
                .filter { (u, _, lbl) ->
                    !u.equals(normalizedTarget, true) &&
                        !UniversalAdBlocker.isAdOrTrackerUrl(u) &&
                        (lbl.isBlank() || lbl.lowercase() !in resolvedServerLabels)
                }
                .sortedByDescending { (u, _, _) ->
                    when {
                        u.contains("as-cdn", true) || u.contains("zephyrflick", true) || u.contains("kwik.", true) -> 120
                        looksLikeEmbedOrMirrorHost(u) -> 100
                        else -> 50
                    }
                }
                .take(6)

            for ((embedUrl, embedRef, srvLabel) in iframeTargets) {
                val leftMs = webViewDeadlineMs - System.currentTimeMillis()
                if (leftMs < 2_200L) break
                val perEmbedBudget = minOf(leftMs - 150L, 4_200L)
                val innerSniff = webViewSniffer.sniffMediaStreams(
                    targetUrl = embedUrl,
                    referer = embedRef,
                    customHeaders = site.customHeaders,
                    timeoutMs = perEmbedBudget,
                    maxStreams = 6,
                    cycleServers = false
                )
                innerSniff.media.forEach { cand ->
                    val prefix = srvLabel.ifBlank { cand.serverLabel }.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                    val fmt = when (cand.formatHint) {
                        "HLS" -> StreamFormat.HLS
                        "DASH" -> StreamFormat.DASH
                        "MP4" -> StreamFormat.MP4
                        else -> classifyFormat(cand.url).takeIf { it != StreamFormat.OTHER } ?: StreamFormat.HLS
                    }
                    addStream(
                        url = cand.url,
                        extractorName = "${prefix}${hostOf(cand.url)}",
                        referer = cand.referer,
                        explicitFormat = fmt,
                        extraHeaders = cand.headers,
                        preserveExactHeaders = cand.fromNetworkIntercept,
                        serverKey = srvLabel.ifBlank { cand.serverLabel }
                    )
                }
                innerSniff.subtitles.forEach { sub ->
                    addSubtitle(sub.url, "en", "Subtitle", sub.headers)
                }
            }
        }

        // ---- PHASE 3: ZERO-LOSS LIVE STREAM VERIFIER & 5-PROFILE HEADER AUTO-NEGOTIATOR ----
        val uniqueCandidates = streams
            .distinctBy { it.url }
            .sortedByDescending { it.qualityScore }
            .take(24)

        val verifyBudgetMs = (hardDeadlineMs - System.currentTimeMillis()).coerceIn(1_200L, 3_600L)
        val verifiedStreams = if (uniqueCandidates.isNotEmpty() && verifyBudgetMs >= 1_200L) {
            verifyAndNegotiateStreams(uniqueCandidates, verifyBudgetMs)
        } else {
            uniqueCandidates
        }

        val sorted = verifiedStreams
            .distinctBy { it.url }
            .sortedByDescending { it.qualityScore }
            .take(36)

        return ResolvedLinks(
            streams = sorted,
            subtitles = subtitles.distinctBy { it.url }
        )
    }

    /**
     * Zero-loss concurrent verifier: stores every completed probe result into a thread-safe map so
     * partial results are NEVER discarded if one slow candidate hits the outer timeout.
     */
    private suspend fun verifyAndNegotiateStreams(
        candidates: List<StreamSource>,
        budgetMs: Long
    ): List<StreamSource> {
        val probeClient = okHttpClient.newBuilder()
            .connectTimeout(1_500L, TimeUnit.MILLISECONDS)
            .readTimeout(1_800L, TimeUnit.MILLISECONDS)
            .callTimeout(2_000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val completed = ConcurrentHashMap<String, SingleProbeResult>()
        val sem = Semaphore(10)

        withTimeoutOrNull(budgetMs) {
            coroutineScope {
                candidates.map { src ->
                    async {
                        sem.withPermit {
                            val res = probeStreamWithProfiles(probeClient, src)
                            completed[src.url] = res
                        }
                    }
                }.awaitAll()
            }
        }

        val outcomes = candidates.map { src ->
            completed[src.url] ?: SingleProbeResult(src, verified = false, hardDead = false)
        }
        val live = outcomes.filter { it.verified }.map { it.source }
        return if (live.isNotEmpty()) {
            val backups = outcomes.filter { !it.verified && !it.hardDead }.map { it.source }
            live + backups
        } else {
            val soft = outcomes.filter { !it.hardDead }.map { it.source }
            soft.ifEmpty { candidates }
        }
    }

    private fun buildHeaderProfiles(src: StreamSource): List<Map<String, String>> {
        val ua = src.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
        val ref = src.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: src.referer?.takeIf { it.isNotBlank() }
        val refOrigin = ref?.let { runCatching { originOf(it) }.getOrNull() }
        val streamOrigin = runCatching { originOf(src.url) + "/" }.getOrNull()

        val profiles = mutableListOf<Map<String, String>>()
        // Profile 1: Exact captured headers
        if (src.headers.isNotEmpty()) {
            profiles.add(src.headers)
        }
        // Profile 2: Referer + Origin + UA (required by CORS-strict HLS CDNs)
        if (!ref.isNullOrBlank() && !refOrigin.isNullOrBlank()) {
            val p2 = linkedMapOf("User-Agent" to ua, "Referer" to ref, "Origin" to refOrigin)
            if (profiles.none { it == p2 }) profiles.add(p2)
        }
        // Profile 3: Referer + UA only (strips Origin/Cookie)
        if (!ref.isNullOrBlank()) {
            val p3 = linkedMapOf("User-Agent" to ua, "Referer" to ref)
            if (profiles.none { it == p3 }) profiles.add(p3)
        }
        // Profile 4: Clean UA ONLY (no Referer, no Origin — unlocks R2/Bunny/PixelDrain/Fastly)
        val p4 = linkedMapOf("User-Agent" to ua)
        if (profiles.none { it == p4 }) profiles.add(p4)

        // Profile 5: Stream host's own origin as Referer + UA
        if (!streamOrigin.isNullOrBlank() && streamOrigin != ref) {
            val p5 = linkedMapOf("User-Agent" to ua, "Referer" to streamOrigin)
            if (profiles.none { it == p5 }) profiles.add(p5)
        }
        return profiles.take(5)
    }

    private fun probeStreamWithProfiles(
        probeClient: OkHttpClient,
        src: StreamSource
    ): SingleProbeResult {
        val profiles = buildHeaderProfiles(src)
        val isLikelyManifest = src.format == StreamFormat.HLS ||
            src.format == StreamFormat.DASH ||
            src.url.contains(".m3u8", true) ||
            src.url.contains("/hls/", true) ||
            src.url.contains("master.", true) ||
            src.url.contains("playlist", true) ||
            src.url.contains(".mpd", true)
        var sawHardDead = false

        for (profile in profiles) {
            val res = runSingleHeaderProbe(probeClient, src.url, profile, isLikelyManifest)
            if (res.alive) {
                val detectedFmt = res.detectedFormat ?: src.format
                val detectedQuality = res.detectedQuality ?: src.qualityLabel
                val winningRef = profile.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                val upgraded = src.copy(
                    format = detectedFmt,
                    qualityLabel = detectedQuality,
                    qualityScore = scoreStream(src.url, detectedQuality, detectedFmt) + 600,
                    headers = profile,
                    referer = winningRef
                )
                return SingleProbeResult(upgraded, verified = true, hardDead = false)
            }
            if (res.isHtmlOrGone) {
                sawHardDead = true
            }
        }
        return SingleProbeResult(src, verified = false, hardDead = sawHardDead)
    }

    private fun runSingleHeaderProbe(
        probeClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        isLikelyManifest: Boolean
    ): HeaderProbeOutcome {
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "*/*")
            // CRITICAL FIX: NEVER send Range header on HLS/DASH manifests (causes 403/400/501 on many CDNs)
            if (!isLikelyManifest) {
                reqBuilder.header("Range", "bytes=0-2047")
            }
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", true) && !k.equals("Accept-Encoding", true)) {
                    reqBuilder.header(k, v)
                }
            }
            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!isLikelyManifest && (resp.code == 416 || resp.code == 400 || resp.code == 405)) {
                    val plainBuilder = Request.Builder().url(url).header("Accept", "*/*")
                    headers.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", true) && !k.equals("Accept-Encoding", true)) {
                            plainBuilder.header(k, v)
                        }
                    }
                    return@runCatching probeClient.newCall(plainBuilder.build()).execute().use { r2 ->
                        evaluateProbeResponse(r2)
                    }
                }
                evaluateProbeResponse(resp)
            }
        }.getOrDefault(HeaderProbeOutcome(alive = false, isHtmlOrGone = false))
    }

    private fun evaluateProbeResponse(resp: okhttp3.Response): HeaderProbeOutcome {
        val code = resp.code
        if (code == 404 || code == 410) return HeaderProbeOutcome(alive = false, isHtmlOrGone = true)
        if (code !in 200..299) return HeaderProbeOutcome(alive = false, isHtmlOrGone = code == 403)

        val ct = resp.header("Content-Type").orEmpty().lowercase()
        val peekBytes = runCatching {
            val source = resp.body?.source() ?: return@runCatching ByteArray(0)
            source.request(2048L)
            val avail = minOf(source.buffer.size, 2048L)
            if (avail > 0L) source.buffer.clone().readByteArray(avail) else ByteArray(0)
        }.getOrDefault(ByteArray(0))

        val headText = String(peekBytes, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val headLower = headText.lowercase()

        // 1. Genuine HLS playlist (#EXTM3U) — even on fake .txt/.jpg/.png/extensionless URLs
        if (headText.startsWith("#EXTM3U") || headText.take(256).contains("#EXTM3U") || ct.contains("mpegurl")) {
            val quality = parseHlsMasterMaxQuality(headText)
            return HeaderProbeOutcome(alive = true, detectedFormat = StreamFormat.HLS, detectedQuality = quality)
        }

        // 2. Genuine DASH manifest (<MPD)
        if (headText.contains("<MPD", ignoreCase = true) || ct.contains("dash+xml")) {
            return HeaderProbeOutcome(alive = true, detectedFormat = StreamFormat.DASH)
        }

        // 3. Reject HTML error pages / Cloudflare interstitials / JSON error payloads
        if (ct.contains("text/html") || headLower.startsWith("<!doctype") || headLower.startsWith("<html") ||
            (ct.contains("application/json") && (headLower.contains("\"error\"") || headLower.contains("\"status\":4")))
        ) {
            return HeaderProbeOutcome(alive = false, isHtmlOrGone = true)
        }

        // 4. Genuine video/* or binary MP4/MKV/WebM/MPEG-TS stream
        val looksLikeMp4Box = peekBytes.size >= 8 &&
            peekBytes[4] == 'f'.code.toByte() && peekBytes[5] == 't'.code.toByte() &&
            peekBytes[6] == 'y'.code.toByte() && peekBytes[7] == 'p'.code.toByte()
        val looksLikeEbml = peekBytes.size >= 4 &&
            peekBytes[0] == 0x1A.toByte() && peekBytes[1] == 0x45.toByte() &&
            peekBytes[2] == 0xDF.toByte() && peekBytes[3] == 0xA3.toByte()
        val looksLikeTs = peekBytes.size >= 189 &&
            peekBytes[0] == 0x47.toByte() && peekBytes[188] == 0x47.toByte()

        if (ct.startsWith("video/") || looksLikeMp4Box || looksLikeEbml || looksLikeTs ||
            (code == 206 && !resp.header("Content-Range").isNullOrBlank()) ||
            (ct.contains("octet-stream") && peekBytes.size >= 256)
        ) {
            return HeaderProbeOutcome(alive = true, detectedFormat = StreamFormat.MP4)
        }

        return HeaderProbeOutcome(alive = false, isHtmlOrGone = false)
    }

    private fun parseHlsMasterMaxQuality(m3u8Head: String): String? {
        val heights = Regex("""RESOLUTION=\d+x(\d{3,4})""", RegexOption.IGNORE_CASE)
            .findAll(m3u8Head)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toList()
        val maxH = heights.maxOrNull() ?: return null
        return when {
            maxH >= 2000 -> "4K"
            maxH >= 1000 -> "1080p"
            maxH >= 700 -> "720p"
            maxH >= 450 -> "480p"
            else -> "${maxH}p"
        }
    }

    // =========================================================================
    //  DEDICATED HOST EXTRACTORS
    // =========================================================================

    private fun tryExtractKwikStream(rawHtml: String): List<String> {
        val out = mutableListOf<String>()
        val unpacked = UniversalAdBlocker.unpackPackerJs(rawHtml).joinToString("\n") + "\n" + rawHtml
        Regex("""https?://[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*""", RegexOption.IGNORE_CASE)
            .findAll(unpacked)
            .forEach { out.add(it.value) }
        return out.distinct()
    }

    private suspend fun resolveModernAjaxEpisodeServers(
        site: UniversalScraperSite,
        origin: String,
        referer: String,
        episodeId: String
    ): List<Pair<String, String>> {
        val out = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val endpoints = listOf(
            "${origin.trimEnd('/')}/ajax/v2/episode/servers?episodeId=$episodeId",
            "${origin.trimEnd('/')}/ajax/episode/servers?episodeId=$episodeId",
            "${origin.trimEnd('/')}/ajax/server/list/$episodeId",
            "${origin.trimEnd('/')}/ajax/episode/servers?id=$episodeId"
        )
        for (srvUrl in endpoints) {
            val resp = runCatching {
                fetchUrl(srvUrl, site.customHeaders + ("X-Requested-With" to "XMLHttpRequest"), referer = referer, timeoutMs = 4_000L)
            }.getOrNull() ?: continue
            if (resp.statusCode !in 200..399 || resp.body.length < 20) continue
            val html = if (resp.body.trim().startsWith("{")) {
                runCatching {
                    val obj = json.parseToJsonElement(resp.body) as? JsonObject
                    (obj?.get("html") as? JsonPrimitive)?.contentOrNull
                        ?: (obj?.get("result") as? JsonPrimitive)?.contentOrNull
                        ?: ""
                }.getOrDefault("")
            } else {
                resp.body
            }
            if (html.isBlank()) continue

            val frag = Jsoup.parseBodyFragment(html, origin)
            val serverItems = frag.select(".server-item[data-id], [data-link-id], [data-sv-id], [data-server-id], a[data-id], li[data-id], button[data-id]")
            val sem = Semaphore(6)
            coroutineScope {
                serverItems.take(12).map { srv ->
                    async {
                        sem.withPermit {
                            val sid = srv.attr("data-id")
                                .ifBlank { srv.attr("data-link-id") }
                                .ifBlank { srv.attr("data-sv-id") }
                                .ifBlank { srv.attr("data-server-id") }
                                .trim()
                            if (sid.isBlank()) return@withPermit
                            val baseLabel = cleanText(srv.text()).ifBlank { "Server" }
                            val typeHint = srv.attr("data-type").ifBlank {
                                srv.closest(".servers-sub, .servers-dub, .servers-raw, [data-type]")?.let { p ->
                                    val c = (p.className() + " " + p.attr("data-type")).lowercase()
                                    when {
                                        c.contains("dub") -> "DUB"
                                        c.contains("sub") -> "SUB"
                                        c.contains("raw") -> "RAW"
                                        else -> ""
                                    }
                                }.orEmpty()
                            }.uppercase()
                            val srvLabel = if (typeHint.isNotBlank() && !baseLabel.contains(typeHint, true)) {
                                "$baseLabel ($typeHint)"
                            } else {
                                baseLabel
                            }

                            val srcEndpoints = when {
                                srvUrl.contains("/v2/") -> listOf("${origin.trimEnd('/')}/ajax/v2/episode/sources?id=$sid")
                                srvUrl.contains("/server/list/") -> listOf(
                                    "${origin.trimEnd('/')}/ajax/server/$sid",
                                    "${origin.trimEnd('/')}/ajax/sources/$sid"
                                )
                                else -> listOf(
                                    "${origin.trimEnd('/')}/ajax/episode/sources?id=$sid",
                                    "${origin.trimEnd('/')}/ajax/sources/$sid"
                                )
                            }
                            for (srcEp in srcEndpoints) {
                                val found = runCatching {
                                    val srcResp = fetchUrl(srcEp, site.customHeaders + ("X-Requested-With" to "XMLHttpRequest"), referer = referer, timeoutMs = 3_600L)
                                    val directLink = extractEmbedUrlFromAjaxBody(srcResp.body, origin)
                                    if (!directLink.isNullOrBlank() && directLink.startsWith("http", true)) {
                                        out.add(directLink to srvLabel)
                                        true
                                    } else {
                                        false
                                    }
                                }.getOrDefault(false)
                                if (found) break
                            }
                        }
                    }
                }.awaitAll()
            }
            if (out.isNotEmpty()) break
        }
        return out.toList()
    }

    /**
     * FIXED FirePlayer / As-CDN / ZephyrFlick extractor:
     * - Sends `X-Requested-With: XMLHttpRequest` + embedding referer
     * - Properly parses boolean `"hls"` flag and returns accurate `StreamFormat.HLS` vs `StreamFormat.MP4`
     */
    private fun tryExtractFirePlayer(
        pageUrl: String,
        rawHtml: String,
        embedReferer: String,
        customHeaders: Map<String, String>
    ): List<FirePlayerResult> {
        val hash = Regex("""FirePlayer\(\s*['"]([a-fA-F0-9]{16,64})['"]""").find(rawHtml)?.groupValues?.getOrNull(1)
            ?: Regex("""/video/([a-fA-F0-9]{16,64})(?:[/?#]|$)""").find(pageUrl)?.groupValues?.getOrNull(1)
            ?: Regex("""player/index\.php\?data=([a-fA-F0-9]{16,64})""").find(rawHtml)?.groupValues?.getOrNull(1)
            ?: return emptyList()

        val origin = runCatching { originOf(pageUrl) }.getOrNull() ?: return emptyList()
        val apiUrl = "$origin/player/index.php?data=$hash&do=getVideo"
        val rParam = runCatching { originOf(embedReferer) }.getOrNull() ?: origin

        val resp = runCatching {
            postForm(
                url = apiUrl,
                fields = mapOf("hash" to hash, "r" to rParam),
                customHeaders = customHeaders + ("X-Requested-With" to "XMLHttpRequest") + ("Origin" to origin),
                referer = pageUrl,
                timeoutMs = 5_500L
            )
        }.getOrNull() ?: return emptyList()

        if (resp.statusCode !in 200..399 || resp.body.isBlank()) return emptyList()
        val out = mutableListOf<FirePlayerResult>()

        runCatching {
            val obj = json.parseToJsonElement(resp.body) as? JsonObject ?: return@runCatching
            val isHlsFlag = (obj["hls"] as? JsonPrimitive)?.booleanOrNull == true
            listOf("securedLink", "videoSource", "hls", "file", "url").forEach { key ->
                val prim = obj[key] as? JsonPrimitive ?: return@forEach
                if (!prim.isString) return@forEach
                val v = prim.contentOrNull?.replace("\\/", "/")?.trim() ?: return@forEach
                if (v.startsWith("http://", true) || v.startsWith("https://", true)) {
                    val fmt = when {
                        isHlsFlag || key == "hls" || v.contains(".m3u8", true) || v.contains("/hls/", true) || v.contains("master.", true) -> StreamFormat.HLS
                        v.contains(".mpd", true) -> StreamFormat.DASH
                        else -> StreamFormat.MP4
                    }
                    out.add(FirePlayerResult(url = v, qualityLabel = inferQuality(v) ?: "Auto", format = fmt))
                }
            }
        }
        return out.distinctBy { it.url }
    }

    private fun tryExtractDoodStream(
        pageUrl: String,
        rawHtml: String,
        customHeaders: Map<String, String>
    ): Pair<String, String>? {
        val md5Path = Regex("""(/pass_md5/[^'"]+)""").find(rawHtml)?.groupValues?.getOrNull(1) ?: return null
        val token = Regex("""\?token=([^&'"]+)""").find(rawHtml)?.groupValues?.getOrNull(1)
            ?: md5Path.substringAfterLast('/')
        val origin = runCatching { originOf(pageUrl) }.getOrNull() ?: return null
        val md5Url = "$origin$md5Path"
        val res = runCatching {
            fetchUrl(md5Url, customHeaders, referer = pageUrl, timeoutMs = 5_000L)
        }.getOrNull() ?: return null
        val baseStream = res.body.trim()
        if (!baseStream.startsWith("http", ignoreCase = true)) return null
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rand = (1..10).map { chars.random() }.joinToString("")
        val expiry = System.currentTimeMillis()
        return "$baseStream$rand?token=$token&expiry=$expiry" to "$origin/"
    }

    private fun tryExtractStreamTape(rawHtml: String): String? {
        val m = Regex("""document\.getElementById\(['"](?:robotlink|ideoolink)['"]\)\.innerHTML\s*=\s*['"]([^'"]+)['"]\s*\+\s*\(['"]([^'"]+)['"]\)\.substring\((\d+)\)""")
            .find(rawHtml) ?: return null
        val part1 = m.groupValues[1]
        val part2 = m.groupValues[2]
        val cut = m.groupValues[3].toIntOrNull() ?: 0
        if (cut >= part2.length) return null
        val combined = "$part1${part2.substring(cut)}"
        val full = when {
            combined.startsWith("//") -> "https:$combined"
            combined.startsWith("http", true) -> combined
            else -> "https://$combined"
        }
        return "$full&stream=1"
    }

    private fun tryExtractVoe(rawHtml: String): List<String> {
        val out = mutableListOf<String>()
        Regex("""['"]hls['"]\s*:\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).findAll(rawHtml).forEach { m ->
            val v = m.groupValues[1].trim()
            if (v.startsWith("http", true)) out.add(v)
            else UniversalAdBlocker.tryDecodeBase64Url(v)?.let { out.add(it) }
        }
        Regex("""['"]mp4['"]\s*:\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).findAll(rawHtml).forEach { m ->
            val v = m.groupValues[1].trim()
            if (v.startsWith("http", true)) out.add(v)
            else UniversalAdBlocker.tryDecodeBase64Url(v)?.let { out.add(it) }
        }
        return out.distinct()
    }

    private fun tryExtractOkRu(rawHtml: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val unescaped = rawHtml.replace("&quot;", "\"").replace("\\u0026", "&").replace("\\/", "/")
        Regex("""\"name\"\s*:\s*\"(mobile|lowest|low|sd|hd|full|ultra)\"\s*,\s*\"url\"\s*:\s*\"(https?://[^\"]+)\"""")
            .findAll(unescaped)
            .forEach { m ->
                val q = when (m.groupValues[1].lowercase()) {
                    "ultra" -> "2160p"
                    "full" -> "1080p"
                    "hd" -> "720p"
                    "sd" -> "480p"
                    "low" -> "360p"
                    else -> "240p"
                }
                out.add(m.groupValues[2] to q)
            }
        return out.distinctBy { it.first }
    }

    private fun extractPixelDrainId(url: String): String? =
        Regex("""pixeldrain\.com/(?:u|file)/([A-Za-z0-9_-]{6,16})""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)

    private fun extractGoFileId(url: String): String? =
        Regex("""gofile\.io/d/([A-Za-z0-9_-]{4,16})""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)

    private fun extractGoFileStreams(contentId: String): List<Triple<String, String, String>> {
        return runCatching {
            val accResp = postForm("https://api.gofile.io/accounts", emptyMap(), timeoutMs = 4_500L)
            val accObj = json.parseToJsonElement(accResp.body) as? JsonObject
            val token = ((accObj?.get("data") as? JsonObject)?.get("token") as? JsonPrimitive)?.contentOrNull
                ?: return emptyList()
            val contentResp = fetchUrl(
                "https://api.gofile.io/contents/$contentId?wt=4fd6sg89d7s6",
                customHeaders = mapOf("Authorization" to "Bearer $token"),
                timeoutMs = 5_000L
            )
            val root = json.parseToJsonElement(contentResp.body) as? JsonObject
            val data = root?.get("data") as? JsonObject
            val children = data?.get("children") as? JsonObject ?: return emptyList()
            val out = mutableListOf<Triple<String, String, String>>()
            children.values.forEach { child ->
                val obj = child as? JsonObject ?: return@forEach
                val link = (obj["link"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (link.startsWith("http", true)) {
                    out.add(Triple(link, inferQuality(name) ?: "HD", token))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun extractDailymotionStreams(url: String): List<Pair<String, String>> {
        val vid = Regex("""(?:dailymotion\.com/(?:embed/)?video/|dai\.ly/)([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1) ?: return emptyList()
        return runCatching {
            val meta = fetchUrl("https://www.dailymotion.com/player/metadata/video/$vid", timeoutMs = 5_000L)
            val root = json.parseToJsonElement(meta.body) as? JsonObject ?: return emptyList()
            val qualities = root["qualities"] as? JsonObject ?: return emptyList()
            val out = mutableListOf<Pair<String, String>>()
            qualities.entries.forEach { (qKey, el) ->
                val arr = el as? JsonArray ?: return@forEach
                arr.forEach { item ->
                    val u = ((item as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                    if (!u.isNullOrBlank() && u.startsWith("http", true)) {
                        out.add(u to if (qKey.equals("auto", true)) "Auto" else "${qKey}p")
                    }
                }
            }
            out.distinctBy { it.first }
        }.getOrDefault(emptyList())
    }

    private fun extractVimeoStreams(url: String, referer: String): List<Triple<String, String, StreamFormat>> {
        val vid = Regex("""vimeo\.com/(?:video/)?(\d+)""").find(url)?.groupValues?.getOrNull(1) ?: return emptyList()
        return runCatching {
            val cfg = fetchUrl("https://player.vimeo.com/video/$vid/config", referer = referer, timeoutMs = 5_000L)
            val root = json.parseToJsonElement(cfg.body) as? JsonObject ?: return emptyList()
            val files = ((root["request"] as? JsonObject)?.get("files") as? JsonObject) ?: return emptyList()
            val out = mutableListOf<Triple<String, String, StreamFormat>>()
            val hlsCdns = (files["hls"] as? JsonObject)?.get("cdns") as? JsonObject
            hlsCdns?.values?.forEach { cdn ->
                val u = ((cdn as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                if (!u.isNullOrBlank()) out.add(Triple(u, "Auto", StreamFormat.HLS))
            }
            val prog = files["progressive"] as? JsonArray
            prog?.forEach { item ->
                val obj = item as? JsonObject ?: return@forEach
                val u = (obj["url"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val q = (obj["quality"] as? JsonPrimitive)?.contentOrNull ?: "HD"
                out.add(Triple(u, q, StreamFormat.MP4))
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun extractEmbedUrlFromAjaxBody(body: String, baseUrl: String): String? {
        val trimmed = body.trim()
        if (trimmed.isBlank() || trimmed == "0") return null
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = json.parseToJsonElement(trimmed) as? JsonObject ?: return@runCatching
                val raw = (obj["embed_url"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["link"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["url"] as? JsonPrimitive)?.contentOrNull
                    ?: ((obj["result"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                    ?: (obj["html"] as? JsonPrimitive)?.contentOrNull
                if (!raw.isNullOrBlank()) {
                    val cleaned = raw.replace("\\/", "/").trim()
                    if (cleaned.contains("<iframe", ignoreCase = true)) {
                        return Jsoup.parseBodyFragment(cleaned, baseUrl).selectFirst("iframe")
                            ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                            ?.let { UniversalAdBlocker.resolveAbsoluteUrl(it, baseUrl) }
                    }
                    return UniversalAdBlocker.resolveAbsoluteUrl(cleaned, baseUrl)
                }
            }
        }
        val doc = Jsoup.parseBodyFragment(trimmed, baseUrl)
        return doc.selectFirst("iframe")?.let { it.attr("src").ifBlank { it.attr("data-src") } }
            ?.let { UniversalAdBlocker.resolveAbsoluteUrl(it, baseUrl) }
    }

    // =========================================================================
    //  DIRECT STREAM SCANNING & HTTP HELPERS
    // =========================================================================

    private fun scanTextForDirectMediaUrls(
        rawText: String,
        providerId: String,
        providerName: String,
        extractorName: String,
        referer: String,
        userAgent: String
    ): ResolvedLinks {
        val streams = mutableListOf<StreamSource>()
        val subtitles = mutableListOf<SubtitleTrack>()
        val seen = HashSet<String>()

        val chunks = buildList {
            add(rawText)
            if (rawText.contains("\\x") || rawText.contains("\\u") || rawText.contains("fromCharCode")) {
                add(UniversalAdBlocker.decodeJsEscapes(rawText))
            }
            addAll(UniversalAdBlocker.unpackPackerJs(rawText))
            addAll(UniversalAdBlocker.extractBase64DecodedStrings(rawText))
        }

        val mediaRegex = Regex(
            """https?://[^\s"'<>\\`]+?(?:\.(?:m3u8|mp4|mkv|webm|mpd)|/master\.txt|/playlist\.txt|/index-v1-a1\.txt)(?:\?[^\s"'<>\\`]*)?""",
            RegexOption.IGNORE_CASE
        )
        val fileJsonRegex = Regex(
            """["']?(?:file|src|source|hls|hls2|hls3|hls4|videoSource|securedLink|streamUrl|stream_url|m3u8|mp4|url)["']?\s*[:=]\s*["'](https?://[^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        val subRegex = Regex(
            """https?://[^\s"'<>\\`]+?\.(?:vtt|srt|ass)(?:\?[^\s"'<>\\`]*)?""",
            RegexOption.IGNORE_CASE
        )

        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", userAgent)
            if (referer.isNotBlank()) {
                put("Referer", referer)
                runCatching { put("Origin", originOf(referer)) }
            }
        }

        fun recordStream(url: String) {
            val clean = url.trim().replace("\\/", "/").replace("&amp;", "&")
            if (UniversalAdBlocker.isAdOrTrackerUrl(clean) || !seen.add(clean)) return
            val format = if (clean.contains(".txt", true) && (clean.contains("master", true) || clean.contains("index", true) || clean.contains("hls", true))) {
                StreamFormat.HLS
            } else {
                classifyFormat(clean)
            }
            val q = inferQuality(clean) ?: "Auto"
            streams.add(
                StreamSource(
                    id = sha1Short(clean),
                    providerId = providerId,
                    providerName = providerName,
                    extractorName = extractorName,
                    url = clean,
                    qualityLabel = q,
                    qualityScore = scoreStream(clean, q, format),
                    format = format,
                    headers = headers,
                    referer = referer
                )
            )
        }

        for (raw in chunks) {
            val chunk = raw.replace("\\/", "/")
            mediaRegex.findAll(chunk).forEach { m -> recordStream(m.value) }
            fileJsonRegex.findAll(chunk).forEach { m ->
                val url = m.groupValues[1]
                if (isDirectMediaUrl(url) ||
                    url.contains("m3u8", ignoreCase = true) ||
                    url.contains("/hls/", ignoreCase = true) ||
                    url.contains("/master", ignoreCase = true) ||
                    url.contains("mime=video", ignoreCase = true)
                ) {
                    recordStream(url)
                }
            }
            subRegex.findAll(chunk).forEach { m ->
                val url = m.value
                if (!UniversalAdBlocker.isAdOrTrackerUrl(url) && seen.add(url)) {
                    subtitles.add(SubtitleTrack(url = url, language = "en", label = "Subtitle", headers = headers))
                }
            }
        }
        return ResolvedLinks(streams = streams, subtitles = subtitles)
    }

    private fun fetchUrl(
        rawUrl: String,
        customHeaders: Map<String, String> = emptyMap(),
        referer: String? = null,
        timeoutMs: Long = 8_000L,
        preferDesktopUa: Boolean = false
    ): FetchedPage {
        val normalized = normalizeInputUrl(rawUrl)
        var page = executeGet(normalized, customHeaders, referer, timeoutMs, preferDesktopUa)
        if (!preferDesktopUa && customHeaders["User-Agent"].isNullOrBlank() &&
            (page.statusCode in listOf(403, 406, 429, 503) || page.body.length < 300)
        ) {
            runCatching {
                val desktopPage = executeGet(normalized, customHeaders, referer, timeoutMs, preferDesktopUa = true)
                if (desktopPage.statusCode in 200..399 && desktopPage.body.length > page.body.length) {
                    page = desktopPage
                }
            }
        }
        return page
    }

    private fun executeGet(
        url: String,
        customHeaders: Map<String, String>,
        referer: String?,
        timeoutMs: Long,
        preferDesktopUa: Boolean
    ): FetchedPage {
        val ua = customHeaders["User-Agent"]?.takeIf { it.isNotBlank() }
            ?: if (preferDesktopUa) DESKTOP_UA else MOBILE_UA

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.7")
            .header("Accept-Language", "en-US,en;q=0.9")

        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }
        attachWebViewCookiesIfMissing(url, customHeaders, reqBuilder)
        customHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
        }

        val client = okHttpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(minOf(timeoutMs, 5_000L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val contentType = resp.header("Content-Type").orEmpty()
            val isBinaryMedia = contentType.startsWith("video/", ignoreCase = true) ||
                contentType.startsWith("audio/", ignoreCase = true) ||
                contentType.contains("octet-stream", ignoreCase = true)
            val bodyStr = if (isBinaryMedia) "" else resp.body?.string().orEmpty()
            return FetchedPage(
                finalUrl = resp.request.url.toString(),
                statusCode = resp.code,
                contentType = contentType,
                body = bodyStr
            )
        }
    }

    private fun postForm(
        url: String,
        fields: Map<String, String>,
        customHeaders: Map<String, String> = emptyMap(),
        referer: String? = null,
        timeoutMs: Long = 6_000L
    ): FetchedPage {
        val formBuilder = FormBody.Builder()
        fields.forEach { (k, v) -> formBuilder.add(k, v) }

        val ua = customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
        val reqBuilder = Request.Builder()
            .url(url)
            .post(formBuilder.build())
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")

        if (!referer.isNullOrBlank()) reqBuilder.header("Referer", referer)
        attachWebViewCookiesIfMissing(url, customHeaders, reqBuilder)
        customHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
        }

        val client = okHttpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(minOf(timeoutMs, 5_000L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        client.newCall(reqBuilder.build()).execute().use { resp ->
            return FetchedPage(
                finalUrl = resp.request.url.toString(),
                statusCode = resp.code,
                contentType = resp.header("Content-Type").orEmpty(),
                body = resp.body?.string().orEmpty()
            )
        }
    }

    private fun attachWebViewCookiesIfMissing(
        url: String,
        customHeaders: Map<String, String>,
        reqBuilder: Request.Builder
    ) {
        if (customHeaders.keys.any { it.equals("Cookie", ignoreCase = true) }) return
        runCatching {
            val cookie = CookieManager.getInstance()?.getCookie(url)
            if (!cookie.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookie)
            }
        }
    }

    private fun looksLikeChallengeOrEmptySpa(page: FetchedPage): Boolean {
        if (page.statusCode in listOf(403, 429, 503)) return true
        val lower = page.body.lowercase()
        if (lower.contains("just a moment...") ||
            lower.contains("checking your browser") ||
            lower.contains("cf-browser-verification") ||
            lower.contains("ddos-guard") ||
            lower.contains("turnstile")
        ) {
            return true
        }
        val strippedLen = lower.replace(Regex("<script[\\s\\S]*?</script>"), "")
            .replace(Regex("<style[\\s\\S]*?</style>"), "")
            .replace(Regex("<[^>]+>"), " ")
            .trim()
            .length
        return strippedLen < 220 && (lower.contains("id=\"root\"") || lower.contains("id=\"app\"") || lower.contains("id=\"__next\"") || lower.contains("id=\"__nuxt\""))
    }

    private fun isYouTubeHost(url: String): Boolean {
        val host = runCatching { URI(normalizeInputUrl(url)).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private fun isDirectMediaUrl(url: String): Boolean =
        Regex("""\.(?:m3u8|mp4|mkv|webm|mpd)(?:\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(url)

    private fun looksLikeEmbedOrMirrorHost(url: String): Boolean {
        val lower = url.lowercase()
        return directStreamHostHints.any { lower.contains(it) } ||
            lower.contains("/embed") ||
            lower.contains("/player") ||
            lower.contains("/video/") ||
            lower.contains("trembed=")
    }

    private fun cleanText(raw: String?): String =
        (raw ?: "").replace(Regex("\\s+"), " ").trim()

    private fun inferQuality(text: String): String? =
        Regex("""\b(2160p|4K|UHD|1080p|720p|480p|360p|HDRip|WEB-DL|WEBRip|BluRay|HEVC|10bit|Dual Audio|Hindi|Sub|Dub)\b""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1)

    private fun classifyFormat(url: String): StreamFormat {
        val lower = url.lowercase()
        return when {
            lower.contains(".m3u8") || lower.contains("m3u8") || lower.contains("/hls/") -> StreamFormat.HLS
            lower.contains(".mpd") -> StreamFormat.DASH
            Regex("""\.(mp4|mkv|webm)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> StreamFormat.MP4
            else -> StreamFormat.OTHER
        }
    }

    private fun scoreStream(url: String, label: String, format: StreamFormat): Int {
        var score = when (format) {
            StreamFormat.HLS -> 320
            StreamFormat.MP4 -> 300
            StreamFormat.DASH -> 270
            StreamFormat.OTHER -> 140
        }
        val combined = "$url $label".lowercase()
        score += when {
            combined.contains("2160") || combined.contains("4k") -> 90
            combined.contains("1080") -> 75
            combined.contains("720") -> 55
            combined.contains("480") -> 35
            combined.contains("360") -> 15
            else -> 20
        }
        if (combined.contains("pixeldrain") || combined.contains("r2.dev") || combined.contains("workers.dev") || combined.contains("owocdn")) {
            score += 25
        }
        return score
    }

    private fun normalizeInputUrl(rawUrl: String): String {
        val t = rawUrl.trim()
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    private fun originOf(rawUrl: String): String {
        val u = URI(normalizeInputUrl(rawUrl))
        return "${u.scheme}://${u.authority}"
    }

    private fun hostOf(rawUrl: String): String =
        runCatching { URI(normalizeInputUrl(rawUrl)).host.removePrefix("www.") }.getOrDefault("Stream")

    private fun sameHost(urlA: String, urlB: String): Boolean =
        hostOf(urlA).equals(hostOf(urlB), ignoreCase = true)

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(12)
    }
}
