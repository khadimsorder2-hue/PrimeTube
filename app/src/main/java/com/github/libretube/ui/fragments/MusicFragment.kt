package com.github.libretube.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.libretube.R
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.databinding.FragmentMusicBinding
import com.github.libretube.enums.PlaylistType
import com.github.libretube.extensions.toID
import com.github.libretube.helpers.NavigationHelper
import com.github.libretube.parcelable.PlayerData
import com.github.libretube.services.StorageDownloadService
import com.github.libretube.ui.adapters.MusicArtistAdapter
import com.github.libretube.ui.adapters.MusicCardAdapter
import com.github.libretube.ui.adapters.MusicCardItem
import com.github.libretube.ui.adapters.MusicTrackAdapter
import com.github.libretube.ui.models.MusicViewModel
import com.github.libretube.ui.sheets.MusicArtistSheet
import com.github.libretube.util.PlayingQueue
import androidx.navigation.fragment.findNavController
import com.github.libretube.helpers.PrimeMusicLibrary
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: SimpMusic-inspired YouTube Music section.
 *
 * Features mood & genre chips, instant in-tab YouTube Music search (Songs, Albums,
 * Playlists, Artists, Videos), Quick Picks, Albums & Playlists, YouTube Music Artist
 * discography sheets, Top Tracks with 1-tap high-quality download to user's folder,
 * zero-empty persistent caching, and 1-tap background audio playback.
 */
class MusicFragment : Fragment(R.layout.fragment_music) {

    private var _binding: FragmentMusicBinding? = null
    private val binding get() = _binding!!

    private val musicViewModel: MusicViewModel by activityViewModels()

    private var currentRecent: List<StreamItem> = emptyList()
    private var currentPicks: List<StreamItem> = emptyList()
    private var currentAlbums: List<ContentItem> = emptyList()
    private var searchQuery: String = ""
    private var activeSearchFilter: String = MusicViewModel.FILTER_SONGS
    private var searchDebounceJob: Job? = null

    private val recentAdapter = MusicCardAdapter { _, pos ->
        val item = currentRecent.getOrNull(pos) ?: return@MusicCardAdapter
        playStreamListInAudioMode(currentRecent, startIndex = pos, fallbackItem = item)
    }

    private val quickPicksAdapter = MusicCardAdapter { _, pos ->
        val item = currentPicks.getOrNull(pos) ?: return@MusicCardAdapter
        playStreamListInAudioMode(currentPicks, startIndex = pos, fallbackItem = item)
    }

    private val albumsAdapter = MusicCardAdapter { _, pos ->
        val album = currentAlbums.getOrNull(pos) ?: return@MusicCardAdapter
        val ctx = context ?: return@MusicCardAdapter
        NavigationHelper.navigatePlaylist(ctx, album.url, PlaylistType.PUBLIC)
    }

    private val artistsAdapter = MusicArtistAdapter { artist ->
        openArtistSheet(artist)
    }

    private val topTracksAdapter = MusicTrackAdapter(
        onPlayAudio = { item, pos ->
            val streamList = currentPicks.drop(6).ifEmpty { currentPicks }
            playStreamListInAudioMode(streamList, startIndex = pos, fallbackItem = item.toStreamItem())
        },
        onPlayVideo = { item -> openInVideoPlayer(item.url) },
        onDownloadAudio = { item -> downloadTrackAudio(item.url) }
    )

    private val searchAdapter = MusicTrackAdapter(
        onPlayAudio = { item, pos ->
            val ctx = context ?: return@MusicTrackAdapter
            when (item.type) {
                "channel" -> openArtistSheet(item)
                "playlist" -> NavigationHelper.navigatePlaylist(ctx, item.url, PlaylistType.PUBLIC)
                else -> {
                    val tracks = musicViewModel.searchResults.value.orEmpty()
                        .filter { it.type != "channel" && it.type != "playlist" }
                        .map { it.toStreamItem() }
                    val clickedId = item.url.toID()
                    val startIdx = tracks.indexOfFirst { it.url?.toID() == clickedId }
                        .takeIf { it >= 0 } ?: pos
                    playStreamListInAudioMode(tracks, startIndex = startIdx, fallbackItem = item.toStreamItem())
                }
            }
        },
        onPlayVideo = { item -> openInVideoPlayer(item.url) },
        onDownloadAudio = { item -> downloadTrackAudio(item.url) }
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMusicBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.musicRecentRV.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.musicRecentRV.adapter = recentAdapter

        binding.musicQuickPicksRV.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.musicQuickPicksRV.adapter = quickPicksAdapter

        binding.musicAlbumsRV.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.musicAlbumsRV.adapter = albumsAdapter

        binding.musicArtistsRV.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.musicArtistsRV.adapter = artistsAdapter

        binding.musicTracksRV.layoutManager = LinearLayoutManager(requireContext())
        binding.musicTracksRV.adapter = topTracksAdapter

        binding.musicSearchRV.layoutManager = LinearLayoutManager(requireContext())
        binding.musicSearchRV.adapter = searchAdapter

        setupMoodChips()
        setupSearchFilterChips()
        setupSearchInput()

        binding.musicSwipe.setOnRefreshListener {
            if (searchQuery.isNotBlank()) {
                musicViewModel.searchMusic(searchQuery, activeSearchFilter)
            } else {
                musicViewModel.loadMusicHome(requireContext(), forceRefresh = true)
            }
        }

        binding.musicPlayAllBtn.setOnClickListener {
            if (currentPicks.isNotEmpty()) {
                playStreamListInAudioMode(currentPicks, startIndex = 0, fallbackItem = currentPicks.first())
            }
        }

        binding.musicShuffleBtn.setOnClickListener {
            if (currentPicks.isNotEmpty()) {
                val shuffled = currentPicks.shuffled()
                playStreamListInAudioMode(shuffled, startIndex = 0, fallbackItem = shuffled.first())
            }
        }

        binding.musicLikedBtn.setOnClickListener {
            showLikedSongsDialog()
        }

        binding.musicDownloadsBtn.setOnClickListener {
            runCatching { findNavController().navigate(R.id.downloadsFragment) }
        }

        binding.musicClearRecentBtn.setOnClickListener {
            context?.let { ctx ->
                // PrimeTube: file I/O off the main thread on the fragment scope,
                // then refresh
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { PrimeMusicLibrary.clearRecent(ctx) }
                    refreshRecentShelf()
                }
            }
        }

        refreshRecentShelf()

        observeViewModel()

        if (musicViewModel.quickPicks.value.isNullOrEmpty()) {
            musicViewModel.loadMusicHome(requireContext())
        }
    }

    private fun openArtistSheet(artist: ContentItem) {
        val name = (artist.name ?: artist.title).orEmpty().trim()
        if (name.isBlank()) {
            context?.let { NavigationHelper.navigateChannel(it, artist.url) }
            return
        }
        val subtitle = if (artist.subscribers > 0) "${artist.subscribers} subscribers" else null
        MusicArtistSheet.newInstance(name, artist.thumbnail, subtitle)
            .show(childFragmentManager, "music_artist")
    }

    private fun downloadTrackAudio(url: String) {
        val ctx = context ?: return
        val videoId = url.toID()
        if (videoId.isBlank()) return
        Toast.makeText(ctx, R.string.prime_saving_to_storage, Toast.LENGTH_SHORT).show()
        StorageDownloadService.enqueue(ctx, videoId, audioOnly = true)
    }

    private fun observeViewModel() {
        musicViewModel.quickPicks.observe(viewLifecycleOwner) { picks ->
            currentPicks = picks
            val cardItems = picks.take(12).mapNotNull { stream ->
                val id = stream.url ?: return@mapNotNull null
                MusicCardItem(
                    id = id,
                    title = stream.title.orEmpty(),
                    subtitle = stream.uploaderName.orEmpty(),
                    thumbnail = stream.thumbnail,
                    badge = MusicCardAdapter.formatDuration(stream.duration)
                )
            }
            quickPicksAdapter.submitList(cardItems)
            binding.musicQuickPicksHeader.isVisible = cardItems.isNotEmpty()

            val verticalTracks = (picks.drop(6).ifEmpty { picks }).mapNotNull { stream ->
                val url = stream.url ?: return@mapNotNull null
                ContentItem(
                    url = url,
                    type = StreamItem.TYPE_STREAM,
                    thumbnail = stream.thumbnail.orEmpty(),
                    title = stream.title,
                    uploaderName = stream.uploaderName,
                    uploaderUrl = stream.uploaderUrl,
                    duration = stream.duration ?: -1L
                )
            }
            topTracksAdapter.submitList(verticalTracks)
            binding.musicTracksHeader.isVisible = verticalTracks.isNotEmpty()
            syncEmptyAndLoading()
        }

        musicViewModel.albumsAndPlaylists.observe(viewLifecycleOwner) { albums ->
            currentAlbums = albums
            val cards = albums.map { album ->
                MusicCardItem(
                    id = album.url,
                    title = album.name ?: album.title.orEmpty(),
                    subtitle = album.uploaderName.orEmpty(),
                    thumbnail = album.thumbnail,
                    badge = if (album.videos > 0) "${album.videos}" else null
                )
            }
            albumsAdapter.submitList(cards)
            binding.musicAlbumsHeader.isVisible = cards.isNotEmpty()
        }

        musicViewModel.artists.observe(viewLifecycleOwner) { artistList ->
            artistsAdapter.submitList(artistList)
            binding.musicArtistsHeader.isVisible = artistList.isNotEmpty()
        }

        musicViewModel.isLoading.observe(viewLifecycleOwner) { syncEmptyAndLoading() }

        musicViewModel.searchResults.observe(viewLifecycleOwner) { results ->
            searchAdapter.submitList(results)
            syncEmptyAndLoading()
        }

        musicViewModel.isSearching.observe(viewLifecycleOwner) { syncEmptyAndLoading() }
    }

    private fun syncEmptyAndLoading() {
        val b = _binding ?: return
        val inSearch = searchQuery.isNotBlank()
        b.musicHomeScroll.isVisible = !inSearch
        b.musicMoodsScroll.isVisible = !inSearch
        b.musicSearchRV.isVisible = inSearch
        b.musicSearchFiltersScroll.isVisible = inSearch

        val loading = if (inSearch) {
            musicViewModel.isSearching.value == true
        } else {
            musicViewModel.isLoading.value == true
        }
        val hasContent = if (inSearch) {
            !musicViewModel.searchResults.value.isNullOrEmpty()
        } else {
            currentPicks.isNotEmpty()
        }

        b.musicProgress.isVisible = loading && !hasContent && !b.musicSwipe.isRefreshing
        if (!loading) b.musicSwipe.isRefreshing = false
        b.musicEmptyText.isVisible = !loading && !hasContent
    }

    private fun setupMoodChips() {
        val ctx = requireContext()
        val moods = listOf(
            MusicViewModel.MOOD_ALL to getString(R.string.prime_category_all),
            MusicViewModel.MOOD_BANGLA to getString(R.string.prime_music_mood_bangla),
            MusicViewModel.MOOD_HINDI to getString(R.string.prime_music_mood_hindi),
            MusicViewModel.MOOD_RELAX to getString(R.string.prime_music_mood_relax),
            MusicViewModel.MOOD_WORKOUT to getString(R.string.prime_music_mood_workout),
            MusicViewModel.MOOD_FOCUS to getString(R.string.prime_music_mood_focus),
            MusicViewModel.MOOD_PARTY to getString(R.string.prime_music_mood_party),
            MusicViewModel.MOOD_LOFI to getString(R.string.prime_music_mood_lofi),
            MusicViewModel.MOOD_SAD to getString(R.string.prime_music_mood_sad)
        )
        binding.musicMoodChips.removeAllViews()
        moods.forEach { (key, label) ->
            val chip = Chip(ctx).apply {
                text = label
                isCheckable = true
                isChecked = key == musicViewModel.activeMood
                chipCornerRadius = resources.displayMetrics.density * 100f
                setTextAppearanceResource(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setOnClickListener {
                    musicViewModel.loadMusicHome(ctx, mood = key)
                }
            }
            binding.musicMoodChips.addView(chip)
        }
    }

    private fun setupSearchFilterChips() {
        val ctx = requireContext()
        val filters = listOf(
            MusicViewModel.FILTER_SONGS to getString(R.string.music_songs),
            MusicViewModel.FILTER_ALBUMS to getString(R.string.music_albums),
            MusicViewModel.FILTER_PLAYLISTS to getString(R.string.music_playlists),
            MusicViewModel.FILTER_ARTISTS to getString(R.string.music_artists),
            MusicViewModel.FILTER_VIDEOS to getString(R.string.music_videos)
        )
        binding.musicSearchFilterChips.removeAllViews()
        filters.forEach { (filterKey, label) ->
            val chip = Chip(ctx).apply {
                text = label
                isCheckable = true
                isChecked = filterKey == activeSearchFilter
                chipCornerRadius = resources.displayMetrics.density * 100f
                setTextAppearanceResource(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setOnClickListener {
                    activeSearchFilter = filterKey
                    if (searchQuery.isNotBlank()) {
                        musicViewModel.searchMusic(searchQuery, activeSearchFilter)
                    }
                }
            }
            binding.musicSearchFilterChips.addView(chip)
        }
    }

    private fun setupSearchInput() {
        binding.musicSearchInput.doAfterTextChanged { text ->
            searchQuery = text?.toString().orEmpty().trim()
            binding.musicSearchClear.isVisible = searchQuery.isNotEmpty()
            syncEmptyAndLoading()
            searchDebounceJob?.cancel()
            if (searchQuery.isNotEmpty()) {
                searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(350L)
                    musicViewModel.searchMusic(searchQuery, activeSearchFilter)
                }
            } else {
                musicViewModel.searchMusic("", activeSearchFilter)
            }
        }
        binding.musicSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH && searchQuery.isNotBlank()) {
                searchDebounceJob?.cancel()
                musicViewModel.searchMusic(searchQuery, activeSearchFilter)
                true
            } else {
                false
            }
        }
        binding.musicSearchClear.setOnClickListener {
            binding.musicSearchInput.text?.clear()
        }
    }

    private fun playStreamListInAudioMode(
        list: List<StreamItem>,
        startIndex: Int,
        fallbackItem: StreamItem
    ) {
        val ctx = context ?: return
        val selected = list.getOrNull(startIndex) ?: fallbackItem
        val videoId = selected.url?.toID() ?: return
        // PrimeTube: record the play off the main thread on the fragment scope
        // (not the view scope - the write must survive leaving the fragment),
        // then refresh the shelf
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { PrimeMusicLibrary.recordPlayed(ctx, selected) }
            refreshRecentShelf()
        }

        val orderedQueue = if (list.isNotEmpty() && startIndex in list.indices) {
            list.subList(startIndex, list.size) + list.subList(0, startIndex)
        } else {
            listOf(selected)
        }
        PlayingQueue.clear()
        PlayingQueue.setStreams(orderedQueue)

        NavigationHelper.navigateVideo(
            context = ctx,
            playerData = PlayerData(videoId = videoId, keepQueue = true),
            audioOnlyPlayerRequested = true
        )
    }

    private fun openInVideoPlayer(url: String) {
        val ctx = context ?: return
        val videoId = url.toID()
        if (videoId.isBlank()) return
        NavigationHelper.navigateVideo(
            context = ctx,
            playerData = PlayerData(videoId = videoId),
            forceVideo = true
        )
    }

    override fun onResume() {
        super.onResume()
        refreshRecentShelf()
    }

    private fun refreshRecentShelf() {
        val ctx = context ?: return
        // PrimeTube: the view may already be torn down - viewLifecycleOwner
        // itself throws in that case, so check the binding first
        if (_binding == null) return
        // the library file is read off the main thread - a long liked/recent
        // list would otherwise block every shelf refresh (ANR risk)
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val recent = PrimeMusicLibrary.getRecent(ctx)
            val cards = recent.mapNotNull { stream ->
                val id = stream.url ?: return@mapNotNull null
                MusicCardItem(
                    id = id,
                    title = stream.title.orEmpty(),
                    subtitle = stream.uploaderName.orEmpty(),
                    thumbnail = stream.thumbnail,
                    badge = MusicCardAdapter.formatDuration(stream.duration)
                )
            }
            withContext(Dispatchers.Main) {
                val b2 = _binding ?: return@withContext
                currentRecent = recent
                recentAdapter.submitList(cards)
                b2.musicRecentHeader.isVisible = cards.isNotEmpty()
                b2.musicRecentRV.isVisible = cards.isNotEmpty()
            }
        }
    }

    private fun showLikedSongsDialog() {
        val ctx = context ?: return
        // PrimeTube: liked-songs file read off the main thread
        viewLifecycleOwner.lifecycleScope.launch {
            val liked = withContext(Dispatchers.IO) { PrimeMusicLibrary.getLiked(ctx) }
            openLikedSongsDialog(ctx, liked)
        }
    }

    private fun openLikedSongsDialog(ctx: android.content.Context, liked: List<StreamItem>) {
        if (liked.isEmpty()) {
            Toast.makeText(ctx, R.string.prime_music_liked_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = liked.map { song ->
            val artist = song.uploaderName.orEmpty()
            if (artist.isNotBlank()) "${song.title.orEmpty()} · $artist" else song.title.orEmpty()
        }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("${getString(R.string.prime_music_liked_songs)} (${liked.size})")
            .setItems(labels) { _, which ->
                val picked = liked.getOrNull(which) ?: return@setItems
                playStreamListInAudioMode(liked, startIndex = which, fallbackItem = picked)
            }
            .setPositiveButton(R.string.prime_music_play_all) { _, _ ->
                playStreamListInAudioMode(liked, startIndex = 0, fallbackItem = liked.first())
            }
            .setNeutralButton(R.string.prime_music_shuffle_play) { _, _ ->
                val shuffled = liked.shuffled()
                playStreamListInAudioMode(shuffled, startIndex = 0, fallbackItem = shuffled.first())
            }
            .setNegativeButton(R.string.prime_close, null)
            .show()
    }

    override fun onDestroyView() {
        searchDebounceJob?.cancel()
        _binding?.musicRecentRV?.adapter = null
        _binding?.musicQuickPicksRV?.adapter = null
        _binding?.musicAlbumsRV?.adapter = null
        _binding?.musicArtistsRV?.adapter = null
        _binding?.musicTracksRV?.adapter = null
        _binding?.musicSearchRV?.adapter = null
        super.onDestroyView()
        _binding = null
    }
}
