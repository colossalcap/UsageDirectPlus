package godau.fynn.usagedirectplus.activity

import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import godau.fynn.usagedirectplus.databinding.ActivityUsageIntervalsBinding
import godau.fynn.usagedirectplus.databinding.RowUsageIntervalBinding
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.UsageInterval
import godau.fynn.usagedirectplus.thread.AppInfoCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

class UsageIntervalsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityUsageIntervalsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val applicationId = intent.getStringExtra(EXTRA_APP_ID) ?: return finish()
        val date = LocalDate.ofEpochDay(intent.getLongExtra(EXTRA_DAY, LocalDate.now().toEpochDay()))
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = AppInfoCache.nameMap[applicationId] ?: applicationId
            subtitle = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
        }
        AppInfoCache.iconMap[applicationId]?.let(binding.appIcon::setImageDrawable) ?: run { binding.appIcon.visibility = View.GONE }

        val zone = ZoneId.systemDefault()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        binding.recyclerview.layoutManager = LinearLayoutManager(this)
        binding.recyclerview.addItemDecoration(DividerItemDecoration(this, DividerItemDecoration.VERTICAL))

        lifecycleScope.launch(Dispatchers.IO) {
            val clamped = HistoryDatabase.get(this@UsageIntervalsActivity)
                .getUsageIntervalDao()
                .getByAppAndTimeRange(applicationId, start, end)
                .mapNotNull { iv ->
                    val b = maxOf(iv.beginTime, start)
                    val e = minOf(iv.endTime, end)
                    if (e > b) UsageInterval(b, e, iv.applicationId) else null
                }
            withContext(Dispatchers.Main) {
                if (clamped.isEmpty()) {
                    binding.recyclerview.visibility = View.GONE
                    binding.emptyMessage.visibility = View.VISIBLE
                    binding.totalTime.visibility = View.GONE
                } else {
                    binding.totalTime.text = formatMinutes(clamped.sumOf { it.endTime - it.beginTime } / 60_000L)
                    binding.recyclerview.adapter = UsageIntervalAdapter(clamped)
                }
            }
        }
    }

    companion object {
        const val EXTRA_APP_ID = "applicationId"
        const val EXTRA_DAY = "day"
        internal fun formatMinutes(minutes: Long): String =
            if (minutes >= 60L) "${minutes / 60L}h ${minutes % 60L} min" else "$minutes min"
    }
}

class UsageIntervalAdapter(private val intervals: List<UsageInterval>) :
    RecyclerView.Adapter<UsageIntervalAdapter.ViewHolder>() {

    class ViewHolder(val binding: RowUsageIntervalBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemCount(): Int = intervals.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(RowUsageIntervalBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val iv = intervals[position]
        val fmt = DateFormat.getTimeFormat(holder.itemView.context)
        holder.binding.timeRange.text = "${fmt.format(Date(iv.beginTime))} \u2013 ${fmt.format(Date(iv.endTime))}"
        holder.binding.duration.text = UsageIntervalsActivity.formatMinutes((iv.endTime - iv.beginTime) / 60_000L)
    }
}
