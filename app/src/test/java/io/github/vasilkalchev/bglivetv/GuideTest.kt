package io.github.vasilkalchev.bglivetv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideTest {
    private val sofia = TimeZone.getTimeZone("Europe/Sofia")
    private val minute = 60_000L

    private fun at(day: Int, hour: Int, min: Int = 0, month: Int = Calendar.DECEMBER) =
        Calendar.getInstance(sofia).apply { clear(); set(2026, month, day, hour, min) }.timeInMillis

    private fun show(start: Long, minutes: Int, title: String, description: String? = null) =
        Programme(start, start + minutes * minute, title, description = description)

    @Test fun descriptionsInTitlesAreSplitOff() {
        assertEquals("Анфас" to "авторско предаване за култура", EpgSources.splitTitle("Анфас - авторско предаване за култура"))
        assertEquals("Арт стрийм" to "/БНТ Пловдив/", EpgSources.splitTitle("Арт стрийм - /БНТ Пловдив/"))
        assertEquals("На кафе" to "предаване на NOVA - с гости", EpgSources.splitTitle("На кафе – предаване на NOVA - с гости"))
    }

    @Test fun titlesWithTheirOwnDashStayWhole() {
        assertNull(EpgSources.splitTitle("Бохум - Магдебург. 16 кръг, Футбол: Втора Бундеслига 2026/2027, /n/"))
        assertNull(EpgSources.splitTitle("Норвегия - Англия, среща от 1/8 - финалите"))
        assertNull(EpgSources.splitTitle("Diamond Rush - Part 1"))
        assertNull(EpgSources.splitTitle("Г-н Бавачка"))
    }

    @Test fun otherSourcesExtendTheMainOne() {
        val main = listOf(show(at(23, 20), 60, "Филм", "Описание"))
        val extra = listOf(show(at(23, 20), 60, "Филм"), show(at(23, 21), 30, "Новини"))
        assertEquals(listOf("Филм", "Новини"), EpgSources.merge(listOf(main, extra)).map { it.title })
    }

    @Test fun findsWhatIsOnAndNext() {
        val guide = Guide(1, mapOf("A" to listOf(show(at(23, 20), 60, "one"), show(at(23, 22), 60, "two"))))
        assertEquals("one", guide.at("A", at(23, 20))?.title)
        assertNull(guide.at("A", at(23, 21))) // a hole
        assertEquals("two", guide.next("A", at(23, 21))?.title)
        assertNull(guide.at("B", at(23, 20)))
        assertEquals(listOf("two"), guide.upcoming("A", at(23, 21)).map { it.title })
    }

    @Test fun savedGuideReadsBackTheSame() {
        val full = Programme(1, 2, "Заглавие", "под", "опис", listOf("Филм", "Драма"), "1.2.", "http://x/y.jpg", 7.5f)
        val out = ByteArrayOutputStream()
        GuideStore.write(Guide(42, mapOf("A" to listOf(full, show(5, 1, "bare")), "B" to emptyList())), out)
        val back = GuideStore.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(42, back.fetchedAtMs)
        assertEquals(mapOf("A" to listOf(full, show(5, 1, "bare")), "B" to emptyList()), back.programmes)
    }

    @Test fun eveningsThatPassedAreGone() {
        assertEquals(10, GuideTimes.slots(at(23, 10), sofia).size)
        assertEquals(listOf(at(23, 22), at(23, 23), at(24, 19)), GuideTimes.slots(at(23, 21, 10), sofia).take(3))
        assertEquals(at(24, 19), GuideTimes.slots(at(23, 23, 30), sofia).first())
    }

    @Test fun daysAreCountedByDateAlsoAroundClockChanges() {
        assertEquals(0, GuideTimes.daysAhead(at(23, 23, 59), at(23, 0), sofia))
        assertEquals(1, GuideTimes.daysAhead(at(24, 0), at(23, 23, 59), sofia))
        assertEquals(1, GuideTimes.daysAhead(at(25, 23, 30, Calendar.OCTOBER), at(24, 23, 45, Calendar.OCTOBER), sofia))
        assertEquals(1, GuideTimes.daysAhead(at(30, 0, 30, Calendar.MARCH), at(29, 0, 30, Calendar.MARCH), sofia))
    }

    @Test fun remindersSurviveSavingAndFollowTheGuide() {
        val r = Reminder("A", at(23, 20), at(23, 21), "Филм: Коледа")
        assertEquals(listOf(r), Reminders.decode(Reminders.encode(listOf(r))))
        assertEquals(emptyList<Reminder>(), Reminders.decode(""))
        val later = Guide(1, mapOf("A" to listOf(show(at(23, 20, 15), 60, "Филм: Коледа"))))
        assertEquals(at(23, 20, 15), Reminders.moved(listOf(r), later).single().startMs)
        assertEquals(listOf(r), Reminders.moved(listOf(r), Guide.EMPTY))
    }
}
