package com.example.scraper

import android.net.Uri
import com.example.data.CapitainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

data class YouTubeVideoMatch(
    val videoId: String,
    val title: String,
    val watchUrl: String,
    val fromCache: Boolean = false
)

/**
 * Low-latency YouTube video resolver with a two-tier cache:
 * - L1: synchronized in-memory LRU cache (instant 0 ms hits, 24h TTL)
 * - L2: persistent Room cache via `scraper_cache` (7-day TTL across restarts)
 * - Network: streaming chunk reader that stops immediately upon extracting the
 *   first videoRenderer match instead of buffering the full 1-2.5 MB HTML page.
 */
object YouTubeResolver {
    private const val MAX_MEMORY_ENTRIES = 128
    private const val MEMORY_TTL_MS = 24L * 60L * 60L * 1000L
    private const val DISK_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_STREAM_CHARS = 520_000
    private const val STREAM_CHUNK_SIZE = 16_384
    private const val CACHE_KEY_PREFIX = "yt_match:"
    private const val CACHE_ENGINE = "youtube_resolver"

    private data class CacheEntry(
        val match: YouTubeVideoMatch,
        val expiresAtMs: Long
    )

    private val client = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val memoryCache = object : LinkedHashMap<String, CacheEntry>(MAX_MEMORY_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > MAX_MEMORY_ENTRIES
        }
    }

    @Volatile
    private var repositoryRef: CapitainRepository? = null

    private val fallbackVideoIdRegex = Regex(""""videoId":"([A-Za-z0-9_-]{11})"""")
    private val fillerPrefixRegex = Regex(
        """^(?:la\s+|una\s+|un\s+|el\s+)?(?:musica|cancion|tema|rolita|video|pista|audio)\s+(?:de\s+)?""",
        RegexOption.IGNORE_CASE
    )
    private val whitespaceRegex = Regex("""\s+""")

    fun attachRepository(repository: CapitainRepository) {
        repositoryRef = repository
    }

    fun clearCache() {
        synchronized(memoryCache) {
            memoryCache.clear()
        }
    }

    /**
     * Normalizes queries so minor phrasing, case, or accent differences
     * ("Bad Bunny", "música de bad bunny ", "BAD BUNNY") hit the same cache key.
     */
    fun normalizeCacheKey(rawQuery: String): String {
        val decomposed = Normalizer.normalize(rawQuery.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val ascii = decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        val collapsed = ascii.replace(whitespaceRegex, " ").trim(' ', ',', '.', '!', '?')
        val stripped = collapsed.replace(fillerPrefixRegex, "").trim()
        return if (stripped.length >= 2) stripped else collapsed
    }

    fun getCachedSync(query: String, nowMs: Long = System.currentTimeMillis()): YouTubeVideoMatch? {
        val key = normalizeCacheKey(query)
        if (key.isBlank()) return null
        return synchronized(memoryCache) {
            val entry = memoryCache[key] ?: return@synchronized null
            if (entry.expiresAtMs <= nowMs) {
                memoryCache.remove(key)
                null
            } else {
                entry.match.copy(fromCache = true)
            }
        }
    }

    internal fun putMemoryCache(query: String, match: YouTubeVideoMatch, ttlMs: Long = MEMORY_TTL_MS, nowMs: Long = System.currentTimeMillis()) {
        val key = normalizeCacheKey(query)
        if (key.isBlank()) return
        synchronized(memoryCache) {
            memoryCache[key] = CacheEntry(
                match = match.copy(fromCache = false),
                expiresAtMs = nowMs + ttlMs
            )
        }
    }

    suspend fun getCachedAsync(query: String): YouTubeVideoMatch? {
        getCachedSync(query)?.let { return it }
        val key = normalizeCacheKey(query)
        if (key.isBlank()) return null
        val repo = repositoryRef ?: return null
        val diskHit = runCatching { repo.getCachedSearch(CACHE_KEY_PREFIX + key) }.getOrNull() ?: return null
        val videoId = runCatching {
            JSONObject(diskHit.content).optString("videoId").trim()
        }.getOrNull().orEmpty()
        if (videoId.length !in 8..15) return null
        val match = YouTubeVideoMatch(
            videoId = videoId,
            title = diskHit.title.ifBlank { query.trim() },
            watchUrl = diskHit.url.ifBlank { "https://m.youtube.com/watch?v=$videoId" },
            fromCache = true
        )
        putMemoryCache(key, match)
        return match
    }

    suspend fun resolveTopVideo(
        query: String,
        forceRefresh: Boolean = false
    ): YouTubeVideoMatch? = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext null
        val cacheKey = normalizeCacheKey(cleanQuery)

        if (!forceRefresh) {
            getCachedAsync(cleanQuery)?.let { return@withContext it }
        }

        val encoded = Uri.encode(cleanQuery)
        val searchUrl = "https://www.youtube.com/results?search_query=$encoded&hl=es&gl=US&sp=EgIQAQ%253D%253D"
        val request = Request.Builder()
            .url(searchUrl)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
            .header("Accept-Language", "es-419,es;q=0.9,en;q=0.7")
            .get()
            .build()

        val resolved = runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val rawBody = response.body ?: return@use null
                BufferedReader(InputStreamReader(rawBody.byteStream(), Charsets.UTF_8), STREAM_CHUNK_SIZE).use { reader ->
                    val buffer = StringBuilder(STREAM_CHUNK_SIZE * 4)
                    val charChunk = CharArray(STREAM_CHUNK_SIZE)
                    var totalRead = 0
                    var fallbackCandidate: String? = null

                    while (totalRead < MAX_STREAM_CHARS) {
                        val readCount = reader.read(charChunk)
                        if (readCount <= 0) break
                        buffer.append(charChunk, 0, readCount)
                        totalRead += readCount

                        val current = buffer.toString()
                        parseFirstRenderer(current, cleanQuery)?.let { return@use it }

                        if (fallbackCandidate == null && current.length >= 24_000) {
                            fallbackCandidate = fallbackVideoIdRegex.find(current)?.groupValues?.getOrNull(1)
                        }

                        // Keep buffer bounded once we scanned past a safe overlap window.
                        if (buffer.length > 96_000 && !current.contains("\"videoRenderer\":{\"videoId\":\"")) {
                            buffer.delete(0, buffer.length - 8_192)
                        }
                    }

                    val finalSlice = buffer.toString()
                    parseFirstRenderer(finalSlice, cleanQuery)?.let { return@use it }
                    val fbId = fallbackCandidate ?: fallbackVideoIdRegex.find(finalSlice)?.groupValues?.getOrNull(1)
                    if (fbId != null) {
                        YouTubeVideoMatch(
                            videoId = fbId,
                            title = cleanQuery,
                            watchUrl = "https://m.youtube.com/watch?v=$fbId"
                        )
                    } else {
                        null
                    }
                }
            }
        }.getOrNull()

        if (resolved != null) {
            putMemoryCache(cacheKey, resolved)
            repositoryRef?.let { repo ->
                runCatching {
                    repo.putCachedSearch(
                        cacheKey = CACHE_KEY_PREFIX + cacheKey,
                        sourceEngine = CACHE_ENGINE,
                        url = resolved.watchUrl,
                        title = resolved.title,
                        content = JSONObject().put("videoId", resolved.videoId).toString(),
                        ttlMillis = DISK_TTL_MS
                    )
                }
            }
        }
        resolved
    }

    internal fun parseFirstMatchFromChunk(html: String, fallbackTitle: String): YouTubeVideoMatch? {
        parseFirstRenderer(html, fallbackTitle)?.let { return it }
        val fallbackId = fallbackVideoIdRegex.find(html)?.groupValues?.getOrNull(1) ?: return null
        return YouTubeVideoMatch(
            videoId = fallbackId,
            title = fallbackTitle,
            watchUrl = "https://m.youtube.com/watch?v=$fallbackId"
        )
    }

    private fun parseFirstRenderer(html: String, fallbackTitle: String): YouTubeVideoMatch? {
        var searchFrom = 0
        val marker = "\"videoRenderer\":{\"videoId\":\""
        var attempts = 0
        while (attempts < 12) {
            attempts++
            val start = html.indexOf(marker, searchFrom)
            if (start < 0) return null
            val idStart = start + marker.length
            val idEnd = html.indexOf('"', idStart)
            if (idEnd < 0 || idEnd - idStart !in 8..15) {
                searchFrom = idStart
                continue
            }
            // Wait for a bit more stream data so the video title is usually included on the first hit.
            val titleMarker = "\"title\":{\"runs\":[{\"text\":\""
            val windowEnd = (start + 2400).coerceAtMost(html.length)
            val slice = html.substring(start, windowEnd)
            val tIdx = slice.indexOf(titleMarker)
            if (tIdx < 0 && html.length - start < 2400) {
                return null
            }
            val videoId = html.substring(idStart, idEnd)
            val title = if (tIdx >= 0) {
                val tStart = tIdx + titleMarker.length
                val tEnd = findJsonStringEnd(slice, tStart)
                if (tEnd < 0 && html.length - start < 2400) return null
                if (tEnd > tStart) unescapeJsonText(slice.substring(tStart, tEnd)) else fallbackTitle
            } else {
                fallbackTitle
            }
            return YouTubeVideoMatch(
                videoId = videoId,
                title = title.ifBlank { fallbackTitle }.take(120),
                watchUrl = "https://m.youtube.com/watch?v=$videoId"
            )
        }
        return null
    }

    private fun findJsonStringEnd(s: String, start: Int): Int {
        var i = start
        val limit = (start + 240).coerceAtMost(s.length)
        while (i < limit) {
            val ch = s[i]
            if (ch == '\\') {
                i += 2
                continue
            }
            if (ch == '"') return i
            i++
        }
        return -1
    }

    private fun unescapeJsonText(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    '"' -> { out.append('"'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    '/' -> { out.append('/'); i += 2 }
                    'n' -> { out.append(' '); i += 2 }
                    'r' -> { i += 2 }
                    't' -> { out.append(' '); i += 2 }
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val hex = raw.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                out.append(code.toChar())
                                i += 6
                            } else {
                                out.append(ch)
                                i += 1
                            }
                        } else {
                            out.append(ch)
                            i += 1
                        }
                    }
                    else -> { out.append(next); i += 2 }
                }
            } else {
                out.append(ch)
                i += 1
            }
        }
        return out.toString().trim()
    }
}
