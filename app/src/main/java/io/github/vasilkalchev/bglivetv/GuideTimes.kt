package io.github.vasilkalchev.bglivetv

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** The times the guide can jump to: the evenings of today and tomorrow. */
object GuideTimes {
    private val EVENING = 19..23

    fun slots(now: Long, zone: TimeZone = TimeZone.getDefault()): List<Long> = (0..1).flatMap { day ->
        EVENING.map { hour ->
            Calendar.getInstance(zone).apply {
                timeInMillis = now
                add(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    }.filter { it > now }

    /** Whole days from [now]'s date to [time]'s: 0 is today, 1 is tomorrow. */
    fun daysAhead(time: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): Int {
        // In UTC every day has 24 hours, unlike around a clock change here.
        fun day(ms: Long) = Math.floorDiv(ms + zone.getOffset(ms), 24 * 60 * 60 * 1000L)
        return (day(time) - day(now)).toInt()
    }

    /** 24-hour clock in both languages. */
    fun clock(time: Long): String = SimpleDateFormat("HH:mm", Locale.ROOT).format(time)
}
