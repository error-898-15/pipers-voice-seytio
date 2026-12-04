// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.pluginhost.scraper

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

data class SniffedMediaCandidate(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val isSubtitle: Boolean = false,
    val serverLabel: String = "",
    val formatHint: String = "",
    val fromNetworkIntercept: Boolean = false
)

data class SniffedIframeCandidate(
    val url: String,
    val serverLabel: String = "",
    val pageUrl: String = ""
)

data class WebViewSniffResult(
    val media: List<SniffedMediaCandidate> = emptyList(),
    val subtitles: List<SniffedMediaCandidate> = emptyList(),
    val discoveredIframes: List<String> = emptyList(),
    val iframeCandidates: List<SniffedIframeCandidate> = emptyList(),
    val discoveredServers: List<String> = emptyList(),
    val finalUrl: String = ""
)

data class RenderedDomResult(
    val html: String,
    val finalUrl: String,
    val cookies: String = ""
)

/**
 * Production headless Chromium (Android WebView) Multi-Server Stream Sniffer & SPA Renderer (v5).
 *
 * Key guarantees:
 * - Zero-loss timeout handling: captured streams, subtitles, and server iframes are ALWAYS returned
 *   even when the outer sniffing budget expires.
 * - NonCancellable WebView teardown: Chromium instances are always cleanly destroyed on the Main
 *   thread even after coroutine cancellation.
 * - Subframe-safe loading: non-ad cross-origin player iframes are ALWAYS allowed to load and
 *   recorded regardless of rotating CDN/embed hostnames.
 * - Delayed AJAX Server Discovery & All-Server Cycling: polls for dynamically hydrated server lists
 *   and clicks through up to 12 servers per episode (SUB + DUB + mirrors).
 */
@Singleton
class UniversalWebViewSniffer @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val webViewMutex = Mutex()

    companion object {
        private const val CHROME_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val DIRECT_MEDIA_REGEX = Regex(
            """(\.m3u8(\?|$|#)|\.mpd(\?|$|#)|\.mp4(\?|$|#)|\.m4v(\?|$|#)|\.mkv(\?|$|#)|\.webm(\?|$|#)|/master\.(m3u8|txt|json|png|jpg|webp|ico|css)|/playlist\.(m3u8|txt|json)|/index[^/]*\.(m3u8|txt|png|jpg)|/hls/[^/]+\.(m3u8|txt|png|jpg)|/m3u8-?proxy|/hls-?proxy|mime=video|videoplayback\?)""",
            RegexOption.IGNORE_CASE
        )

        private val DISGUISED_STREAM_HOST_HINT = Regex(
            """(megavid\.|megacloud\.|vidcloud\.|vidplay\.|rabbitstream\.|owocdn\.|sunburst|stormshade|rainveil|frostbyte|lightningbolt|breezy|rapid-cloud|gogocdn\.|kwik\.|vidcdn\.|hubcdn\.|pixeldrain\.com/api/file/|r2\.dev/|workers\.dev/|akamaized\.net/|b-cdn\.net/|fsl-|as-cdn|zephyrflick|cdnstream|playcdn|streamcdn|vidmoly|upns|rpmhub|p2pplay|streamp2p|abyss|short\.icu|filemoon|streamwish|vidhide|filelions|dood|ds2play|streamtape|voe\.)""",
            RegexOption.IGNORE_CASE
        )

        private val SUBTITLE_REGEX = Regex(
            """\.(vtt|srt|ass|ssa)(\?|$|#)""",
            RegexOption.IGNORE_CASE
        )

        private val EMBED_HINT_REGEX = Regex(
            """(embed|player|stream|video/|/e/|trembed=|kwik\.|megacloud|megavid|vidcloud|vidplay|vidstream|filemoon|streamwish|vidhide|filelions|dood|d000|ds2play|streamtape|voe\.|mixdrop|mp4upload|luluvdo|lulustream|rapid-cloud|rabbitstream|ok\.ru|dailymotion|vimeo|as-cdn|zephyrflick|short\.icu|abysscdn|abyss\.|embtaku|gotaku|s3taku|playtaku|aniwave|hianime|anix|mycloud|mcloud|vizcloud|moon|wish|hide|tape|cloud|taku|hoshi|gogo|rpmhub|upns|vidmoly|p2pplay|watchx|earnvids|vidguard|smoothpre|callistanise|minochinos|premilkyway|bembed)""",
            RegexOption.IGNORE_CASE
        )

        private val STATIC_FONT_EXTENSIONS = listOf(".woff", ".woff2", ".ttf", ".otf", ".eot")

        private val DOM_BLOCKED_EXTENSIONS = listOf(
            ".woff", ".woff2", ".ttf", ".otf", ".eot",
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".bmp",
            ".mp3", ".wav", ".ogg", ".pdf", ".zip"
        )

        private val NON_PLAYLIST_TAIL_REGEX = Regex(
            """(\.ts|\.m4s|\.m4a|\.aac|\.key|\.js|\.css|\.woff2?|\.ttf|\.svg|\.ico|\.gif)(\?|$|#)""",
            RegexOption.IGNORE_CASE
        )

        private val STATIC_ASSET_EXT_REGEX = Regex(
            """\.(js|css|png|jpg|jpeg|webp|gif|svg|ico|woff2?|ttf|otf|eot|json|xml)(\?|$|#)""",
            RegexOption.IGNORE_CASE
        )

        private val SNIFFER_HOOK_JS = """
            (function() {
                if (window.__kestrelHooked) return;
                window.__kestrelHooked = true;
                var emit = function(u, kind) {
                    try {
                        if (!u || typeof u !== 'string') return;
                        if (u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
                        var abs = u;
                        if (u.indexOf('//') === 0) abs = location.protocol + u;
                        else if (u.indexOf('http') !== 0) abs = new URL(u, location.href).href;
                        if (window.__kestrelSniff && window.__kestrelSniff.onCandidate) {
                            window.__kestrelSniff.onCandidate(abs, kind || 'net', location.href);
                        }
                    } catch(e) {}
                };

                try {
                    var origFetch = window.fetch;
                    if (origFetch) {
                        window.fetch = function(input, init) {
                            var urlStr = '';
                            try {
                                urlStr = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                                if (urlStr) emit(urlStr, 'fetch');
                            } catch(e) {}
                            var p = origFetch.apply(this, arguments);
                            try {
                                p.then(function(resp) {
                                    try {
                                        var finalU = (resp && resp.url) ? resp.url : urlStr;
                                        var ct = (resp && resp.headers && resp.headers.get) ? (resp.headers.get('content-type') || '').toLowerCase() : '';
                                        if (ct.indexOf('mpegurl') !== -1 || ct.indexOf('x-mpegurl') !== -1) {
                                            emit(finalU, 'hls');
                                            return;
                                        }
                                        if (ct.indexOf('dash+xml') !== -1) {
                                            emit(finalU, 'dash');
                                            return;
                                        }
                                        if (ct.indexOf('video/') === 0) {
                                            emit(finalU, 'mp4');
                                            return;
                                        }
                                        if (resp && resp.clone && finalU && finalU.indexOf('.js') === -1 && finalU.indexOf('.css') === -1) {
                                            resp.clone().text().then(function(txt) {
                                                if (!txt) return;
                                                var head = txt.slice(0, 96).replace(/^\uFEFF/, '').trim();
                                                if (head.indexOf('#EXTM3U') === 0) {
                                                    emit(finalU, 'hls');
                                                } else if (head.indexOf('<MPD') !== -1) {
                                                    emit(finalU, 'dash');
                                                } else if (txt.length < 60000) {
                                                    var cleaned = txt.replace(/\\\//g, '/');
                                                    if (cleaned.indexOf('.m3u8') !== -1 || cleaned.indexOf('"file"') !== -1 || cleaned.indexOf('"sources"') !== -1 || cleaned.indexOf('"videoSource"') !== -1 || cleaned.indexOf('"securedLink"') !== -1) {
                                                        var m = cleaned.match(/https?:\/\/[^"'\s<>\\]+\.(?:m3u8|mp4|mpd)(?:\?[^"'\s<>\\]*)?/gi);
                                                        if (m) { for (var k = 0; k < Math.min(m.length, 8); k++) emit(m[k], 'video'); }
                                                    }
                                                    if (cleaned.indexOf('<iframe') !== -1 || cleaned.indexOf('"link"') !== -1 || cleaned.indexOf('"embed_url"') !== -1) {
                                                        var ifr = cleaned.match(/https?:\/\/[^"'\s<>\\]+(?:embed|player|video\/|\/e\/|kwik|megacloud|vidcloud|vidplay|as-cdn|zephyrflick|streamwish|vidhide|filemoon|dood|streamtape|voe)[^"'\s<>\\]*/gi);
                                                        if (ifr) { for (var j = 0; j < Math.min(ifr.length, 8); j++) emit(ifr[j], 'iframe'); }
                                                    }
                                                }
                                            }).catch(function(){});
                                        }
                                    } catch(e) {}
                                }).catch(function(){});
                            } catch(e) {}
                            return p;
                        };
                    }
                } catch(e) {}

                try {
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        try {
                            this.__kestrelUrl = (typeof url === 'string') ? url : '';
                            if (this.__kestrelUrl) emit(this.__kestrelUrl, 'xhr');
                        } catch(e) {}
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function() {
                        try {
                            var xhr = this;
                            xhr.addEventListener('load', function() {
                                try {
                                    var finalU = xhr.responseURL || xhr.__kestrelUrl || '';
                                    var ct = (xhr.getResponseHeader && xhr.getResponseHeader('content-type') || '').toLowerCase();
                                    if (ct.indexOf('mpegurl') !== -1) { emit(finalU, 'hls'); return; }
                                    if (ct.indexOf('dash+xml') !== -1) { emit(finalU, 'dash'); return; }
                                    if (!xhr.responseType || xhr.responseType === 'text') {
                                        var txt = xhr.responseText || '';
                                        var head = txt.slice(0, 96).replace(/^\uFEFF/, '').trim();
                                        if (head.indexOf('#EXTM3U') === 0) {
                                            emit(finalU, 'hls');
                                        } else if (head.indexOf('<MPD') !== -1) {
                                            emit(finalU, 'dash');
                                        } else if (txt.length < 60000) {
                                            var cleaned = txt.replace(/\\\//g, '/');
                                            if (cleaned.indexOf('.m3u8') !== -1 || cleaned.indexOf('"sources"') !== -1 || cleaned.indexOf('"file"') !== -1 || cleaned.indexOf('"videoSource"') !== -1 || cleaned.indexOf('"securedLink"') !== -1) {
                                                var m = cleaned.match(/https?:\/\/[^"'\s<>\\]+\.(?:m3u8|mp4|mpd)(?:\?[^"'\s<>\\]*)?/gi);
                                                if (m) { for (var k = 0; k < Math.min(m.length, 8); k++) emit(m[k], 'video'); }
                                            }
                                            if (cleaned.indexOf('<iframe') !== -1 || cleaned.indexOf('"link"') !== -1 || cleaned.indexOf('"embed_url"') !== -1) {
                                                var ifr = cleaned.match(/https?:\/\/[^"'\s<>\\]+(?:embed|player|video\/|\/e\/|kwik|megacloud|vidcloud|vidplay|as-cdn|zephyrflick|streamwish|vidhide|filemoon|dood|streamtape|voe)[^"'\s<>\\]*/gi);
                                                if (ifr) { for (var j = 0; j < Math.min(ifr.length, 8); j++) emit(ifr[j], 'iframe'); }
                                            }
                                        }
                                    }
                                } catch(e) {}
                            });
                        } catch(e) {}
                        return origSend.apply(this, arguments);
                    };
                } catch(e) {}

                try {
                    var desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                    if (desc && desc.set) {
                        Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                            get: desc.get,
                            set: function(v) { emit(v, 'video'); return desc.set.call(this, v); }
                        });
                    }
                } catch(e) {}

                try {
                    var ifrDesc = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'src');
                    if (ifrDesc && ifrDesc.set) {
                        Object.defineProperty(HTMLIFrameElement.prototype, 'src', {
                            get: ifrDesc.get,
                            set: function(v) {
                                if (v && v !== 'about:blank') emit(v, 'iframe');
                                return ifrDesc.set.call(this, v);
                            }
                        });
                    }
                } catch(e) {}
            })();
        """.trimIndent()

        private val DOM_PROBE_AND_PLAY_JS = """
            (function() {
                var emit = function(u, kind) {
                    try {
                        if (!u || typeof u !== 'string') return;
                        if (u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
                        var abs = u;
                        if (u.indexOf('//') === 0) abs = location.protocol + u;
                        else if (u.indexOf('http') !== 0) abs = new URL(u, location.href).href;
                        if (window.__kestrelSniff && window.__kestrelSniff.onCandidate) {
                            window.__kestrelSniff.onCandidate(abs, kind, location.href);
                        }
                    } catch(e) {}
                };

                try {
                    document.querySelectorAll('video, source').forEach(function(el) {
                        var s = el.currentSrc || el.src || el.getAttribute('src') || el.getAttribute('data-src');
                        if (s) emit(s, 'video');
                        if (el.tagName === 'VIDEO' && el.paused && el.play) {
                            try { el.muted = true; el.play().catch(function(){}); } catch(e) {}
                        }
                    });
                    document.querySelectorAll('track').forEach(function(t) {
                        var s = t.src || t.getAttribute('src');
                        if (s) emit(s, 'sub');
                    });
                    document.querySelectorAll('iframe').forEach(function(f) {
                        var s = f.src || f.getAttribute('src') || f.getAttribute('data-src') || f.getAttribute('data-lazy-src') || f.getAttribute('data-litespeed-src');
                        if (s && s !== 'about:blank') emit(s, 'iframe');
                    });
                    if (typeof window.jwplayer === 'function') {
                        try {
                            var jp = window.jwplayer();
                            if (jp && jp.getPlaylist) {
                                var pl = jp.getPlaylist() || [];
                                pl.forEach(function(item) {
                                    if (item.file) emit(item.file, 'video');
                                    (item.sources || []).forEach(function(src) { if (src && src.file) emit(src.file, 'video'); });
                                    (item.tracks || []).forEach(function(tr) { if (tr && tr.file) emit(tr.file, 'sub'); });
                                });
                            }
                            if (jp && jp.play) { try { jp.setMute && jp.setMute(true); jp.play(true); } catch(e) {} }
                        } catch(e) {}
                    }
                    if (typeof window.videojs === 'function' && window.videojs.getAllPlayers) {
                        try {
                            window.videojs.getAllPlayers().forEach(function(vp) {
                                if (vp.currentSrc && vp.currentSrc()) emit(vp.currentSrc(), 'video');
                                if (vp.play) { try { vp.muted && vp.muted(true); vp.play(); } catch(e) {} }
                            });
                        } catch(e) {}
                    }
                    var playSelectors = [
                        '.jw-icon-display', '.jw-display-icon-container',
                        '.vjs-big-play-button', '.plyr__control--overlaid',
                        '.art-state', '.player-cover', '#player-cover',
                        '.play-overlay', '.play-button', '.btn-play', '.watch-btn',
                        'button[aria-label*="play" i]', '[class*="play-btn" i]',
                        '#player > .play', '#player-embed .play', '.video-play-button',
                        '.play-video', '.start-video', '#play-btn'
                    ];
                    for (var i = 0; i < playSelectors.length; i++) {
                        var btn = document.querySelector(playSelectors[i]);
                        if (btn && btn.offsetParent !== null) {
                            try { btn.click(); } catch(e) {}
                        }
                    }
                    var pBox = document.querySelector('#player, #player-embed, .player-wrapper, .video-player, #iframe-embed, .TPlayer');
                    if (pBox && !pBox.querySelector('iframe[src*="http"], video[src*="http"]')) {
                        try { pBox.click(); } catch(e) {}
                    }
                } catch(e) {}
            })();
        """.trimIndent()

        private val ENUMERATE_SERVERS_JS = """
            (function() {
                try {
                    var blacklist = /^(report|download|prev|next|auto\s*play|auto\s*next|auto\s*skip|light|add\s*to|bookmark|share|login|sign\s*in|register|comment|telegram|discord|facebook|twitter|home|movies|series|anime|genres|search|trailer|all|sub\s*&\s*dub|find\s*number|episode\s*\d+|select\s*server|choose\s*server)$/i;
                    var selectors = [
                        '.anime_muti_link ul li a',
                        '.anime_muti_link li a',
                        '.servers-list [data-id]',
                        '.servers-list [data-sv-id]',
                        '.servers-list [data-server-id]',
                        '.servers-list [data-link-id]',
                        '.servers-list button',
                        '.servers-list a',
                        '.server-item[data-id]',
                        '.server-item',
                        '.server-item a',
                        '.server-item button',
                        '.btn-server',
                        '.linkserver',
                        '.dooplay_player_option',
                        '[data-tplayernv]',
                        '.TPlayerNv li',
                        '[data-sv-id]',
                        '[data-server-id]',
                        '[data-link-id]',
                        '[data-video]',
                        '[data-embed]',
                        '[data-player]',
                        '[data-em]',
                        '.ps_-block .item a',
                        '.ps_-block .item button',
                        '.ps_-block .server-item',
                        '.servers .server',
                        '.servers button',
                        '.servers a',
                        '.server-list li',
                        '.server-list a',
                        '.server-list button',
                        '#resolutionMenu button[data-src]',
                        '[class*="server" i] button',
                        '[class*="server" i] a[href="#"]',
                        '[class*="server" i] a[href^="javascript"]',
                        '[class*="server" i] li[data-id]',
                        '[class*="server" i] li[data-video]',
                        '[class*="server" i] li[data-embed]',
                        '[class*="server" i] [data-index]',
                        'select.mirror option',
                        'select.mobius option',
                        'select[name*="server" i] option',
                        'select[name*="mirror" i] option'
                    ];
                    var seenEls = [];
                    var seenLabels = {};
                    var out = [];

                    var isServerElement = function(el) {
                        if (!el) return false;
                        if (el.tagName === 'OPTION') {
                            var v = (el.value || '').trim();
                            return v.length > 0 && v !== '0';
                        }
                        var txt = (el.innerText || el.textContent || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
                        if (!txt || txt.length < 2 || txt.length > 42) return false;
                        if (/^\d{1,4}$/.test(txt)) return false;
                        if (blacklist.test(txt)) return false;
                        if (/^(ep\.?\s*\d+|\d+\s*-\s*\d+)$/i.test(txt)) return false;
                        var hasServerAttr = el.hasAttribute('data-video') || el.hasAttribute('data-embed') ||
                            el.hasAttribute('data-id') || el.hasAttribute('data-sv-id') ||
                            el.hasAttribute('data-server-id') || el.hasAttribute('data-link-id') ||
                            el.hasAttribute('data-tplayernv') || el.hasAttribute('data-post') ||
                            el.hasAttribute('data-src') || el.hasAttribute('data-em');
                        if (el.offsetParent === null && !hasServerAttr) return false;
                        var href = (el.getAttribute('href') || '').trim();
                        if (href && href.indexOf('http') === 0 && !hasServerAttr && href.indexOf('trembed=') === -1) {
                            return false;
                        }
                        return true;
                    };

                    for (var s = 0; s < selectors.length; s++) {
                        var nodes = document.querySelectorAll(selectors[s]);
                        for (var n = 0; n < nodes.length; n++) {
                            var el = nodes[n];
                            if (seenEls.indexOf(el) !== -1) continue;
                            if (!isServerElement(el)) continue;
                            var rawTxt = (el.innerText || el.textContent || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
                            var groupHint = '';
                            var parent = el.closest('[class*="server" i], .ps_-block, .servers-sub, .servers-dub, .servers-raw, [data-type], div');
                            if (parent) {
                                var cls = ((parent.className || '') + ' ' + (parent.getAttribute('data-type') || '')).toLowerCase();
                                if (cls.indexOf('dub') !== -1) groupHint = 'DUB';
                                else if (cls.indexOf('sub') !== -1) groupHint = 'SUB';
                                else if (cls.indexOf('raw') !== -1) groupHint = 'RAW';
                            }
                            var label = rawTxt;
                            var uniqueId = el.getAttribute('data-id') || el.getAttribute('data-sv-id') ||
                                el.getAttribute('data-server-id') || el.getAttribute('data-link-id') ||
                                el.getAttribute('data-video') || el.getAttribute('data-embed') ||
                                el.getAttribute('data-tplayernv') || el.getAttribute('data-nume') ||
                                el.getAttribute('data-src') || el.getAttribute('value') || '';
                            var fullKey = (groupHint + '|' + label.toLowerCase() + '|' + uniqueId);
                            if (seenLabels[fullKey]) continue;
                            seenLabels[fullKey] = true;
                            seenEls.push(el);
                            var idx = out.length;
                            el.setAttribute('data-kestrel-srv-idx', String(idx));
                            var elCls = ((el.className || '') + ' ' + ((el.parentElement && el.parentElement.className) || '')).toLowerCase();
                            var isActive = elCls.indexOf('active') !== -1 || elCls.indexOf('selected') !== -1 || elCls.indexOf('current') !== -1 || (el.tagName === 'OPTION' && el.selected);
                            out.push({ idx: idx, label: groupHint ? (label + ' (' + groupHint + ')') : label, active: isActive });
                            if (out.length >= 16) break;
                        }
                        if (out.length >= 16) break;
                    }
                    return JSON.stringify(out);
                } catch(e) {
                    return '[]';
                }
            })();
        """.trimIndent()

        private val DOM_SNAPSHOT_JS = """
            (function() {
                try {
                    var cards = document.querySelectorAll('article, .flw-item, .film-poster, .movie-card, .card, .item, .bs, .ml-item, .post, li a img, a[href*="/watch/"], a[href*="/movie/"], a[href*="/series/"], a[href*="/anime/"], a[href*="episode"]').length;
                    var title = document.title || '';
                    var bodyTextLen = (document.body && document.body.innerText) ? document.body.innerText.trim().length : 0;
                    var html = document.documentElement ? document.documentElement.outerHTML : '';
                    return JSON.stringify({ cards: cards, title: title, bodyTextLen: bodyTextLen, html: html });
                } catch(e) {
                    return JSON.stringify({ cards: 0, title: '', bodyTextLen: 0, html: '' });
                }
            })();
        """.trimIndent()
    }

    fun isWebViewAvailable(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage() != null
        } else {
            true
        }
    }.getOrDefault(true)

    /**
     * Loads [targetUrl] in an ad-blocked, laid-out headless Chromium WebView, clicks Play overlays,
     * polls for AJAX-loaded server buttons, actively cycles through ALL discovered servers (when
     * [cycleServers] is true), and ALWAYS returns everything captured even on timeout.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniffMediaStreams(
        targetUrl: String,
        referer: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Long = 12_000L,
        maxStreams: Int = 16,
        cycleServers: Boolean = true,
        maxServersToTry: Int = 12
    ): WebViewSniffResult {
        if (!isWebViewAvailable()) return WebViewSniffResult(finalUrl = targetUrl)

        return webViewMutex.withLock {
            val effectiveTimeoutMs = timeoutMs.coerceAtLeast(3_000L)
            val hardDeadlineMs = System.currentTimeMillis() + (effectiveTimeoutMs - 400L).coerceAtLeast(2_200L)
            val ua = customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: CHROME_MOBILE_UA
            val mediaMap = ConcurrentHashMap<String, SniffedMediaCandidate>()
            val subsMap = ConcurrentHashMap<String, SniffedMediaCandidate>()
            val iframeMap = ConcurrentHashMap<String, SniffedIframeCandidate>()
            val discoveredServerLabels = Collections.synchronizedList(mutableListOf<String>())
            val activeServerLabel = AtomicReference("")
            val streamSignal = AtomicReference(CompletableDeferred<Unit>())
            val iframeSignal = AtomicReference(CompletableDeferred<Unit>())
            val pageFinished = CompletableDeferred<Unit>()
            val destroyed = AtomicBoolean(false)
            val initialHost = runCatching { URI(targetUrl).host?.removePrefix("www.")?.lowercase() }.getOrNull().orEmpty()
            var latestUrl = targetUrl
            var webView: WebView? = null

            fun notifyNewStream() {
                val cur = streamSignal.get()
                if (!cur.isCompleted) cur.complete(Unit)
            }

            fun notifyNewIframe() {
                val cur = iframeSignal.get()
                if (!cur.isCompleted) cur.complete(Unit)
            }

            fun resetServerSignals(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
                val s = CompletableDeferred<Unit>()
                val f = CompletableDeferred<Unit>()
                streamSignal.set(s)
                iframeSignal.set(f)
                return s to f
            }

            fun recordCandidate(
                rawUrl: String,
                kind: String,
                reqHeaders: Map<String, String>,
                pageRef: String,
                fromNetwork: Boolean
            ) {
                val clean = rawUrl.trim().replace("\\/", "/").replace("&amp;", "&")
                if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
                if (UniversalAdBlocker.isAdOrTrackerUrl(clean)) return

                val netReferer = reqHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                val netOrigin = reqHeaders.entries.firstOrNull { it.key.equals("Origin", true) }?.value
                val netUa = reqHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value

                val effectiveRef = netReferer?.takeIf { it.isNotBlank() }
                    ?: pageRef.takeIf { it.isNotBlank() }
                    ?: referer?.takeIf { it.isNotBlank() }
                    ?: targetUrl

                val mergedHeaders = LinkedHashMap<String, String>()
                mergedHeaders["User-Agent"] = netUa?.takeIf { it.isNotBlank() } ?: ua
                if (effectiveRef.isNotBlank()) {
                    mergedHeaders["Referer"] = effectiveRef
                }
                if (!netOrigin.isNullOrBlank()) {
                    mergedHeaders["Origin"] = netOrigin
                }
                runCatching {
                    val cookie = CookieManager.getInstance()?.getCookie(clean)
                    if (!cookie.isNullOrBlank()) mergedHeaders["Cookie"] = cookie
                }

                val srvLabel = activeServerLabel.get().orEmpty()

                if (kind == "sub" || SUBTITLE_REGEX.containsMatchIn(clean)) {
                    val existing = subsMap[clean]
                    if (existing == null || (fromNetwork && !existing.fromNetworkIntercept)) {
                        subsMap[clean] = SniffedMediaCandidate(
                            url = clean,
                            referer = effectiveRef,
                            headers = mergedHeaders,
                            isSubtitle = true,
                            serverLabel = srvLabel,
                            fromNetworkIntercept = fromNetwork
                        )
                    }
                    return
                }

                if (kind == "iframe") {
                    if (!clean.equals(targetUrl, ignoreCase = true) && !STATIC_ASSET_EXT_REGEX.containsMatchIn(clean)) {
                        val existing = iframeMap[clean]
                        if (existing == null || (srvLabel.isNotBlank() && existing.serverLabel.isBlank())) {
                            iframeMap[clean] = SniffedIframeCandidate(
                                url = clean,
                                serverLabel = srvLabel.ifBlank { existing?.serverLabel.orEmpty() },
                                pageUrl = pageRef.ifBlank { latestUrl }
                            )
                            if (existing == null) notifyNewIframe()
                        }
                    }
                    return
                }

                val lower = clean.lowercase()
                val isExplicitMediaKind = kind == "hls" || kind == "dash" || kind == "mp4" || kind == "video"
                val isNonPlaylistTail = NON_PLAYLIST_TAIL_REGEX.containsMatchIn(clean) &&
                    !lower.contains(".m3u8") && !lower.contains("master.") && !lower.contains("playlist")

                val looksLikeDisguisedPlaylist = DISGUISED_STREAM_HOST_HINT.containsMatchIn(clean) &&
                    (lower.contains("master") || lower.contains("playlist") || lower.contains("index") ||
                        lower.contains("/hls") || lower.contains("m3u8") || lower.contains("/stream") ||
                        lower.contains("/manifest") || lower.contains(".txt") || lower.contains(".mp4") ||
                        lower.contains("proxy"))

                val looksLikeVideo = !isNonPlaylistTail && (
                    isExplicitMediaKind ||
                        DIRECT_MEDIA_REGEX.containsMatchIn(clean) ||
                        looksLikeDisguisedPlaylist ||
                        lower.contains("pixeldrain.com/api/file/") ||
                        (lower.contains("/hls/") && !lower.endsWith(".ts") && !lower.endsWith(".key"))
                    )

                if (looksLikeVideo) {
                    val formatHint = when {
                        kind == "hls" || lower.contains(".m3u8") || lower.contains("/hls/") ||
                            lower.contains("master.") || lower.contains("m3u8-proxy") || lower.contains("m3u8proxy") -> "HLS"
                        kind == "dash" || lower.contains(".mpd") -> "DASH"
                        kind == "mp4" || lower.contains(".mp4") || lower.contains(".mkv") || lower.contains(".webm") -> "MP4"
                        else -> ""
                    }
                    val existing = mediaMap[clean]
                    val shouldWrite = existing == null ||
                        (fromNetwork && !existing.fromNetworkIntercept) ||
                        (formatHint.isNotBlank() && existing.formatHint.isBlank()) ||
                        (srvLabel.isNotBlank() && existing.serverLabel.isBlank())

                    if (shouldWrite) {
                        val finalHeaders = if (fromNetwork || existing == null || !existing.fromNetworkIntercept) {
                            mergedHeaders
                        } else {
                            existing.headers
                        }
                        val finalRef = if (fromNetwork || existing == null || !existing.fromNetworkIntercept) {
                            effectiveRef
                        } else {
                            existing.referer
                        }
                        mediaMap[clean] = SniffedMediaCandidate(
                            url = clean,
                            referer = finalRef,
                            headers = finalHeaders,
                            isSubtitle = false,
                            serverLabel = srvLabel.ifBlank { existing?.serverLabel.orEmpty() },
                            formatHint = formatHint.ifBlank { existing?.formatHint.orEmpty() },
                            fromNetworkIntercept = fromNetwork || (existing?.fromNetworkIntercept == true)
                        )
                        if (existing == null) {
                            notifyNewStream()
                        }
                    }
                } else if (EMBED_HINT_REGEX.containsMatchIn(clean) &&
                    !clean.equals(targetUrl, ignoreCase = true) &&
                    !STATIC_ASSET_EXT_REGEX.containsMatchIn(clean)
                ) {
                    val existing = iframeMap[clean]
                    if (existing == null || (srvLabel.isNotBlank() && existing.serverLabel.isBlank())) {
                        iframeMap[clean] = SniffedIframeCandidate(
                            url = clean,
                            serverLabel = srvLabel.ifBlank { existing?.serverLabel.orEmpty() },
                            pageUrl = pageRef.ifBlank { latestUrl }
                        )
                        if (existing == null) notifyNewIframe()
                    }
                }
            }

            try {
                withTimeoutOrNull(effectiveTimeoutMs) {
                    withContext(Dispatchers.Main) {
                        val wv = WebView(context.applicationContext)
                        webView = wv
                        layoutHeadlessWebView(wv)
                        configureHeadlessSettings(wv, ua, blockImages = false)

                        wv.addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onCandidate(url: String?, kind: String?, pageHref: String?) {
                                    if (url.isNullOrBlank()) return
                                    recordCandidate(url, kind ?: "net", emptyMap(), pageHref ?: latestUrl, fromNetwork = false)
                                }
                            },
                            "__kestrelSniff"
                        )

                        wv.webChromeClient = object : WebChromeClient() {
                            override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean {
                                r?.cancel(); return true
                            }
                            override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean {
                                r?.cancel(); return true
                            }
                            override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: JsPromptResult?): Boolean {
                                r?.cancel(); return true
                            }
                        }

                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val next = request?.url?.toString() ?: return true
                                if (!next.startsWith("http://", true) && !next.startsWith("https://", true)) return true
                                if (UniversalAdBlocker.isAdOrTrackerUrl(next)) return true

                                // CRITICAL FIX: NEVER block non-ad subframe (iframe) player navigations!
                                // Rotating embed domains (as-cdn, vidhide, streamwish, megacloud, etc.)
                                // must be allowed to load AND recorded as server iframes.
                                if (!request.isForMainFrame) {
                                    recordCandidate(next, "iframe", request.requestHeaders ?: emptyMap(), latestUrl, fromNetwork = true)
                                    return false
                                }

                                val nextHost = runCatching { URI(next).host?.removePrefix("www.")?.lowercase() }.getOrNull().orEmpty()
                                val allowed = nextHost == initialHost ||
                                    nextHost.endsWith(".$initialHost") ||
                                    EMBED_HINT_REGEX.containsMatchIn(next) ||
                                    DIRECT_MEDIA_REGEX.containsMatchIn(next)
                                return !allowed
                            }

                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
                                if (UniversalAdBlocker.isAdOrTrackerUrl(reqUrl)) {
                                    return emptyWebResponse()
                                }
                                val headers = request.requestHeaders ?: emptyMap()
                                val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty().lowercase()
                                val secFetchDest = headers.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", true) }?.value.orEmpty().lowercase()

                                // Detect cross-origin player iframe document loads even on brand-new/unknown domains!
                                val isIframeDoc = secFetchDest == "iframe" ||
                                    (!request.isForMainFrame && accept.contains("text/html") && !STATIC_ASSET_EXT_REGEX.containsMatchIn(reqUrl))

                                if (isIframeDoc && !reqUrl.equals(targetUrl, ignoreCase = true)) {
                                    recordCandidate(reqUrl, "iframe", headers, latestUrl, fromNetwork = true)
                                } else {
                                    recordCandidate(reqUrl, "net", headers, latestUrl, fromNetwork = true)
                                }

                                val path = runCatching { Uri.parse(reqUrl).path.orEmpty().lowercase() }.getOrDefault("")
                                if (STATIC_FONT_EXTENSIONS.any { path.endsWith(it) }) {
                                    return emptyWebResponse()
                                }
                                return null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank()) latestUrl = url
                                if (!pageFinished.isCompleted) pageFinished.complete(Unit)
                                runCatching {
                                    view?.evaluateJavascript(SNIFFER_HOOK_JS, null)
                                    view?.evaluateJavascript(DOM_PROBE_AND_PLAY_JS, null)
                                }
                            }

                            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                destroyed.set(true)
                                return true
                            }
                        }

                        val loadHeaders = LinkedHashMap<String, String>()
                        if (!referer.isNullOrBlank()) loadHeaders["Referer"] = referer
                        customHeaders.forEach { (k, v) ->
                            if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", ignoreCase = true)) {
                                loadHeaders[k] = v
                            }
                        }
                        wv.loadUrl(targetUrl, loadHeaders)
                    }

                    // Wait for initial document load up to 3.5s
                    withTimeoutOrNull(minOf(3_500L, (hardDeadlineMs - System.currentTimeMillis()).coerceAtLeast(1_000L))) {
                        pageFinished.await()
                    }

                    if (!destroyed.get()) {
                        evaluateJsQuiet(webView, SNIFFER_HOOK_JS)
                        evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)
                    }

                    // Poll up to 3 times for AJAX-injected server switcher buttons (HiAnime/AniWaves/AnimeSalt/DooPlay/Themesia)
                    var servers = emptyList<ServerButtonSpec>()
                    if (cycleServers && !destroyed.get()) {
                        repeat(3) { attempt ->
                            if (destroyed.get() || System.currentTimeMillis() >= hardDeadlineMs - 1_500L) return@repeat
                            servers = enumerateServerButtons(webView)
                            if (servers.isNotEmpty()) return@repeat
                            delay(if (attempt == 0) 550L else 700L)
                            evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)
                        }
                    }
                    servers.forEach { discoveredServerLabels.add(it.label) }

                    val initialActive = servers.firstOrNull { it.active } ?: servers.firstOrNull()
                    if (initialActive != null) {
                        activeServerLabel.set(initialActive.label)
                    }

                    // Wait for Server #1 stream (or iframe load)
                    val firstWaitBudget = if (servers.size > 1) {
                        minOf(2_200L, (hardDeadlineMs - System.currentTimeMillis()).coerceAtLeast(700L))
                    } else {
                        (hardDeadlineMs - System.currentTimeMillis()).coerceAtLeast(1_500L)
                    }
                    withTimeoutOrNull(firstWaitBudget) {
                        var waited = 0L
                        while (isActive && !destroyed.get() && waited < firstWaitBudget) {
                            if (mediaMap.values.any { it.fromNetworkIntercept }) {
                                delay(350L)
                                break
                            }
                            if (waited == 750L || waited == 1_500L) {
                                evaluateJsQuiet(webView, SNIFFER_HOOK_JS)
                                evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)
                            }
                            delay(250L)
                            waited += 250L
                        }
                    }

                    // ACTIVE ALL-SERVER CYCLING: click through every remaining server button!
                    if (cycleServers && servers.size > 1 && !destroyed.get()) {
                        val remainingServers = servers
                            .filterNot { it.idx == initialActive?.idx }
                            .take((maxServersToTry - 1).coerceAtLeast(1))

                        for (srv in remainingServers) {
                            val leftMs = hardDeadlineMs - System.currentTimeMillis()
                            if (leftMs < 1_000L || destroyed.get() || mediaMap.size >= maxStreams) break

                            activeServerLabel.set(srv.label)
                            val (sSig, fSig) = resetServerSignals()
                            val prevStreams = mediaMap.size
                            val prevIframes = iframeMap.size

                            clickServerButton(webView, srv.idx)
                            delay(320L)
                            evaluateJsQuiet(webView, SNIFFER_HOOK_JS)
                            evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)

                            val perServerBudget = minOf(1_850L, (hardDeadlineMs - System.currentTimeMillis()).coerceAtLeast(500L))
                            withTimeoutOrNull(perServerBudget) {
                                var waited = 0L
                                while (isActive && !destroyed.get() && waited < perServerBudget) {
                                    if (sSig.isCompleted || mediaMap.size > prevStreams) {
                                        delay(300L)
                                        break
                                    }
                                    if ((fSig.isCompleted || iframeMap.size > prevIframes) && waited >= 700L) {
                                        // New server iframe captured; give it a brief extra moment to emit its stream
                                        delay(450L)
                                        break
                                    }
                                    if (waited == 600L) {
                                        evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)
                                    }
                                    delay(200L)
                                    waited += 200L
                                }
                            }
                        }
                    } else if (mediaMap.isEmpty() && !destroyed.get()) {
                        val extraLeft = (hardDeadlineMs - System.currentTimeMillis()).coerceAtMost(2_800L)
                        if (extraLeft > 600L) {
                            evaluateJsQuiet(webView, DOM_PROBE_AND_PLAY_JS)
                            withTimeoutOrNull(extraLeft) {
                                streamSignal.get().await()
                                delay(400L)
                            }
                        }
                    }

                    runCatching { CookieManager.getInstance()?.flush() }
                }
            } finally {
                destroyWebViewSafely(webView, destroyed)
            }

            // ZERO-LOSS RETURN: always return every stream, subtitle, and server iframe captured!
            val iframeList = iframeMap.values.toList()
            WebViewSniffResult(
                media = mediaMap.values.toList(),
                subtitles = subsMap.values.toList(),
                discoveredIframes = iframeList.map { it.url },
                iframeCandidates = iframeList,
                discoveredServers = discoveredServerLabels.distinct(),
                finalUrl = latestUrl
            )
        }
    }

    /**
     * Renders a JS-driven SPA or Cloudflare-gated webpage in a headless WebView and returns its
     * fully hydrated HTML DOM + harvested session cookies (zero-loss on timeout).
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun renderDomHtml(
        targetUrl: String,
        referer: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Long = 9_000L
    ): RenderedDomResult? {
        if (!isWebViewAvailable()) return null

        return webViewMutex.withLock {
            val ua = customHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: CHROME_MOBILE_UA
            val pageFinished = CompletableDeferred<Unit>()
            val destroyed = AtomicBoolean(false)
            var latestUrl = targetUrl
            var bestHtml = ""
            var bestCards = -1
            var webView: WebView? = null

            try {
                withTimeoutOrNull(timeoutMs.coerceAtLeast(3_000L)) {
                    withContext(Dispatchers.Main) {
                        val wv = WebView(context.applicationContext)
                        webView = wv
                        layoutHeadlessWebView(wv)
                        configureHeadlessSettings(wv, ua, blockImages = true)

                        wv.webChromeClient = object : WebChromeClient() {
                            override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean {
                                r?.cancel(); return true
                            }
                            override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean {
                                r?.cancel(); return true
                            }
                        }

                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
                                if (UniversalAdBlocker.isAdOrTrackerUrl(reqUrl)) return emptyWebResponse()
                                val path = runCatching { Uri.parse(reqUrl).path.orEmpty().lowercase() }.getOrDefault("")
                                if (DOM_BLOCKED_EXTENSIONS.any { path.endsWith(it) }) return emptyWebResponse()
                                return null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank()) latestUrl = url
                                if (!pageFinished.isCompleted) pageFinished.complete(Unit)
                            }

                            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                destroyed.set(true)
                                return true
                            }
                        }

                        val loadHeaders = LinkedHashMap<String, String>()
                        if (!referer.isNullOrBlank()) loadHeaders["Referer"] = referer
                        customHeaders.forEach { (k, v) ->
                            if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", ignoreCase = true)) {
                                loadHeaders[k] = v
                            }
                        }
                        wv.loadUrl(targetUrl, loadHeaders)
                    }

                    withTimeoutOrNull(minOf(4_500L, (timeoutMs - 2_000L).coerceAtLeast(1_500L))) {
                        pageFinished.await()
                    }

                    repeat(4) { attempt ->
                        if (destroyed.get()) return@repeat
                        delay(if (attempt == 0) 750L else 1_050L)
                        val snap = evaluateDomSnapshot(webView)
                        if (snap != null) {
                            val isChallenge = snap.title.contains("just a moment", true) ||
                                snap.title.contains("attention required", true) ||
                                snap.title.contains("ddos-guard", true)
                            if (snap.html.length > bestHtml.length || snap.cards > bestCards) {
                                bestHtml = snap.html
                                bestCards = snap.cards
                            }
                            if (!isChallenge && (snap.cards >= 6 || snap.bodyTextLen >= 1_200)) {
                                return@repeat
                            }
                        }
                    }

                    runCatching { CookieManager.getInstance()?.flush() }
                }
            } finally {
                destroyWebViewSafely(webView, destroyed)
            }

            val cookies = runCatching { CookieManager.getInstance()?.getCookie(latestUrl).orEmpty() }.getOrDefault("")
            if (bestHtml.length >= 200) {
                RenderedDomResult(html = bestHtml, finalUrl = latestUrl, cookies = cookies)
            } else {
                null
            }
        }
    }

    private data class ServerButtonSpec(val idx: Int, val label: String, val active: Boolean)
    private data class DomSnapshot(val cards: Int, val title: String, val bodyTextLen: Int, val html: String)

    private suspend fun evaluateJsQuiet(webView: WebView?, script: String) {
        if (webView == null) return
        runCatching {
            withContext(Dispatchers.Main) {
                webView.evaluateJavascript(script, null)
            }
        }
    }

    private suspend fun enumerateServerButtons(webView: WebView?): List<ServerButtonSpec> {
        if (webView == null) return emptyList()
        val deferred = CompletableDeferred<List<ServerButtonSpec>>()
        withContext(Dispatchers.Main) {
            runCatching {
                webView.evaluateJavascript(ENUMERATE_SERVERS_JS) { raw ->
                    val parsed = runCatching {
                        if (raw.isNullOrBlank() || raw == "null") return@runCatching emptyList<ServerButtonSpec>()
                        val unquoted = JSONObject("{\"v\":$raw}").optString("v", "[]")
                        val arr = JSONArray(unquoted)
                        buildList {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val label = obj.optString("label", "").trim()
                                if (label.isNotBlank()) {
                                    add(ServerButtonSpec(obj.optInt("idx", i), label, obj.optBoolean("active", false)))
                                }
                            }
                        }
                    }.getOrDefault(emptyList())
                    deferred.complete(parsed)
                }
            }.onFailure { deferred.complete(emptyList()) }
        }
        return withTimeoutOrNull(1_500L) { deferred.await() }.orEmpty()
    }

    private suspend fun clickServerButton(webView: WebView?, idx: Int) {
        if (webView == null) return
        val script = """
            (function() {
                try {
                    var el = document.querySelector('[data-kestrel-srv-idx="$idx"]');
                    if (!el) return;
                    if (el.tagName === 'OPTION' && el.parentElement && el.parentElement.tagName === 'SELECT') {
                        el.parentElement.value = el.value;
                        el.selected = true;
                        el.parentElement.dispatchEvent(new Event('change', { bubbles: true }));
                    } else {
                        el.scrollIntoView && el.scrollIntoView({ block: 'center' });
                        el.click();
                    }
                } catch(e) {}
            })();
        """.trimIndent()
        evaluateJsQuiet(webView, script)
    }

    private suspend fun evaluateDomSnapshot(webView: WebView?): DomSnapshot? {
        if (webView == null) return null
        val deferred = CompletableDeferred<DomSnapshot?>()
        withContext(Dispatchers.Main) {
            runCatching {
                webView.evaluateJavascript(DOM_SNAPSHOT_JS) { raw ->
                    val parsed = runCatching {
                        if (raw.isNullOrBlank() || raw == "null") return@runCatching null
                        val unquoted = JSONObject("{\"v\":$raw}").optString("v", "")
                        if (unquoted.isBlank()) return@runCatching null
                        val obj = JSONObject(unquoted)
                        DomSnapshot(
                            cards = obj.optInt("cards", 0),
                            title = obj.optString("title", ""),
                            bodyTextLen = obj.optInt("bodyTextLen", 0),
                            html = obj.optString("html", "")
                        )
                    }.getOrNull()
                    deferred.complete(parsed)
                }
            }.onFailure { deferred.complete(null) }
        }
        return withTimeoutOrNull(2_000L) { deferred.await() }
    }

    private fun layoutHeadlessWebView(wv: WebView) {
        runCatching {
            val wSpec = View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
            wv.measure(wSpec, hSpec)
            wv.layout(0, 0, 1280, 720)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureHeadlessSettings(wv: WebView, userAgent: String, blockImages: Boolean) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = !blockImages
            blockNetworkImage = blockImages
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgent
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        runCatching {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }
        }
    }

    private fun emptyWebResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private suspend fun destroyWebViewSafely(webView: WebView?, destroyed: AtomicBoolean) {
        if (webView == null) return
        if (!destroyed.compareAndSet(false, true)) return
        withContext(NonCancellable + Dispatchers.Main) {
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }
}
