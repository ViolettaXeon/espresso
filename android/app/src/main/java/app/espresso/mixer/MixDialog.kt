package app.espresso.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlin.math.roundToInt

@Composable
fun MixDialog(playlist: Playlist, first: Track, second: Track, library: Library, close: () -> Unit) {
    val initial = remember(playlist.id, first.uri, second.uri) { library.mixSettings(playlist, first, second) }
    var seconds by rememberSaveable { mutableIntStateOf(initial.seconds) }
    var outgoing by rememberSaveable { mutableIntStateOf(initial.outgoingOffset) }
    var incoming by rememberSaveable { mutableIntStateOf(initial.incomingOffset) }
    var curve by rememberSaveable { mutableStateOf(initial.curve) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var syncTempo by rememberSaveable { mutableStateOf(initial.syncTempo) }
    var firstAnalysis by remember(first.uri) { mutableStateOf<AudioAnalysis?>(null) }
    var secondAnalysis by remember(second.uri) { mutableStateOf<AudioAnalysis?>(null) }
    var analyzing by remember { mutableStateOf(true) }
    LaunchedEffect(first.uri, second.uri) {
        analyzing = true
        kotlinx.coroutines.coroutineScope {
            val outgoingAnalysis = async { library.analyze(first) }
            val incomingAnalysis = async { library.analyze(second) }
            firstAnalysis = outgoingAnalysis.await()
            secondAnalysis = incomingAnalysis.await()
        }
        analyzing = false
    }
    val settings = MixSettings(seconds, outgoing, incoming, curve, syncTempo)
    val leave = {
        library.stopMixPreview()
        close()
    }
    val dismiss = { if (settings == initial) leave() else confirmDiscard = true }
    val preview = library.previewProgress

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Editar transición") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${first.title} → ${second.title}")
                if (analyzing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Analizando tempo…")
                } else {
                    TrackWaveform(first, firstAnalysis)
                    TrackWaveform(second, secondAnalysis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(checked = syncTempo, onCheckedChange = { syncTempo = it }, enabled = preview == null)
                    Text("Sincronizar tempos compatibles")
                }
                MixCurve.entries.forEach { option ->
                    FilterChip(selected = curve == option, onClick = { curve = option }, enabled = preview == null,
                        label = { Text(option.label) })
                }
                Text("Duración · $seconds s")
                Slider(seconds.toFloat(), { seconds = it.roundToInt() }, valueRange = 1f..30f, steps = 28,
                    enabled = preview == null)
                Text("Salida de la primera pista · $outgoing s antes del final")
                Slider(outgoing.toFloat(), { outgoing = it.roundToInt() }, valueRange = 0f..30f, steps = 29,
                    enabled = preview == null)
                Text("Entrada de la segunda pista · $incoming s desde el inicio")
                Slider(incoming.toFloat(), { incoming = it.roundToInt() }, valueRange = 0f..30f, steps = 29,
                    enabled = preview == null)
                FilledTonalButton(enabled = !analyzing, onClick = {
                    if (preview == null) library.previewMix(first, second, settings) else library.stopMixPreview()
                }) { Text(if (preview == null) "Escuchar transición" else "Detener vista previa") }
                if (preview != null) LinearProgressIndicator(progress = { preview }, modifier = Modifier.fillMaxWidth())
                library.previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { library.saveMix(playlist, first, second, settings); leave() }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cerrar") } }
    )

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Hay cambios sin guardar") },
            text = { Text("Puedes descartar los cambios de esta transición o volver al editor.") },
            confirmButton = { TextButton(onClick = leave) { Text("Descartar") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Volver") } }
        )
    }
}

@Composable
private fun TrackWaveform(track: Track, analysis: AudioAnalysis?) {
    val color = MaterialTheme.colorScheme.primary
    Text("${track.title} · ${analysis?.bpm?.let { "$it BPM" } ?: "BPM indeterminado"}",
        style = MaterialTheme.typography.labelMedium)
    val waveform = analysis?.waveform.orEmpty()
    if (waveform.isEmpty()) return
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        val spacing = size.width / waveform.size
        waveform.forEachIndexed { index, amplitude ->
            val x = (index + .5f) * spacing
            val half = size.height * amplitude.coerceAtLeast(.05f) / 2
            drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half),
                strokeWidth = spacing * .55f, cap = StrokeCap.Round)
        }
    }
}
