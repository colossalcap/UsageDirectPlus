package godau.fynn.usagedirectplus.activity

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.charts.ClockPieCharts
import godau.fynn.usagedirectplus.charts.DailyBarChart
import godau.fynn.usagedirectplus.charts.DailyCondensedBarChart
import godau.fynn.usagedirectplus.charts.UnlockTimelineChart
import godau.fynn.usagedirectplus.charts.UsageTimelineChart
import godau.fynn.usagedirectplus.charts.WeeklyAverageBarChart
import godau.fynn.usagedirectplus.databinding.ActivityFragmentBinding
import godau.fynn.usagedirectplus.databinding.FragmentChartSelectionBinding
import godau.fynn.usagedirectplus.databinding.RowChartSelectionBinding

class ChartsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityFragmentBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(binding.fragment.id, ChartSelectionFragment())
                .commit()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}

class ChartSelectionFragment : Fragment() {

    private var _binding: FragmentChartSelectionBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentChartSelectionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.recyclerview.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerview.addItemDecoration(DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL))
        binding.recyclerview.adapter = ChartSelectionAdapter(PROVIDERS)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    data class ChartProvider(@StringRes val title: Int, val fragment: Class<out Fragment>)

    private class ChartSelectionAdapter(private val items: List<ChartProvider>) :
        RecyclerView.Adapter<ChartSelectionAdapter.ViewHolder>() {

        class ViewHolder(val binding: RowChartSelectionBinding) : RecyclerView.ViewHolder(binding.root)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            ViewHolder(RowChartSelectionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val provider = items[position]
            holder.binding.title.setText(provider.title)
            holder.binding.row.setOnClickListener { view ->
                (view.context as? FragmentActivity)?.supportFragmentManager
                    ?.beginTransaction()
                    ?.setCustomAnimations(
                        R.anim.slide_in_left, R.anim.slide_out_left,
                        R.anim.slide_in_right, R.anim.slide_out_right
                    )
                    ?.replace(R.id.fragment, provider.fragment, null)
                    ?.addToBackStack(null)
                    ?.commit()
            }
        }
    }

    companion object {
        val PROVIDERS = listOf(
            ChartProvider(R.string.charts_bar_daily, DailyBarChart::class.java),
            ChartProvider(R.string.charts_bar_daily_condensed, DailyCondensedBarChart::class.java),
            ChartProvider(R.string.chart_average, WeeklyAverageBarChart::class.java),
            ChartProvider(R.string.charts_clock_pie_general, ClockPieCharts::class.java),
            ChartProvider(R.string.charts_usage_timeline_general, UsageTimelineChart::class.java),
            ChartProvider(R.string.charts_unlock_timeline_general, UnlockTimelineChart::class.java)
        )
    }
}
