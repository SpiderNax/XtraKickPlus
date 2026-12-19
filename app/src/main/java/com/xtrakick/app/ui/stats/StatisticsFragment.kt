package com.xtrakick.app.ui.stats

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import coil3.load
import coil3.request.error
import coil3.request.placeholder
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xtrakick.app.R
import com.xtrakick.app.databinding.FragmentStatisticsBinding
import com.xtrakick.app.databinding.ItemStatsRankedRowBinding
import com.xtrakick.app.ui.main.MainActivity
import com.xtrakick.app.util.isTvDevice
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class StatisticsFragment : Fragment(R.layout.fragment_statistics) {

    private var _binding: FragmentStatisticsBinding? = null
    private val binding get() = _binding!!

    // 0 = 7 days, 1 = 30 days, 2 = All time
    private var selectedPeriodIndex: Int = 1

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentStatisticsBinding.bind(view)

        val isTv = requireContext().isTvDevice()
        val isWide = isTv || resources.configuration.screenWidthDp >= 720

        configureResponsiveLayout(isTv, isWide)

        if (!isTv) {
            ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                binding.toolbar.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    topMargin = insets.top
                }
                WindowInsetsCompat.CONSUMED
            }
            binding.toolbar.setNavigationOnClickListener {
                findNavController().navigateUp()
            }
        }

        setupPeriodChips(isTv)
        renderStats()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                WatchStats.changes.collect {
                    renderStats()
                }
            }
        }
    }

    private fun configureResponsiveLayout(isTv: Boolean, isWide: Boolean) {
        binding.toolbar.isVisible = !isTv
        binding.tvTitleRow.isVisible = isTv
        binding.mobileSinceSubtitle.isVisible = !isTv

        val density = resources.displayMetrics.density
        val gapPx = (12f * density).toInt()

        if (isWide) {
            binding.kpiOuterContainer.orientation = LinearLayout.HORIZONTAL
            binding.kpiRowTop.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gapPx / 2
            }
            binding.kpiRowBottom.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = gapPx / 2
                topMargin = 0
            }

            binding.sectionRow1.orientation = LinearLayout.HORIZONTAL
            binding.dailyChartCard.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
                marginEnd = gapPx / 2
            }
            binding.topStreamersCard.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = gapPx / 2
                topMargin = 0
            }

            binding.sectionRow2.orientation = LinearLayout.HORIZONTAL
            binding.topCategoriesCard.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gapPx / 2
            }
            binding.recordsCard.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply {
                marginStart = gapPx / 2
                topMargin = 0
            }
        }
    }

    private fun setupPeriodChips(isTv: Boolean) {
        val chips = listOf(binding.chip7Days, binding.chip30Days, binding.chipAllTime)
        chips.forEachIndexed { index, chip ->
            chip.setOnClickListener {
                selectedPeriodIndex = index
                updateChipSelection()
                renderStats()
            }
        }

        binding.chipReset.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.statistics_reset_title)
                .setMessage(R.string.statistics_reset_message)
                .setPositiveButton(R.string.statistics_reset) { _, _ ->
                    WatchStats.reset(requireContext())
                    renderStats()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        if (isTv) {
            val scrollStep = (160f * resources.displayMetrics.density).toInt()
            val dpadListener = View.OnKeyListener { v, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        binding.statsScroll.smoothScrollBy(0, scrollStep)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        binding.statsScroll.smoothScrollBy(0, -scrollStep)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (v.id == R.id.chip7Days) {
                            (activity as? MainActivity)?.focusTvSidebar()
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
            listOf(binding.chip7Days, binding.chip30Days, binding.chipAllTime, binding.chipReset).forEach {
                it.setOnKeyListener(dpadListener)
            }
        }

        updateChipSelection()
    }

    private fun updateChipSelection() {
        binding.chip7Days.isSelected = selectedPeriodIndex == 0
        binding.chip30Days.isSelected = selectedPeriodIndex == 1
        binding.chipAllTime.isSelected = selectedPeriodIndex == 2
    }

    private fun renderStats() {
        val ctx = context ?: return
        val periodDays = when (selectedPeriodIndex) {
            0 -> 7
            1 -> 30
            else -> null
        }
        val detail = WatchStats.detail(ctx, periodDays)

        val sinceText = if (detail.since > 0L) {
            getString(
                R.string.statistics_since,
                DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(detail.since)),
            )
        } else {
            getString(R.string.statistics_no_data_yet)
        }
        binding.tvSinceSubtitle.text = sinceText
        binding.mobileSinceSubtitle.text = sinceText

        binding.kpiWatchTimeValue.text = WatchStats.formatDuration(detail.totalWatchMs)
        binding.kpiStreamsValue.text = detail.streamsCount.toString()
        binding.kpiMessagesValue.text = detail.messagesCount.toString()
        binding.kpiStreakValue.text = getString(R.string.statistics_streak_days, detail.currentStreakDays)
        binding.kpiStreakBest.text = getString(R.string.statistics_streak_best, detail.bestStreakDays)
        binding.kpiStreakBest.isVisible = detail.bestStreakDays > 0

        // Daily bar chart
        val dailyBars = detail.dailySeries.map { StatsBarChartView.Bar(it.shortLabel, it.watchMs) }
        val dailyStep = if (dailyBars.size <= 7) 1 else 5
        binding.dailyBarChart.setData(dailyBars, dailyStep)

        // Top streamers
        populateRankedList(
            container = binding.topStreamersContainer,
            emptyView = binding.topStreamersEmpty,
            items = detail.topStreamers,
            showAvatar = true,
        )

        // Top categories
        populateRankedList(
            container = binding.topCategoriesContainer,
            emptyView = binding.topCategoriesEmpty,
            items = detail.topCategories,
            showAvatar = false,
        )

        // Records & Peak Hours
        binding.longestSessionText.text = if (detail.longestSessionMs > 0L) {
            val dur = WatchStats.formatDuration(detail.longestSessionMs)
            val streamer = detail.longestSessionStreamer
            if (!streamer.isNullOrBlank()) {
                getString(R.string.statistics_longest_session_with_streamer, dur, streamer)
            } else {
                getString(R.string.statistics_longest_session, dur)
            }
        } else {
            getString(R.string.statistics_longest_session, "0m")
        }

        if (detail.mostActiveDayMs > 0L && !detail.mostActiveDayLabel.isNullOrBlank()) {
            binding.mostActiveDayText.isVisible = true
            binding.mostActiveDayText.text = getString(
                R.string.statistics_most_active_day,
                detail.mostActiveDayLabel,
                WatchStats.formatDuration(detail.mostActiveDayMs),
            )
        } else {
            binding.mostActiveDayText.isVisible = false
        }

        if (detail.peakHour in 0..23) {
            binding.peakHourText.isVisible = true
            binding.peakHourText.text = getString(
                R.string.statistics_peak_hour,
                String.format(Locale.US, "%02d:00", detail.peakHour),
            )
        } else {
            binding.peakHourText.isVisible = false
        }

        val hourlyBars = (0 until 24).map { hour ->
            val label = when (hour) {
                0 -> "0h"
                6 -> "6h"
                12 -> "12h"
                18 -> "18h"
                23 -> "23h"
                else -> ""
            }
            StatsBarChartView.Bar(label, detail.hourlyWatchMs[hour])
        }
        binding.hourlyBarChart.setData(hourlyBars, 1)
    }

    private fun populateRankedList(
        container: LinearLayout,
        emptyView: TextView,
        items: List<WatchStats.RankedStat>,
        showAvatar: Boolean,
    ) {
        container.removeAllViews()
        if (items.isEmpty()) {
            emptyView.isVisible = true
            return
        }
        emptyView.isVisible = false
        val maxMs = items.first().watchMs.coerceAtLeast(1L)
        val inflater = LayoutInflater.from(requireContext())
        for (item in items) {
            val row = ItemStatsRankedRowBinding.inflate(inflater, container, false)
            row.rowTitle.text = item.displayName
            row.rowValue.text = WatchStats.formatDuration(item.watchMs)
            val progress = ((item.watchMs * 1000L) / maxMs).toInt().coerceIn(25, 1000)
            row.rowProgress.progress = progress
            if (showAvatar) {
                row.rowAvatar.isVisible = true
                if (!item.avatarUrl.isNullOrBlank()) {
                    row.rowAvatar.load(item.avatarUrl) {
                        placeholder(R.drawable.ic_tv_account_24)
                        error(R.drawable.ic_tv_account_24)
                        transformations(CircleCropTransformation())
                    }
                } else {
                    row.rowAvatar.setImageResource(R.drawable.ic_tv_account_24)
                }
            } else {
                row.rowAvatar.isVisible = false
            }
            container.addView(row.root)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
