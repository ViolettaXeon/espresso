@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.espresso.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import moe.rukamori.archivetune.R
import kotlinx.coroutines.delay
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
    var advanced by rememberSaveable { mutableStateOf(initial.advanced) }
    val settings = MixSettings(seconds, outgoing, incoming, curve, syncTempo, eq, filter, effect, advanced)
    var detectedTempo by remember(first.uri) { mutableStateOf<Int?>(null) }
    val tempo = advanced.bpmA.takeIf { it > 0 } ?: detectedTempo
    val estimatedDuration = settings.durationMs(tempo).coerceAtLeast(1000)
    val outgoingStart = (advanced.startA ?: if (first.duration > 0)
        first.duration - outgoing - estimatedDuration / 1000f else 0f).coerceAtLeast(0f)
    val incomingStart = settings.incomingStartMs() / 1000f
    val outgoingWindow = ((outgoingStart - 4).toInt().coerceAtLeast(0) / 5) * 5
    val incomingWindow = ((incomingStart - 4).toInt().coerceAtLeast(0) / 5) * 5
    LaunchedEffect(first.uri, second.uri, outgoingWindow, incomingWindow) {
        analyzing = true
        try {
            delay(250)
            kotlinx.coroutines.coroutineScope {
                val nextOutgoing = async { library.analyzeWindow(first, outgoingWindow) }
                val nextIncoming = async { library.analyzeWindow(second, incomingWindow) }
                firstAnalysis = nextOutgoing.await()
                if (detectedTempo == null) detectedTempo = firstAnalysis?.bpm
                secondAnalysis = nextIncoming.await()
            }
        } finally {
            analyzing = false
        }
    }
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
                    IconButton(onClick = dismiss) {
                        Icon(painterResource(R.drawable.close), contentDescription = "Cerrar editor")
                    }
                    Text("Editar transición", style = MaterialTheme.typography.titleMedium)
                    FilledTonalButton(onClick = {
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
                val available = preview == null
                val bars = listOf(0, 1, 2, 4, 8, 16)
                TransitionTrack(first, firstAnalysis, advanced.bpmA)
                Box(Modifier.fillMaxWidth()) {
                    TransitionTimeline(settings, firstAnalysis, secondAnalysis, preview,
                        outgoingStart, incomingStart, estimatedDuration / 1000f, tempo)
                    FilledTonalIconButton(
                        modifier = Modifier.align(Alignment.Center),
                        onClick = {
                            if (preview == null) library.previewMix(first, second, settings) else library.stopMixPreview()
                        },
                    ) {
                        Icon(painterResource(if (preview == null) R.drawable.play else R.drawable.espresso_stop_preview),
                            contentDescription = if (preview == null) "Escuchar transición" else "Detener vista previa")
                    }
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        EffectSelector("Compases", bars, advanced.bars,
                            { if (it == 0) "${seconds} s" else "$it compases" }, available, compact = true) {
                            advanced = advanced.copy(bars = it)
                        }
                    }
                }
                if (analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!analyzing && (firstAnalysis?.waveform.isNullOrEmpty() || secondAnalysis?.waveform.isNullOrEmpty())) {
                    Text("Forma de onda no disponible para alguna pista.", style = MaterialTheme.typography.bodySmall)
                }
                library.previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TransitionTrack(second, secondAnalysis, advanced.bpmB)
                Text("Preajustes", style = MaterialTheme.typography.labelLarge)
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
                                advanced = advanced.copy(bars = choice.bars, loopBeats = choice.loop,
                                    targetBpm = if (choice == TransitionPreset.Auto) 0 else advanced.targetBpm)
                            })
                    }
                }
                EffectSelector("Volumen", MixCurve.entries, curve, MixCurve::label, available) { curve = it }
                EffectSelector("Ecualizador", MixEq.entries, eq, MixEq::label, available) { eq = it }
                EffectSelector("Filtro", MixFilter.entries, filter, MixFilter::label, available) { filter = it }
                EffectSelector("Efectos", MixEffect.entries, effect, MixEffect::label, available) { effect = it }
                EffectSelector("Bucles", bars, advanced.loopBeats,
                    { if (it == 0) "Ninguno" else "$it pulsos" }, available) {
                    advanced = advanced.copy(loopBeats = it)
                }
                ListItem(
                    headlineContent = { Text("Sincronización de ritmos") },
                    trailingContent = {
                        Switch(checked = syncTempo, onCheckedChange = { syncTempo = it }, enabled = available)
                    },
                )
                HorizontalDivider()
                Text("Temporización avanzada", style = MaterialTheme.typography.titleMedium)
                AdvancedNumber("Límite de solapamiento (s)", advanced.overlapLimit.takeIf { it > 0f }, available, 0f..120f) {
                    advanced = advanced.copy(overlapLimit = it ?: 0f)
                }
                AdvancedNumber("BPM de salida", advanced.bpmA.takeIf { it > 0 }?.toFloat(), available, 40f..240f) {
                    advanced = advanced.copy(bpmA = it?.roundToInt() ?: 0)
                }
                AdvancedNumber("BPM de entrada", advanced.bpmB.takeIf { it > 0 }?.toFloat(), available, 40f..240f) {
                    advanced = advanced.copy(bpmB = it?.roundToInt() ?: 0)
                }
                AdvancedNumber("BPM objetivo", advanced.targetBpm.takeIf { it > 0 }?.toFloat(), available, 40f..179f) {
                    advanced = advanced.copy(targetBpm = it?.roundToInt() ?: 0)
                }
                AdvancedNumber("Inicio absoluto A (s)", advanced.startA, available, 0f..86_400f) {
                    advanced = advanced.copy(startA = it)
                }
                AdvancedNumber("Inicio absoluto B (s)", advanced.startB, available, 0f..86_400f) {
                    advanced = advanced.copy(startB = it)
                }
                if (curve == MixCurve.Custom) EnvelopeControls("Volumen", advanced.volume, available) {
                    advanced = advanced.copy(volume = it)
                }
                if (eq == MixEq.Custom) EnvelopeControls("Ecualización", advanced.eq, available) {
                    advanced = advanced.copy(eq = it)
                }
                if (filter == MixFilter.Custom) EnvelopeControls("Filtro", advanced.filter, available) {
                    advanced = advanced.copy(filter = it)
                }
                Text("Duración · $seconds s")
                Slider(seconds.toFloat(), { seconds = it.roundToInt() }, valueRange = 1f..60f, steps = 58,
                    enabled = available && advanced.bars == 0)
                Text("Salida · $outgoing s antes del final")
                Slider(outgoing.toFloat(), { outgoing = it.roundToInt() }, valueRange = 0f..60f, steps = 59,
                    enabled = available && advanced.startA == null)
                Text("Entrada · $incoming s desde el inicio")
                Slider(incoming.toFloat(), { incoming = it.roundToInt() }, valueRange = 0f..60f, steps = 59,
                    enabled = available && advanced.startB == null)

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
    val bars: Int = 0,
    val loop: Int = 0,
) {
    Auto("Auto", MixCurve.Overlap, MixEq.BassSwap, MixFilter.LowIncoming, bars = 8),
    Custom("Personalizado", MixCurve.Custom, MixEq.Custom, MixFilter.Custom),
    Fade("Fundido", MixCurve.Smooth, MixEq.BassSwap),
    Crescendo("Crescendo", MixCurve.Overlap, MixEq.BassEnd, MixFilter.Split),
    Fusion("Fusión", MixCurve.Overlap, MixEq.ThreeBands),
    BassWave("Onda de graves", MixCurve.Overlap, MixEq.BassSwap, MixFilter.LowBoth),
    Gradual("Gradual", MixCurve.FadeInOut, MixEq.BassSwap, MixFilter.HighBoth),
    Cut("Corte", MixCurve.Cut),
    Dissolve("Disolver", MixCurve.CutFadeIn, MixEq.BassEnd, MixFilter.HighMidOutgoing, MixEffect.Echo),
    Impact("Impacto", MixCurve.CutFadeIn, MixEq.BassEnd, MixFilter.HighMidOutgoing, MixEffect.Reverb),
    WarmEcho("Eco cálido", MixCurve.Smooth, MixEq.BassSwap, effect = MixEffect.ReverbMid),
    ShortLowPass("Paso bajo corto", MixCurve.Smooth, MixEq.BassSwap, MixFilter.LowBoth, seconds = 5),
    NoTransition("Sin transición", MixCurve.None),
    StartBass("Graves al inicio", MixCurve.Overlap, MixEq.BassStart, bars = 8),
    OverlapHighPass("Superposición paso alto", MixCurve.Overlap, MixEq.BassSwap, MixFilter.HighBoth, bars = 4),
    ShortSplit("Filtro dividido corto", MixCurve.Smooth, MixEq.BassSwap, MixFilter.Split, seconds = 5),
    LoopEcho("Bucle con eco", MixCurve.Overlap, MixEq.ThreeBands, MixFilter.HighIncoming, MixEffect.Echo, bars = 4, loop = 4),
    LoopReverb("Bucle con reverberación", MixCurve.Smooth, MixEq.BassSwap, MixFilter.Split, MixEffect.Reverb, bars = 2, loop = 1);

    fun matches(settings: MixSettings): Boolean =
        curve == settings.curve && eq == settings.eq && filter == settings.filter &&
            effect == settings.effect && (seconds == null || seconds == settings.seconds) &&
            bars == settings.advanced.bars && loop == settings.advanced.loopBeats
}

@Composable
private fun TransitionTrack(track: Track, analysis: AudioAnalysis?, manualBpm: Int) {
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
            (manualBpm.takeIf { it > 0 } ?: analysis?.bpm)?.let { Text("$it BPM", style = MaterialTheme.typography.labelSmall) }
            if (track.duration > 0) {
                Text("${track.duration / 60}:${(track.duration % 60).toString().padStart(2, '0')}",
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun TransitionTimeline(
    settings: MixSettings,
    first: AudioAnalysis?,
    second: AudioAnalysis?,
    progress: Float?,
    outgoingStart: Float,
    incomingStart: Float,
    duration: Float,
    bpm: Int?,
) {
    val scheme = MaterialTheme.colorScheme
    val volumeColor = Color(0xFF76D6E2)
    val eqColor = Color(0xFFF3C978)
    val effectColor = Color(0xFFD6A7F4)
    val curves = remember(settings, bpm) {
        List(2) { lane ->
            List(101) { step ->
                val x = step / 100f
                val (a, b) = settings.gains(x)
                val treatment = settings.treatment(x, incoming = lane == 1, bpm = bpm)
                listOf(if (lane == 0) a else b, treatment.bassGain, maxOf(treatment.lowPass, treatment.highPass, treatment.wet))
            }
        }
    }
    Surface(shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerLow) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.14f)) {
            val left = size.width * .12f
            val span = size.width * .76f
            val right = left + span
            val laneHeight = size.height / 2
            drawRoundRect(scheme.surfaceContainerHighest, Offset(left, 6.dp.toPx()),
                Size(span, size.height - 12.dp.toPx()), CornerRadius(12.dp.toPx()))
            val bars = (settings.advanced.bars.takeIf { it > 0 } ?: 4).coerceAtMost(16)
            for (index in 0..bars) {
                val x = left + index * span / bars
                drawLine(scheme.outlineVariant.copy(alpha = .55f), Offset(x, 8.dp.toPx()),
                    Offset(x, size.height - 8.dp.toPx()))
            }
            drawLine(scheme.outlineVariant, Offset(0f, laneHeight), Offset(size.width, laneHeight))
            listOf(first to outgoingStart, second to incomingStart).forEachIndexed { lane, (analysis, start) ->
                val center = laneHeight * (lane + .5f)
                fun drawBand(samples: List<Float>, color: Color, multiplier: Float) {
                    if (samples.isEmpty() || analysis == null || analysis.windowSeconds <= 0f) return
                    val stepWidth = size.width / 320
                    for (sample in 0 until 320) {
                        val x = stepWidth * sample
                        val position = start + (x - left) / span * duration
                        val index = ((position - analysis.startSeconds) / analysis.windowSeconds * samples.size).toInt()
                        val amplitude = samples.getOrNull(index) ?: continue
                        val halfHeight = amplitude * laneHeight * multiplier
                        drawLine(color.copy(alpha = if (x in left..right) color.alpha else color.alpha * .3f),
                            Offset(x, center - halfHeight), Offset(x, center + halfHeight), strokeWidth = stepWidth)
                    }
                }
                if (analysis != null) {
                    drawBand(analysis.waveform, scheme.onSurface.copy(alpha = .78f), .47f)
                    drawBand(analysis.bass, eqColor.copy(alpha = .72f), .36f)
                    drawBand(analysis.treble, volumeColor.copy(alpha = .64f), .44f)
                }
                val tones = listOf(volumeColor, eqColor, effectColor)
                tones.forEachIndexed { index, color ->
                    val path = Path()
                    curves[lane].forEachIndexed { step, values ->
                        val y = laneHeight * (lane + .91f - values[index].coerceIn(0f, 1f) * .78f)
                        val x = left + span * step / 100
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color, style = Stroke(width = 1.6.dp.toPx()))
                }
            }
            progress?.let {
                val x = left + span * it.coerceIn(0f, 1f)
                drawLine(scheme.primary, Offset(x, 6.dp.toPx()), Offset(x, size.height - 6.dp.toPx()),
                    strokeWidth = 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun AdvancedNumber(label: String, value: Float?, enabled: Boolean, range: ClosedFloatingPointRange<Float>,
    onValue: (Float?) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(value?.toString().orEmpty()) }
    val parsed = draft.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in range }
    OutlinedTextField(
        value = draft,
        onValueChange = { text ->
            draft = text
            if (text.isBlank()) onValue(null)
            else text.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in range }?.let(onValue)
        },
        label = { Text(label) },
        supportingText = { Text(if (draft.isNotBlank() && parsed == null) "Valor fuera de rango" else "Vacío para automático") },
        isError = draft.isNotBlank() && parsed == null,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun EnvelopeControls(label: String, curves: MixEnvelopes, enabled: Boolean, update: (MixEnvelopes) -> Unit) {
    Text("$label · curva personalizada", style = MaterialTheme.typography.titleSmall)
    listOf("Salida" to curves.outgoing, "Entrada" to curves.incoming).forEachIndexed { index, (track, envelope) ->
        Text(track)
        listOf("Inicio" to envelope.start, "Centro" to envelope.middle, "Final" to envelope.end).forEachIndexed { point, (name, value) ->
            Text("$name · ${(value * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
            Slider(value, { amount ->
                val changed = when (point) {
                    0 -> envelope.copy(start = amount)
                    1 -> envelope.copy(middle = amount)
                    else -> envelope.copy(end = amount)
                }
                update(if (index == 0) curves.copy(outgoing = changed) else curves.copy(incoming = changed))
            }, enabled = enabled)
        }
    }
}

@Composable
private fun <T> EffectSelector(label: String, options: List<T>, selected: T, title: (T) -> String,
    enabled: Boolean, compact: Boolean = false, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    if (compact) {
        FilledTonalButton(enabled = enabled, onClick = { expanded = true }) {
            Text("${title(selected)} ▾")
        }
    } else {
        ListItem(
            headlineContent = { Text(label) },
            trailingContent = { Text("${title(selected)} ▾", maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 205.dp)) },
            modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled) { expanded = true },
        )
    }
    if (expanded) {
        ModalBottomSheet(onDismissRequest = { expanded = false }) {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)) {
                Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
                options.forEach { option ->
                    ListItem(
                        headlineContent = { Text(title(option)) },
                        leadingContent = { RadioButton(selected = option == selected, onClick = null) },
                        modifier = Modifier.clickable {
                            select(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}
