package com.github.libretube.ui.sheets

import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.R
import com.github.libretube.databinding.SheetSyncedLyricsBinding
import com.github.libretube.helpers.MusicLyricsHelper
import com.github.libretube.helpers.MusicLyricsHelper.LyricLine
import com.github.libretube.helpers.ThemeHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * PrimeTube: SimpMusic & Metrolist-inspired real-time karaoke synced lyrics sheet.
 *
 * Highlights the active lyric line in sync with playback position, auto-scrolls
 * smoothly, and lets the user tap any line to seek directly to that timestamp.
 */
class SyncedLyricsSheet : BottomSheetDialogFragment() {

    private var _binding: SheetSyncedLyricsBinding? = null
    private val binding get() = _binding!!

    var positionProvider: (() -> Long)? = null
    var onSeekTo: ((Long) -> Unit)? = null

    private var syncJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetSyncedLyricsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val title = arguments?.getString(ARG_TITLE).orEmpty()
        val artist = arguments?.getString(ARG_ARTIST).orEmpty()
        binding.lyricsTrackTitle.text = title
        binding.lyricsSubtitle.text = artist

        val layoutManager = LinearLayoutManager(requireContext())
        binding.lyricsSyncedRV.layoutManager = layoutManager

        viewLifecycleOwner.lifecycleScope.launch {
            val result = MusicLyricsHelper.fetchLyrics(title, artist)
            val b = _binding ?: return@launch
            b.lyricsProgress.isVisible = false

            if (result == null) {
                b.lyricsEmpty.isVisible = true
                return@launch
            }

            val displayArtist = result.artistName.ifBlank { artist }
            if (result.syncedLines.isNotEmpty()) {
                b.lyricsSubtitle.text = if (displayArtist.isNotBlank()) {
                    "$displayArtist · ${getString(R.string.prime_lyrics_synced_hint)}"
                } else {
                    getString(R.string.prime_lyrics_synced_hint)
                }
                val adapter = SyncedLyricsAdapter(result.syncedLines) { line ->
                    onSeekTo?.invoke(line.timeMs)
                }
                b.lyricsSyncedRV.adapter = adapter
                b.lyricsSyncedRV.isVisible = true
                startSyncLoop(result.syncedLines, adapter, layoutManager)
            } else {
                b.lyricsSubtitle.text = displayArtist
                b.lyricsPlainText.text = result.plainLyrics
                b.lyricsPlainScroll.isVisible = true
            }
        }
    }

    private fun startSyncLoop(
        lines: List<LyricLine>,
        adapter: SyncedLyricsAdapter,
        layoutManager: LinearLayoutManager
    ) {
        syncJob?.cancel()
        syncJob = viewLifecycleOwner.lifecycleScope.launch {
            var lastIndex = -1
            while (isActive) {
                val posMs = positionProvider?.invoke() ?: -1L
                if (posMs >= 0L) {
                    var activeIdx = -1
                    for (i in lines.indices) {
                        if (lines[i].timeMs <= posMs + 150L) {
                            activeIdx = i
                        } else {
                            break
                        }
                    }
                    if (activeIdx != lastIndex) {
                        lastIndex = activeIdx
                        adapter.setActiveIndex(activeIdx)
                        if (activeIdx >= 0) {
                            val scrollTarget = (activeIdx - 2).coerceAtLeast(0)
                            layoutManager.scrollToPositionWithOffset(scrollTarget, 48)
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    override fun onDestroyView() {
        syncJob?.cancel()
        syncJob = null
        _binding?.lyricsSyncedRV?.adapter = null
        super.onDestroyView()
        _binding = null
    }

    private class SyncedLyricsAdapter(
        private val items: List<LyricLine>,
        private val onLineClick: (LyricLine) -> Unit
    ) : RecyclerView.Adapter<SyncedLyricsAdapter.VH>() {

        private var activeIndex = -1

        fun setActiveIndex(index: Int) {
            if (activeIndex == index) return
            val old = activeIndex
            activeIndex = index
            if (old in items.indices) notifyItemChanged(old)
            if (index in items.indices) notifyItemChanged(index)
        }

        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val density = parent.resources.displayMetrics.density
            val tv = TextView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, (density * 8).toInt(), 0, (density * 8).toInt())
                setLineSpacing(0f, 1.2f)
            }
            return VH(tv)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val line = items[position]
            val isActive = position == activeIndex
            val ctx = holder.tv.context
            holder.tv.text = line.text
            holder.tv.textSize = if (isActive) 19f else 15.5f
            holder.tv.typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            holder.tv.alpha = if (isActive) 1f else 0.48f
            holder.tv.setTextColor(
                ThemeHelper.getThemeColor(
                    ctx,
                    if (isActive) androidx.appcompat.R.attr.colorPrimary else android.R.attr.textColorPrimary
                )
            )
            holder.tv.setOnClickListener { onLineClick(line) }
        }
    }

    companion object {
        private const val ARG_TITLE = "title"
        private const val ARG_ARTIST = "artist"

        fun newInstance(title: String, artist: String) = SyncedLyricsSheet().apply {
            arguments = bundleOf(ARG_TITLE to title, ARG_ARTIST to artist)
        }
    }
}
