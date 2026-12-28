package godau.fynn.usagedirectplus.charts

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.ViewPager
import godau.fynn.usagedirectplus.databinding.FragmentUsageTimelineBinding
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.view.adapter.BaseTimelinePagerAdapter
import godau.fynn.usagedirectplus.view.adapter.UnlockTimelinePagerAdapter
import godau.fynn.usagedirectplus.view.adapter.UsageTimelinePagerAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

abstract class BaseTimelineChartFragment : Fragment() {
    private var _binding: FragmentUsageTimelineBinding? = null
    private val binding get() = _binding!!
    private var pagerAdapter: BaseTimelinePagerAdapter? = null
    private var dayCount = 1

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        FragmentUsageTimelineBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.timelineNavPrev.setOnClickListener {
            val cur = binding.timelineViewPager.currentItem
            if (cur > 0) binding.timelineViewPager.currentItem = cur - 1
        }
        binding.timelineNavNext.setOnClickListener {
            val cur = binding.timelineViewPager.currentItem
            if (cur < dayCount - 1) binding.timelineViewPager.currentItem = cur + 1
        }
        binding.timelineViewPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) = updateHeader(position)
        })

        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val (count, adapter) = buildAdapter(ctx, viewLifecycleOwner.lifecycleScope, HistoryDatabase.get(ctx))
            dayCount = maxOf(count, 1)
            withContext(Dispatchers.Main) {
                if (!isAdded || _binding == null) return@withContext
                pagerAdapter = adapter
                binding.timelineViewPager.adapter = adapter
                binding.timelineViewPager.currentItem = dayCount - 1
                updateHeader(dayCount - 1)
            }
        }
    }

    protected abstract fun buildAdapter(context: Context, scope: CoroutineScope, database: HistoryDatabase): Pair<Int, BaseTimelinePagerAdapter>

    private fun updateHeader(position: Int) {
        binding.timelineDateLabel.text = DATE_FORMAT.format(LocalDate.now().minusDays((dayCount - 1 - position).toLong()))
        binding.timelineNavPrev.visibility = if (position > 0) View.VISIBLE else View.INVISIBLE
        binding.timelineNavNext.visibility = if (position < dayCount - 1) View.VISIBLE else View.INVISIBLE
    }

    override fun onDestroyView() {
        pagerAdapter?.clearPool(); pagerAdapter = null; _binding = null
        super.onDestroyView()
    }

    companion object {
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy")
    }
}

class UsageTimelineChart : BaseTimelineChartFragment() {
    override fun buildAdapter(context: Context, scope: CoroutineScope, database: HistoryDatabase): Pair<Int, BaseTimelinePagerAdapter> {
        val colorMap = database.getAppColorDao().getAppColorMap()
        val today = LocalDate.now().toEpochDay()
        val minDay = database.getUsageStatsDao().getMinimumDay() ?: today
        val days = maxOf((today - minDay + 1).toInt(), 1)
        return days to UsageTimelinePagerAdapter(context, scope, database.getUsageIntervalDao(), colorMap, days)
    }
}

class UnlockTimelineChart : BaseTimelineChartFragment() {
    override fun buildAdapter(context: Context, scope: CoroutineScope, database: HistoryDatabase): Pair<Int, BaseTimelinePagerAdapter> {
        val dao = database.getScreenEventDao()
        val today = LocalDate.now().toEpochDay()
        val firstDay = dao.getFirstScreenEventTimestamp()?.takeIf { it > 0L }
            ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay() } ?: today
        val days = maxOf((today - firstDay + 1).toInt(), 1)
        return days to UnlockTimelinePagerAdapter(context, scope, dao, days)
    }
}
