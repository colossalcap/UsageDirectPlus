package godau.fynn.usagedirectplus.view

import android.content.Context
import android.content.res.Resources
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.viewpager.widget.ViewPager
import com.ogaclejapan.smarttablayout.SmartTabLayout
import godau.fynn.usagedirectplus.R
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class LateInitSmartTabLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : SmartTabLayout(context, attrs, defStyle) {

    override fun setViewPager(viewPager: ViewPager) {
        super.setViewPager(viewPager)
        val strip = tabStrip as? ViewGroup ?: return
        if (strip.childCount == 0) return
        strip.getChildAt(0)?.measure(0, 0)
        strip.getChildAt(strip.childCount - 1)?.measure(0, 0)
        onSizeChanged(measuredWidth, measuredHeight, measuredWidth, measuredHeight)
    }
}

object TextFormat {
    @JvmStatic
    fun formatDay(offset: Int, resources: Resources): String = when (offset) {
        0 -> resources.getString(R.string.ts_today)
        1 -> resources.getString(R.string.ts_yesterday)
        else -> LocalDate.now().minusDays(offset.toLong()).format(
            DateTimeFormatter.ofPattern(if (offset in 2..6) "EEEE" else "MMM dd")
        )
    }

    @JvmStatic
    fun formatWeekday(weekday: DayOfWeek, locale: Locale = Locale.getDefault()): String =
        weekday.getDisplayName(TextStyle.SHORT, locale)
}
