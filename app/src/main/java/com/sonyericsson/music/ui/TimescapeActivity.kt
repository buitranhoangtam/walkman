package com.sonyericsson.music.ui

import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load
import coil.transform.CircleCropTransformation
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.data.TimescapeAddedItem
import com.sonyericsson.music.data.TimescapeListenEvent
import com.sonyericsson.music.data.TimescapeRepository
import com.sonyericsson.music.databinding.ActivityTimescapeBinding
import com.sonyericsson.music.databinding.ItemTimescapeRowBinding
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.ui.chrome.XperiaPhotoTiltHelper
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper
import com.sonyericsson.ui.XperiaChrome
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class TimescapeActivity : AppCompatActivity() {

    private data class TimescapeDisplayRow(
        val id: String,
        val title: String,
        val subtitle: String,
        val isCloud: Boolean,
        val track: Track,
    )

    private lateinit var binding: ActivityTimescapeBinding
    private val baseMonthCal = Calendar.getInstance()
    private val photoTiltHelper = XperiaPhotoTiltHelper()
    private val calendarAdapter by lazy { CalendarMonthPagerAdapter() }
    private var selectedDateKey: String = TimescapeRepository.formatDateKey(System.currentTimeMillis())
    private var showAddedTab = false

    private var listenedByDate: Map<String, List<TimescapeListenEvent>> = emptyMap()
    private var addedByDate: Map<String, List<TimescapeAddedItem>> = emptyMap()

    private val rowAdapter by lazy {
        TimescapeRowAdapter { row ->
            val app = application as WalkmanApp
            app.playbackController.playQueue(listOf(row.track), 0)
            finish()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (binding.timescapeCalendarPager.width > 0) {
            val loc = IntArray(2)
            binding.timescapeCalendarPager.getLocationInWindow(loc)
            photoTiltHelper.onTouchEvent(
                ev = ev,
                centerX = loc[0] + binding.timescapeCalendarPager.width * 0.5f,
                centerY = loc[1] + binding.timescapeCalendarPager.height * 0.5f,
            )
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        binding = ActivityTimescapeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        TimescapeRepository.ensureInitialized(this)
        binding.timescapeRecyclerView.adapter = rowAdapter

        setupBottomBar()
        setupMonthHeader()
        setupTabs()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TimescapeRepository.eventsFlow.collectLatest { events ->
                    listenedByDate = events.groupBy { it.dateKey }
                    renderCalendar()
                    renderSelectedDay()
                }
            }
        }

        lifecycleScope.launch {
            addedByDate = TimescapeRepository.loadAddedSongsByDate(applicationContext)
            renderCalendar()
            renderSelectedDay()
        }

        lifecycleScope.launch {
            TimescapeRepository.syncWithGoogleDrive(applicationContext)
        }
    }

    private fun setupBottomBar() {
        val pillTint = Color.rgb(37, 39, 43)
        val tealTint = ContextCompat.getColor(this, R.color.walkman_accent_teal_pill)
        val pillRadius = resources.getDimension(com.sonyericsson.ui.R.dimen.xperia_ui_pill_radius)
        val circleRadius = resources.getDimension(com.sonyericsson.ui.R.dimen.xperia_ui_hamburger_radius)
        val density = resources.displayMetrics.density

        XperiaChrome.initializeGlass(binding.timescapeBackGlass, binding.timescapeSyncGlass)
        XperiaChrome.initializeGlass(binding.timescapePillGlass, binding.timescapeSyncGlass)

        binding.timescapeBackShadow.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = circleRadius
            setColor(pillTint)
        }
        binding.timescapePillShadow.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillRadius
            setColor(pillTint)
        }
        binding.timescapeSyncShadow.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = circleRadius
            setColor(tealTint)
        }

        listOf(binding.timescapeBackGlass, binding.timescapePillGlass).forEach { glass ->
            glass.apply {
                backdropSource = binding.timescapeScrollView
                enableAdaptiveTint = false
                glassTint = ColorUtils.setAlphaComponent(pillTint, 184)
                blurAmount = 0.30f
                enableChromaticDispersion = true
            }
        }

        binding.timescapeSyncGlass.apply {
            backdropSource = binding.timescapeScrollView
            enableAdaptiveTint = false
            glassTint = ColorUtils.setAlphaComponent(tealTint, 196)
            blurAmount = 0.30f
            enableChromaticDispersion = true
        }

        binding.timescapeBackGlass.setOnClickListener { finish() }
        binding.timescapeSyncGlass.setOnClickListener {
            Toast.makeText(this, "Syncing Timescape...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val ok = TimescapeRepository.syncWithGoogleDrive(applicationContext)
                val msg = if (ok) "Timescape synced with Google Drive" else "Saved locally (Drive not connected)"
                Toast.makeText(this@TimescapeActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        val baseBottom = resources.getDimensionPixelSize(R.dimen.walkman_chrome_bottom_margin)
        ViewCompat.setOnApplyWindowInsetsListener(binding.timescapeRoot) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.timescapeScrollView.updatePadding(
                top = insets.top + (8 * density).toInt(),
                bottom = insets.bottom + (96 * density).toInt(),
                left = insets.left,
                right = insets.right,
            )
            val barParams = binding.timescapeFloatingBar.layoutParams as ViewGroup.MarginLayoutParams
            barParams.bottomMargin = insets.bottom + baseBottom
            binding.timescapeFloatingBar.layoutParams = barParams
            windowInsets
        }
    }

    private fun setupMonthHeader() {
        val density = resources.displayMetrics.density
        binding.timescapeMonthBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f * density
            setColor(Color.argb(60, 51, 201, 220))
        }

        binding.timescapeCalendarPager.adapter = calendarAdapter
        binding.timescapeCalendarPager.offscreenPageLimit = 1
        photoTiltHelper.attachTo(binding.timescapeCalendarPager)
        binding.timescapeCalendarPager.setCurrentItem(BASE_MONTH_INDEX, false)
        updateMonthTitleForPosition(BASE_MONTH_INDEX)

        binding.timescapeCalendarPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateMonthTitleForPosition(position)
            }
        })

        binding.timescapePrevMonth.setOnClickListener {
            val cur = binding.timescapeCalendarPager.currentItem
            if (cur > 0) binding.timescapeCalendarPager.setCurrentItem(cur - 1, true)
        }
        binding.timescapeNextMonth.setOnClickListener {
            val cur = binding.timescapeCalendarPager.currentItem
            if (cur < TOTAL_MONTHS - 1) binding.timescapeCalendarPager.setCurrentItem(cur + 1, true)
        }
    }

    private fun monthForPosition(position: Int): Calendar =
        (baseMonthCal.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, position - BASE_MONTH_INDEX)
        }

    private fun updateMonthTitleForPosition(position: Int) {
        val monthFormat = SimpleDateFormat("MMM yyyy", Locale.US)
        binding.timescapeMonthTitle.text = monthFormat.format(monthForPosition(position).time)
    }

    private fun setupTabs() {
        binding.timescapeModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            showAddedTab = (checkedId == R.id.timescapeTabAdded)
            renderSelectedDay()
        }
    }

    private fun renderCalendar() {
        calendarAdapter.notifyDataSetChanged()
    }

    private inner class CalendarMonthPagerAdapter :
        RecyclerView.Adapter<CalendarMonthPagerAdapter.MonthHolder>() {

        inner class MonthHolder(val grid: GridLayout) : RecyclerView.ViewHolder(grid)

        override fun getItemCount(): Int = TOTAL_MONTHS

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MonthHolder {
            val grid = GridLayout(parent.context).apply {
                columnCount = 7
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            return MonthHolder(grid)
        }

        override fun onBindViewHolder(holder: MonthHolder, position: Int) {
            bindMonthGrid(holder.grid, monthForPosition(position))
        }
    }

    private fun bindMonthGrid(grid: GridLayout, cal: Calendar) {
        val firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK) - 1
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH)

        val density = resources.displayMetrics.density
        val cellHeight = (46 * density).toInt()
        val dotSize = (5 * density).toInt()
        val cyanColor = ContextCompat.getColor(this, R.color.walkman_accent_cyan)
        val fgColor = ContextCompat.getColor(this, R.color.walkman_text_primary)

        grid.removeAllViews()

        for (i in 0 until firstDayOfWeek) {
            val spacer = View(this)
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = cellHeight
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            }
            grid.addView(spacer, lp)
        }

        for (day in 1..daysInMonth) {
            val dayKey = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
            val isSelected = (dayKey == selectedDateKey)
            val hasListened = !listenedByDate[dayKey].isNullOrEmpty()
            val hasAdded = !addedByDate[dayKey].isNullOrEmpty()

            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                if (isSelected) {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 12f * density
                        setColor(ColorUtils.setAlphaComponent(cyanColor, 72))
                    }
                }
                setOnClickListener {
                    selectedDateKey = dayKey
                    renderCalendar()
                    renderSelectedDay()
                }
            }

            val dayTv = TextView(this).apply {
                text = day.toString()
                textSize = 14f
                setTextColor(if (isSelected) cyanColor else fgColor)
                gravity = Gravity.CENTER
            }
            cell.addView(dayTv)

            val dotsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (8 * density).toInt(),
                )
            }
            if (hasListened) {
                dotsRow.addView(makeDot(dotSize, cyanColor, density))
            }
            if (hasAdded) {
                dotsRow.addView(makeDot(dotSize, Color.rgb(245, 158, 11), density))
            }
            cell.addView(dotsRow)

            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = cellHeight
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            }
            grid.addView(cell, lp)
        }
    }

    private fun makeDot(sizePx: Int, color: Int, density: Float): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
            marginStart = (1.5f * density).toInt()
            marginEnd = (1.5f * density).toInt()
        }
    }

    private fun renderSelectedDay() {
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(selectedDateKey)
        }.getOrNull()
        binding.timescapeSelectedDateTitle.text = if (parsed != null) {
            SimpleDateFormat("MMMM d, yyyy", Locale.US).format(parsed)
        } else {
            selectedDateKey
        }

        if (!showAddedTab) {
            val list = listenedByDate[selectedDateKey].orEmpty()
            val totalMs = list.sumOf { it.durationListenedMs }
            binding.timescapeSelectedSummary.text = "${list.size} tracks • ${formatDuration(totalMs)} listened"

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
            val rows = list.map { ev ->
                val timeStr = timeFmt.format(Date(ev.startedAtMs))
                val durStr = formatDuration(ev.durationListenedMs)
                val artistPart = ev.artist.ifBlank { if (ev.source == "gdrive") "Google Drive" else "Local" }
                TimescapeDisplayRow(
                    id = ev.id,
                    title = ev.title,
                    subtitle = "$artistPart • $timeStr ($durStr)",
                    isCloud = (ev.source == "gdrive"),
                    track = TimescapeRepository.toPlayableTrack(ev),
                )
            }
            rowAdapter.submitList(rows)
            binding.timescapeEmptyText.isVisible = rows.isEmpty()
            binding.timescapeRecyclerView.isVisible = rows.isNotEmpty()
        } else {
            val list = addedByDate[selectedDateKey].orEmpty()
            binding.timescapeSelectedSummary.text = "${list.size} songs added"

            val rows = list.mapIndexed { idx, item ->
                val isCloud = item.track.source == com.sonyericsson.music.model.TrackSource.GOOGLE_DRIVE
                val sourceLabel = if (isCloud) "Google Drive" else "Added to device"
                val artist = item.track.artist.ifBlank { sourceLabel }
                TimescapeDisplayRow(
                    id = "${item.track.id}_$idx",
                    title = item.track.title,
                    subtitle = "$artist • $sourceLabel",
                    isCloud = isCloud,
                    track = item.track,
                )
            }
            rowAdapter.submitList(rows)
            binding.timescapeEmptyText.isVisible = rows.isEmpty()
            binding.timescapeRecyclerView.isVisible = rows.isNotEmpty()
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0 -> "${hours}h ${mins}m"
            mins > 0 -> "${mins}m ${secs}s"
            else -> "${secs}s"
        }
    }

    private class TimescapeRowAdapter(
        private val onRowClick: (TimescapeDisplayRow) -> Unit,
    ) : ListAdapter<TimescapeDisplayRow, TimescapeRowAdapter.Holder>(DIFF) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemTimescapeRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(b)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(getItem(position), onRowClick)
        }

        class Holder(private val binding: ItemTimescapeRowBinding) : RecyclerView.ViewHolder(binding.root) {
            init {
                binding.timescapeRowArt.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                binding.timescapeRowArt.clipToOutline = true
            }

            fun bind(row: TimescapeDisplayRow, onRowClick: (TimescapeDisplayRow) -> Unit) {
                binding.timescapeRowTitle.text = row.title
                binding.timescapeRowSubtitle.text = row.subtitle
                binding.timescapeRowBadge.setImageResource(
                    if (row.isCloud) R.drawable.ic_cloud else R.drawable.ic_music_note
                )

                val fallbackSize = (46 * binding.root.resources.displayMetrics.density).toInt().coerceAtLeast(192)
                val gaw = SquareGawArtworkHelper.generateSquareArtwork(row.title, fallbackSize)
                val fallback = BitmapDrawable(binding.root.resources, gaw)
                if (row.track.artworkUri != null) {
                    binding.timescapeRowArt.load(row.track.artworkUri) {
                        placeholder(fallback)
                        error(fallback)
                        transformations(CircleCropTransformation())
                    }
                } else {
                    binding.timescapeRowArt.setImageDrawable(fallback)
                }

                binding.root.setOnClickListener { onRowClick(row) }
            }
        }

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<TimescapeDisplayRow>() {
                override fun areItemsTheSame(a: TimescapeDisplayRow, b: TimescapeDisplayRow) = a.id == b.id
                override fun areContentsTheSame(a: TimescapeDisplayRow, b: TimescapeDisplayRow) = a == b
            }
        }
    }

    companion object {
        private const val TOTAL_MONTHS = 61
        private const val BASE_MONTH_INDEX = 36
    }
}
