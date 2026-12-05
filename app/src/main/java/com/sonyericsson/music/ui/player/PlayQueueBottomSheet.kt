package com.sonyericsson.music.ui.player

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.DialogPlayQueueBinding
import com.sonyericsson.music.ui.library.LibraryAdapter
import com.sonyericsson.music.ui.library.LibraryCardItem
import kotlinx.coroutines.launch

class PlayQueueBottomSheet : BottomSheetDialogFragment() {
    private var _binding: DialogPlayQueueBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogPlayQueueBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val controller = (requireActivity().application as WalkmanApp).playbackController
        val adapter = LibraryAdapter(
            onItemClick = { item ->
                val index = item.payload as? Int ?: return@LibraryAdapter
                controller.skipToQueueIndex(index)
                dismiss()
            }
        )
        binding.queueRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.queueRecyclerView.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    binding.queueSheetTitle.text = "Hàng đợi phát (${state.queue.size} bài)"
                    val items = state.queue.mapIndexed { idx, track ->
                        val prefix = if (idx == state.currentIndex) "▶ " else "${idx + 1}. "
                        LibraryCardItem(
                            stableId = "q_${idx}_${track.id}",
                            title = "$prefix${track.title}",
                            subtitle = "${track.artist} • ${track.album}",
                            artworkUri = track.artworkUri,
                            source = track.source,
                            payload = idx,
                        )
                    }
                    adapter.submitList(items)
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
