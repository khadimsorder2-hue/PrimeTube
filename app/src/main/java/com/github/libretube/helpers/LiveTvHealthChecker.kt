package com.github.libretube.helpers

import android.content.Context
import com.github.libretube.ui.models.LiveChannel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * PrimeTube: fast, low-RAM Live TV channel health checker & persistent status store.
 *
 * Probes channel URLs concurrently (bounded to 6 parallel sockets) using a tiny
 * HTTP Range request (`bytes=0-2047`) with a short 3.5s timeout so it verifies
 * reachability + valid stream headers without downloading video data.
 *
 * Results are cached for 6 hours and also updated live by [LiveTVPlayerActivity]
 * whenever a channel plays cleanly or fails playback.
 */
object LiveTvHealthChecker {

    enum class ChannelHealth { UNKNOWN, WORKING, DEAD }

    data class HealthProgress(
        val checked: Int,
        val total: Int,
        val working: Int,
        val dead: Int
    )

    private const val PREFS = "primetube_live_tv_health"
    private const val KEY_MAP = "health_map"
    private const val KEY_FILTER_WORKING = "filter_working_only"
    private const val HEALTH_TTL_MS = 6L * 60 * 60 * 1000L
    private const val MAX_CONCURRENT_PROBES = 6
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0 Mobile Safari/537.36 PrimeTube/1.0"

    private data class Record(val health: ChannelHealth, val checkedAt: Long)

    @Volatile
    private var loaded = false
    private val cache = ConcurrentHashMap<String, Record>()

    private val probeClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val now = System.currentTimeMillis()
            runCatching {
                val raw = prefs(context).getString(KEY_MAP, "{}").orEmpty()
                val json = JSONObject(raw)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val url = keys.next()
                    val obj = json.optJSONObject(url) ?: continue
                    val ts = obj.optLong("t", 0L)
                    if (now - ts > HEALTH_TTL_MS) continue
                    val status = when (obj.optInt("s", 0)) {
                        1 -> ChannelHealth.WORKING
                        2 -> ChannelHealth.DEAD
                        else -> ChannelHealth.UNKNOWN
                    }
                    if (status != ChannelHealth.UNKNOWN) {
                        cache[url] = Record(status, ts)
                    }
                }
            }
            loaded = true
        }
    }

    private fun persist(context: Context) {
        runCatching {
            val now = System.currentTimeMillis()
            val json = JSONObject()
            cache.forEach { (url, rec) ->
                if (now - rec.checkedAt <= HEALTH_TTL_MS && rec.health != ChannelHealth.UNKNOWN) {
                    val code = if (rec.health == ChannelHealth.WORKING) 1 else 2
                    json.put(url, JSONObject().put("s", code).put("t", rec.checkedAt))
                }
            }
            prefs(context).edit().putString(KEY_MAP, json.toString()).apply()
        }
    }

    fun getStatus(context: Context, url: String): ChannelHealth {
        ensureLoaded(context)
        val rec = cache[url] ?: return ChannelHealth.UNKNOWN
        if (System.currentTimeMillis() - rec.checkedAt > HEALTH_TTL_MS) {
            cache.remove(url)
            return ChannelHealth.UNKNOWN
        }
        return rec.health
    }

    fun snapshot(context: Context): Map<String, ChannelHealth> {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        val result = HashMap<String, ChannelHealth>(cache.size)
        cache.forEach { (url, rec) ->
            if (now - rec.checkedAt <= HEALTH_TTL_MS) {
                result[url] = rec.health
            }
        }
        return result
    }

    fun markWorking(context: Context, url: String) {
        if (url.isBlank()) return
        ensureLoaded(context)
        cache[url] = Record(ChannelHealth.WORKING, System.currentTimeMillis())
        persist(context)
    }

    fun markDead(context: Context, url: String) {
        if (url.isBlank()) return
        ensureLoaded(context)
        cache[url] = Record(ChannelHealth.DEAD, System.currentTimeMillis())
        persist(context)
    }

    fun isWorkingOnlyFilterEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FILTER_WORKING, false)

    fun setWorkingOnlyFilterEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FILTER_WORKING, enabled).apply()
    }

    /**
     * Probes all [channels] concurrently and streams progress updates to [onProgress].
     * Cancels cleanly when the caller's coroutine scope is cancelled.
     */
    suspend fun checkAll(
        context: Context,
        channels: List<LiveChannel>,
        onProgress: (HealthProgress) -> Unit
    ): HealthProgress = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val total = channels.size
        if (total == 0) {
            val empty = HealthProgress(0, 0, 0, 0)
            onProgress(empty)
            return@withContext empty
        }

        val checked = AtomicInteger(0)
        val working = AtomicInteger(0)
        val dead = AtomicInteger(0)
        val semaphore = Semaphore(MAX_CONCURRENT_PROBES)

        coroutineScope {
            channels.map { channel ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val alive = probeChannel(channel.url)
                        val status = if (alive) ChannelHealth.WORKING else ChannelHealth.DEAD
                        cache[channel.url] = Record(status, System.currentTimeMillis())
                        if (alive) working.incrementAndGet() else dead.incrementAndGet()
                        val done = checked.incrementAndGet()
                        onProgress(HealthProgress(done, total, working.get(), dead.get()))
                    }
                }
            }.awaitAll()
        }

        persist(context)
        HealthProgress(total, total, working.get(), dead.get())
    }

    /**
     * Lightweight single-channel reachability probe:
     * sends GET with Range: bytes=0-2047 so servers that block HEAD still respond,
     * checks HTTP 2xx/206, rejects HTML error pages, and validates #EXTM3U on HLS playlists.
     */
    private fun probeChannel(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-2047")
                .header("Connection", "close")
                .build()

            probeClient.newCall(request).execute().use { response ->
                val code = response.code
                // Some IPTV origins return 416 when Range isn't supported on live streams
                if (code !in 200..299 && code != 416) return@use false

                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
                if (contentType.contains("text/html")) return@use false

                // Read at most 2 KB to verify it's not a disguised HTML error page
                val peek = response.peekBody(2048).string().trimStart()
                val lowerHead = peek.take(120).lowercase(Locale.US)
                if (lowerHead.startsWith("<!doctype html") || lowerHead.startsWith("<html")) {
                    return@use false
                }
                if (url.lowercase(Locale.US).contains(".m3u8") && peek.isNotEmpty()) {
                    // Valid HLS manifests start with #EXTM3U
                    if (!peek.contains("#EXTM3U") && !contentType.contains("mpegurl") && !contentType.contains("video/")) {
                        return@use false
                    }
                }
                true
            }
        }.getOrDefault(false)
    }
}
