package com.github.libretube.ui.adapters

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.github.libretube.databinding.RowLiveChannelBinding
import com.github.libretube.helpers.ImageHelper
import com.github.libretube.helpers.LiveTvHealthChecker
import com.github.libretube.helpers.LiveTvHealthChecker.ChannelHealth
import com.github.libretube.helpers.ThemeHelper
import com.github.libretube.ui.models.LiveChannel
import com.github.libretube.ui.viewholders.LiveTVViewHolder
import java.util.Locale

class LiveTVAdapter(
    private val onClick: (LiveChannel, Int) -> Unit,
    /** PrimeTube: called when the star of a channel card is tapped. */
    private val onFavoriteToggle: ((LiveChannel) -> Unit)? = null
) : ListAdapter<LiveChannel, LiveTVViewHolder>(DIFF) {

    private var currentUrl: String? = null

    /** PrimeTube: names of the favorite channels (stars). */
    private var favoriteNames: Set<String> = emptySet()

    /** PrimeTube: cached channel health map (URL -> WORKING / DEAD / UNKNOWN). */
    private var healthMap: Map<String, ChannelHealth> = emptyMap()

    /** PrimeTube: highlight the currently playing channel card. */
    @SuppressLint("NotifyDataSetChanged")
    fun setCurrentUrl(url: String?) {
        if (currentUrl == url) return
        currentUrl = url
        notifyDataSetChanged()
    }

    /** PrimeTube: update the star states cleanly. */
    @SuppressLint("NotifyDataSetChanged")
    fun setFavorites(names: Set<String>) {
        if (favoriteNames == names) return
        favoriteNames = names
        notifyDataSetChanged()
    }

    /** PrimeTube: update per-channel health status dots & offline dimming. */
    @SuppressLint("NotifyDataSetChanged")
    fun setHealthMap(map: Map<String, ChannelHealth>) {
        if (healthMap == map) return
        healthMap = map
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LiveTVViewHolder {
        val binding = RowLiveChannelBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return LiveTVViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LiveTVViewHolder, position: Int) {
        val channel = getItem(position) ?: return
        holder.binding.apply {
            val context = root.context
            val primaryColor = ThemeHelper.getThemeColor(
                context,
                androidx.appcompat.R.attr.colorPrimary
            )

            // PrimeTube: 1-based numbering like a TV channel list (01, 02, ...)
            channelNumber.text = String.format(Locale.US, "%02d", position + 1)
            ImageHelper.loadImage(channel.logo, channelLogo)
            channelName.text = channel.name
            channelGroup.text = channel.group
            channelGroup.visibility =
                if (channel.group.isNullOrBlank()) View.GONE else View.VISIBLE

            // PrimeTube: channel health status dot + subtle dimming for offline channels
            when (healthMap[channel.url] ?: ChannelHealth.UNKNOWN) {
                ChannelHealth.WORKING -> {
                    channelStatusDot.setColorFilter(COLOR_WORKING)
                    channelCard.alpha = 1f
                }
                ChannelHealth.DEAD -> {
                    channelStatusDot.setColorFilter(COLOR_OFFLINE)
                    channelCard.alpha = 0.55f
                }
                ChannelHealth.UNKNOWN -> {
                    channelStatusDot.clearColorFilter()
                    channelCard.alpha = 1f
                }
            }

            // PrimeTube: borderless cards when idle; crisp primary accent ring when playing
            val isCurrent = channel.url == currentUrl
            if (isCurrent) {
                channelCard.strokeWidth = (root.resources.displayMetrics.density * 2).toInt()
                channelCard.strokeColor = primaryColor
            } else {
                channelCard.strokeWidth = 0
            }

            // PrimeTube: theme-accented favorite star
            val isFavorite = favoriteNames.contains(channel.name)
            channelFav.setColorFilter(
                if (isFavorite) primaryColor else Color.parseColor("#CCFFFFFF")
            )
            channelFav.alpha = if (isFavorite) 1f else 0.72f
            channelFav.setOnClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                onFavoriteToggle?.invoke(channel)
            }

            root.setOnClickListener {
                val adapterPos = holder.bindingAdapterPosition
                if (adapterPos != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                    onClick(channel, adapterPos)
                }
            }
        }
    }

    companion object {
        private val COLOR_WORKING = Color.parseColor("#22C55E")
        private val COLOR_OFFLINE = Color.parseColor("#EF4444")

        private val DIFF = object : DiffUtil.ItemCallback<LiveChannel>() {
            override fun areItemsTheSame(oldItem: LiveChannel, newItem: LiveChannel) =
                oldItem.url == newItem.url && oldItem.name == newItem.name

            override fun areContentsTheSame(oldItem: LiveChannel, newItem: LiveChannel) =
                oldItem == newItem
        }
    }
}
