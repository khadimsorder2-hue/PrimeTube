package com.github.libretube.api

import androidx.annotation.StringRes
import com.github.libretube.R
import com.github.libretube.api.obj.Channel
import com.github.libretube.api.obj.ChannelTabResponse
import com.github.libretube.api.obj.CommentsPage
import com.github.libretube.api.obj.DeArrowContent
import com.github.libretube.api.obj.Playlist
import com.github.libretube.api.obj.SearchResult
import com.github.libretube.api.obj.SegmentData
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.api.obj.Streams
import com.github.libretube.helpers.PlayerHelper

interface MediaServiceRepository {
    fun getTrendingCategories(): List<TrendingCategory>

    suspend fun getTrending(region: String, category: TrendingCategory): List<StreamItem>
    suspend fun getStreams(videoId: String): Streams
    suspend fun getComments(videoId: String): CommentsPage
    suspend fun getSegments(
        videoId: String,
        category: List<String>,
        actionType: List<String>? = null
    ): SegmentData

    suspend fun getDeArrowContent(videoId: String): DeArrowContent?
    suspend fun getCommentsNextPage(videoId: String, nextPage: String): CommentsPage
    suspend fun getSearchResults(searchQuery: String, filter: String): SearchResult
    suspend fun getSearchResultsNextPage(
        searchQuery: String,
        filter: String,
        nextPage: String
    ): SearchResult

    suspend fun getSuggestions(query: String): List<String>
    suspend fun getChannel(channelId: String): Channel
    suspend fun getChannelTab(data: String, nextPage: String? = null): ChannelTabResponse
    suspend fun getChannelByName(channelName: String): Channel
    suspend fun getChannelNextPage(channelId: String, nextPage: String): Channel
    suspend fun getPlaylist(playlistId: String): Playlist
    suspend fun getPlaylistNextPage(playlistId: String, nextPage: String): Playlist

    companion object {
        val instance: MediaServiceRepository
            get() = when {
                PlayerHelper.fullLocalMode -> NewPipeMediaServiceRepository()
                PlayerHelper.localStreamExtraction -> LocalStreamsExtractionPipedMediaServiceRepository()
                else -> PipedMediaServiceRepository()
            }

        /**
         * PrimeTube: fetch streams from the source that is NOT the currently
         * selected one (local extraction <-> Piped). Used as an automatic
         * second chance when the primary source fails, e.g. for age-restricted
         * videos or blocked instances. Returns null when both sources fail.
         */
        suspend fun getStreamsFromAlternativeSource(videoId: String): Streams? {
            val alternative = if (instance is PipedMediaServiceRepository) {
                NewPipeMediaServiceRepository()
            } else {
                PipedMediaServiceRepository()
            }
            return runCatching { alternative.getStreams(videoId) }.getOrNull()
        }

        /**
         * PrimeTube: full stream-load failover chain.
         *
         * 1. the currently selected source (local extraction or the user's
         *    Piped instance),
         * 2. the OTHER source,
         * 3. the remaining known public Piped instances one by one - YouTube
         *    blocks or kills instances regularly, so a single dead instance
         *    must never make playback impossible.
         *
         * Returns null when EVERY source failed.
         */
        suspend fun getStreamsWithFailover(videoId: String): Streams? {
            runCatching { instance.getStreams(videoId) }.getOrNull()?.let { return it }

            getStreamsFromAlternativeSource(videoId)?.let { return it }

            for (fallbackUrl in FALLBACK_PIPED_INSTANCES) {
                if (fallbackUrl == PipedMediaServiceRepository.apiUrl) continue
                val streams = runCatching {
                    RetrofitInstance.buildRetrofitInstance<PipedApi>(fallbackUrl)
                        .getStreams(videoId)
                }.getOrNull()
                if (streams != null) return streams
            }
            return null
        }

        /**
         * PrimeTube: known public Piped instances used as last-resort stream
         * sources, most-reliable first (verified alive as of Dec 2026; the
         * dead ones fail fast and cost only one quick request).
         */
        private val FALLBACK_PIPED_INSTANCES = listOf(
            "https://api.piped.private.coffee",
            "https://api.piped.projectsegfau.lt",
            "https://pipedapi.adminforge.de",
            "https://pipedapi.reallyaweso.me",
            "https://pipedapi.kavin.rocks"
        )
    }
}

enum class TrendingCategory(@StringRes val titleRes: Int) {
    GAMING(R.string.gaming),
    TRAILERS(R.string.trailers),
    PODCASTS(R.string.podcasts),
    MUSIC(R.string.music),
    LIVE(R.string.live)
}