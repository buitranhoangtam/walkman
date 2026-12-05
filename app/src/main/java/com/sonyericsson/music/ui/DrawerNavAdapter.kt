package com.sonyericsson.music.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.sonyericsson.music.R
import com.sonyericsson.music.databinding.ItemDrawerNavBinding

data class DrawerMenuItem(
    val id: String,
    val title: String,
    val iconRes: Int,
)

class DrawerNavAdapter(
    private val items: List<DrawerMenuItem>,
    private var selectedId: String,
    private val onClick: (DrawerMenuItem) -> Unit,
) : RecyclerView.Adapter<DrawerNavAdapter.Holder>() {

    fun setSelected(id: String) {
        selectedId = id
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemDrawerNavBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], items[position].id == selectedId, onClick)
    }

    override fun getItemCount(): Int = items.size

    class Holder(private val binding: ItemDrawerNavBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: DrawerMenuItem, selected: Boolean, onClick: (DrawerMenuItem) -> Unit) {
            val ctx = binding.root.context
            val activeColor = ContextCompat.getColor(ctx, R.color.walkman_accent_cyan)
            val normalText = ContextCompat.getColor(ctx, R.color.walkman_text_primary)
            val normalIcon = ContextCompat.getColor(ctx, R.color.walkman_text_secondary)

            binding.drawerItemTitle.text = item.title
            binding.drawerItemIcon.setImageResource(item.iconRes)
            binding.drawerItemTitle.setTextColor(if (selected) activeColor else normalText)
            binding.drawerItemIcon.setColorFilter(if (selected) activeColor else normalIcon)
            binding.root.setOnClickListener { onClick(item) }
        }
    }
}
