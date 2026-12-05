package com.sonyericsson.music.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.ActivityMainBinding
import com.sonyericsson.music.model.LibrarySection
import com.sonyericsson.music.ui.chrome.ChromeMode
import com.sonyericsson.music.ui.chrome.WalkmanFloatingChromeController
import com.sonyericsson.music.ui.library.LibraryFragment
import com.sonyericsson.music.ui.player.EqualizerFragment
import com.sonyericsson.music.ui.player.NowPlayingFragment
import com.sonyericsson.music.ui.player.VisualizerFragment
import com.sonyericsson.ui.XperiaDrawer
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var chromeController: WalkmanFloatingChromeController
    private lateinit var drawerAdapter: DrawerNavAdapter

    private val libraryFragment = LibraryFragment()
    private var isLibraryDrilled = false
    private var lastTopInset = 0

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.any { it }) {
            libraryFragment.reloadLibrary()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupWindowInsets()
        setupPersistentChrome()
        setupDrawer()

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.main_content_container, libraryFragment, TAG_LIBRARY)
                .commit()
        }

        libraryFragment.onDrillStateChanged = { drilled ->
            isLibraryDrilled = drilled
            updateChromeBackMode()
        }
        libraryFragment.onSectionChanged = {
            updateChromeBackMode()
        }

        supportFragmentManager.addOnBackStackChangedListener {
            updateChromeBackMode()
        }

        updateChromeBackMode()
        observePlaybackState()
        setupBackNavigation()
        requestAudioPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
        if (libraryFragment.isAdded && current is LibraryFragment) {
            libraryFragment.reloadLibrary()
        }
    }

    private fun setupWindowInsets() {
        val baseChromeBottom = resources.getDimensionPixelSize(R.dimen.walkman_chrome_bottom_margin)
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            lastTopInset = sysBars.top
            val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
            val fullBleed = current is NowPlayingFragment ||
                current is VisualizerFragment ||
                (current is LibraryFragment && libraryFragment.isHomeOverview())
            binding.mainContentContainer.updatePadding(
                top = if (fullBleed) 0 else lastTopInset
            )

            val chromeParams = binding.floatingChrome.floatingChromeRow.layoutParams
                as android.view.ViewGroup.MarginLayoutParams
            chromeParams.bottomMargin = maxOf(sysBars.bottom, ime.bottom) + baseChromeBottom
            binding.floatingChrome.floatingChromeRow.layoutParams = chromeParams
            insets
        }
    }

    private fun setupPersistentChrome() {
        val app = application as WalkmanApp
        chromeController = WalkmanFloatingChromeController(
            binding = binding.floatingChrome,
            backdropSource = binding.mainBackdropSource,
            onHamburgerOrBackClick = { handleLeftCircleClick() },
            onMiniPlayerClick = { openNowPlaying() },
            onPlayPauseClick = { app.playbackController.togglePlayPause() },
            onNextClick = {
                (supportFragmentManager.findFragmentById(R.id.main_content_container) as? NowPlayingFragment)
                    ?.markNextTransitionDirection(1)
                app.playbackController.next()
            },
            onPrevClick = {
                (supportFragmentManager.findFragmentById(R.id.main_content_container) as? NowPlayingFragment)
                    ?.markNextTransitionDirection(-1)
                app.playbackController.previous()
            },
            onShuffleClick = { app.playbackController.toggleShuffle() },
            onRepeatClick = { app.playbackController.cycleRepeatMode() },
            onSearchQueryChanged = { query -> libraryFragment.setSearchQuery(query) },
            onSearchStateChanged = { /* LibraryFragment automatically filters on query */ },
        )
    }

    private fun setupDrawer() {
        val surface = ContextCompat.getColor(this, R.color.walkman_bg_canvas)
        val foreground = ContextCompat.getColor(this, R.color.walkman_text_primary)
        XperiaDrawer.bind(
            drawer = binding.drawerLayout,
            panel = binding.drawerPanel,
            navigation = binding.drawerNavigationView,
            source = binding.mainBackdropSource,
            leadingIcon = binding.floatingChrome.leftCircleIcon,
            surface = surface,
            foreground = foreground,
            title = getString(R.string.app_name),
            closeDescription = getString(R.string.drawer_close),
        )

        val menuItems = listOf(
            DrawerMenuItem("home", getString(R.string.section_home), R.drawable.ic_home),
            DrawerMenuItem("playlists", getString(R.string.section_playlists), R.drawable.ic_playlist),
            DrawerMenuItem("artists", getString(R.string.section_artists), R.drawable.ic_artist),
            DrawerMenuItem("albums", getString(R.string.section_albums), R.drawable.ic_album),
            DrawerMenuItem("songs", getString(R.string.section_songs), R.drawable.ic_music_note),
            DrawerMenuItem("folders", getString(R.string.section_folders), R.drawable.ic_folder),
            DrawerMenuItem("cloud", getString(R.string.section_cloud), R.drawable.ic_cloud),
            DrawerMenuItem("timescape", getString(R.string.section_timescape), R.drawable.ic_timescape),
            DrawerMenuItem("nearby", getString(R.string.section_nearby), R.drawable.ic_nearby_playing),
            DrawerMenuItem("eq", getString(R.string.section_equalizer), R.drawable.ic_equalizer),
            DrawerMenuItem("settings", getString(R.string.section_settings), R.drawable.ic_settings),
        )

        drawerAdapter = DrawerNavAdapter(menuItems, "home") { item ->
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            onDrawerItemSelected(item.id)
        }
        binding.drawerMenuList.layoutManager = LinearLayoutManager(this)
        binding.drawerMenuList.adapter = drawerAdapter
    }

    private fun onDrawerItemSelected(id: String) {
        when (id) {
            "home" -> switchToSection(LibrarySection.HOME, id)
            "playlists" -> switchToSection(LibrarySection.PLAYLISTS, id)
            "artists" -> switchToSection(LibrarySection.ARTISTS, id)
            "albums" -> switchToSection(LibrarySection.ALBUMS, id)
            "songs" -> switchToSection(LibrarySection.SONGS, id)
            "folders" -> switchToSection(LibrarySection.FOLDERS, id)
            "cloud" -> switchToSection(LibrarySection.CLOUD, id)
            "timescape" -> startActivity(Intent(this, TimescapeActivity::class.java))
            "nearby" -> startActivity(Intent(this, NearbyPlayingActivity::class.java))
            "eq" -> openEqualizer()
            "settings" -> startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun switchToSection(section: LibrarySection, menuId: String) {
        drawerAdapter.setSelected(menuId)
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        libraryFragment.setSection(section)
        updateChromeBackMode()
    }

    private fun openNowPlaying() {
        val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
        if (current is NowPlayingFragment) return

        val miniArtLoc = IntArray(2)
        binding.floatingChrome.miniPlayerArt.getLocationInWindow(miniArtLoc)
        val fragment = NowPlayingFragment().apply {
            onOpenEqualizer = { openEqualizer() }
            onOpenVisualizer = { openVisualizer() }
            onDragShrinkProgress = { progress ->
                chromeController.updateDragToMiniProgress(progress)
            }
            onStartShrinkDismiss = {
                chromeController.setBackMode(isLibraryDrilled)
                chromeController.setMode(ChromeMode.MINI_PLAYER)
            }
            onArtworkPaletteColor = { dominant ->
                chromeController.setNowPlayingAccentColor(dominant)
            }
            onUnifiedCardModeChanged = { unified ->
                chromeController.setUnifiedCardMode(unified)
            }
            arguments = Bundle().apply {
                putInt(NowPlayingFragment.ARG_ORIGIN_X, miniArtLoc[0] + binding.floatingChrome.miniPlayerArt.width / 2)
                putInt(NowPlayingFragment.ARG_ORIGIN_Y, miniArtLoc[1] + binding.floatingChrome.miniPlayerArt.height / 2)
                putInt(NowPlayingFragment.ARG_ORIGIN_SIZE, binding.floatingChrome.miniPlayerArt.width)
            }
        }
        supportFragmentManager.beginTransaction()
            .add(R.id.main_content_container, fragment, TAG_NOW_PLAYING)
            .addToBackStack(TAG_NOW_PLAYING)
            .commit()
    }

    private fun openEqualizer() {
        val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
        if (current is EqualizerFragment) return
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.xperia_timescape_enter,
                R.anim.xperia_timescape_exit,
                R.anim.xperia_timescape_enter,
                R.anim.xperia_timescape_exit,
            )
            .add(R.id.main_content_container, EqualizerFragment(), TAG_EQUALIZER)
            .addToBackStack(TAG_EQUALIZER)
            .commit()
    }

    private fun openVisualizer() {
        val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
        if (current is VisualizerFragment) return
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.xperia_timescape_enter,
                R.anim.xperia_timescape_exit,
                R.anim.xperia_timescape_enter,
                R.anim.xperia_timescape_exit,
            )
            .add(R.id.main_content_container, VisualizerFragment(), TAG_VISUALIZER)
            .addToBackStack(TAG_VISUALIZER)
            .commit()
    }

    private fun handleLeftCircleClick() {
        if (chromeController.isBackMode) {
            onBackPressedDispatcher.onBackPressed()
        } else {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }
    }

    private fun updateChromeBackMode() {
        val hasBackStack = supportFragmentManager.backStackEntryCount > 0
        val current = supportFragmentManager.findFragmentById(R.id.main_content_container)
        val inSubScreen = hasBackStack || (current != null && current !is LibraryFragment)
        chromeController.setBackMode(inSubScreen || isLibraryDrilled)

        if (!chromeController.isSearchExpanded) {
            chromeController.setMode(
                if (current is NowPlayingFragment || current is VisualizerFragment) {
                    ChromeMode.NOW_PLAYING
                } else {
                    ChromeMode.MINI_PLAYER
                }
            )
        }
        val fullBleed = current is NowPlayingFragment ||
            current is VisualizerFragment ||
            ((current == null || current is LibraryFragment) && libraryFragment.isHomeOverview())
        binding.mainContentContainer.updatePadding(
            top = if (fullBleed) 0 else lastTopInset
        )
    }

    private fun observePlaybackState() {
        val controller = (application as WalkmanApp).playbackController
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    chromeController.bindPlaybackState(state)
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    chromeController.isSearchExpanded -> chromeController.setSearchExpanded(false)
                    binding.drawerLayout.isDrawerOpen(GravityCompat.START) ->
                        binding.drawerLayout.closeDrawer(GravityCompat.START)
                    supportFragmentManager.backStackEntryCount > 0 -> {
                        val top = supportFragmentManager.findFragmentById(R.id.main_content_container)
                        if (top is NowPlayingFragment) {
                            top.triggerShrinkDismiss()
                        } else {
                            supportFragmentManager.popBackStack()
                        }
                    }
                    libraryFragment.navigateBackFromDrill() -> updateChromeBackMode()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun requestAudioPermissionIfNeeded() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    companion object {
        private const val TAG_LIBRARY = "library"
        private const val TAG_NOW_PLAYING = "now_playing"
        private const val TAG_EQUALIZER = "equalizer"
        private const val TAG_VISUALIZER = "visualizer"
    }
}
