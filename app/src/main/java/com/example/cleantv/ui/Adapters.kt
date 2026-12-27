package com.example.cleantv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.request.CachePolicy
import com.example.cleantv.R
import com.example.cleantv.data.Channel
import com.example.cleantv.databinding.ItemChannelBinding
import java.util.Locale

data class CategoryRow(
    val name: String,
    val selected: Boolean
)

data class ChannelRow(
    val channel: Channel,
    val number: Int,
    val isFavorite: Boolean,
    val nowLabel: String?
)

object ChannelInitials {
    private val parenRegex = Regex("""\s*\([^)]*\)""")

    fun fromName(rawName: String): String {
        val clean = parenRegex.replace(rawName, "").trim()
        if (clean.isEmpty()) return "TV"
        val words = clean.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val result = when {
            words.size >= 2 -> "${words[0].first()}${words[1].first()}"
            else -> words[0].take(2)
        }
        return result.uppercase(Locale.US)
    }
}

class CategoryAdapter(
    private val isHorizontal: Boolean,
    private val onSelect: (String) -> Unit
) : ListAdapter<CategoryRow, CategoryAdapter.ViewHolder>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<CategoryRow>() {
            override fun areItemsTheSame(oldItem: CategoryRow, newItem: CategoryRow): Boolean =
                oldItem.name == newItem.name

            override fun areContentsTheSame(oldItem: CategoryRow, newItem: CategoryRow): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutId = if (isHorizontal) R.layout.item_category_chip else R.layout.item_category
        val view = LayoutInflater.from(parent.context).inflate(layoutId, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val title: TextView = itemView.findViewById(R.id.categoryTitle)

        fun bind(row: CategoryRow) {
            title.text = row.name
            itemView.isSelected = row.selected
            itemView.setOnClickListener { onSelect(row.name) }
        }
    }
}

class ChannelAdapter(
    private val onPlay: (ChannelRow, Int) -> Unit,
    private val onToggleFavorite: (Channel) -> Unit
) : ListAdapter<ChannelRow, ChannelAdapter.ViewHolder>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ChannelRow>() {
            override fun areItemsTheSame(oldItem: ChannelRow, newItem: ChannelRow): Boolean =
                oldItem.channel.id == newItem.channel.id

            override fun areContentsTheSame(oldItem: ChannelRow, newItem: ChannelRow): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.clearImage()
    }

    inner class ViewHolder(private val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: ChannelRow) {
            binding.channelNumber.text = "${row.number}"
            binding.channelName.text = row.channel.name
            binding.channelGroup.text = row.channel.group
            binding.favoriteIndicator.text = if (row.isFavorite) "★" else "☆"

            // Logo with crisp monogram fallback (memory + disk cache, zero flicker on fast scroll)
            binding.channelLogoFallback.text = ChannelInitials.fromName(row.channel.name)
            binding.channelLogoFallback.visibility = View.VISIBLE
            val logoUrl = row.channel.logoUrl
            if (!logoUrl.isNullOrBlank() && logoUrl.startsWith("https://", ignoreCase = true)) {
                binding.channelLogo.visibility = View.INVISIBLE
                binding.channelLogo.load(logoUrl) {
                    size(96, 96)
                    crossfade(false)
                    memoryCachePolicy(CachePolicy.ENABLED)
                    diskCachePolicy(CachePolicy.ENABLED)
                    listener(
                        onSuccess = { _, _ ->
                            binding.channelLogo.visibility = View.VISIBLE
                            binding.channelLogoFallback.visibility = View.GONE
                        },
                        onError = { _, _ ->
                            binding.channelLogo.visibility = View.INVISIBLE
                            binding.channelLogoFallback.visibility = View.VISIBLE
                        }
                    )
                }
            } else {
                binding.channelLogo.dispose()
                binding.channelLogo.setImageDrawable(null)
                binding.channelLogo.visibility = View.INVISIBLE
            }

            if (!row.nowLabel.isNullOrBlank()) {
                binding.nowPlayingText.text = row.nowLabel
                binding.nowPlayingText.visibility = View.VISIBLE
            } else {
                binding.nowPlayingText.visibility = View.GONE
            }

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onPlay(row, pos)
                }
            }
            binding.root.setOnLongClickListener {
                onToggleFavorite(row.channel)
                true
            }
            // Direct tap on ★ makes favoriting effortless on mobile phones
            binding.favoriteIndicator.setOnClickListener {
                onToggleFavorite(row.channel)
            }
        }

        fun clearImage() {
            binding.channelLogo.dispose()
            binding.channelLogo.setImageDrawable(null)
        }
    }
}
