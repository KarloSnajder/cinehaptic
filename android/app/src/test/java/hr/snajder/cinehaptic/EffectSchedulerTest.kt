package hr.snajder.cinehaptic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Jedinični testovi logike sinkronizacije. Izvode se na računalu (JVM), bez mobitela:
 * vrijeme je simulirano lažnim satom pa su rezultati ponovljivi.
 */
class EffectSchedulerTest {

    private var now = 0L
    private lateinit var clock: PlaybackClock
    private lateinit var scheduler: EffectScheduler
    private val played = mutableListOf<String>()
    private val reports = mutableListOf<FiredReport>()

    private fun ev(id: String, at: Long, cat: String = "gunshot") =
        EffectEvent(id, at, cat, EffectType.VIBRATE, 100, 200)

    /** Simulira petlju raspoređivača: tick, pa "spavanje" koliko tick traži. */
    private fun advanceTo(t: Long) {
        while (now < t) now += minOf(scheduler.tick(), t - now).coerceAtLeast(1)
    }

    private fun seek(pos: Long, playing: Boolean = true) {
        clock.update(pos, playing, 1.0, now, 0)
        scheduler.resyncTo(clock.positionMs())
    }

    @Before
    fun setUp() {
        now = 0
        clock = PlaybackClock { now }
        scheduler = EffectScheduler(clock, { played += it.id }, { reports += it })
        scheduler.enabledCategories = setOf("gunshot")
        scheduler.setEvents(listOf(ev("a", 1000), ev("b", 2000), ev("c", 3000), ev("d", 5000), ev("x", 2500, "explosion")))
    }

    @Test fun efektiSeIzvrsavajuNaOznakama() {
        seek(0)
        advanceTo(2100)
        assertEquals(listOf("a", "b"), played)
        assertTrue(reports.all { it.lateMs in 0..1 })
    }

    @Test fun tijekomPauzeNemaEfekata() {
        seek(1500)
        advanceTo(now + 200)
        seek(clock.positionMs(), playing = false)
        advanceTo(now + 10_000)
        assertTrue(played.isEmpty())
    }

    @Test fun iskljucenaKategorijaSeNeIzvrsava() {
        seek(2400)
        advanceTo(now + 200)
        assertFalse("x" in played)
        assertTrue(reports.any { it.event.id == "x" && it.status == FireStatus.DISABLED })
    }

    @Test fun premotavanjeNaprijedPreskaceEfekte() {
        seek(0); advanceTo(500)
        seek(6000); advanceTo(now + 500)
        assertTrue(played.isEmpty())
    }

    @Test fun premotavanjeNatragPonavljaEfektTocnoJednom() {
        seek(0); advanceTo(1500)
        seek(900); advanceTo(now + 300)
        assertEquals(listOf("a", "a"), played)
    }

    @Test fun ispravakProcjeneUnatragNePonavljaEfekt() {
        seek(950); advanceTo(now + 60)
        clock.update(clock.positionMs() - 30, true, 1.0, now, 0)
        advanceTo(now + 100)
        assertEquals(1, played.count { it == "a" })
    }

    @Test fun zakasnioDogadajSePreskace() {
        seek(1500, playing = false)
        clock.update(2400, true, 1.0, now, 0)     // novo stanje bez resinkronizacije
        scheduler.tick()
        assertFalse("b" in played)
        assertTrue(reports.any { it.event.id == "b" && it.status == FireStatus.SKIPPED })
    }

    @Test fun stopSprjecavaSveEfekte() {
        scheduler.muted = true
        seek(0); advanceTo(4000)
        assertTrue(played.isEmpty())
    }

    @Test fun kompenzacijaKasnjenja() {
        clock.update(1000, true, 1.0, now, oneWayLatencyMs = 40)
        assertEquals(1040L, clock.positionMs())
    }
}
