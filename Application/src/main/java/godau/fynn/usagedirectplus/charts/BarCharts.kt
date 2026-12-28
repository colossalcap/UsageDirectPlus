package godau.fynn.usagedirectplus.charts

import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.CallSuper
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import im.dacer.androidcharts.bar.BarView
import im.dacer.androidcharts.bar.CondensedBarView
import im.dacer.androidcharts.bar.Line
import im.dacer.androidcharts.bar.MultiValue
import im.dacer.androidcharts.bar.Value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.temporal.WeekFields
import kotlin.math.log10

abstract class UsageStatBarChart : Fragment() {
    private lateinit var textView: TextView
    protected lateinit var barView: BarView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(getLayout(), container, false).also {
            textView = it.findViewById(R.id.bar_chart_label)
            barView = it.findViewById(R.id.bar_chart)
        }

    @CallSuper
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        textView.setText(getText())
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            getData(HistoryDatabase.get(appContext))
            withContext(Dispatchers.Main) { if (isAdded) onDataLoaded() }
        }
    }

    @LayoutRes protected open fun getLayout(): Int = R.layout.content_bar_view
    protected abstract fun getData(database: HistoryDatabase)
    @StringRes protected abstract fun getText(): Int
    protected abstract fun onDataLoaded()

    protected fun addScale(chartMax: Int) {
        val maxHours = (chartMax / 3600) + 1
        var freq = 1
        while (maxHours / freq > 10) {
            freq = when {
                log10(freq.toDouble()) % 1 == 0.0 -> freq * 2
                log10((freq / 2).toDouble()) % 1 == 0.0 -> freq / 2 * 5
                else -> freq * 2
            }
        }
        val lines = Array(((maxHours - 1) / freq).coerceAtLeast(0)) { i ->
            val h = (i + 1) * freq
            Line(h * 3600, h.toString())
        }
        barView.setHorizontalLines(lines, chartMax)
        val tv = TypedValue()
        requireContext().theme.resolveAttribute(android.R.attr.windowBackground, tv, true)
        barView.setScrollHorizontalLines(tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT, tv.data)
    }
}

open class DailyBarChart : UsageStatBarChart() {
    private var values: Array<Value> = emptyArray()
    private var chartMax: Int = 1800

    override fun getText(): Int = R.string.charts_bar_daily

    override fun getData(database: HistoryDatabase) {
        val dao = database.getUsageStatsDao()
        val minDay = dao.getMinimumDay()
        val maxDay = dao.getMaximumDay()
        if (minDay == null || maxDay == null || maxDay < minDay) {
            values = emptyArray(); chartMax = 1800; return
        }
        val byDay = database.getAppColorDao().getColoredUsageStats().groupBy { it.day }
        var maxSec = 0
        values = Array((maxDay - minDay + 1).toInt()) { idx ->
            val epochDay = minDay + idx
            val stats = byDay[epochDay].orEmpty()
            val secs = ArrayList<Int>(stats.size + 1)
            val cols = ArrayList<Int?>(stats.size + 1)
            var uncolored = 0
            for (s in stats) {
                val sec = (s.timeUsed / 1000L).toInt()
                if (s.color == null) uncolored += sec else { secs.add(sec); cols.add(s.color) }
            }
            secs.add(uncolored); cols.add(null)
            maxSec = maxOf(maxSec, secs.sum())
            MultiValue(secs.toIntArray(), cols.toTypedArray(), getLabel(LocalDate.ofEpochDay(epochDay)))
        }
        chartMax = maxSec + 1800
    }

    override fun onDataLoaded() {
        if (values.isEmpty()) return
        barView.setData(values, chartMax)
        barView.scrollToEnd()
        if (javaClass == DailyBarChart::class.java) addScale(chartMax)
    }

    protected open fun getLabel(date: LocalDate): String? = date.dayOfMonth.toString()
}

class DailyCondensedBarChart : DailyBarChart() {
    override fun getLayout(): Int = R.layout.content_bar_view_condensed
    override fun getText(): Int = R.string.charts_bar_daily_condensed

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        barView.setZeroLineEnabled(true)
        (barView as CondensedBarView).apply {
            setBarWidth(8)
            setLabelIndicatorMode(CondensedBarView.LabelIndicatorMode.IN_CHART)
        }
    }

    override fun getLabel(date: LocalDate): String? {
        val week = WeekFields.ISO
        return if (date.dayOfWeek == week.firstDayOfWeek) date.get(week.weekOfYear()).toString() else null
    }
}

class WeeklyAverageBarChart : UsageStatBarChart() {
    private var usagePerDayMap: Array<Value> = emptyArray()
    override fun getText(): Int = R.string.chart_average
    override fun getData(database: HistoryDatabase) { usagePerDayMap = database.getWeeklyDao().getData() }

    override fun onDataLoaded() {
        if (usagePerDayMap.isEmpty()) return
        val chartMax = (usagePerDayMap.maxOfOrNull { it.value } ?: 0) + 1800
        barView.setData(usagePerDayMap, chartMax)
        addScale(chartMax)
    }
}
