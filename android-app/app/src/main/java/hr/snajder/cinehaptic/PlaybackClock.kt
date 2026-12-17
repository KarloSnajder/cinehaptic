package hr.snajder.cinehaptic

/**
 * Lokalna procjena pozicije reprodukcije.
 *
 * Poruke stanja stižu otprilike jednom u sekundi. Između njih mobitel poziciju računa sam:
 *   pozicija = sidrišna pozicija + (sada − trenutak sidra) × brzina
 * Za "sada" koristi se monotoni sat (SystemClock.elapsedRealtime), koji se ne mijenja kad
 * korisnik ili mreža promijene vrijeme sustava. Satovi laptopa i mobitela se ne uspoređuju.
 *
 * @param now izvor vremena u ms; u aplikaciji elapsedRealtime, u testovima lažni sat
 */
class PlaybackClock(private val now: () -> Long) {

    private var anchorPositionMs = 0L
    private var anchorTimeMs = 0L
    private var rate = 1.0

    @get:Synchronized
    var playing = false
        private set

    /**
     * Postavlja novo sidro na temelju primljene poruke stanja.
     *
     * @param receivedAtMs trenutak primitka poruke (lokalni monotoni sat), uhvaćen odmah
     *                     u mrežnoj niti, prije prebacivanja na glavnu nit
     * @param oneWayLatencyMs procjena kašnjenja poslužitelj → mobitel (RTT / 2)
     */
    @Synchronized
    fun update(positionMs: Long, playing: Boolean, rate: Double, receivedAtMs: Long, oneWayLatencyMs: Long) {
        // Poruka opisuje stanje iz trenutka slanja; dok je putovala, film je napredovao.
        anchorPositionMs = if (playing) positionMs + (oneWayLatencyMs * rate).toLong() else positionMs
        anchorTimeMs = receivedAtMs
        this.playing = playing
        this.rate = rate
    }

    @Synchronized
    fun positionMs(): Long =
        if (playing) anchorPositionMs + ((now() - anchorTimeMs) * rate).toLong()
        else anchorPositionMs

    @Synchronized
    fun rate(): Double = rate

    /** Zamrzava procjenu na trenutnoj poziciji (npr. pri prekidu veze). */
    @Synchronized
    fun freeze() {
        anchorPositionMs = positionMs()
        anchorTimeMs = now()
        playing = false
    }
}
