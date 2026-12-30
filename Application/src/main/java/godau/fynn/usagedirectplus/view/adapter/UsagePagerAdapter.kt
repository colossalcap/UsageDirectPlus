package godau.fynn.usagedirectplus.view.adapter

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.PagerAdapter
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.activity.UsageIntervalsActivity
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.SimpleUsageStat
import godau.fynn.usagedirectplus.thread.AppInfoCache
import godau.fynn.usagedirectplus.view.TextFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class UsageListView(context: Context) : RecyclerView(context) {
    val usageListAdapter = UsageListAdapter(context)
    internal var loadJob: Job? = null

    init {
        adapter = usageListAdapter
        layoutManager = LinearLayoutManager(context)
        addItemDecoration(DividerItemDecoration(context, DividerItemDecoration.VERTICAL))
        setItemViewCacheSize(6)
    }
}

class UsagePagerAdapter(private val activity: AppCompatActivity) : PagerAdapter() {

    /** Everything the pages show. Loaded in the background and swapped in at once on the main thread. */
    class Data(
        val days: LongArray = LongArray(0),
        val statsByDay: Map<Long, List<SimpleUsageStat>> = emptyMap(),
        val lastUsedMap: Map<String, Long> = emptyMap(),
        val colorMap: Map<String, Int> = emptyMap()
    )

    private var data = Data()
    private val viewPool = ArrayDeque<UsageListView>()
    private var fakeInstantiateFirstPages = true

    fun loadFromDatabase(): Data {
        val db = HistoryDatabase.get(activity)
        val usageStatsDao = db.getUsageStatsDao()
        return Data(
            days = usageStatsDao.getDaysStored(),
            statsByDay = usageStatsDao.getUsageStats().filter { it.timeUsed > 0L }.groupBy { it.day },
            lastUsedMap = db.getLastUsedDao().getLastUsedStats().associate { it.applicationId to it.lastUsed },
            colorMap = db.getAppColorDao().getAppColorMap()
        )
    }

    @MainThread
    fun show(data: Data) {
        this.data = data
        notifyDataSetChanged()
    }

    override fun getCount(): Int = data.days.size

    override fun getPageTitle(position: Int): CharSequence {
        val offset = (LocalDate.now().toEpochDay() - data.days[position]).toInt()
        return TextFormat.formatDay(offset, activity.resources).replace(' ', '\n')
    }

    override fun instantiateItem(container: ViewGroup, position: Int): Any {
        if (fakeInstantiateFirstPages && position < 2 && count > 7) return Any()
        if (position > 5) fakeInstantiateFirstPages = false

        val listView = viewPool.removeFirstOrNull()?.also {
            it.loadJob?.cancel()
            it.usageListAdapter.setUsageStatsList(null)
        } ?: UsageListView(activity)

        container.addView(listView)

        val day = data.days[position]
        val dayStats = data.statsByDay[day].orEmpty()
        listView.usageListAdapter.setLastUsedMap(data.lastUsedMap)
        listView.usageListAdapter.setColorMap(data.colorMap)
        listView.usageListAdapter.setUsageStatsList(dayStats)
        listView.usageListAdapter.setOnItemClickListener { stat ->
            activity.startActivity(
                Intent(activity, UsageIntervalsActivity::class.java)
                    .putExtra(UsageIntervalsActivity.EXTRA_APP_ID, stat.applicationId)
                    .putExtra(UsageIntervalsActivity.EXTRA_DAY, stat.day)
            )
        }

        val lm = listView.layoutManager
        val appIds = dayStats.map { it.applicationId }
        listView.loadJob = activity.lifecycleScope.launch {
            AppInfoCache.loadMissing(activity, appIds) { index, pkg ->
                // +1 offset for the Total header row at position 0
                val row = lm?.findViewByPosition(index + 1) ?: return@loadMissing
                row.findViewById<ImageView>(R.id.app_icon)?.setImageDrawable(AppInfoCache.iconMap[pkg])
                row.findViewById<TextView>(R.id.textview_package_name)?.text = AppInfoCache.nameMap[pkg]
            }
        }

        return listView
    }

    override fun destroyItem(container: ViewGroup, position: Int, `object`: Any) {
        if (`object` is UsageListView) {
            `object`.loadJob?.cancel()
            `object`.loadJob = null
            container.removeView(`object`)
            if (viewPool.size < 6) viewPool.addLast(`object`)
        }
    }

    override fun isViewFromObject(view: View, `object`: Any): Boolean = view === `object`

    override fun getItemPosition(`object`: Any): Int = POSITION_NONE

    fun clearPool() {
        viewPool.forEach { it.loadJob?.cancel() }
        viewPool.clear()
    }
}
