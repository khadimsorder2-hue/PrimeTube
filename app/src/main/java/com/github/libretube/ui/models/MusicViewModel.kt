package com.github.libretube.ui.models

import android.content.Context
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.libretube.api.MediaServiceRepository
import com.github.libretube.api.TrendingCategory
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.helpers.PrimeMusicCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: ViewModel for the SimpMusic-inspired YouTube Music section.
 *
 * Uses PrimeTube's native [MediaServiceRepository] (NewPipeExtractor / Piped) with
 * YouTube Music endpoints (`TrendingCategory.MUSIC`, `music_songs`, `music_albums`,
 * `music_playlists`, `music_artists`, `music_videos`) plus persistent disk caching
 * via [PrimeMusicCache] so the Music tab never opens to an empty screen.
 */
class MusicViewModel : ViewModel() {

    val quickPicks = MutableLiveData<List<StreamItem>>(emptyList())
    val albumsAndPlaylists = MutableLiveData<List<ContentItem>>(emptyList())
    val artists = MutableLiveData<List<ContentItem>>(emptyList())
    val isLoading = MutableLiveData(false)

    val searchResults = MutableLiveData<List<ContentItem>>(emptyList())
    val isSearching = MutableLiveData(false)

    var activeMood: String = MOOD_ALL
        private set

    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var hydratedFromDisk = false

    fun loadMusicHome(context: Context, mood: String = activeMood, forceRefresh: Boolean = false) {
        val appContext = context.applicationContext
        val moodChanged = mood != activeMood
        activeMood = mood

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!hydratedFromDisk && mood == MOOD_ALL) {
                hydratedFromDisk = true
                val (cachedPicks, cachedAlbums, cachedArtists) = withContext(Dispatchers.IO) {
                    Triple(
                        PrimeMusicCache.readQuickPicks(appContext),
                        PrimeMusicCache.readAlbums(appContext),
                        PrimeMusicCache.readArtists(appContext)
                    )
                }
                if (cachedPicks.isNotEmpty()) quickPicks.value = cachedPicks
                if (cachedAlbums.isNotEmpty()) albumsAndPlaylists.value = cachedAlbums
                if (cachedArtists.isNotEmpty()) artists.value = cachedArtists
            }

            val hasData = !quickPicks.value.isNullOrEmpty()
            isLoading.value = !hasData || forceRefresh || moodChanged

            val region = PreferenceHelper.getTrendingRegion(appContext)

            val picksDeferred = async(Dispatchers.IO) { fetchQuickPicks(region, mood) }
            val albumsDeferred = async(Dispatchers.IO) { fetchAlbumsAndPlaylists(mood) }
            val artistsDeferred = async(Dispatchers.IO) { fetchArtists(mood) }

            val (picks, albums, artistList) = Triple(
                picksDeferred.await(),
                albumsDeferred.await(),
                artistsDeferred.await()
            )

            if (picks.isNotEmpty()) {
                quickPicks.value = picks
                if (mood == MOOD_ALL) {
                    withContext(Dispatchers.IO) { PrimeMusicCache.writeQuickPicks(appContext, picks) }
                }
            }
            if (albums.isNotEmpty()) {
                albumsAndPlaylists.value = albums
                if (mood == MOOD_ALL) {
                    withContext(Dispatchers.IO) { PrimeMusicCache.writeAlbums(appContext, albums) }
                }
            }
            if (artistList.isNotEmpty()) {
                artists.value = artistList
                if (mood == MOOD_ALL) {
                    withContext(Dispatchers.IO) { PrimeMusicCache.writeArtists(appContext, artistList) }
                }
            }

            isLoading.value = false
        }
    }

    fun searchMusic(query: String, filter: String) {
        val trimmed = query.trim()
        searchJob?.cancel()
        if (trimmed.isEmpty()) {
            searchResults.value = emptyList()
            isSearching.value = false
            return
        }
        isSearching.value = true
        searchJob = viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                runCatching {
                    MediaServiceRepository.instance.getSearchResults(trimmed, filter).items
                }.getOrDefault(emptyList())
            }
            searchResults.value = items
            isSearching.value = false
        }
    }

    private suspend fun fetchQuickPicks(region: String, mood: String): List<StreamItem> {
        if (mood == MOOD_ALL) {
            val trending = runCatching {
                MediaServiceRepository.instance.getTrending(region, TrendingCategory.MUSIC)
                    .filterNot { it.isShort }
            }.getOrDefault(emptyList())
            if (trending.isNotEmpty()) return trending.take(30)
        }
        val query = when (mood) {
            MOOD_ALL -> "top hits songs"
            MOOD_BANGLA -> "bangla popular songs"
            MOOD_HINDI -> "bollywood trending songs"
            else -> "$mood music songs"
        }
        return runCatching {
            MediaServiceRepository.instance.getSearchResults(query, FILTER_SONGS)
                .items
                .map { it.toStreamItem() }
                .filter { !it.url.isNullOrBlank() }
                .take(30)
        }.getOrDefault(emptyList())
    }

    private suspend fun fetchAlbumsAndPlaylists(mood: String): List<ContentItem> {
        val query = when (mood) {
            MOOD_ALL -> "top music hits playlist"
            MOOD_BANGLA -> "bangla hits playlist"
            MOOD_HINDI -> "hindi hits album"
            else -> "$mood music mix"
        }
        val playlists = runCatching {
            MediaServiceRepository.instance.getSearchResults(query, FILTER_PLAYLISTS).items
        }.getOrDefault(emptyList())
        val albums = runCatching {
            MediaServiceRepository.instance.getSearchResults(query, FILTER_ALBUMS).items
        }.getOrDefault(emptyList())

        val combined = mutableListOf<ContentItem>()
        val seen = HashSet<String>()
        val maxLen = maxOf(playlists.size, albums.size)
        for (i in 0 until maxLen) {
            playlists.getOrNull(i)?.let { if (seen.add(it.url)) combined += it }
            albums.getOrNull(i)?.let { if (seen.add(it.url)) combined += it }
            if (combined.size >= 16) break
        }
        return combined
    }

    private suspend fun fetchArtists(mood: String): List<ContentItem> {
        val query = when (mood) {
            MOOD_BANGLA -> "bangla singer"
            MOOD_HINDI -> "indian singer"
            MOOD_ALL -> "popular music artist"
            else -> "$mood music artist"
        }
        return runCatching {
            MediaServiceRepository.instance.getSearchResults(query, FILTER_ARTISTS)
                .items
                .distinctBy { it.url }
                .take(14)
        }.getOrDefault(emptyList())
    }

    companion object {
        const val MOOD_ALL = "all"
        const val MOOD_RELAX = "relax"
        const val MOOD_WORKOUT = "workout"
        const val MOOD_FOCUS = "focus"
        const val MOOD_PARTY = "party"
        const val MOOD_SAD = "sad"
        const val MOOD_LOFI = "lofi"
        const val MOOD_BANGLA = "bangla"
        const val MOOD_HINDI = "hindi"

        const val FILTER_SONGS = "music_songs"
        const val FILTER_ALBUMS = "music_albums"
        const val FILTER_PLAYLISTS = "music_playlists"
        const val FILTER_ARTISTS = "music_artists"
        const val FILTER_VIDEOS = "music_videos"
    }
}
