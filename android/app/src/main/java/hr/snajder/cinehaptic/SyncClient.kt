package hr.snajder.cinehaptic

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

sealed interface ConnectionStatus {
    data object Disconnected : ConnectionStatus
    data class Connecting(val attempt: Int) : ConnectionStatus
    data object Connected : ConnectionStatus
    data class WaitingToReconnect(val attempt: Int, val delayMs: Long, val reason: String) : ConnectionStatus
    data class Error(val reason: String) : ConnectionStatus
}

/**
 * WebSocket klijent (OkHttp) s automatskim ponovnim povezivanjem.
 *
 * OkHttp poziva povratne funkcije na svojim mrežnim nitima. Trenutak primitka poruke bilježi
 * se odmah u toj niti, a obrada se zatim prebacuje u [scope] (glavna nit ViewModela), tako da
 * se cijelo stanje aplikacije mijenja samo iz jedne niti.
 */
class SyncClient(
    private val scope: CoroutineScope,
    private val deviceName: String,
    private val onStatus: (ConnectionStatus) -> Unit,
    private val onMessage: (msg: ServerMessage, receivedAtMs: Long) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // WebSocket veza namjerno dugo miruje
        .pingInterval(5, TimeUnit.SECONDS)       // ping/pong okviri protokola: otkrivanje "mrtve" veze
        .build()

    private var socket: WebSocket? = null
    private var url: String? = null
    private var wantConnected = false
    private var attempt = 0
    private var generation = 0          // povratne funkcije starih veza se ignoriraju
    private var reconnectJob: Job? = null
    private var pingJob: Job? = null

    fun connect(hostAndPort: String) {
        disconnect()
        url = "ws://${hostAndPort.trim()}/ws"
        wantConnected = true
        attempt = 0
        open()
    }

    fun disconnect() {
        wantConnected = false
        reconnectJob?.cancel()
        pingJob?.cancel()
        generation++
        socket?.close(1000, "Korisnik je prekinuo vezu")
        socket = null
        onStatus(ConnectionStatus.Disconnected)
    }

    fun send(text: String): Boolean = socket?.send(text) ?: false

    private fun open() {
        val target = url ?: return
        val gen = ++generation
        attempt++
        onStatus(ConnectionStatus.Connecting(attempt))

        val request = try {
            Request.Builder().url(target).build()
        } catch (e: IllegalArgumentException) {
            wantConnected = false
            onStatus(ConnectionStatus.Error("Neispravna adresa: $target"))
            return
        }

        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (gen != generation) return@launch
                    attempt = 0
                    onStatus(ConnectionStatus.Connected)
                    webSocket.send(Protocol.hello(deviceName))
                    startPing(webSocket, gen)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val receivedAt = SystemClock.elapsedRealtime()   // prije promjene niti!
                val msg = Protocol.parse(text) ?: return
                scope.launch { if (gen == generation) onMessage(msg, receivedAt) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch { if (gen == generation) handleDrop("Poslužitelj je zatvorio vezu ($code)") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch { if (gen == generation) handleDrop(t.message ?: t.javaClass.simpleName) }
            }
        })
    }

    private fun handleDrop(reason: String) {
        pingJob?.cancel()
        socket = null
        if (!wantConnected) {
            onStatus(ConnectionStatus.Disconnected)
            return
        }
        // Eksponencijalno povećanje razmaka: 0,5 s, 1 s, 2 s, 4 s ... najviše 10 s,
        // uz malo slučajnog odstupanja (jitter)
        val backoff = min(10_000L, 500L shl min(attempt - 1, 5)) + Random.nextLong(0, 250)
        onStatus(ConnectionStatus.WaitingToReconnect(attempt, backoff, reason))
        reconnectJob = scope.launch {
            delay(backoff)
            if (wantConnected) open()
        }
    }

    /** Aplikacijski ping svake sekunde: služi za mjerenje RTT-a (poslužitelj vraća t0). */
    private fun startPing(ws: WebSocket, gen: Int) {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive && gen == generation) {
                ws.send(Protocol.ping(SystemClock.elapsedRealtime()))
                delay(1000)
            }
        }
    }
}
