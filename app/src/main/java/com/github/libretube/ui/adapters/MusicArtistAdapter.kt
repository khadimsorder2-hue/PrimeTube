package com.github.libretube.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.api.obj.ContentItem
import com.github.libretube.databinding.RowMusicArtistBinding
import com.github.libretube.helpers.ImageHelper

class MusicArtistAdapter(
    private val onClick: (ContentItem) -> Unit
) : ListAdapter<ContentItem, MusicArtistAdapter.VH>(DIFF) {

    class VH(val binding: RowMusicArtistBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = RowMusicArtistBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val artist = getItem(position) ?: return
        holder.binding.apply {
            ImageHelper.loadImage(artist.thumbnail, musicArtistAvatar, true)
            musicArtistName.text = artist.name ?: artist.title.orEmpty()
            root.setOnClickListener { onClick(artist) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ContentItem>() {
            override fun areItemsTheSame(oldItem: ContentItem, newItem: ContentItem) =
                oldItem.url == newItem.url

            override fun areContentsTheSame(oldItem: ContentItem, newItem: ContentItem) =
                oldItem == newItem
        }
    }
}
