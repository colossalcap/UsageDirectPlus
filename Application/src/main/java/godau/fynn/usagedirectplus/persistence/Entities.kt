package godau.fynn.usagedirectplus.persistence

import androidx.annotation.ColorInt
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import im.dacer.androidcharts.clockpie.ClockPieSegment
import java.time.Instant
import java.time.ZoneId

@Entity(tableName = "usageStats", primaryKeys = ["day", "appId"])
data class StoredUsageStat(val day: Long, val timeUsed: Long, val appId: Long, val hidden: Boolean)

@Entity(tableName = "lastUsed", primaryKeys = ["appId"])
data class StoredLastUsedStat(val appId: Long, val lastUsed: Long)

@Entity(tableName = "colors", primaryKeys = ["appId"])
data class StoredAppColor(val appId: Long, val color: Int, val priority: Int)

@Entity(tableName = "usageIntervals", primaryKeys = ["beginTime", "appId"], indices = [Index("appId")])
data class StoredUsageInterval(val beginTime: Long, val endTime: Long, val appId: Long)

@Entity(tableName = "apps", indices = [Index(value = ["applicationId"], unique = true)])
data class StoredApp(@PrimaryKey(autoGenerate = true) val id: Long = 0, val applicationId: String)

@Entity(tableName = "screenEvents", primaryKeys = ["timestamp", "eventType"])
data class ScreenEvent(val timestamp: Long, val eventType: Int) {
    companion object {
        const val SCREEN_ON = 15
        const val SCREEN_OFF = 16
        const val KEYGUARD_SHOWN = 17
        const val KEYGUARD_HIDDEN = 18
    }
}

open class SimpleUsageStat(
    val day: Long,
    val timeUsed: Long,
    val applicationId: String,
    val hidden: Boolean = false
) {
    @Ignore
    constructor(day: Long, timeUsed: Long, applicationId: String) : this(day, timeUsed, applicationId, false)
}

class ColoredSimpleUsageStat(
    day: Long, timeUsed: Long, applicationId: String, hidden: Boolean, val color: Int?
) : SimpleUsageStat(day, timeUsed, applicationId, hidden)

data class AppColor(val applicationId: String, @ColorInt var color: Int, var priority: Int) {
    @Ignore
    constructor(other: AppColor) : this(other.applicationId, other.color, other.priority)
}

data class TimeAppColor(
    @Embedded(prefix = "color_") var appColor: AppColor?,
    val totalTimeUsed: Long,
    val applicationId: String
)

data class LastUsedStat(val applicationId: String, val lastUsed: Long)

data class UsageInterval(val beginTime: Long, val endTime: Long, val applicationId: String)

/** Joins intervals of one app that overlap. Intervals that only touch stay separate. */
internal fun joinOverlapping(intervals: Collection<UsageInterval>): List<UsageInterval> {
    val joined = ArrayList<UsageInterval>(intervals.size)
    for (interval in intervals.sortedBy { it.beginTime }) {
        val last = joined.lastOrNull()
        if (last != null && interval.beginTime < last.endTime) {
            joined[joined.lastIndex] = last.copy(endTime = maxOf(last.endTime, interval.endTime))
        } else joined.add(interval)
    }
    return joined
}

data class ComponentForegroundStat(val beginTime: Long, val endTime: Long, val packageName: String) {
    fun asClockPieSegment(zone: ZoneId = ZoneId.systemDefault()): ClockPieSegment {
        val b = Instant.ofEpochMilli(beginTime).atZone(zone).toLocalTime()
        val e = Instant.ofEpochMilli(endTime).atZone(zone).toLocalTime()
        return ClockPieSegment(b.hour, b.minute, b.second - 10, e.hour, e.minute, e.second + 10)
    }
}
