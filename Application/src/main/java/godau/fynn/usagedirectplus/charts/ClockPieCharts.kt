package godau.fynn.usagedirectplus.charts

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.PagerAdapter
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ContentClockPieChartBinding
import godau.fynn.usagedirectplus.databinding.FragmentClockPieChartsBinding
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.view.TextFormat
import godau.fynn.usagedirectplus.wrapper.HarmonizedEventLogWrapper
import im.dacer.androidcharts.clockpie.ClockPieSegment
import im.dacer.androidcharts.clockpie.ClockPieView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime

class FramedClockPieView(context: Context) : FrameLayout(context) {
    private val binding = ContentClockPieChartBinding.inflate(LayoutInflater.from(context), this, true)
    val clockPieView: ClockPieView = binding.clockPieView
    fun setText(text: String) { binding.clockPieLabel.text = text }
}

class ClockPieCharts : Fragment() {
    private var _binding: FragmentClockPieChartsBinding? = null
    private val binding get() = _binding!!
    private var pagerAdapter: ClockPiePagerAdapter? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        FragmentClockPieChartsBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val colorMap = HistoryDatabase.get(ctx).getAppColorDao().getAppColorMap()
            withContext(Dispatchers.Main) {
                if (!isAdded || _binding == null) return@withContext
                val adapter = ClockPiePagerAdapter(ctx, viewLifecycleOwner.lifecycleScope, HarmonizedEventLogWrapper(ctx), colorMap)
                pagerAdapter = adapter
                binding.clockPieViewPager.adapter = adapter
                binding.clockPieViewPager.currentItem = adapter.count - 1
                binding.clockPieViewPagerTab.setViewPager(binding.clockPieViewPager)
            }
        }
    }

    override fun onDestroyView() {
        pagerAdapter?.clearPool(); pagerAdapter = null; _binding = null
        super.onDestroyView()
    }
}

class ClockPiePagerAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val eventLogWrapper: HarmonizedEventLogWrapper,
    private val colorMap: Map<String, Int>
) : PagerAdapter() {

    private val viewPool = ArrayDeque<FramedClockPieView>()
    private val activeJobs = HashMap<FramedClockPieView, Job>()
    private var fakeInstantiateFirstPages = true

    override fun getCount(): Int = 10
    override fun isViewFromObject(view: View, `object`: Any): Boolean = view === `object`

    override fun instantiateItem(container: ViewGroup, position: Int): Any {
        if (fakeInstantiateFirstPages && position < 2) return Any()
        if (position > 5) fakeInstantiateFirstPages = false

        val frame = viewPool.removeFirstOrNull()?.also {
            activeJobs.remove(it)?.cancel()
            it.clockPieView.setData(emptyArray<ClockPieSegment>())
        } ?: FramedClockPieView(context)
        container.addView(frame)

        val dayOffset = count - 1 - position
        frame.setText(context.getString(R.string.charts_clock_pie, TextFormat.formatDay(dayOffset, context.resources)))
        val pieView = frame.clockPieView
        pieView.setBackgroundSegment(
            if (position == count - 1) LocalTime.now().let { ClockPieSegment(0, 0, 0, it.hour, it.minute, it.second) }
            else ClockPieSegment(0, 0, 24, 0)
        )

        activeJobs[frame] = scope.launch(Dispatchers.IO) {
            val segments = eventLogWrapper.getForegroundStatsByRelativeDay(dayOffset).mapTo(ArrayList()) { stat ->
                stat.asClockPieSegment().apply { colorMap[stat.packageName]?.let(::setColor) }
            }
            withContext(Dispatchers.Main) { pieView.setData(segments) }
        }
        return frame
    }

    override fun destroyItem(container: ViewGroup, position: Int, `object`: Any) {
        if (`object` is FramedClockPieView) {
            activeJobs.remove(`object`)?.cancel()
            container.removeView(`object`)
            if (viewPool.size < 6) viewPool.addLast(`object`)
        }
    }

    fun clearPool() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear(); viewPool.clear()
    }
}
