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
    var bars by rememberSaveable { mutableIntStateOf(initial.bars) }
    var extraMs by rememberSaveable { mutableIntStateOf(initial.extraMs) }
    var loop by rememberSaveable { mutableIntStateOf(initial.loopBeats) }
    var outgoing by rememberSaveable { mutableIntStateOf(initial.outgoingOffset) }
    var incoming by rememberSaveable { mutableIntStateOf(initial.incomingOffset) }
    var curve by rememberSaveable { mutableStateOf(initial.curve) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var syncTempo by rememberSaveable { mutableStateOf(initial.syncTempo) }
    var eq by rememberSaveable { mutableStateOf(initial.eq) }
    var filter by rememberSaveable { mutableStateOf(initial.filter) }
    var level by rememberSaveable { mutableIntStateOf(initial.effectLevel) }
    var feedback by rememberSaveable { mutableIntStateOf(initial.echoFeedback) }
    var repeats by rememberSaveable { mutableIntStateOf(initial.echoRepeats) }
    var decay by rememberSaveable { mutableDoubleStateOf(initial.reverbSeconds) }
    var matchLevels by rememberSaveable { mutableStateOf(initial.matchLevels) }
    var effect by rememberSaveable { mutableStateOf(initial.effect) }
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
    val settings = MixSettings(seconds, outgoing, incoming, curve, syncTempo, eq, filter, effect, bars, loop, extraMs,
        level, feedback, repeats, decay, matchLevels)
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
                EffectSelector("Ecualización", MixEq.entries, eq, MixEq::label, preview == null) { eq = it }
                EffectSelector("Filtro", MixFilter.entries, filter, MixFilter::label, preview == null) { filter = it }
                EffectSelector("Efecto", MixEffect.entries, effect, MixEffect::label, preview == null) { effect = it }
                if (effect != MixEffect.None) {
                    Text("Intensidad del efecto · $level %")
                    Slider(level.toFloat(), { level = it.roundToInt() }, valueRange = 0f..100f, enabled = preview == null)
                    if (effect == MixEffect.Reverb) {
                        Text("Duración de la reverberación · $decay s")
                        Slider(decay.toFloat(), { decay = (it * 10).roundToInt() / 10.0 },
                            valueRange = .4f..3f, steps = 25, enabled = preview == null)
                    } else {
                        Text("Realimentación del eco · $feedback %")
                        Slider(feedback.toFloat(), { feedback = it.roundToInt() }, valueRange = 0f..85f, enabled = preview == null)
                        Text("Repeticiones del eco · $repeats")
                        Slider(repeats.toFloat(), { repeats = it.roundToInt() }, valueRange = 1f..8f, steps = 6, enabled = preview == null)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(checked = matchLevels, onCheckedChange = { matchLevels = it }, enabled = preview == null)
                    Text("Equilibrar niveles durante la mezcla")
                }
                EffectSelector("Bucle", listOf(0, 1, 2, 4), loop,
                    { when (it) { 0 -> "Ninguno"; 1 -> "1 pulso"; else -> "$it pulsos" } }, preview == null) { loop = it }
                EffectSelector("Duración", listOf(0, 1, 2, 4, 8, 16), bars,
                    { when (it) { 0 -> "Segundos"; 1 -> "1 compás"; else -> "$it compases" } }, preview == null) { bars = it }
                Text("${settings.durationMs(firstAnalysis?.bpm) / 1000.0} s")
                if (bars == 0) {
                    Slider(seconds + extraMs / 1000f, {
                        val tenths = (it * 10).roundToInt()
                        seconds = tenths / 10
                        extraMs = tenths % 10 * 100
                    }, valueRange = 1f..30f, enabled = preview == null)
                } else if (firstAnalysis?.bpm == null) Text("Se usan 120 BPM hasta detectar el tempo.")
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

@Composable
private fun <T> EffectSelector(label: String, options: List<T>, selected: T, title: (T) -> String,
    enabled: Boolean, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) {
            Text("$label · ${title(selected)}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(title(option)) }, onClick = {
                    select(option)
                    expanded = false
                })
            }
        }
    }
}
