package com.github.libretube.ui.fragments

import android.os.Bundle
import android.view.View
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.libretube.R
import com.github.libretube.databinding.FragmentDownloadContentBinding
import com.github.libretube.db.DatabaseHolder.Database
import com.github.libretube.db.obj.SavedDownload
import com.github.libretube.extensions.formatAsFileSize
import com.github.libretube.ui.adapters.SavedFilesAdapter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: Dedicated "Saved files" tab of the Download Manager — displays merged
 * videos & high-quality audio saved to user storage with All/Video/Audio filtering,
 * total storage summary, 1-tap open, share, and delete.
 */
class SavedFilesFragmentPage : Fragment(R.layout.fragment_download_content) {
    private var _binding: FragmentDownloadContentBinding? = null
    private val binding get() = _binding!!

    private var allItems: List<SavedDownload> = emptyList()
    private var filterMode: Int = FILTER_ALL

    private val adapter = SavedFilesAdapter { deleted ->
        allItems = allItems.filterNot { it.videoId == deleted.videoId }
        applyFilterAndSummary()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentDownloadContentBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        binding.downloadsRecView.layoutManager = LinearLayoutManager(requireContext())
        binding.downloadsRecView.adapter = adapter

        binding.sortType.setOnClickListener {
            filterMode = (filterMode + 1) % 3
            applyFilterAndSummary()
        }

        loadSavedFiles()
    }

    override fun onResume() {
        super.onResume()
        loadSavedFiles()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun loadSavedFiles() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { Database.savedDownloadDao().getAll() }
            if (_binding == null) return@launch
            allItems = items
            applyFilterAndSummary()
        }
    }

    private fun isAudioFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in setOf("m4a", "opus", "ogg", "mp3")
    }

    private fun applyFilterAndSummary() {
        val b = _binding ?: return
        b.sortType.text = getString(
            when (filterMode) {
                FILTER_VIDEO -> R.string.video
                FILTER_AUDIO -> R.string.audio
                else -> R.string.prime_category_all
            }
        )
        val filtered = when (filterMode) {
            FILTER_VIDEO -> allItems.filterNot { isAudioFile(it.fileName) }
            FILTER_AUDIO -> allItems.filter { isAudioFile(it.fileName) }
            else -> allItems
        }
        val totalBytes = filtered.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        b.playlistName.isVisible = filtered.isNotEmpty()
        if (filtered.isNotEmpty()) {
            b.playlistName.text = getString(
                R.string.prime_saved_files_summary,
                filtered.size,
                totalBytes.formatAsFileSize()
            )
        }
        adapter.submitList(filtered)
        b.downloadsEmpty.isGone = filtered.isNotEmpty()
        b.downloadsRecView.isVisible = filtered.isNotEmpty()
    }

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_VIDEO = 1
        private const val FILTER_AUDIO = 2
    }
}
