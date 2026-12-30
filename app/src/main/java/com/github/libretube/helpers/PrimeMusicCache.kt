package com.github.libretube.helpers

import android.content.Context
import com.github.libretube.api.JsonHelper
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.api.obj.StreamItem
import java.io.File
import kotlinx.serialization.builtins.ListSerializer

/**
 * PrimeTube: persistent disk cache for the YouTube Music section so Quick Picks,
 * Albums/Playlists, Artists, and Top Tracks render immediately on open with zero
 * empty-screen flash.
 */
object PrimeMusicCache {

    private const val DIR_NAME = "prime_music_cache"
    private const val FILE_QUICK_PICKS = "quick_picks.json"
    private const val FILE_ALBUMS = "albums.json"
    private const val FILE_ARTISTS = "artists.json"
    private const val MAX_ITEMS = 40

    private val streamListSerializer = ListSerializer(StreamItem.serializer())
    private val contentListSerializer = ListSerializer(ContentItem.serializer())

    private fun cacheFile(context: Context, name: String): File {
        val dir = File(context.applicationContext.cacheDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name)
    }

    fun readQuickPicks(context: Context): List<StreamItem> =
        readPayload(context, FILE_QUICK_PICKS) { JsonHelper.json.decodeFromString(streamListSerializer, it) }

    fun writeQuickPicks(context: Context, items: List<StreamItem>) {
        if (items.isNotEmpty()) {
            writePayload(context, FILE_QUICK_PICKS) {
                JsonHelper.json.encodeToString(streamListSerializer, items.take(MAX_ITEMS))
            }
        }
    }

    fun readAlbums(context: Context): List<ContentItem> =
        readPayload(context, FILE_ALBUMS) { JsonHelper.json.decodeFromString(contentListSerializer, it) }

    fun writeAlbums(context: Context, items: List<ContentItem>) {
        if (items.isNotEmpty()) {
            writePayload(context, FILE_ALBUMS) {
                JsonHelper.json.encodeToString(contentListSerializer, items.take(MAX_ITEMS))
            }
        }
    }

    fun readArtists(context: Context): List<ContentItem> =
        readPayload(context, FILE_ARTISTS) { JsonHelper.json.decodeFromString(contentListSerializer, it) }

    fun writeArtists(context: Context, items: List<ContentItem>) {
        if (items.isNotEmpty()) {
            writePayload(context, FILE_ARTISTS) {
                JsonHelper.json.encodeToString(contentListSerializer, items.take(MAX_ITEMS))
            }
        }
    }

    private inline fun <T> readPayload(context: Context, fileName: String, decode: (String) -> List<T>): List<T> {
        return runCatching {
            val file = cacheFile(context, fileName)
            if (!file.isFile || file.length() == 0L) return emptyList()
            decode(file.readText())
        }.getOrDefault(emptyList())
    }

    private inline fun writePayload(context: Context, fileName: String, encode: () -> String) {
        runCatching {
            val target = cacheFile(context, fileName)
            val parent = target.parentFile ?: return@runCatching
            if (!parent.exists()) parent.mkdirs()
            val tmp = File(parent, "$fileName.${System.nanoTime()}.tmp")
            tmp.writeText(encode())
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }
}
