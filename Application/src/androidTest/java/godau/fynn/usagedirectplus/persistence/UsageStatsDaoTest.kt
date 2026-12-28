package godau.fynn.usagedirectplus.persistence

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class UsageStatsDaoTest {

    private lateinit var db: HistoryDatabase
    private lateinit var dao: UsageStatsDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            HistoryDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.getUsageStatsDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun insertAndQueryTotalTime() {
        dao.insert(
            listOf(
                SimpleUsageStat(1L, 5000L, "com.a", false),
                SimpleUsageStat(1L, 3000L, "com.b", false)
            )
        )

        assertThat(dao.getTotalTimeUsed()).isEqualTo(8000L)
    }

    @Test
    fun insertAndQueryTotalTimeForDay() {
        dao.insert(
            listOf(
                SimpleUsageStat(1L, 5000L, "com.a", false),
                SimpleUsageStat(2L, 3000L, "com.b", false)
            )
        )

        assertThat(dao.getTotalTimeUsed(1L)).isEqualTo(5000L)
        assertThat(dao.getTotalTimeUsed(2L)).isEqualTo(3000L)
    }

    @Test
    fun hiddenStatsExcludedFromTotalTime() {
        dao.insert(
            listOf(
                SimpleUsageStat(1L, 5000L, "com.a", false),
                SimpleUsageStat(1L, 3000L, "com.b", true)
            )
        )

        assertThat(dao.getTotalTimeUsed()).isEqualTo(5000L)
    }

    @Test
    fun getDaysStoredReturnsDistinctDaysAndExcludesHidden() {
        dao.insert(
            listOf(
                SimpleUsageStat(1L, 100L, "com.a", false),
                SimpleUsageStat(1L, 200L, "com.b", false),
                SimpleUsageStat(2L, 200L, "com.hidden", true),
                SimpleUsageStat(3L, 300L, "com.c", false)
            )
        )

        assertThat(dao.getDaysStored().toList()).containsExactly(1L, 3L).inOrder()
    }

    @Test
    fun replaceFromIntervalsIsIdempotentAndPreservesHiddenFlag() {
        val utc = ZoneOffset.UTC
        val day = LocalDate.of(2027, 1, 10)
        val dayStart = day.atStartOfDay(utc).toInstant().toEpochMilli()
        dao.insert(listOf(SimpleUsageStat(day.toEpochDay(), 1000L, "com.a", true)))

        val intervals = listOf(
            UsageInterval(dayStart + 1000L, dayStart + 6000L, "com.a"),
            UsageInterval(dayStart + 10_000L, dayStart + 13_000L, "com.b")
        )
        dao.replaceFromIntervals(day.toEpochDay(), intervals, utc)
        dao.replaceFromIntervals(day.toEpochDay(), intervals, utc)

        assertThat(dao.getHiddenAmount()).isEqualTo(1)
        assertThat(dao.getTotalTimeUsed(day.toEpochDay())).isEqualTo(3000L)
    }

    @Test
    fun markHiddenAndMarkUnhiddenAll() {
        val stat = SimpleUsageStat(1L, 1000L, "com.a", false)
        dao.insert(listOf(stat))

        dao.markHidden(stat)
        assertThat(dao.getHiddenAmount()).isEqualTo(1)
        assertThat(dao.getTotalTimeUsed()).isEqualTo(0L)

        dao.markUnhiddenAll()
        assertThat(dao.getHiddenAmount()).isEqualTo(0)
        assertThat(dao.getTotalTimeUsed()).isEqualTo(1000L)
    }
}
