package com.github.libretube.ui.models

import android.content.Context
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.libretube.api.MediaServiceRepository
import com.github.libretube.api.SubscriptionHelper
import com.github.libretube.api.TrendingCategory
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.constants.PreferenceKeys
import com.github.libretube.db.DatabaseHelper
import com.github.libretube.extensions.runSafely
import com.github.libretube.extensions.toID
import com.github.libretube.extensions.updateIfChanged
import com.github.libretube.helpers.PlayerHelper
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.helpers.PrimeFeedCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class HomeViewModel : ViewModel() {
    private val hideWatched
        get() = PreferenceHelper.getBoolean(
            PreferenceKeys.HIDE_WATCHED_FROM_FEED,
            false
        )
    private val showUpcoming
        get() = PreferenceHelper.getBoolean(
            PreferenceKeys.SHOW_UPCOMING_IN_FEED,
            true
        )

    val feed: MutableLiveData<List<StreamItem>> = MutableLiveData(null)
    val recommended: MutableLiveData<List<StreamItem>> = MutableLiveData(null)
    val isLoading: MutableLiveData<Boolean> = MutableLiveData(true)
    val loadedSuccessfully: MutableLiveData<Boolean> = MutableLiveData(false)

    private var loadHomeJob: Job? = null
    private var recommendedCache: List<StreamItem>? = null
    private var hydratedFromDisk = false

    /**
     * PrimeTube: YouTube-app-like home loading with zero-empty persistent disk cache.
     *
     * 1. On cold start, immediately hydrates [feed] and [recommended] from [PrimeFeedCache]
     *    so the Home tab renders instantly with zero blank-screen flash.
     * 2. Runs stale-while-revalidate refresh in the background without wiping cached data
     *    if the network is slow or offline.
     * 3. On a brand-new install with no watch history or subscriptions, falls back to
     *    regional Trending videos so the Home tab is never empty.
     */
    fun loadHomeFeed(
        context: Context,
        subscriptionsViewModel: SubscriptionsViewModel,
        forceRefresh: Boolean,
        onUnusualLoadTime: () -> Unit
    ) {
        val appContext = context.applicationContext

        loadHomeJob?.cancel()
        loadHomeJob = viewModelScope.launch {
            // Hydrate from disk cache on first launch so cached videos appear immediately
            if (!hydratedFromDisk) {
                hydratedFromDisk = true
                val (cachedFeed, cachedRec) = withContext(Dispatchers.IO) {
                    PrimeFeedCache.readFeed(appContext) to PrimeFeedCache.readRecommended(appContext)
                }
                if (feed.value.isNullOrEmpty() && cachedFeed.isNotEmpty()) {
                    feed.value = cachedFeed
                }
                if (recommended.value.isNullOrEmpty() && cachedRec.isNotEmpty()) {
                    recommendedCache = cachedRec
                    recommended.value = cachedRec
                }
            }

            val hasCachedContent = listOf(feed, recommended).any { !it.value.isNullOrEmpty() }
            if (hasCachedContent) {
                loadedSuccessfully.value = true
                // Keep UI crisp during background stale-while-revalidate; only show
                // loading state when user explicitly triggers pull-to-refresh or cache is empty
                isLoading.value = forceRefresh
            } else {
                isLoading.value = true
            }

            val result = async {
                awaitAll(
                    async { loadFeed(appContext, subscriptionsViewModel, forceRefresh) },
                    async {
                        if (forceRefresh || recommendedCache.isNullOrEmpty()) {
                            loadRecommended(appContext)
                        } else {
                            recommended.updateIfChanged(recommendedCache.orEmpty())
                        }
                    }
                )
                // Cold-start fallback: if both subscriptions and recommendations are still empty,
                // populate with regional Trending so the Home tab never looks empty
                if (feed.value.isNullOrEmpty() && recommended.value.isNullOrEmpty()) {
                    val trending = withContext(Dispatchers.IO) {
                        fetchTrendingFallback(appContext)
                    }
                    if (trending.isNotEmpty()) {
                        recommendedCache = trending
                        recommended.updateIfChanged(trending)
                        withContext(Dispatchers.IO) {
                            PrimeFeedCache.writeRecommended(appContext, trending)
                        }
                    }
                }
                loadedSuccessfully.value = listOf(feed, recommended)
                    .any { !it.value.isNullOrEmpty() }
                isLoading.value = false
            }

            withContext(Dispatchers.IO) {
                delay(UNUSUAL_LOAD_TIME_MS)
                if (result.isActive && !hasCachedContent) {
                    // PrimeTube: hop to the main thread - the callback shows a
                    // Snackbar, and touching the view hierarchy off-main races
                    // with fragment teardown and can crash the process
                    withContext(Dispatchers.Main) { onUnusualLoadTime.invoke() }
                }
            }
        }
    }

    private suspend fun loadFeed(
        appContext: Context,
        subscriptionsViewModel: SubscriptionsViewModel,
        forceRefresh: Boolean
    ) {
        runSafely(
            onSuccess = { videos ->
                // Never wipe non-empty cached feed with an empty network response
                if (videos.isNotEmpty() || feed.value.isNullOrEmpty()) {
                    feed.updateIfChanged(videos)
                }
            },
            ioBlock = {
                tryLoadFeed(subscriptionsViewModel, forceRefresh).also { videos ->
                    if (videos.isNotEmpty()) {
                        PrimeFeedCache.writeFeed(appContext, videos)
                    }
                }
            }
        )
    }

    private suspend fun loadRecommended(appContext: Context) {
        val videos = withContext(Dispatchers.IO) {
            val personalized = runCatching { fetchPersonalizedRecommendations() }
                .onFailure { it.printStackTrace() }
                .getOrDefault(emptyList())
            val resolved = personalized.ifEmpty { fetchTrendingFallback(appContext) }
            if (resolved.isNotEmpty()) {
                PrimeFeedCache.writeRecommended(appContext, resolved)
            }
            resolved
        }
        // Keep previously cached recommendations if the refresh failed offline
        if (videos.isNotEmpty()) {
            recommendedCache = videos
            recommended.updateIfChanged(videos)
        } else if (recommended.value.isNullOrEmpty() && !recommendedCache.isNullOrEmpty()) {
            recommended.updateIfChanged(recommendedCache.orEmpty())
        }
    }

    /**
     * PrimeTube: regional Trending fallback used when the user has no watch history yet
     * so a fresh install immediately shows rich videos instead of an empty state.
     */
    private suspend fun fetchTrendingFallback(appContext: Context): List<StreamItem> {
        return runCatching {
            val region = PreferenceHelper.getTrendingRegion(appContext)
            val categories = MediaServiceRepository.instance.getTrendingCategories()
            val primary = categories.firstOrNull() ?: TrendingCategory.LIVE
            MediaServiceRepository.instance.getTrending(region, primary)
                .filterNot { it.isShort || it.isUpcoming }
                .take(MAX_RECOMMENDATIONS)
        }.getOrDefault(emptyList())
    }

    /**
     * Usage-based recommendations: take the most recent videos from the watch history and
     * mix together the related videos of each of them, round-robin per seed video so that
     * the result is a diverse, personalized feed.
     */
    private suspend fun fetchPersonalizedRecommendations(): List<StreamItem> {
        if (!PlayerHelper.watchHistoryEnabled) return emptyList()

        val history = DatabaseHelper.getWatchHistoryPage(1, HISTORY_SEED_PAGE_SIZE)
        val watchedIds = history.map { it.videoId }.toHashSet()

        val seedIds = history.map { it.videoId }.distinct().take(RECOMMENDATION_SEEDS)
        if (seedIds.isEmpty()) return emptyList()

        val semaphore = Semaphore(MAX_CONCURRENT_FETCHES)
        val relatedLists = coroutineScope {
            seedIds.map { videoId ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        runCatching {
                            MediaServiceRepository.instance.getStreams(videoId).relatedStreams
                        }.getOrDefault(emptyList())
                    }
                }
            }.awaitAll()
        }

        // round-robin over the related videos of every seed so the feed stays mixed
        val seen = mutableSetOf<String>()
        val result = mutableListOf<StreamItem>()
        val iterators = relatedLists.map { it.asSequence().iterator() }

        while (result.size < MAX_RECOMMENDATIONS) {
            var progressed = false
            for (iterator in iterators) {
                while (iterator.hasNext()) {
                    val item = iterator.next() ?: continue
                    val videoId = item.url?.toID() ?: continue
                    // don't recommend shorts/upcoming videos or videos the user just watched
                    if (videoId in seen || videoId in watchedIds) continue
                    if (item.isShort || item.isUpcoming) continue
                    seen += videoId
                    result += item
                    progressed = true
                    break
                }
                if (result.size >= MAX_RECOMMENDATIONS) break
            }
            if (!progressed) break
        }

        return result
    }

    private suspend fun tryLoadFeed(
        subscriptionsViewModel: SubscriptionsViewModel,
        forceRefresh: Boolean
    ): List<StreamItem> {
        // use cached feed if available and not forcing refresh, otherwise load from API/database
        val feed = if (!forceRefresh) {
            subscriptionsViewModel.videoFeed.value
        } else {
            null
        } ?: run {
            SubscriptionHelper.getFeed(forceRefresh = forceRefresh).also {
                if (it.isNotEmpty()) {
                    subscriptionsViewModel.videoFeed.postValue(it)
                }
            }
        }

        return DatabaseHelper.filterByStreamTypeAndWatchPosition(feed, hideWatched, showUpcoming)
    }

    companion object {
        private const val UNUSUAL_LOAD_TIME_MS = 10000L
        private const val HISTORY_SEED_PAGE_SIZE = 20
        private const val RECOMMENDATION_SEEDS = 8
        private const val MAX_CONCURRENT_FETCHES = 4
        private const val MAX_RECOMMENDATIONS = 40
    }
}
