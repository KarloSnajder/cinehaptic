package hr.snajder.cinehaptic

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Zaslon ostaje upaljen dok je aplikacija otvorena – inače bi se Activity zaustavio
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by viewModel.ui.collectAsState()
                MainScreen(state, viewModel)
            }
        }
    }

    // Životni ciklus: efekti se izvršavaju samo dok je aplikacija vidljiva.
    override fun onStart() {
        super.onStart()
        viewModel.setForeground(true)
    }

    override fun onStop() {
        viewModel.setForeground(false)
        super.onStop()
    }
}

@Composable
fun MainScreen(s: UiState, vm: MainViewModel) {
    Scaffold(modifier = Modifier.fillMaxSize()) { inner ->
        Column(
            modifier = Modifier.padding(inner).padding(16.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("CineHaptic", fontSize = 22.sp, fontWeight = FontWeight.Bold)

            // --- veza ---
            val connected = s.connection !is ConnectionStatus.Disconnected && s.connection !is ConnectionStatus.Error
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = s.host,
                    onValueChange = vm::setHost,
                    label = { Text("Adresa laptopa (IP:port)") },
                    singleLine = true,
                    enabled = !connected,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
                if (connected) OutlinedButton(onClick = vm::disconnect) { Text("Prekini") }
                else Button(onClick = vm::connect) { Text("Spoji") }
            }
            Text(statusText(s.connection), color = statusColor(s.connection))

            // --- reprodukcija ---
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        (if (s.playing) "▶  " else "⏸  ") + formatMs(s.positionMs),
                        fontSize = 32.sp, fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "Profil: ${s.movieId ?: "–"} · ${s.eventCount} događaja · RTT: ${s.rttMs?.let { "$it ms" } ?: "–"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // --- STOP ---
            Button(
                onClick = { vm.setMuted(!s.muted) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (s.muted) Color(0xFF3A7D44) else Color(0xFFC0392B),
                ),
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(if (s.muted) "UKLJUČI EFEKTE" else "STOP – ZAUSTAVI SVE EFEKTE", fontWeight = FontWeight.Bold)
            }

            // --- prekidači po kategoriji ---
            if (s.categories.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        for (c in s.categories) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(c.label, Modifier.weight(1f))
                                Switch(
                                    checked = c.id in s.enabledCategories,
                                    onCheckedChange = { vm.toggleCategory(c.id, it) },
                                    enabled = !s.muted,
                                )
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::testVibration, enabled = s.hasVibrator) { Text("Test vibracije") }
                OutlinedButton(onClick = vm::testFlash, enabled = s.hasTorch) { Text("Test bljeskalice") }
            }

            HorizontalDivider()
            Text("Dnevnik", style = MaterialTheme.typography.labelLarge)
            LazyColumn(Modifier.weight(1f)) {
                items(s.log) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

private fun statusText(c: ConnectionStatus): String = when (c) {
    ConnectionStatus.Disconnected -> "Nije spojeno"
    is ConnectionStatus.Connecting -> "Spajanje… (pokušaj ${c.attempt})"
    ConnectionStatus.Connected -> "Spojeno"
    is ConnectionStatus.WaitingToReconnect -> "Veza prekinuta – novi pokušaj za ${c.delayMs / 100 / 10.0} s"
    is ConnectionStatus.Error -> "Greška: ${c.reason}"
}

private fun statusColor(c: ConnectionStatus): Color = when (c) {
    ConnectionStatus.Connected -> Color(0xFF5FBF7A)
    is ConnectionStatus.Connecting, is ConnectionStatus.WaitingToReconnect -> Color(0xFFE0B04A)
    else -> Color(0xFFE0614A)
}
