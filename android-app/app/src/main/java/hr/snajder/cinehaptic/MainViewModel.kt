package hr.snajder.cinehaptic

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlin.math.abs

data class UiState(
    val host: String = "",
    val connection: ConnectionStatus = ConnectionStatus.Disconnected,
    val positionMs: Long = 0,
    val playing: Boolean = false,
    val rttMs: Long? = null,
    val movieId: String? = null,
    val eventCount: Int = 0,
    val categories: List<Category> = emptyList(),
    val enabledCategories: Set<String> = emptySet(),
    val muted: Boolean = false,
    val hasVibrator: Boolean = true,
    val hasTorch: Boolean = true,
    val log: List<String> = emptyList(),
)

/**
 * ViewModel preživljava promjene konfiguracije (npr. rotaciju zaslona), pa se WebSocket veza
 * ne prekida kad se Activity ponovno stvori. Veza se zatvara u onCleared().
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("cinehaptic", Context.MODE_PRIVATE)
    private val clock = PlaybackClock { SystemClock.elapsedRealtime() }
    private val effects = EffectPlayer(app)
    private val scheduler = EffectScheduler(clock, effects, ::onReport)

    private val _ui = MutableStateFlow(
        UiState(
            host = prefs.getString("host", "192.168.1.10:8080")!!,
            hasVibrator = effects.hasVibrator,
            hasTorch = effects.hasTorch,
        )
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val client = SyncClient(
        scope = viewModelScope,
        deviceName = Build.MODEL,
        onStatus = ::onStatus,
        onMessage = ::onMessage,
    )

    private var sessionId: String? = null
    private var lastSeq = -1L
    private val rttSamples = ArrayDeque<Long>()
    private var inForeground = true

    init {
        // Raspoređivač radi na pozadinskoj niti (Dispatchers.Default), neovisno o crtanju UI-ja
        scheduler.start(viewModelScope + Dispatchers.Default)
        // Prikaz pozicije osvježava se 10 puta u sekundi
        viewModelScope.launch {
            while (isActive) {
                _ui.update { it.copy(positionMs = clock.positionMs(), playing = clock.playing) }
                delay(100)
            }
        }
    }

    // ---------------- korisničke akcije ----------------

    fun setHost(host: String) = _ui.update { it.copy(host = host) }

    fun connect() {
        val host = _ui.value.host.trim()
        prefs.edit().putString("host", host).apply()
        log("Spajanje na $host")
        client.connect(host)
    }

    fun disconnect() = client.disconnect()

    fun toggleCategory(id: String, enabled: Boolean) {
        val set = _ui.value.enabledCategories.let { if (enabled) it + id else it - id }
        scheduler.enabledCategories = set
        _ui.update { it.copy(enabledCategories = set) }
    }

    /** Gumb STOP: trenutno prekida sve efekte i ne izvršava nove dok se ne uključi ponovno. */
    fun setMuted(muted: Boolean) {
        scheduler.muted = muted || !inForeground
        if (muted) effects.stopAll()
        _ui.update { it.copy(muted = muted) }
        log(if (muted) "Svi efekti zaustavljeni" else "Efekti ponovno uključeni")
    }

    fun testVibration() = effects.vibrate(300, 255)
    fun testFlash() = effects.flash(300)

    /** Aplikacija izvršava efekte samo dok je u prvom planu (vidi MainActivity.onStop). */
    fun setForeground(foreground: Boolean) {
        inForeground = foreground
        scheduler.muted = _ui.value.muted || !foreground
        if (!foreground) effects.stopAll()
    }

    // ---------------- mrežni događaji ----------------

    private fun onStatus(status: ConnectionStatus) {
        _ui.update { it.copy(connection = status) }
        when (status) {
            is ConnectionStatus.Connected -> log("Spojeno")
            is ConnectionStatus.WaitingToReconnect -> log("Veza prekinuta: ${status.reason}")
            is ConnectionStatus.Error -> log(status.reason)
            else -> {}
        }
        if (status !is ConnectionStatus.Connected) {
            // Bez veze nemamo pouzdanu informaciju o filmu: zaustavljamo procjenu i efekte
            clock.freeze()
            effects.stopAll()
        }
    }

    private fun onMessage(msg: ServerMessage, receivedAtMs: Long) {
        when (msg) {
            is ServerMessage.Welcome -> {
                if (msg.sessionId != sessionId) {
                    // Nova instanca poslužitelja: njeni redni brojevi kreću ispočetka
                    sessionId = msg.sessionId
                    lastSeq = -1
                }
            }

            is ServerMessage.ProfileMsg -> {
                val p = msg.profile
                scheduler.setEvents(p.events)
                val allIds = p.categories.map { it.id }.toSet()
                // Pri prvom profilu sve su kategorije uključene; kasnije se čuva izbor korisnika
                val enabled = if (_ui.value.categories.isEmpty()) allIds
                              else _ui.value.enabledCategories.intersect(allIds) + (allIds - _ui.value.categories.map { it.id }.toSet())
                scheduler.enabledCategories = enabled
                _ui.update {
                    it.copy(movieId = p.movieId, eventCount = p.events.size, categories = p.categories, enabledCategories = enabled)
                }
                log("Profil \"${p.movieId}\": ${p.events.size} događaja")
            }

            is ServerMessage.State -> handleState(msg, receivedAtMs)

            is ServerMessage.Pong -> {
                val rtt = SystemClock.elapsedRealtime() - msg.t0
                rttSamples.addLast(rtt)
                if (rttSamples.size > 15) rttSamples.removeFirst()
                client.send(Protocol.metrics(rtt))
                _ui.update { it.copy(rttMs = rtt) }
            }
        }
    }

    private fun handleState(s: ServerMessage.State, receivedAtMs: Long) {
        // Zastarjela poruka (stigla je novija): odbacujemo je
        if (s.seq < lastSeq) {
            Log.d(TAG, "Odbačena zastarjela poruka seq=${s.seq} (zadnja $lastSeq)")
            return
        }
        lastSeq = s.seq

        val before = clock.positionMs()
        clock.update(s.positionMs, s.playing, s.rate, receivedAtMs, oneWayLatencyMs())
        val after = clock.positionMs()

        // Premotavanje: eksplicitno (seek), nakon (ponovnog) spajanja (sync) ili veliki skok
        // koji znači da smo propustili poruku o premotavanju
        val jumped = abs(after - before) > SEEK_THRESHOLD_MS
        if (s.reason == "seek" || s.reason == "sync" || jumped) {
            scheduler.resyncTo(after)
            if (s.reason != "sync") effects.stopAll()   // efekt iz stare scene se prekida
            log("Resinkronizacija (${s.reason}) na ${formatMs(after)}")
        } else if (s.reason == "pause" || s.reason == "buffering" || s.reason == "ended") {
            log("Pauza na ${formatMs(after)}")
        } else if (s.reason == "play") {
            log("Reprodukcija od ${formatMs(after)}")
        }

        if (s.reason == "tick") Log.d(TAG, "Ispravak procjene: ${after - before} ms")
    }

    /** Medijan zadnjih RTT mjerenja / 2. Medijan je otporniji na pojedinačne skokove od prosjeka. */
    private fun oneWayLatencyMs(): Long {
        if (rttSamples.isEmpty()) return 0
        val sorted = rttSamples.sorted()
        return sorted[sorted.size / 2] / 2
    }

    // ---------------- izvješća ----------------

    private fun onReport(r: FiredReport) {
        // Poziva se iz niti raspoređivača; slanje putem OkHttpa je sigurno iz bilo koje niti
        client.send(Protocol.report(r, _ui.value.rttMs))
        Log.i(TAG, "${r.status} ${r.event.id} ${r.event.category} odstupanje=${r.lateMs} ms")
        viewModelScope.launch {
            val tag = when (r.status) {
                FireStatus.FIRED -> "✓"
                FireStatus.DISABLED -> "isključen"
                FireStatus.SKIPPED -> "preskočen"
            }
            log("${formatMs(r.event.atMs)} ${r.event.category} $tag (${signed(r.lateMs)} ms)")
        }
    }

    private fun log(line: String) {
        _ui.update { it.copy(log = (listOf(line) + it.log).take(40)) }
    }

    override fun onCleared() {
        client.disconnect()
        scheduler.stop()
        effects.stopAll()
    }

    companion object {
        private const val TAG = "CineHaptic"
        const val SEEK_THRESHOLD_MS = 1000L
    }
}

fun formatMs(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    return "%02d:%02d.%03d".format(t / 60000, (t % 60000) / 1000, t % 1000)
}

private fun signed(v: Long) = if (v >= 0) "+$v" else "$v"
