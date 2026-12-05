package com.sonyericsson.music.ui.library

import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.sonyericsson.music.R
import com.sonyericsson.music.databinding.ItemHomeBannerBinding
import com.sonyericsson.music.databinding.ItemHomeGridRowBinding
import com.sonyericsson.music.databinding.ItemHomeShowMoreBinding
import com.sonyericsson.music.databinding.ItemHomeSquareTileBinding
import com.sonyericsson.music.databinding.ItemSectionHeaderBinding
import com.sonyericsson.music.databinding.ItemTrackCardBinding
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper

sealed interface LibraryListEntry {
    val stableId: String
}

data class LibraryBannerItem(
    override val stableId: String = "home_banner",
    val title: String = "Play queue",
) : LibraryListEntry

data class LibraryHeaderItem(
    override val stableId: String,
    val title: String,
    val actionTag: String? = null,
) : LibraryListEntry

data class LibraryGridRowItem(
    override val stableId: String,
    val tracks: List<Track>,
    val activeTrackId: Long? = null,
    val isPlaying: Boolean = false,
) : LibraryListEntry

data class LibraryShowMoreItem(
    override val stableId: String,
    val actionTag: String,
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
    private val onBannerOpenClick: (() -> Unit)? = null,
    private val onTileTrackClick: ((Track) -> Unit)? = null,
    private val onTileMoreClick: ((Track) -> Unit)? = null,
    private val onShowMoreClick: ((String) -> Unit)? = null,
) : ListAdapter<LibraryListEntry, RecyclerView.ViewHolder>(DiffCallback) {

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is LibraryBannerItem -> TYPE_BANNER
        is LibraryHeaderItem -> TYPE_HEADER
        is LibraryGridRowItem -> TYPE_GRID_ROW
        is LibraryShowMoreItem -> TYPE_SHOW_MORE
        is LibraryCardItem -> TYPE_CARD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_BANNER -> BannerViewHolder(ItemHomeBannerBinding.inflate(inflater, parent, false), onBannerOpenClick)
            TYPE_HEADER -> HeaderViewHolder(ItemSectionHeaderBinding.inflate(inflater, parent, false), onHeaderSeeAllClick)
            TYPE_GRID_ROW -> GridRowViewHolder(
                ItemHomeGridRowBinding.inflate(inflater, parent, false),
                onTileTrackClick,
                onTileMoreClick,
            )
            TYPE_SHOW_MORE -> ShowMoreViewHolder(ItemHomeShowMoreBinding.inflate(inflater, parent, false), onShowMoreClick)
            else -> CardViewHolder(ItemTrackCardBinding.inflate(inflater, parent, false), onItemClick, onMoreClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is LibraryBannerItem -> (holder as BannerViewHolder).bind(item)
            is LibraryHeaderItem -> (holder as HeaderViewHolder).bind(item)
            is LibraryGridRowItem -> (holder as GridRowViewHolder).bind(item)
            is LibraryShowMoreItem -> (holder as ShowMoreViewHolder).bind(item)
            is LibraryCardItem -> (holder as CardViewHolder).bind(item)
        }
    }

    class BannerViewHolder(
        private val binding: ItemHomeBannerBinding,
        private val onOpenClick: (() -> Unit)?,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LibraryBannerItem) {
            binding.bannerTitle.text = item.title
            binding.bannerOpenBtn.setOnClickListener { onOpenClick?.invoke() }
            binding.root.setOnClickListener { onOpenClick?.invoke() }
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
            binding.sectionHeaderSeeAll.setOnClickListener { onSeeAllClick?.invoke(item) }
        }
    }

    class GridRowViewHolder(
        private val binding: ItemHomeGridRowBinding,
        private val onTileClick: ((Track) -> Unit)?,
        private val onTileMoreClick: ((Track) -> Unit)?,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val tiles = listOf(binding.tile1, binding.tile2, binding.tile3)

        fun bind(item: LibraryGridRowItem) {
            tiles.forEachIndexed { index, tile ->
                val track = item.tracks.getOrNull(index)
                if (track == null) {
                    tile.root.visibility = View.INVISIBLE
                    tile.root.setOnClickListener(null)
                } else {
                    tile.root.visibility = View.VISIBLE
                    bindTile(tile, track, item.activeTrackId == track.id, item.isPlaying)
                }
            }
        }

        private fun bindTile(
            tile: ItemHomeSquareTileBinding,
            track: Track,
            isCurrent: Boolean,
            isPlaying: Boolean,
        ) {
            tile.tileTitle.text = track.title
            tile.tileSubtitle.text = track.artist
            tile.tilePlayingIndicator.visibility = if (isCurrent) View.VISIBLE else View.GONE
            tile.tilePlayingIndicator.setImageResource(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )

            val gaw = SquareGawArtworkHelper.generateSquareArtwork(track.title, 384)
            val fallback = BitmapDrawable(tile.root.resources, gaw)
            if (track.artworkUri != null) {
                tile.tileArtwork.load(track.artworkUri) {
                    placeholder(fallback)
                    error(fallback)
                }
            } else {
                tile.tileArtwork.setImageDrawable(fallback)
            }

            tile.root.setOnClickListener { onTileClick?.invoke(track) }
            tile.tileMoreBtn.setOnClickListener { onTileMoreClick?.invoke(track) }
        }
    }

    class ShowMoreViewHolder(
        private val binding: ItemHomeShowMoreBinding,
        private val onShowMoreClick: ((String) -> Unit)?,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LibraryShowMoreItem) {
            binding.showMoreBtn.setOnClickListener { onShowMoreClick?.invoke(item.actionTag) }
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
            when (item.source) {
                TrackSource.LOCAL -> {
                    binding.cardSourceBadge.visibility = View.GONE
                }
                TrackSource.GOOGLE_DRIVE -> {
                    binding.cardSourceBadge.visibility = View.VISIBLE
                    binding.cardSourceBadge.setImageResource(R.drawable.ic_cloud)
                    binding.cardSourceBadge.imageTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(binding.root.context, R.color.walkman_text_secondary)
                    )
                }
                TrackSource.YOUTUBE -> {
                    binding.cardSourceBadge.visibility = View.VISIBLE
                    binding.cardSourceBadge.setImageResource(R.drawable.ic_youtube)
                    binding.cardSourceBadge.imageTintList = null
                }
            }
            binding.cardMoreBtn.visibility =
                if (item.showMoreButton && onMoreClick != null) View.VISIBLE else View.GONE
            binding.cardMoreBtn.setOnClickListener { onMoreClick?.invoke(item) }

            val fallbackSize = (48 * binding.root.resources.displayMetrics.density).toInt().coerceAtLeast(192)
            val fallbackBitmap = SquareGawArtworkHelper.generateSquareArtwork(item.title, fallbackSize)

            if (item.artworkUri != null) {
                binding.cardArtwork.load(item.artworkUri) {
                    transformations(CircleCropTransformation())
                    placeholder(BitmapDrawable(binding.root.resources, fallbackBitmap))
                    error(BitmapDrawable(binding.root.resources, fallbackBitmap))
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
        private const val TYPE_BANNER = 0
        private const val TYPE_HEADER = 1
        private const val TYPE_GRID_ROW = 2
        private const val TYPE_SHOW_MORE = 3
        private const val TYPE_CARD = 4
    }
}
