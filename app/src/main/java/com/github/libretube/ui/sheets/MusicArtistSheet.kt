package com.github.libretube.ui.sheets

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.libretube.R
import com.github.libretube.api.MediaServiceRepository
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.databinding.SheetMusicArtistBinding
import com.github.libretube.enums.PlaylistType
import com.github.libretube.extensions.toID
import com.github.libretube.helpers.ImageHelper
import com.github.libretube.helpers.NavigationHelper
import com.github.libretube.parcelable.PlayerData
import com.github.libretube.services.StorageDownloadService
import com.github.libretube.ui.adapters.MusicCardAdapter
import com.github.libretube.ui.adapters.MusicCardItem
import com.github.libretube.ui.adapters.MusicTrackAdapter
import com.github.libretube.ui.models.MusicViewModel
import com.github.libretube.util.PlayingQueue
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: YouTube Music-style Artist sheet showing an artist's Top Songs
 * (`music_songs`) and Albums (`music_albums`) directly inside the Music experience,
 * with 1-tap background audio playback, Shuffle, and high-quality song download.
 */
class MusicArtistSheet : BottomSheetDialogFragment() {

    private var _binding: SheetMusicArtistBinding? = null
    private val binding get() = _binding!!

    private var songs: List<ContentItem> = emptyList()
    private var albums: List<ContentItem> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetMusicArtistBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val artistName = arguments?.getString(ARG_NAME).orEmpty()
        val artistThumb = arguments?.getString(ARG_THUMB)
        val artistSub = arguments?.getString(ARG_SUBTITLE).orEmpty()

        binding.artistHeroName.text = artistName
        binding.artistHeroSubtitle.text =
            artistSub.ifBlank { getString(R.string.prime_music_artist_label) }
        ImageHelper.loadImage(artistThumb, binding.artistHeroAvatar, true)

        val songsAdapter = MusicTrackAdapter(
            onPlayAudio = { item, pos ->
                playSongs(startIndex = pos, fallback = item.toStreamItem())
                dismiss()
            },
            onPlayVideo = { item ->
                val ctx = context ?: return@MusicTrackAdapter
                val id = item.url.toID()
                if (id.isNotBlank()) {
                    NavigationHelper.navigateVideo(ctx, PlayerData(videoId = id), forceVideo = true)
                    dismiss()
                }
            },
            onDownloadAudio = { item ->
                val ctx = context ?: return@MusicTrackAdapter
                val id = item.url.toID()
                if (id.isNotBlank()) {
                    Toast.makeText(ctx, R.string.prime_saving_to_storage, Toast.LENGTH_SHORT).show()
                    StorageDownloadService.enqueue(ctx, id, audioOnly = true)
                }
            }
        )

        val albumsAdapter = MusicCardAdapter { _, pos ->
            val album = albums.getOrNull(pos) ?: return@MusicCardAdapter
            val ctx = context ?: return@MusicCardAdapter
            NavigationHelper.navigatePlaylist(ctx, album.url, PlaylistType.PUBLIC)
            dismiss()
        }

        binding.artistSongsRV.layoutManager = LinearLayoutManager(requireContext())
        binding.artistSongsRV.adapter = songsAdapter

        binding.artistAlbumsRV.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.artistAlbumsRV.adapter = albumsAdapter

        binding.artistPlayBtn.setOnClickListener {
            if (songs.isNotEmpty()) {
                playSongs(0, songs.first().toStreamItem())
                dismiss()
            }
        }

        binding.artistShuffleBtn.setOnClickListener {
            if (songs.isNotEmpty()) {
                val shuffled = songs.map { it.toStreamItem() }.shuffled()
                val ctx = context ?: return@setOnClickListener
                val firstId = shuffled.first().url?.toID() ?: return@setOnClickListener
                PlayingQueue.clear()
                PlayingQueue.setStreams(shuffled)
                NavigationHelper.navigateVideo(
                    ctx,
                    PlayerData(videoId = firstId, keepQueue = true),
                    audioOnlyPlayerRequested = true
                )
                dismiss()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val songsDeferred = async(Dispatchers.IO) {
                runCatching {
                    MediaServiceRepository.instance
                        .getSearchResults(artistName, MusicViewModel.FILTER_SONGS)
                        .items
                        .take(15)
                }.getOrDefault(emptyList())
            }
            val albumsDeferred = async(Dispatchers.IO) {
                runCatching {
                    MediaServiceRepository.instance
                        .getSearchResults(artistName, MusicViewModel.FILTER_ALBUMS)
                        .items
                        .take(12)
                }.getOrDefault(emptyList())
            }
            songs = songsDeferred.await()
            albums = albumsDeferred.await()

            val b = _binding ?: return@launch
            b.artistProgress.isVisible = false

            songsAdapter.submitList(songs)
            b.artistSongsHeader.isVisible = songs.isNotEmpty()

            val albumCards = albums.map { alb ->
                MusicCardItem(
                    id = alb.url,
                    title = alb.name ?: alb.title.orEmpty(),
                    subtitle = alb.uploaderName.orEmpty(),
                    thumbnail = alb.thumbnail,
                    badge = if (alb.videos > 0) "${alb.videos}" else null
                )
            }
            albumsAdapter.submitList(albumCards)
            b.artistAlbumsHeader.isVisible = albumCards.isNotEmpty()
        }
    }

    private fun playSongs(startIndex: Int, fallback: StreamItem) {
        val ctx = context ?: return
        val streams = songs.map { it.toStreamItem() }
        val selected = streams.getOrNull(startIndex) ?: fallback
        val videoId = selected.url?.toID() ?: return
        val ordered = if (streams.isNotEmpty() && startIndex in streams.indices) {
            streams.subList(startIndex, streams.size) + streams.subList(0, startIndex)
        } else {
            listOf(selected)
        }
        PlayingQueue.clear()
        PlayingQueue.setStreams(ordered)
        NavigationHelper.navigateVideo(
            ctx,
            PlayerData(videoId = videoId, keepQueue = true),
            audioOnlyPlayerRequested = true
        )
    }

    override fun onDestroyView() {
        _binding?.artistSongsRV?.adapter = null
        _binding?.artistAlbumsRV?.adapter = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_NAME = "artist_name"
        private const val ARG_THUMB = "artist_thumb"
        private const val ARG_SUBTITLE = "artist_subtitle"

        fun newInstance(name: String, thumbnail: String?, subtitle: String? = null) =
            MusicArtistSheet().apply {
                arguments = bundleOf(
                    ARG_NAME to name,
                    ARG_THUMB to thumbnail,
                    ARG_SUBTITLE to subtitle
                )
            }
    }
}
