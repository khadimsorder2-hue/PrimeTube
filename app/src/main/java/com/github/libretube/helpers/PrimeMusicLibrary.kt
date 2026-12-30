package com.github.libretube.helpers

import android.content.Context
import com.github.libretube.api.JsonHelper
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.extensions.toID
import java.io.File

/**
 * PrimeTube: persistent, lightweight local library for YouTube Music.
 * Stores Recently Played tracks (capped at 20) and user Liked Songs atomically
 * on disk so they survive restarts with zero RAM bloat.
 */
object PrimeMusicLibrary {

    private const val RECENT_FILE = "primetube_music_recent.json"
    private const val LIKED_FILE = "primetube_music_liked.json"
    private const val MAX_RECENT = 20
    private const val MAX_LIKED = 200

    private val lock = Any()

    fun getRecent(context: Context): List<StreamItem> = synchronized(lock) {
        readList(File(context.applicationContext.filesDir, RECENT_FILE))
    }

    fun recordPlayed(context: Context, item: StreamItem) = synchronized(lock) {
        val id = item.url?.toID()?.takeIf { it.isNotBlank() } ?: return
        val file = File(context.applicationContext.filesDir, RECENT_FILE)
        val current = readList(file).filterNot { it.url?.toID() == id }
        val updated = (listOf(item) + current).take(MAX_RECENT)
        writeList(file, updated)
    }

    fun clearRecent(context: Context) = synchronized(lock) {
        runCatching { File(context.applicationContext.filesDir, RECENT_FILE).delete() }
    }

    fun getLiked(context: Context): List<StreamItem> = synchronized(lock) {
        readList(File(context.applicationContext.filesDir, LIKED_FILE))
    }

    fun isLiked(context: Context, videoId: String): Boolean = synchronized(lock) {
        if (videoId.isBlank()) return false
        readList(File(context.applicationContext.filesDir, LIKED_FILE))
            .any { it.url?.toID() == videoId }
    }

    /** Toggles liked state for [item]. Returns true if now liked, false if unliked. */
    fun toggleLiked(context: Context, item: StreamItem): Boolean = synchronized(lock) {
        val id = item.url?.toID()?.takeIf { it.isNotBlank() } ?: return false
        val file = File(context.applicationContext.filesDir, LIKED_FILE)
        val current = readList(file)
        val exists = current.any { it.url?.toID() == id }
        val updated = if (exists) {
            current.filterNot { it.url?.toID() == id }
        } else {
            (listOf(item) + current).take(MAX_LIKED)
        }
        writeList(file, updated)
        return !exists
    }

    private fun readList(file: File): List<StreamItem> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return runCatching {
            JsonHelper.json.decodeFromString<List<StreamItem>>(file.readText())
        }.getOrDefault(emptyList())
    }

    private fun writeList(file: File, items: List<StreamItem>) {
        runCatching {
            // PrimeTube: nanoTime-suffixed temp name - two writers on the same
            // fixed .tmp name could publish a corrupt file (same pattern as
            // PrimeFeedCache / PrimeMusicCache)
            val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
            tmp.writeText(JsonHelper.json.encodeToString(items))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }
}
