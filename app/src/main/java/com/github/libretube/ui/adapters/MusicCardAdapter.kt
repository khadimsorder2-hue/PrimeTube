package com.github.libretube.ui.adapters

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.databinding.RowMusicCardBinding
import com.github.libretube.helpers.ImageHelper

data class MusicCardItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnail: String?,
    val badge: String? = null
)

class MusicCardAdapter(
    private val onClick: (MusicCardItem, Int) -> Unit
) : ListAdapter<MusicCardItem, MusicCardAdapter.VH>(DIFF) {

    class VH(val binding: RowMusicCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = RowMusicCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position) ?: return
        holder.binding.apply {
            ImageHelper.loadImage(item.thumbnail, musicCardArt)
            musicCardTitle.text = item.title
            musicCardSubtitle.text = item.subtitle
            musicCardSubtitle.isVisible = item.subtitle.isNotBlank()
            musicCardBadge.text = item.badge
            musicCardBadge.isVisible = !item.badge.isNullOrBlank()
            root.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onClick(item, pos)
            }
        }
    }

    companion object {
        fun formatDuration(seconds: Long?): String? {
            if (seconds == null || seconds <= 0) return null
            return DateUtils.formatElapsedTime(seconds)
        }

        private val DIFF = object : DiffUtil.ItemCallback<MusicCardItem>() {
            override fun areItemsTheSame(oldItem: MusicCardItem, newItem: MusicCardItem) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: MusicCardItem, newItem: MusicCardItem) =
                oldItem == newItem
        }
    }
}
