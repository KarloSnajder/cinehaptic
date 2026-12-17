package hr.snajder.cinehaptic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Ono što raspoređivač poziva kad treba izvršiti efekt (na Androidu: EffectPlayer). */
fun interface EffectSink {
    fun play(event: EffectEvent)
}

enum class FireStatus { FIRED, DISABLED, SKIPPED }

/**
 * @param estimatedPositionMs procijenjena pozicija u trenutku izvršavanja
 * @param lateMs koliko je efekt zakasnio u odnosu na oznaku (može biti i malo negativan
 *               ako je procjena pozicije u međuvremenu ispravljena)
 */
data class FiredReport(
    val event: EffectEvent,
    val estimatedPositionMs: Long,
    val lateMs: Long,
    val status: FireStatus,
)

/**
 * Raspoređivač efekata: prati procijenjenu poziciju i izvršava efekte čije su oznake dosegnute.
 *
 * Pravila:
 *  - svaki događaj izvršava se najviše jednom (skup [handled] s ID-ovima obrađenih događaja)
 *  - događaj koji je zakasnio više od [lateToleranceMs] ne izvršava se nego se bilježi kao preskočen
 *    (npr. aplikacija je bila zaustavljena ili je stiglo staro stanje)
 *  - pri premotavanju se poziva [resyncTo]: događaji prije nove pozicije označe se kao obrađeni,
 *    a oni nakon nje ponovno postaju "na čekanju"
 */
class EffectScheduler(
    private val clock: PlaybackClock,
    private val sink: EffectSink,
    private val onReport: (FiredReport) -> Unit,
    private val lateToleranceMs: Long = 250,
) {
    private val lock = Any()
    private var events: List<EffectEvent> = emptyList()   // sortirano po atMs
    private val handled = HashSet<String>()
    private var job: Job? = null

    /** Kategorije koje je korisnik uključio. */
    @Volatile var enabledCategories: Set<String> = emptySet()

    /** Glavni prekidač "STOP": efekti se ne izvršavaju, ali se i dalje označavaju kao obrađeni. */
    @Volatile var muted: Boolean = false

    fun setEvents(newEvents: List<EffectEvent>) = synchronized(lock) {
        events = newEvents.sortedBy { it.atMs }
        resyncLocked(clock.positionMs())
    }

    fun resyncTo(positionMs: Long) = synchronized(lock) { resyncLocked(positionMs) }

    private fun resyncLocked(positionMs: Long) {
        handled.clear()
        for (e in events) if (e.atMs < positionMs) handled += e.id
    }

    /** Jedan prolaz provjere. Vraća broj ms do sljedeće provjere. Javno zbog testiranja. */
    fun tick(): Long {
        if (!clock.playing) return IDLE_DELAY_MS
        val pos = clock.positionMs()
        val due = ArrayList<FiredReport>()
        var nextAt: Long? = null

        synchronized(lock) {
            for (e in events) {
                if (e.id in handled) continue
                if (e.atMs > pos) { nextAt = e.atMs; break }     // lista je sortirana
                handled += e.id
                val late = pos - e.atMs
                val status = when {
                    late > lateToleranceMs -> FireStatus.SKIPPED
                    muted || e.category !in enabledCategories -> FireStatus.DISABLED
                    else -> FireStatus.FIRED
                }
                due += FiredReport(e, pos, late, status)
            }
        }

        // Efekti se izvršavaju izvan zaključavanja kako ne bi blokirali ostale niti
        for (r in due) {
            if (r.status == FireStatus.FIRED) sink.play(r.event)
            onReport(r)
        }

        // Spavamo točno do sljedeće oznake (najviše MAX_DELAY_MS, kako bismo brzo uočili
        // ispravak pozicije ili pauzu)
        val wait = nextAt?.let { ((it - pos) / clock.rate()).toLong() } ?: MAX_DELAY_MS
        return wait.coerceIn(1, MAX_DELAY_MS)
    }

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) delay(tick())
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        const val MAX_DELAY_MS = 20L
        const val IDLE_DELAY_MS = 50L
    }
}
