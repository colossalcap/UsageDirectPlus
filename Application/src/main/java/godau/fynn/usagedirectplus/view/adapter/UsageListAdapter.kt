package godau.fynn.usagedirectplus.view.adapter

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import godau.fynn.usagedirectplus.BuildConfig
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.RowUsageBinding
import godau.fynn.usagedirectplus.databinding.RowUsageTotalBinding
import godau.fynn.usagedirectplus.persistence.SimpleUsageStat
import godau.fynn.usagedirectplus.thread.AppInfoCache
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class UsageListAdapter(private val context: Context) :
    RecyclerView.Adapter<UsageListAdapter.ViewHolder>() {

    fun interface OnItemClickListener {
        fun onItemClick(stat: SimpleUsageStat)
    }

    private val items = ArrayList<SimpleUsageStat>()
    private var lastUsedMap: Map<String, Long> = emptyMap()
    private var colorMap: Map<String, Int> = emptyMap()
    private var onItemClickListener: OnItemClickListener? = null

    fun setOnItemClickListener(listener: OnItemClickListener?) {
        onItemClickListener = listener
    }

    class ViewHolder(
        root: View,
        val packageName: TextView,
        val lastTimeUsed: TextView,
        val timeUsed: TextView,
        val appIcon: ImageView
    ) : RecyclerView.ViewHolder(root)

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = if (position == 0) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            val b = RowUsageTotalBinding.inflate(inflater, parent, false)
            ViewHolder(b.root, b.textviewPackageName, b.textviewLastTimeUsed, b.textviewTimeUsed, b.appIcon)
        } else {
            val b = RowUsageBinding.inflate(inflater, parent, false)
            val holder = ViewHolder(b.root, b.textviewPackageName, b.textviewLastTimeUsed, b.textviewTimeUsed, b.appIcon)
            holder.appIcon.setOnClickListener {
                val pkg = holder.appIcon.tag as? String
                val launch = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
                if (launch != null) {
                    context.startActivity(launch)
                } else {
                    Toast.makeText(context, R.string.launch_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
            b.root.setOnClickListener { v ->
                (v.tag as? SimpleUsageStat)?.let { onItemClickListener?.onItemClick(it) }
            }
            (context as? Activity)?.registerForContextMenu(b.root)
            holder
        }
    }

    @SuppressLint("ResourceType")
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val stat = items[position]
        holder.packageName.text = AppInfoCache.nameMap[stat.applicationId] ?: stat.applicationId
        holder.lastTimeUsed.visibility = View.GONE

        if (position > 0) {
            val bgColor = colorMap[stat.applicationId]
            val attrs = intArrayOf(android.R.attr.textColorPrimary, android.R.attr.textColorSecondary)
            val styled = if (bgColor != null) {
                holder.itemView.setBackgroundColor(bgColor)
                val style = if (Color.luminance(bgColor) < 0.4f) {
                    android.R.style.Theme_DeviceDefault
                } else {
                    android.R.style.Theme_DeviceDefault_Light
                }
                context.resources.newTheme().apply { applyStyle(style, true) }.obtainStyledAttributes(attrs)
            } else {
                holder.itemView.background = null
                context.theme.obtainStyledAttributes(attrs)
            }
            holder.packageName.setTextColor(styled.getColor(0, Color.BLACK))
            val secondary = styled.getColor(1, Color.DKGRAY)
            holder.timeUsed.setTextColor(secondary)
            holder.lastTimeUsed.setTextColor(secondary)
            styled.recycle()
        }

        val lastUsed = lastUsedMap[stat.applicationId]
        if (position > 0 && lastUsed != null) {
            val zone = ZoneId.systemDefault()
            val day = LocalDate.ofEpochDay(stat.day)
            val startOfDay = day.atStartOfDay(zone).toInstant()
            val endOfDay = day.plusDays(1).atStartOfDay(zone).toInstant()
            val lastInstant = Instant.ofEpochMilli(lastUsed)

            if (lastInstant.isAfter(startOfDay) && lastInstant.isBefore(endOfDay)) {
                holder.lastTimeUsed.visibility = View.VISIBLE
                if (day == LocalDate.now(zone)) {
                    when {
                        stat.applicationId == BuildConfig.APPLICATION_ID ->
                            holder.lastTimeUsed.setText(R.string.last_used_now)
                        lastUsed > 1L ->
                            holder.lastTimeUsed.text = DateUtils.getRelativeTimeSpanString(
                                lastUsed, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                            )
                        else -> holder.lastTimeUsed.setText(R.string.not_used)
                    }
                } else {
                    holder.lastTimeUsed.setText(R.string.last_used_this_day)
                }
            }
        }

        val secondsUsed = stat.timeUsed / 1000L
        holder.timeUsed.text = context.getString(
            R.string.time_used_time_only,
            secondsUsed / 3600L, (secondsUsed / 60L) % 60L, secondsUsed % 60L
        )
        holder.appIcon.setImageDrawable(AppInfoCache.iconMap[stat.applicationId])
        holder.appIcon.tag = stat.applicationId
        holder.itemView.tag = stat
    }

    fun setUsageStatsList(usageStats: List<SimpleUsageStat>?) {
        items.clear()
        if (usageStats != null) {
            val total = usageStats.sumOf { it.timeUsed }
            items.add(SimpleUsageStat(0L, total, context.getString(R.string.total)))
            items.addAll(usageStats)
        }
        notifyDataSetChanged()
    }

    fun setLastUsedMap(map: Map<String, Long>) {
        lastUsedMap = map
    }

    fun setColorMap(map: Map<String, Int>) {
        colorMap = map
    }
}
