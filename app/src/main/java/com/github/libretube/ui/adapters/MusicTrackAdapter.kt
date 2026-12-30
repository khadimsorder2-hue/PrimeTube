package com.github.libretube.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.databinding.RowMusicTrackBinding
import com.github.libretube.helpers.ImageHelper

class MusicTrackAdapter(
    private val onPlayAudio: (ContentItem, Int) -> Unit,
    private val onPlayVideo: (ContentItem) -> Unit,
    private val onDownloadAudio: ((ContentItem) -> Unit)? = null
) : ListAdapter<ContentItem, MusicTrackAdapter.VH>(DIFF) {

    class VH(val binding: RowMusicTrackBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = RowMusicTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position) ?: return
        holder.binding.apply {
            val isChannel = item.type == "channel"
            val isPlaylist = item.type == "playlist"
            val isTrack = !isChannel && !isPlaylist

            ImageHelper.loadImage(item.thumbnail, musicTrackArt, isChannel)
            musicTrackTitle.text = item.title ?: item.name.orEmpty()

            val subtitleParts = mutableListOf<String>()
            val creator = item.uploaderName?.takeIf { it.isNotBlank() }
            if (creator != null) subtitleParts += creator
            if (isTrack) {
                MusicCardAdapter.formatDuration(item.duration)?.let { subtitleParts += it }
            } else if (isPlaylist && item.videos > 0) {
                subtitleParts += "${item.videos} tracks"
            } else if (isChannel && item.subscribers > 0) {
                subtitleParts += "${item.subscribers} subscribers"
            }
            musicTrackSubtitle.text = subtitleParts.joinToString(" · ")
            musicTrackSubtitle.isVisible = subtitleParts.isNotEmpty()

            musicTrackDownloadBtn.isVisible = isTrack && onDownloadAudio != null
            musicTrackDownloadBtn.setOnClickListener { onDownloadAudio?.invoke(item) }

            musicTrackVideoBtn.isVisible = isTrack
            musicTrackVideoBtn.setOnClickListener { onPlayVideo(item) }

            root.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onPlayAudio(item, pos)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ContentItem>() {
            override fun areItemsTheSame(oldItem: ContentItem, newItem: ContentItem) =
                oldItem.url == newItem.url && oldItem.type == newItem.type

            override fun areContentsTheSame(oldItem: ContentItem, newItem: ContentItem) =
                oldItem == newItem
        }
    }
}
