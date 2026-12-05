package com.sonyericsson.music.ui.library

import android.graphics.Outline
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.sonyericsson.music.databinding.ItemSectionHeaderBinding
import com.sonyericsson.music.databinding.ItemTrackCardBinding
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.ui.XperiaAvatarArtworkHelper

sealed interface LibraryListEntry {
    val stableId: String
}

data class LibraryHeaderItem(
    override val stableId: String,
    val title: String,
    val actionTag: String? = null,
) : LibraryListEntry

data class LibraryCardItem(
    override val stableId: String,
    val title: String,
    val subtitle: String,
    val artworkUri: Uri? = null,
    val source: TrackSource = TrackSource.LOCAL,
    val showMoreButton: Boolean = false,
    val payload: Any? = null,
) : LibraryListEntry

class LibraryAdapter(
    private val onItemClick: (LibraryCardItem) -> Unit,
    private val onMoreClick: ((LibraryCardItem) -> Unit)? = null,
    private val onHeaderSeeAllClick: ((LibraryHeaderItem) -> Unit)? = null,
) : ListAdapter<LibraryListEntry, RecyclerView.ViewHolder>(DiffCallback) {

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is LibraryHeaderItem -> TYPE_HEADER
        is LibraryCardItem -> TYPE_CARD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderViewHolder(ItemSectionHeaderBinding.inflate(inflater, parent, false), onHeaderSeeAllClick)
        } else {
            CardViewHolder(ItemTrackCardBinding.inflate(inflater, parent, false), onItemClick, onMoreClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is LibraryHeaderItem -> (holder as HeaderViewHolder).bind(item)
            is LibraryCardItem -> (holder as CardViewHolder).bind(item)
        }
    }

    class HeaderViewHolder(
        private val binding: ItemSectionHeaderBinding,
        private val onSeeAllClick: ((LibraryHeaderItem) -> Unit)?,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LibraryHeaderItem) {
            binding.sectionHeaderTitle.text = item.title
            binding.sectionHeaderSeeAll.visibility =
                if (item.actionTag != null && onSeeAllClick != null) View.VISIBLE else View.GONE
            binding.sectionHeaderSeeAll.setOnClickListener {
                onSeeAllClick?.invoke(item)
            }
        }
    }

    class CardViewHolder(
        private val binding: ItemTrackCardBinding,
        private val onItemClick: (LibraryCardItem) -> Unit,
        private val onMoreClick: ((LibraryCardItem) -> Unit)?,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.cardArtwork.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            binding.cardArtwork.clipToOutline = true
        }

        fun bind(item: LibraryCardItem) {
            binding.cardTitle.text = item.title
            binding.cardSubtitle.text = item.subtitle
            binding.cardSourceBadge.visibility =
                if (item.source == TrackSource.GOOGLE_DRIVE) View.VISIBLE else View.GONE
            binding.cardMoreBtn.visibility =
                if (item.showMoreButton && onMoreClick != null) View.VISIBLE else View.GONE
            binding.cardMoreBtn.setOnClickListener { onMoreClick?.invoke(item) }

            val fallbackSize = (48 * binding.root.resources.displayMetrics.density).toInt()
            val fallbackBitmap = XperiaAvatarArtworkHelper.generateArtwork(item.title, fallbackSize)

            if (item.artworkUri != null) {
                binding.cardArtwork.load(item.artworkUri) {
                    transformations(CircleCropTransformation())
                    placeholder(android.graphics.drawable.BitmapDrawable(binding.root.resources, fallbackBitmap))
                    error(android.graphics.drawable.BitmapDrawable(binding.root.resources, fallbackBitmap))
                }
            } else {
                binding.cardArtwork.setImageBitmap(fallbackBitmap)
            }

            binding.root.setOnClickListener { onItemClick(item) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<LibraryListEntry>() {
        override fun areItemsTheSame(oldItem: LibraryListEntry, newItem: LibraryListEntry): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: LibraryListEntry, newItem: LibraryListEntry): Boolean =
            oldItem == newItem
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_CARD = 1
    }
}
