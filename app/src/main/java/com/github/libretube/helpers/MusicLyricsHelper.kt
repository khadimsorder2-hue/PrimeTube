package com.github.libretube.helpers

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * PrimeTube: lightweight LRCLIB synced + plain lyrics fetcher (same open lyrics API
 * used by SimpMusic, Metrolist, and BetterLyrics).
 *
 * Parses standard LRC `[mm:ss.xx]` timestamps into sorted [LyricLine] entries for
 * real-time karaoke highlighting and tap-to-seek inside [SyncedLyricsSheet].
 */
object MusicLyricsHelper {

    data class LyricLine(
        val timeMs: Long,
        val text: String
    )

    data class LyricsResult(
        val trackName: String,
        val artistName: String,
        val plainLyrics: String,
        val syncedLyrics: String? = null,
        val syncedLines: List<LyricLine> = emptyList()
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val cache = ConcurrentHashMap<String, LyricsResult>()

    private val NOISE_REGEX = Regex(
        "\\s*[(\\[](official\\s*(music\\s*)?video|official\\s*audio|lyric\\s*video|lyrics|hd|4k|mv|visualizer|audio|full\\s*song|topic)[)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val TOPIC_SUFFIX = Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE)
    private val LRC_TAG_REGEX = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?]")

    suspend fun fetchLyrics(rawTitle: String, rawArtist: String?): LyricsResult? = withContext(Dispatchers.IO) {
        val cleanTitle = cleanTrackTitle(rawTitle)
        val cleanArtist = cleanArtistName(rawArtist.orEmpty())
        if (cleanTitle.isBlank()) return@withContext null

        val key = "$cleanTitle|$cleanArtist".lowercase()
        cache[key]?.let { return@withContext it }

        val exact = queryExact(cleanTitle, cleanArtist)
        if (exact != null) {
            cache[key] = exact
            return@withContext exact
        }

        val searched = querySearch("$cleanTitle $cleanArtist".trim())
            ?: if (cleanArtist.isNotEmpty()) querySearch(cleanTitle) else null
        if (searched != null) {
            cache[key] = searched
        }
        searched
    }

    fun parseSyncedLines(syncedLyrics: String?): List<LyricLine> {
        if (syncedLyrics.isNullOrBlank()) return emptyList()
        val lines = mutableListOf<LyricLine>()
        syncedLyrics.lineSequence().forEach { rawLine ->
            val matches = LRC_TAG_REGEX.findAll(rawLine).toList()
            if (matches.isEmpty()) return@forEach
            val text = rawLine.replace(LRC_TAG_REGEX, "").trim()
            if (text.isEmpty()) return@forEach
            for (m in matches) {
                val mins = m.groupValues[1].toLongOrNull() ?: continue
                val secs = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val millis = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val totalMs = mins * 60_000L + secs * 1_000L + millis
                lines += LyricLine(totalMs, text)
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    private fun queryExact(title: String, artist: String): LyricsResult? {
        if (artist.isBlank()) return null
        val url = Uri.parse("https://lrclib.net/api/get").buildUpon()
            .appendQueryParameter("track_name", title)
            .appendQueryParameter("artist_name", artist)
            .build()
            .toString()
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "PrimeTube/32.6 (Android)")
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                parseJsonObject(JSONObject(res.body?.string().orEmpty()))
            }
        }.getOrNull()
    }

    private fun querySearch(query: String): LyricsResult? {
        val url = Uri.parse("https://lrclib.net/api/search").buildUpon()
            .appendQueryParameter("q", query)
            .build()
            .toString()
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "PrimeTube/32.6 (Android)")
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val arr = JSONArray(res.body?.string().orEmpty())
                for (i in 0 until arr.length()) {
                    val parsed = parseJsonObject(arr.optJSONObject(i) ?: continue)
                    if (parsed != null) return@use parsed
                }
                null
            }
        }.getOrNull()
    }

    private fun parseJsonObject(obj: JSONObject): LyricsResult? {
        val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val parsedLines = parseSyncedLines(synced)
        val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            ?: synced?.replace(LRC_TAG_REGEX, "")?.trim()
        if (plain.isNullOrBlank() && parsedLines.isEmpty()) return null
        return LyricsResult(
            trackName = obj.optString("trackName"),
            artistName = obj.optString("artistName"),
            plainLyrics = plain.orEmpty(),
            syncedLyrics = synced,
            syncedLines = parsedLines
        )
    }

    private fun cleanTrackTitle(raw: String): String {
        var s = raw.replace(NOISE_REGEX, "").trim()
        if (s.contains(" - ")) {
            val parts = s.split(" - ", limit = 2)
            if (parts.size == 2 && parts[1].length >= 2) {
                s = parts[1].trim()
            }
        }
        return s.substringBefore("|").trim()
    }

    private fun cleanArtistName(raw: String): String {
        return raw.replace(TOPIC_SUFFIX, "")
            .replace("VEVO", "", ignoreCase = true)
            .trim()
    }
}
