package com.example.cleantv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cleantv.data.Channel
import com.example.cleantv.databinding.ItemCategoryBinding
import com.example.cleantv.databinding.ItemChannelBinding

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

class CategoryAdapter(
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
        val binding = ItemCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(private val binding: ItemCategoryBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: CategoryRow) {
            binding.categoryTitle.text = row.name
            binding.root.isSelected = row.selected
            binding.root.setOnClickListener { onSelect(row.name) }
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
        holder.bind(getItem(position), position)
    }

    inner class ViewHolder(private val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: ChannelRow, position: Int) {
            binding.channelNumber.text = "${row.number}"
            binding.channelName.text = row.channel.name
            binding.channelGroup.text = row.channel.group
            binding.favoriteIndicator.text = if (row.isFavorite) "★" else "☆"

            if (!row.nowLabel.isNullOrBlank()) {
                binding.nowPlayingText.text = row.nowLabel
                binding.nowPlayingText.visibility = View.VISIBLE
            } else {
                binding.nowPlayingText.visibility = View.GONE
            }

            binding.root.setOnClickListener { onPlay(row, position) }
            binding.root.setOnLongClickListener {
                onToggleFavorite(row.channel)
                true
            }
        }
    }
}
