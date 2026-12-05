package com.sonyericsson.music.ui.library

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.data.GoogleDriveMusicRepository
import com.sonyericsson.music.data.MediaStoreRepository
import com.sonyericsson.music.data.WalkmanYouTubeRepository
import com.sonyericsson.music.databinding.FragmentLibraryBinding
import com.sonyericsson.music.model.Album
import com.sonyericsson.music.model.Artist
import com.sonyericsson.music.model.FolderBucket
import com.sonyericsson.music.model.LibrarySection
import com.sonyericsson.music.model.Playlist
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import java.text.Normalizer
import java.util.Locale
import com.sonyericsson.music.ui.player.PlayQueueBottomSheet
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LibraryFragment : Fragment() {
    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var repository: MediaStoreRepository
    private lateinit var cloudRepository: GoogleDriveMusicRepository
    private lateinit var adapter: LibraryAdapter

    private var allTracks: List<Track> = emptyList()
    private var cloudTracks: List<Track> = emptyList()
    private var youtubeTracks: List<Track> = emptyList()
    private var lastSearchResults: List<Track> = emptyList()
    private var youtubeSearchJob: Job? = null
    private var currentSection: LibrarySection = LibrarySection.HOME
    private var activeQuery: String = ""
    private var drillTracks: List<Track>? = null
    private var drillTitle: String? = null

    var onDrillStateChanged: ((Boolean) -> Unit)? = null
    var onSectionChanged: ((LibrarySection) -> Unit)? = null

    fun isHomeOverview(): Boolean =
        currentSection == LibrarySection.HOME && activeQuery.isEmpty() && drillTracks == null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentLibraryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repository = MediaStoreRepository(requireContext())
        cloudRepository = GoogleDriveMusicRepository(requireContext())
        adapter = LibraryAdapter(
            onItemClick = ::handleItemClick,
            onMoreClick = ::handleMoreClick,
            onHeaderSeeAllClick = ::handleHeaderSeeAllClick,
            onBannerOpenClick = {
                PlayQueueBottomSheet().show(childFragmentManager, "play_queue")
            },
            onTileTrackClick = { track ->
                val app = requireActivity().application as WalkmanApp
                val combined = (allTracks + cloudTracks).ifEmpty { listOf(track) }
                val idx = combined.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                app.playbackController.playQueue(combined, idx)
            },
            onTileMoreClick = { track ->
                TrackActionsHelper.showTrackOptions(requireContext(), track) { renderList() }
            },
            onShowMoreClick = { tag -> handleShowMoreAction(tag) },
        )
        binding.libraryRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.libraryRecyclerView.adapter = adapter
        reloadLibrary()
    }

    override fun onResume() {
        super.onResume()
        refreshOverridesInMemory()
    }

    private fun refreshOverridesInMemory() {
        val prefs = (requireActivity().application as WalkmanApp).preferences
        val overrides = prefs.trackOverrides
        if (overrides.isEmpty()) return
        allTracks = allTracks.map { prefs.applyTrackOverride(it, overrides) }
        cloudTracks = cloudTracks.map { prefs.applyTrackOverride(it, overrides) }
        drillTracks = drillTracks?.map { prefs.applyTrackOverride(it, overrides) }
        renderList()
    }

    fun reloadLibrary() {
        viewLifecycleOwner.lifecycleScope.launch {
            allTracks = repository.loadTracks()
            renderList()
            val app = requireActivity().application as WalkmanApp
            if (app.preferences.showCloudInLibrary) {
                cloudTracks = cloudRepository.loadCloudTracks()
                renderList()
            } else {
                cloudTracks = emptyList()
            }
        }
    }

    fun setSection(section: LibrarySection) {
        currentSection = section
        drillTracks = null
        drillTitle = null
        onDrillStateChanged?.invoke(false)
        onSectionChanged?.invoke(section)
        renderList()
    }

    fun setSearchQuery(query: String) {
        val trimmed = query.trim()
        activeQuery = trimmed
        youtubeSearchJob?.cancel()
        if (trimmed.length < 2) {
            youtubeTracks = emptyList()
            lastSearchResults = emptyList()
            onSectionChanged?.invoke(currentSection)
            renderList()
            return
        }
        onSectionChanged?.invoke(currentSection)
        renderList()

        youtubeSearchJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(380)
            val results = WalkmanYouTubeRepository.searchMusic(trimmed)
            if (isActive && activeQuery == trimmed) {
                youtubeTracks = results
                renderList()
            }
        }
    }

    fun navigateBackFromDrill(): Boolean {
        if (drillTracks != null) {
            drillTracks = null
            drillTitle = null
            onDrillStateChanged?.invoke(false)
            renderList()
            return true
        }
        return false
    }

    private fun renderList() {
        if (_binding == null) return
        val app = requireActivity().application as WalkmanApp
        if (activeQuery.isNotEmpty()) {
            val queryTokens = normalizeForSearch(activeQuery)
                .split(WHITESPACE_REGEX)
                .filter { it.isNotEmpty() }
            if (queryTokens.isNotEmpty()) {
                binding.librarySectionHeader.visibility = View.VISIBLE
                binding.librarySectionHeader.text = getString(R.string.action_search)
                val searchable = allTracks + cloudTracks
                val matched = searchable.filter { matchesTokens(it, queryTokens) } + youtubeTracks
                lastSearchResults = matched
                submitTrackCards(matched)
                return
            }
        }

        val drilled = drillTracks
        if (drilled != null) {
            binding.librarySectionHeader.visibility = View.VISIBLE
            binding.librarySectionHeader.text = drillTitle ?: currentSection.titleResName
            submitTrackCards(drilled)
            return
        }

        binding.librarySectionHeader.visibility =
            if (currentSection == LibrarySection.HOME) View.GONE else View.VISIBLE
        binding.librarySectionHeader.text = when (currentSection) {
            LibrarySection.HOME -> getString(R.string.section_home)
            LibrarySection.PLAYLISTS -> getString(R.string.section_playlists)
            LibrarySection.ARTISTS -> getString(R.string.section_artists)
            LibrarySection.ALBUMS -> getString(R.string.section_albums)
            LibrarySection.SONGS -> getString(R.string.section_songs)
            LibrarySection.FOLDERS -> getString(R.string.section_folders)
            LibrarySection.CLOUD -> getString(R.string.section_cloud)
        }

        val entries: List<LibraryListEntry> = when (currentSection) {
            LibrarySection.HOME -> buildLandingEntries(app)
            LibrarySection.SONGS -> allTracks.map { it.toCardItem("song") }
            LibrarySection.ALBUMS -> {
                repository.groupAlbums(allTracks).map { album ->
                    LibraryCardItem(
                        stableId = "album_${album.id}",
                        title = album.title,
                        subtitle = "${album.artist} • ${album.trackCount} tracks",
                        artworkUri = album.artworkUri,
                        payload = album,
                    )
                }
            }
            LibrarySection.ARTISTS -> {
                repository.groupArtists(allTracks).map { artist ->
                    LibraryCardItem(
                        stableId = "artist_${artist.name}",
                        title = artist.name,
                        subtitle = "${artist.albumCount} albums • ${artist.trackCount} tracks",
                        artworkUri = artist.artworkUri,
                        payload = artist,
                    )
                }
            }
            LibrarySection.FOLDERS -> {
                repository.groupFolders(allTracks).map { folder ->
                    LibraryCardItem(
                        stableId = "folder_${folder.path}",
                        title = folder.name,
                        subtitle = "${folder.trackCount} tracks • ${folder.path}",
                        payload = folder,
                    )
                }
            }
            LibrarySection.PLAYLISTS -> {
                val createCard = LibraryCardItem(
                    stableId = "create_playlist_action",
                    title = "+ Create new playlist",
                    subtitle = "Create a custom playlist",
                    payload = CREATE_PLAYLIST_ACTION,
                )
                val playlistCards = app.preferences.playlists.map { pl ->
                    val count = when (pl.id) {
                        "recently_added" -> minOf(25, allTracks.size)
                        "favorites" -> app.preferences.favoriteTrackIds.size
                        else -> pl.trackIds.size
                    }
                    val isCustom = pl.id != "favorites" && pl.id != "recently_added"
                    LibraryCardItem(
                        stableId = "playlist_${pl.id}",
                        title = pl.name,
                        subtitle = "$count tracks",
                        showMoreButton = isCustom,
                        payload = pl,
                    )
                }
                listOf(createCard) + playlistCards
            }
            LibrarySection.CLOUD -> {
                cloudTracks.map { it.toCardItem("cloud") }
            }
        }

        binding.libraryEmptyView.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(entries)
    }

    private fun buildLandingEntries(app: WalkmanApp): List<LibraryListEntry> {
        val entries = mutableListOf<LibraryListEntry>()
        val combined = allTracks + cloudTracks
        val trackMap = combined.associateBy { it.id }
        val pbState = app.playbackController.state.value

        // Banner trên cùng (Play queue + nút OPEN giống ảnh 2)
        entries.add(LibraryBannerItem(title = "Play queue"))
        val queueOrTop = pbState.queue.ifEmpty { combined }.take(3)
        if (queueOrTop.isNotEmpty()) {
            entries.add(
                LibraryGridRowItem(
                    stableId = "grid_queue",
                    tracks = queueOrTop,
                    activeTrackId = pbState.currentTrack?.id,
                    isPlaying = pbState.isPlaying,
                )
            )
        }

        val recentTracks = app.preferences.recentlyPlayedIds.mapNotNull { trackMap[it] }
        if (recentTracks.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_recent", "Recently played"))
            entries.add(
                LibraryGridRowItem(
                    stableId = "grid_recent",
                    tracks = recentTracks.take(3),
                    activeTrackId = pbState.currentTrack?.id,
                    isPlaying = pbState.isPlaying,
                )
            )
            entries.add(LibraryShowMoreItem("more_recent", TAG_RECENT))
        }

        val newlyAdded = combined.sortedByDescending { it.dateAddedSec }
        if (newlyAdded.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_new", "Newly added"))
            entries.add(
                LibraryGridRowItem(
                    stableId = "grid_new",
                    tracks = newlyAdded.take(3),
                    activeTrackId = pbState.currentTrack?.id,
                    isPlaying = pbState.isPlaying,
                )
            )
            entries.add(LibraryShowMoreItem("more_new", TAG_NEW))
        }

        if (combined.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_all", "All songs"))
            combined.take(6).chunked(3).forEachIndexed { idx, rowTracks ->
                entries.add(
                    LibraryGridRowItem(
                        stableId = "grid_all_$idx",
                        tracks = rowTracks,
                        activeTrackId = pbState.currentTrack?.id,
                        isPlaying = pbState.isPlaying,
                    )
                )
            }
            entries.add(LibraryShowMoreItem("more_all", TAG_ALL_SONGS))
        }
        return entries
    }

    private fun handleHeaderSeeAllClick(header: LibraryHeaderItem) {
        header.actionTag?.let(::handleShowMoreAction)
    }

    private fun handleShowMoreAction(actionTag: String) {
        val app = requireActivity().application as WalkmanApp
        val combined = allTracks + cloudTracks
        val trackMap = combined.associateBy { it.id }
        when (actionTag) {
            TAG_RECENT -> openDrill("Recently played", app.preferences.recentlyPlayedIds.mapNotNull { trackMap[it] })
            TAG_NEW -> openDrill("Newly added", combined.sortedByDescending { it.dateAddedSec }.take(30))
            TAG_FAV -> openDrill("Favorites", combined.filter { it.id in app.preferences.favoriteTrackIds })
            TAG_ALL_SONGS -> setSection(LibrarySection.SONGS)
        }
    }

    private fun openDrill(title: String, tracks: List<Track>) {
        drillTracks = tracks
        drillTitle = title
        onDrillStateChanged?.invoke(true)
        renderList()
    }

    private fun submitTrackCards(tracks: List<Track>) {
        val items = tracks.map { it.toCardItem("list") }
        binding.libraryEmptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(items)
    }

    private fun handleItemClick(item: LibraryCardItem) {
        val app = requireActivity().application as WalkmanApp
        when (val data = item.payload) {
            CREATE_PLAYLIST_ACTION -> {
                TrackActionsHelper.showCreatePlaylistDialog(requireContext()) { renderList() }
            }
            is Track -> {
                val queue = when {
                    activeQuery.isNotEmpty() -> lastSearchResults.ifEmpty { allTracks + cloudTracks }
                    drillTracks != null -> drillTracks!!
                    currentSection == LibrarySection.CLOUD -> cloudTracks
                    data.source == TrackSource.GOOGLE_DRIVE -> cloudTracks
                    else -> allTracks
                }
                val idx = queue.indexOfFirst { it.id == data.id }.coerceAtLeast(0)
                app.playbackController.playQueue(queue, idx)
            }
            is Album -> openDrill(data.title, allTracks.filter { it.albumId == data.id })
            is Artist -> openDrill(data.name, allTracks.filter { it.artist == data.name })
            is FolderBucket -> openDrill(data.name, data.tracks)
            is Playlist -> {
                val tracks = when (data.id) {
                    "recently_added" -> allTracks.sortedByDescending { it.dateAddedSec }.take(25)
                    "favorites" -> allTracks.filter { it.id in app.preferences.favoriteTrackIds }
                    else -> allTracks.filter { it.id in data.trackIds }
                }
                openDrill(data.name, tracks)
            }
        }
    }

    private fun handleMoreClick(item: LibraryCardItem) {
        val app = requireActivity().application as WalkmanApp
        when (val data = item.payload) {
            is Track -> TrackActionsHelper.showTrackOptions(requireContext(), data) { renderList() }
            is Playlist -> {
                AlertDialog.Builder(requireContext())
                    .setTitle(data.name)
                    .setItems(arrayOf("Delete playlist")) { _, _ ->
                        app.preferences.deletePlaylist(data.id)
                        renderList()
                    }
                    .show()
            }
        }
    }

    private fun Track.toCardItem(prefix: String): LibraryCardItem {
        val sourceText = when (source) {
            TrackSource.GOOGLE_DRIVE -> "Google Drive"
            TrackSource.YOUTUBE -> "YouTube"
            TrackSource.LOCAL -> album
        }
        return LibraryCardItem(
            stableId = "${prefix}_track_$id",
            title = title,
            subtitle = "$artist • $sourceText",
            artworkUri = artworkUri,
            source = source,
            showMoreButton = true,
            payload = this,
        )
    }

    private fun normalizeForSearch(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
            .lowercase(Locale.ROOT)
    }

    private fun matchesTokens(track: Track, queryTokens: List<String>): Boolean {
        val haystack = normalizeForSearch(
            "${track.title} ${track.artist} ${track.album} ${track.originalTitle}"
        )
        return queryTokens.all { token -> haystack.contains(token) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val CREATE_PLAYLIST_ACTION = "create_playlist_action"
        private const val TAG_RECENT = "see_recent"
        private const val TAG_NEW = "see_new"
        private const val TAG_FAV = "see_fav"
        private const val TAG_ALL_SONGS = "see_all_songs"
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
