package com.github.libretube.helpers

import android.content.Context
import com.github.libretube.api.JsonHelper
import com.github.libretube.api.obj.StreamItem
import java.io.File
import kotlinx.serialization.builtins.ListSerializer

/**
 * PrimeTube: persistent disk cache for the Home feed (subscriptions + personalized
 * recommendations) so the app NEVER opens to an empty screen on cold start, slow
 * networks, or temporary instance hiccups.
 *
 * Uses atomic temp-file writes and caps stored items to stay ultra-lightweight on
 * low-RAM devices.
 */
object PrimeFeedCache {

    private const val DIR_NAME = "prime_feed_cache"
    private const val FILE_FEED = "home_feed.json"
    private const val FILE_RECOMMENDED = "home_recommended.json"
    private const val MAX_ITEMS = 80

    private val listSerializer = ListSerializer(StreamItem.serializer())

    private fun cacheFile(context: Context, name: String): File {
        val dir = File(context.applicationContext.cacheDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name)
    }

    fun readFeed(context: Context): List<StreamItem> = readList(context, FILE_FEED)

    fun writeFeed(context: Context, items: List<StreamItem>) {
        if (items.isNotEmpty()) writeList(context, FILE_FEED, items)
    }

    fun readRecommended(context: Context): List<StreamItem> = readList(context, FILE_RECOMMENDED)

    fun writeRecommended(context: Context, items: List<StreamItem>) {
        if (items.isNotEmpty()) writeList(context, FILE_RECOMMENDED, items)
    }

    private fun readList(context: Context, fileName: String): List<StreamItem> {
        return runCatching {
            val file = cacheFile(context, fileName)
            if (!file.isFile || file.length() == 0L) return emptyList()
            JsonHelper.json.decodeFromString(listSerializer, file.readText())
        }.getOrDefault(emptyList())
    }

    private fun writeList(context: Context, fileName: String, items: List<StreamItem>) {
        runCatching {
            val target = cacheFile(context, fileName)
            val parent = target.parentFile ?: return@runCatching
            if (!parent.exists()) parent.mkdirs()
            val payload = JsonHelper.json.encodeToString(listSerializer, items.take(MAX_ITEMS))
            val tmp = File(parent, "$fileName.${System.nanoTime()}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }
}
