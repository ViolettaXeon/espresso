@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlin.math.roundToInt

@Composable
fun MixDialog(playlist: Playlist, first: Track, second: Track, library: Library, onSaved: () -> Unit = {}, close: () -> Unit) {
    val initial = remember(playlist.id, first.uri, second.uri) { library.mixSettings(playlist, first, second) }
    var seconds by rememberSaveable { mutableIntStateOf(initial.seconds) }
    var outgoing by rememberSaveable { mutableIntStateOf(initial.outgoingOffset) }
    var incoming by rememberSaveable { mutableIntStateOf(initial.incomingOffset) }
    var curve by rememberSaveable { mutableStateOf(initial.curve) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var syncTempo by rememberSaveable { mutableStateOf(initial.syncTempo) }
    var eq by rememberSaveable { mutableStateOf(initial.eq) }
    var filter by rememberSaveable { mutableStateOf(initial.filter) }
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
    val settings = MixSettings(seconds, outgoing, incoming, curve, syncTempo, eq, filter, effect)
    val leave = {
        library.stopMixPreview()
        close()
    }
    val dismiss = { if (settings == initial) leave() else confirmDiscard = true }
    val preview = library.previewProgress

    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = dismiss) { Text("Cancelar") }
                    Text("Editar transición", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = {
                        library.saveMix(playlist, first, second, settings)
                        onSaved()
                        leave()
                    }) { Text("Guardar") }
                }
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TransitionTrack(first, firstAnalysis)
                if (analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
                TransitionTimeline(curve, firstAnalysis, secondAnalysis, preview)
                FilledTonalButton(
                    enabled = !analyzing,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    onClick = {
                        if (preview == null) library.previewMix(first, second, settings) else library.stopMixPreview()
                    },
                ) { Text(if (preview == null) "Escuchar transición" else "Detener vista previa") }
                library.previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TransitionTrack(second, secondAnalysis)
                val beat = firstAnalysis?.bpm
                if (beat != null) {
                    EffectSelector("Compases", listOf(1, 2, 4, 8, 16),
                        listOf(1, 2, 4, 8, 16).minBy { kotlin.math.abs(it * 240f / beat - seconds) },
                        { "${it} compases" }, preview == null) {
                        seconds = (it * 240f / beat).roundToInt().coerceIn(1, 60)
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EffectSelector("Volumen", MixCurve.entries, curve, MixCurve::label, preview == null) { curve = it }
                    EffectSelector("EQ", MixEq.entries, eq, MixEq::label, preview == null) { eq = it }
                    EffectSelector("Filtro", MixFilter.entries, filter, MixFilter::label, preview == null) { filter = it }
                    EffectSelector("Efecto", MixEffect.entries, effect, MixEffect::label, preview == null) { effect = it }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransitionPreset.entries.forEach { choice ->
                        FilterChip(selected = choice.matches(settings), enabled = preview == null,
                            label = { Text(choice.label) }, onClick = {
                                curve = choice.curve
                                eq = choice.eq
                                filter = choice.filter
                                effect = choice.effect
                                choice.seconds?.let { seconds = it }
                            })
                    }
                }
                Text("Duración · $seconds s")
                Slider(seconds.toFloat(), { seconds = it.roundToInt() }, valueRange = 1f..60f, steps = 58,
                    enabled = preview == null)
                Text("Salida · $outgoing s antes del final")
                Slider(outgoing.toFloat(), { outgoing = it.roundToInt() }, valueRange = 0f..60f, steps = 59,
                    enabled = preview == null)
                Text("Entrada · $incoming s desde el inicio")
                Slider(incoming.toFloat(), { incoming = it.roundToInt() }, valueRange = 0f..60f, steps = 59,
                    enabled = preview == null)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(checked = syncTempo, onCheckedChange = { syncTempo = it },
                        enabled = preview == null && firstAnalysis?.bpm != null && secondAnalysis?.bpm != null)
                    Text("Sincronizar tempo")
                }
            }
        }
    }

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

private enum class TransitionPreset(
    val label: String,
    val curve: MixCurve,
    val eq: MixEq = MixEq.None,
    val filter: MixFilter = MixFilter.None,
    val effect: MixEffect = MixEffect.None,
    val seconds: Int? = null,
) {
    Auto("Auto", MixCurve.Smooth),
    Fade("Fundido", MixCurve.Smooth, MixEq.BassSwap),
    Crescendo("Crescendo", MixCurve.Overlap, MixEq.BassEnd, MixFilter.Split),
    BassWave("Onda de graves", MixCurve.Overlap, MixEq.BassSwap, MixFilter.LowBoth),
    Gradual("Gradual", MixCurve.FadeInOut, MixEq.BassSwap, MixFilter.HighBoth),
    Cut("Corte", MixCurve.Cut),
    Dissolve("Disolver", MixCurve.CutFadeIn, MixEq.BassEnd, MixFilter.HighMidOutgoing, MixEffect.Echo),
    Impact("Impacto", MixCurve.CutFadeIn, MixEq.BassEnd, MixFilter.HighMidOutgoing, MixEffect.Reverb),
    WarmEcho("Eco cálido", MixCurve.Smooth, MixEq.BassSwap, effect = MixEffect.ReverbMid),
    ShortLowPass("Paso bajo corto", MixCurve.Smooth, MixEq.BassSwap, MixFilter.LowBoth, seconds = 5),
    ShortSplit("Filtro dividido corto", MixCurve.Smooth, MixEq.BassSwap, MixFilter.Split, seconds = 5);

    fun matches(settings: MixSettings): Boolean =
        curve == settings.curve && eq == settings.eq && filter == settings.filter &&
            effect == settings.effect && (seconds == null || seconds == settings.seconds)
}

@Composable
private fun TransitionTrack(track: Track, analysis: AudioAnalysis?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AsyncImage(
            model = track.artwork,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            contentScale = ContentScale.Crop,
        )
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            analysis?.bpm?.let { Text("$it BPM", style = MaterialTheme.typography.labelSmall) }
            if (track.duration > 0) {
                Text("${track.duration / 60}:${(track.duration % 60).toString().padStart(2, '0')}",
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun TransitionTimeline(curve: MixCurve, first: AudioAnalysis?, second: AudioAnalysis?, progress: Float?) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh) {
        Canvas(Modifier.fillMaxWidth().height(184.dp).padding(12.dp)) {
            val laneHeight = size.height / 2
            listOf(first, second).forEachIndexed { lane, analysis ->
                val center = laneHeight * (lane + .5f)
                drawLine(scheme.outlineVariant, Offset(0f, center), Offset(size.width, center))
                val samples = analysis?.waveform.orEmpty()
                if (samples.isNotEmpty()) {
                    val spacing = size.width / samples.size
                    samples.forEachIndexed { index, amplitude ->
                        val x = (index + .5f) * spacing
                        val halfHeight = amplitude.coerceIn(0f, 1f) * laneHeight * .42f
                        drawLine(scheme.onSurfaceVariant, Offset(x, center - halfHeight), Offset(x, center + halfHeight),
                            strokeWidth = spacing.coerceAtLeast(1f), cap = StrokeCap.Round)
                    }
                }
                val path = Path()
                for (step in 0..100) {
                    val fraction = step / 100f
                    val (outgoing, incoming) = curve.gains(fraction)
                    val gain = if (lane == 0) outgoing else incoming
                    val y = laneHeight * (lane + .95f - gain * .9f)
                    if (step == 0) path.moveTo(0f, y) else path.lineTo(size.width * fraction, y)
                }
                drawPath(path, if (lane == 0) scheme.primary else scheme.tertiary, style = Stroke(width = 2.dp.toPx()))
            }
            progress?.let {
                val x = size.width * it.coerceIn(0f, 1f)
                drawLine(scheme.onSurface, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
            }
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
