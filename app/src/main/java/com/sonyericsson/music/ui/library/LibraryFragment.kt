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
import com.sonyericsson.music.databinding.FragmentLibraryBinding
import com.sonyericsson.music.model.Album
import com.sonyericsson.music.model.Artist
import com.sonyericsson.music.model.FolderBucket
import com.sonyericsson.music.model.LibrarySection
import com.sonyericsson.music.model.Playlist
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import kotlinx.coroutines.launch

class LibraryFragment : Fragment() {
    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var repository: MediaStoreRepository
    private lateinit var cloudRepository: GoogleDriveMusicRepository
    private lateinit var adapter: LibraryAdapter

    private var allTracks: List<Track> = emptyList()
    private var cloudTracks: List<Track> = emptyList()
    private var currentSection: LibrarySection = LibrarySection.HOME
    private var activeQuery: String = ""
    private var drillTracks: List<Track>? = null
    private var drillTitle: String? = null

    var onDrillStateChanged: ((Boolean) -> Unit)? = null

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
        )
        binding.libraryRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.libraryRecyclerView.adapter = adapter
        reloadLibrary()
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
        renderList()
    }

    fun setSearchQuery(query: String) {
        activeQuery = query.trim()
        renderList()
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
        val query = activeQuery.lowercase()

        if (query.isNotEmpty()) {
            binding.librarySectionHeader.text = getString(R.string.action_search)
            val searchable = allTracks + cloudTracks
            val matched = searchable.filter {
                it.title.lowercase().contains(query) ||
                    it.artist.lowercase().contains(query) ||
                    it.album.lowercase().contains(query)
            }
            submitTrackCards(matched)
            return
        }

        val drilled = drillTracks
        if (drilled != null) {
            binding.librarySectionHeader.text = drillTitle ?: currentSection.titleResName
            submitTrackCards(drilled)
            return
        }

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
        val trackMap = allTracks.associateBy { it.id }

        val recentTracks = app.preferences.recentlyPlayedIds.mapNotNull { trackMap[it] }
        if (recentTracks.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_recent", "Recently played", TAG_RECENT))
            recentTracks.take(4).forEach { entries.add(it.toCardItem("recent")) }
        }

        val newlyAdded = allTracks.sortedByDescending { it.dateAddedSec }
        if (newlyAdded.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_new", "Newly added", TAG_NEW))
            newlyAdded.take(4).forEach { entries.add(it.toCardItem("new")) }
        }

        val favTracks = allTracks.filter { it.id in app.preferences.favoriteTrackIds }
        if (favTracks.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_fav", "Favorites", TAG_FAV))
            favTracks.take(4).forEach { entries.add(it.toCardItem("fav")) }
        }

        if (allTracks.isNotEmpty()) {
            entries.add(LibraryHeaderItem("hdr_all", "All songs", TAG_ALL_SONGS))
            allTracks.take(15).forEach { entries.add(it.toCardItem("home_all")) }
        }
        return entries
    }

    private fun handleHeaderSeeAllClick(header: LibraryHeaderItem) {
        val app = requireActivity().application as WalkmanApp
        val trackMap = allTracks.associateBy { it.id }
        when (header.actionTag) {
            TAG_RECENT -> openDrill("Recently played", app.preferences.recentlyPlayedIds.mapNotNull { trackMap[it] })
            TAG_NEW -> openDrill("Newly added", allTracks.sortedByDescending { it.dateAddedSec }.take(30))
            TAG_FAV -> openDrill("Favorites", allTracks.filter { it.id in app.preferences.favoriteTrackIds })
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
                    activeQuery.isNotEmpty() -> allTracks + cloudTracks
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
        val sourceText = if (source == TrackSource.GOOGLE_DRIVE) "Google Drive" else album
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
    }
}
