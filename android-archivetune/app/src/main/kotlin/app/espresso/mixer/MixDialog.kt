@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package app.espresso.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.floor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import moe.rukamori.archivetune.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun MixDialog(playlist: Playlist, first: Track, second: Track, library: Library, onSaved: () -> Unit = {}, close: () -> Unit) {
    val initial = remember(playlist.id, first.uri, second.uri) { library.mixSettings(playlist, first, second) }
    var draft by rememberSaveable(playlist.id, first.uri, second.uri) { mutableStateOf(initial) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var firstAnalysis by remember(first.uri) { mutableStateOf<AudioAnalysis?>(null) }
    var secondAnalysis by remember(second.uri) { mutableStateOf<AudioAnalysis?>(null) }
    var firstLoading by remember(first.uri) { mutableStateOf(true) }
    var secondLoading by remember(second.uri) { mutableStateOf(true) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var effectPage by rememberSaveable { mutableStateOf<Int?>(null) }
    val editorScroll = rememberScrollState()
    val advancedScroll = rememberScrollState()
    var firstTiming by remember(first.uri) { mutableStateOf(library.mixTiming(first)) }
    var secondTiming by remember(second.uri) { mutableStateOf(library.mixTiming(second)) }
    var firstDuration by remember(first.uri) { mutableFloatStateOf(first.duration.toFloat()) }
    var secondDuration by remember(second.uri) { mutableFloatStateOf(second.duration.toFloat()) }
    val previewing = library.previewing
    val playback = moe.rukamori.archivetune.LocalPlayerConnection.current
    var previewInputs by remember { mutableStateOf<Pair<MixTrackTiming, MixTrackTiming>?>(null) }
    val estimate = draft.durationMs(draft.advanced.bpmA.takeIf { it > 0 } ?: firstTiming.bpm).coerceAtLeast(500)
    val frozenInputs = previewInputs.takeIf { previewing }
    val timingA = frozenInputs?.first ?: firstTiming.copy(
        measuredDuration = firstAnalysis?.trackSeconds?.let { it > 0f && it == firstDuration } == true,
        durationMs = if (firstDuration > 0) (firstDuration * 1000).toLong() else estimate,
    )
    val timingB = frozenInputs?.second ?: secondTiming.copy(
        measuredDuration = secondAnalysis?.trackSeconds?.let { it > 0f && it == secondDuration } == true,
        durationMs = if (secondDuration > 0) (secondDuration * 1000).toLong() else estimate,
    )
    val (settings, tempo, window) = draft.desktopPlan(timingA, timingB, audition = true)
    val advanced = settings.advanced
    val seconds = settings.seconds
    val curve = settings.curve
    val outgoing = settings.outgoingOffset
    val incoming = settings.incomingOffset
    val eq = settings.eq
    val filter = settings.filter
    val effect = settings.effect
    val syncTempo = settings.syncTempo
    val incomingTempo = advanced.bpmB.takeIf { it > 0 } ?: timingB.bpm
    val outgoingStart = window.startA / 1000f
    val incomingStart = window.startB / 1000f
    val outgoingDuration = (window.overlap / 1000.0 * window.speedA).toFloat()
    val incomingDuration = (window.overlap / 1000.0 * window.speedB).toFloat()
    LaunchedEffect(first.uri) {
        firstTiming = library.analyzeMixTiming(first)
    }
    LaunchedEffect(second.uri) {
        secondTiming = library.analyzeMixTiming(second)
    }
    var retryWaveforms by remember { mutableIntStateOf(0) }
    val outgoingWindow = WaveformWindow.around(outgoingStart, outgoingDuration)
    val incomingWindow = WaveformWindow.around(incomingStart, incomingDuration)
    LaunchedEffect(first.uri, outgoingWindow, retryWaveforms) {
        firstLoading = true
        val analysis = library.analyzeWindow(first, outgoingWindow.start, outgoingWindow.length,
            requestedStart = outgoingStart, requestedEnd = outgoingStart + outgoingDuration) { partial ->
            if (partial.startSeconds + partial.windowSeconds > outgoingStart) firstAnalysis = partial
        }
        if (analysis != null) firstAnalysis = analysis
        analysis?.trackSeconds?.let { firstDuration = it }
        firstTiming = library.mixTiming(first)
        firstLoading = false
    }
    LaunchedEffect(second.uri, incomingWindow, retryWaveforms) {
        secondLoading = true
        val analysis = library.analyzeWindow(second, incomingWindow.start, incomingWindow.length,
            requestedStart = incomingStart, requestedEnd = incomingStart + incomingDuration) { partial ->
            if (partial.startSeconds + partial.windowSeconds > incomingStart) secondAnalysis = partial
        }
        if (analysis != null) secondAnalysis = analysis
        secondAnalysis?.trackSeconds?.let { secondDuration = it }
        secondTiming = library.mixTiming(second)
        secondLoading = false
    }
    val leave = {
        library.stopMixPreview()
        close()
    }
    val dismiss = {
        when {
            effectPage != null -> effectPage = null
            showAdvanced -> showAdvanced = false
            draft == initial -> leave()
            else -> confirmDiscard = true
        }
    }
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
                        Icon(
                            painterResource(if (showAdvanced || effectPage != null) R.drawable.arrow_back else R.drawable.close),
                            contentDescription = if (showAdvanced || effectPage != null) "Volver a la transición" else "Cerrar editor",
                        )
                    }
                    Text(
                        if (showAdvanced) "Ajustes avanzados" else "Editar transición",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    FilledTonalButton(onClick = {
                        library.saveMix(playlist, first, second, draft)
                        onSaved()
                        leave()
                    }) { Text("Guardar") }
                }
            },
        ) { padding ->
            val available = !previewing
            if (showAdvanced) {
                Column(
                    Modifier.fillMaxSize().padding(padding).verticalScroll(advancedScroll).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListItem(
                        headlineContent = { Text("Equilibrar niveles durante la mezcla") },
                        trailingContent = {
                            Switch(checked = settings.matchLevels, enabled = available, onCheckedChange = {
                                draft = draft.copy(matchLevels = it)
                            })
                        },
                    )
                    if (effect != MixEffect.None) {
                        Text("Intensidad del efecto · ${settings.effectLevel} %")
                        Slider(settings.effectLevel.toFloat(), { draft = settings.copy(effectLevel = it.roundToInt()) },
                            valueRange = 0f..100f, enabled = available)
                        if (effect.isReverb) {
                            Text("Duración de la reverberación · ${settings.reverbSeconds} s")
                            Slider(settings.reverbSeconds.toFloat(), {
                                draft = settings.copy(reverbSeconds = (it * 10).roundToInt() / 10.0)
                            }, valueRange = .4f..3f, steps = 25, enabled = available)
                        } else if (effect != MixEffect.DelayHalfCut && effect != MixEffect.DelayThreeQuartersCut) {
                            Text("Realimentación del eco · ${settings.echoFeedback} %")
                            Slider(settings.echoFeedback.toFloat(), { draft = settings.copy(echoFeedback = it.roundToInt()) },
                                valueRange = 0f..85f, enabled = available)
                            Text("Repeticiones del eco · ${settings.echoRepeats}")
                            Slider(settings.echoRepeats.toFloat(), { draft = settings.copy(echoRepeats = it.roundToInt()) },
                                valueRange = 1f..8f, steps = 6, enabled = available)
                        }
                    }
                    Text("Temporización avanzada", style = MaterialTheme.typography.titleMedium)
                    AdvancedNumber("Límite de solapamiento (s)", advanced.overlapLimit.takeIf { it > 0f },
                        available && advanced.bars > 0, 0f..120f) {
                        draft = settings.copy(advanced = advanced.copy(overlapLimit = it ?: 0f))
                    }
                    AdvancedNumber("BPM de salida", advanced.bpmA.takeIf { it > 0 }?.toFloat(), available, 40f..240f) {
                        draft = settings.copy(advanced = advanced.copy(bpmA = it?.roundToInt() ?: 0))
                    }
                    AdvancedNumber("BPM de entrada", advanced.bpmB.takeIf { it > 0 }?.toFloat(), available, 40f..240f) {
                        draft = settings.copy(advanced = advanced.copy(bpmB = it?.roundToInt() ?: 0))
                    }
                    AdvancedNumber("BPM objetivo", advanced.targetBpm.takeIf { it > 0 }?.toFloat(), available, 40f..179f) {
                        draft = settings.copy(advanced = advanced.copy(targetBpm = it?.roundToInt() ?: 0))
                    }
                    AdvancedNumber("Inicio absoluto A (s)", advanced.startA, available, 0f..86_400f) {
                        draft = settings.copy(advanced = advanced.copy(startA = it))
                    }
                    AdvancedNumber("Inicio absoluto B (s)", advanced.startB, available, 0f..86_400f) {
                        draft = settings.copy(advanced = advanced.copy(startB = it))
                    }
                    if (curve == MixCurve.Custom) EnvelopeControls("Volumen", advanced.volume, available) {
                        draft = settings.copy(advanced = advanced.copy(volume = it))
                    }
                    if (eq == MixEq.Custom) EnvelopeControls("Ecualización", advanced.eq, available) {
                        draft = settings.copy(advanced = advanced.copy(eq = it))
                    }
                    if (filter == MixFilter.Custom) EnvelopeControls("Filtro", advanced.filter, available) {
                        draft = settings.copy(advanced = advanced.copy(filter = it))
                    }
                    Text("Duración · ${advanced.mixSeconds ?: seconds} s")
                    Slider(seconds.toFloat(), { draft = settings.copy(seconds = it.roundToInt(), advanced = advanced.copy(mixSeconds = null)) }, valueRange = 1f..60f, steps = 58,
                        enabled = available && advanced.bars == 0)
                    Text("Salida · $outgoing s antes del final")
                    Slider(outgoing.toFloat(), { draft = settings.copy(outgoingOffset = it.roundToInt()) }, valueRange = 0f..60f, steps = 59,
                        enabled = available && advanced.startA == null)
                    Text("Entrada · $incoming s desde el inicio")
                    Slider(incoming.toFloat(), { draft = settings.copy(incomingOffset = it.roundToInt()) }, valueRange = 0f..60f, steps = 59,
                        enabled = available && advanced.startB == null)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().padding(padding)
                        .then(if (effectPage == null) Modifier.verticalScroll(editorScroll) else Modifier)
                        .padding(start = 16.dp, top = 16.dp, end = 16.dp,
                            bottom = if (effectPage == null) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val bars = listOf(0, 1, 2, 4, 8, 16)
                    if (effectPage == null) {
                        TransitionTrack(first, tempo, "Salida", outgoingStart, outgoingDuration, firstDuration)
                    }
                    val togglePreview = {
                        if (previewing) {
                            library.stopMixPreview()
                        } else {
                            playback?.player?.pause()
                            previewInputs = timingA to timingB
                            library.previewMix(first, second, settings, timingA, timingB)
                        }
                    }
                    Box(Modifier.fillMaxWidth()) {
                        TransitionTimeline(
                            settings = settings,
                            first = firstAnalysis,
                            second = secondAnalysis,
                            previewing = previewing,
                            readPreviewPosition = library.previewPosition,
                            outgoingStart = outgoingStart,
                            incomingStart = incomingStart,
                            outgoingDuration = outgoingDuration,
                            incomingDuration = incomingDuration,
                            overlapMs = window.overlap,
                            bpm = tempo,
                            effectPage = effectPage,
                            selectStart = { lane, start ->
                                val bounded = if (lane == 0) {
                                    clampMixStart(start, firstDuration, outgoingDuration)
                                } else {
                                    clampMixStart(start, secondDuration, incomingDuration)
                                }
                                val source = if (lane == 0) timingA.copy(bpm = tempo) else timingB.copy(bpm = incomingTempo)
                                val local = if (lane == 0) firstAnalysis else secondAnalysis
                                val manualBpm = if (lane == 0) advanced.bpmA else advanced.bpmB
                                val timing = if (manualBpm == 0 && local != null && local.bpm == source.bpm &&
                                    local.beatPhaseMs != null && bounded >= local.startSeconds &&
                                    bounded < local.startSeconds + minOf(45f, local.windowSeconds)
                                ) source.copy(beatPhaseMs = local.beatPhaseMs) else source
                                val length = if (lane == 0) outgoingDuration else incomingDuration
                                val selected = if (syncTempo && timing.beatPhaseMs != null) {
                                    val limit = (timing.durationMs - length * 1000.0).coerceAtLeast(0.0)
                                    (timing.snap(bounded * 1000.0, limit) / 1000.0).toFloat()
                                } else bounded
                                draft = settings.copy(advanced = if (lane == 0) advanced.copy(startA = selected) else advanced.copy(startB = selected))
                                bounded
                            },
                        )
                    }
                    if (effectPage == null) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MixPreviewButton(previewing, togglePreview)
                            if (previewing && library.previewPosition == null) {
                                Text("Preparando audio…", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            } else Spacer(Modifier.weight(1f))
                            DurationSelector(bars, advanced.bars, seconds, available) {
                                draft = settings.copy(advanced = advanced.copy(bars = it, mixSeconds = null))
                            }
                        }
                    }
                    val page = effectPage
                    if (page == null) {
                        TransitionTrack(second, incomingTempo, "Entrada", incomingStart, incomingDuration, secondDuration)
                    }
                    if (page != null) {
                        MixPreviewButton(previewing, togglePreview, Modifier.align(Alignment.CenterHorizontally))
                        val mainScope = rememberCoroutineScope()
                        val labels = listOf("Volumen", "Ecualizador", "Filtro", "Efectos", "Bucles")
                        val accents = listOf(MixVolumeColor, MixEqColor, MixFilterColor, MixEffectColor, MixLoopColor)
                        val pager = rememberPagerState(initialPage = page) { labels.size }
                        LaunchedEffect(pager.currentPage) { effectPage = pager.currentPage }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            labels.forEachIndexed { index, label ->
                                FilterChip(
                                    selected = pager.currentPage == index,
                                    onClick = { mainScope.launch { pager.animateScrollToPage(index) } },
                                    label = { Text(label) },
                                )
                            }
                        }
                        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().weight(1f)) { index ->
                            var dragOffset by remember { mutableFloatStateOf(0f) }
                            val closeDistance = with(LocalDensity.current) { 64.dp.toPx() }
                            Surface(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp)
                                    .offset { IntOffset(0, dragOffset.roundToInt()) },
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(Modifier.fillMaxSize()) {
                                    Column(
                                        Modifier.fillMaxWidth().pointerInput(closeDistance) {
                                            detectVerticalDragGestures(
                                                onDragCancel = { dragOffset = 0f },
                                                onDragEnd = {
                                                    if (dragOffset >= closeDistance) effectPage = null
                                                    dragOffset = 0f
                                                },
                                                onVerticalDrag = { change, amount ->
                                                    if (amount > 0f || dragOffset > 0f) {
                                                        change.consume()
                                                        dragOffset = (dragOffset + amount).coerceAtLeast(0f)
                                                    }
                                                },
                                            )
                                        }.padding(horizontal = 16.dp, vertical = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f),
                                            shape = MaterialTheme.shapes.extraLarge,
                                        ) { Spacer(Modifier.size(30.dp, 4.dp)) }
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            EffectAccent(accents[index])
                                            Text(labels[index], style = MaterialTheme.typography.titleMedium,
                                                modifier = Modifier.weight(1f))
                                            TextButton(onClick = { effectPage = null }) { Text("Listo") }
                                        }
                                    }
                                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                                        .padding(horizontal = 12.dp, vertical = 4.dp)) {
                                        when (index) {
                                            0 -> EffectOptions(MixCurve.entries, curve, MixCurve::label, available) { draft = settings.copy(curve = it) }
                                            1 -> EffectOptions(MixEq.entries, eq, MixEq::label, available) { draft = settings.copy(eq = it) }
                                            2 -> EffectOptions(MixFilter.entries, filter, MixFilter::label, available) { draft = settings.copy(filter = it) }
                                            3 -> EffectOptions(MixEffect.entries, effect, MixEffect::label, available) { draft = settings.copy(effect = it) }
                                            4 -> EffectOptions(bars, advanced.loopBeats,
                                                { if (it == 0) "Ninguno" else "Bucle de $it pulsos" }, available) {
                                                draft = settings.copy(advanced = advanced.copy(loopBeats = it))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        library.previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        return@Column
                    }
                    if (firstLoading || secondLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        val missingWave = when {
                            firstAnalysis?.waveform.isNullOrEmpty() && secondAnalysis?.waveform.isNullOrEmpty() ->
                                "No se pudo dibujar ninguna de las dos ondas."
                            firstAnalysis?.waveform.isNullOrEmpty() -> "No se pudo dibujar la onda de salida."
                            secondAnalysis?.waveform.isNullOrEmpty() -> "No se pudo dibujar la onda de entrada."
                            else -> null
                        }
                        Text(
                            missingWave ?: "Toca o arrastra una onda para ajustar el fragmento.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (!firstLoading && !secondLoading) {
                        val errors = listOfNotNull(
                            library.waveformFailure(first)?.let { "Salida · $it" },
                            library.waveformFailure(second)?.let { "Entrada · $it" },
                        )
                        if (errors.isNotEmpty()) {
                            Text(errors.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { retryWaveforms++ }) { Text("Reintentar ondas") }
                        }
                    }
                    TextButton(enabled = available, colors = ButtonDefaults.textButtonColors(
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f)),
                        onClick = { showAdvanced = true }) {
                        Text("Ajustar inicio exacto")
                    }
                    library.previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text("Preajustes", style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TransitionPreset.entries.forEach { choice ->
                            FilterChip(selected = if (draft.automatic) choice == TransitionPreset.Auto else choice.matches(settings),
                                enabled = available,
                                label = { Text(choice.label, color = if (available) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = .68f)) }, onClick = {
                                    draft = choice.apply(settings, (window.startA + window.overlap / 2) / 1000f)
                                    if (choice == TransitionPreset.Custom) showAdvanced = true
                                })
                        }
                    }
                    EffectRow("Volumen", curve.label, MixVolumeColor, available) { effectPage = 0 }
                    EffectRow("Ecualizador", eq.label, MixEqColor, available) { effectPage = 1 }
                    EffectRow("Filtro", filter.label, MixFilterColor, available) { effectPage = 2 }
                    EffectRow("Efectos", effect.label, MixEffectColor, available) { effectPage = 3 }
                    EffectRow("Bucles", advanced.loopBeats.takeIf { it > 0 }?.let { "$it pulsos" } ?: "Ninguno",
                        MixLoopColor, available) { effectPage = 4 }
                    ListItem(
                        headlineContent = { Text("Sincronización de ritmos") },
                        trailingContent = {
                            Switch(checked = syncTempo, onCheckedChange = { draft = settings.copy(syncTempo = it) }, enabled = available)
                        },
                    )
                    FilledTonalButton(onClick = { showAdvanced = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Avanzado", modifier = Modifier.weight(1f))
                        Text("›", style = MaterialTheme.typography.titleLarge)
                    }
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
    val bars: Int = 0,
    val loop: Int = 0,
) {
    Auto("Auto", MixCurve.Overlap, MixEq.BassSwap, MixFilter.LowIncoming, bars = 8),
    Custom("Personalizado", MixCurve.Custom, MixEq.Custom, MixFilter.Custom),
    Fade("Fundido", MixCurve.Smooth, MixEq.BassSwap),
    Crescendo("Crescendo", MixCurve.Overlap, MixEq.BassEnd, MixFilter.Split),
    FilteredOverlap("Entrada filtrada", MixCurve.Overlap, MixEq.BassSwap, MixFilter.LowIncoming, bars = 8),
    Mashup("Mashup · entrada progresiva", MixCurve.RampCut, MixEq.BassSwap, MixFilter.LowIncoming, bars = 4),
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

    fun apply(settings: MixSettings, cutStart: Float): MixSettings {
        val advanced = settings.advanced
        if (this == Auto) return MixSettings(
            automatic = true,
            matchLevels = settings.matchLevels,
            advanced = AdvancedTransition(bpmA = advanced.bpmA, bpmB = advanced.bpmB),
        )
        if (this == Custom) return settings
        return settings.copy(
            seconds = seconds ?: settings.seconds,
            curve = curve, eq = eq, filter = filter, effect = effect,
            advanced = advanced.copy(
                bars = if (seconds != null) 0 else bars.takeIf { it > 0 } ?: advanced.bars,
                mixSeconds = if (seconds != null || bars > 0) null else advanced.mixSeconds,
                overlapLimit = if (bars > 0) 0f else advanced.overlapLimit,
                loopBeats = loop,
                startA = if (this == NoTransition && settings.curve != MixCurve.None) cutStart else advanced.startA,
            ),
        )
    }

    fun matches(settings: MixSettings): Boolean =
        this != Auto && curve == settings.curve && eq == settings.eq && filter == settings.filter &&
            effect == settings.effect && (seconds == null || seconds == settings.seconds) &&
            (bars == 0 || bars == settings.advanced.bars) && loop == settings.advanced.loopBeats
}

@Composable
private fun TransitionTrack(
    track: Track,
    bpm: Int?,
    role: String,
    start: Float,
    duration: Float,
    trackLength: Float,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AsyncImage(
            model = track.artwork,
            contentDescription = null,
            modifier = Modifier.size(40.dp).clip(MaterialTheme.shapes.small),
            contentScale = ContentScale.Crop,
        )
        Column(Modifier.weight(1f)) {
            Text("$role · ${track.title}", style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(track.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            bpm?.let { Text("$it BPM", style = MaterialTheme.typography.labelSmall) }
            val end = start + duration
            Text("${mixTimestamp(start)}–${mixTimestamp(if (trackLength > 0f) end.coerceAtMost(trackLength) else end)}",
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun clampMixStart(start: Float, trackLength: Float, overlap: Float): Float {
    val maximum = if (trackLength > 0f) (trackLength - overlap).coerceAtLeast(0f) else 86_400f
    return start.coerceIn(0f, maximum)
}

private fun mixTimestamp(seconds: Float): String {
    val total = (seconds * 100).roundToInt().coerceAtLeast(0)
    val minutes = total / 6000
    val wholeSeconds = (total / 100 % 60).toString().padStart(2, '0')
    val hundredths = (total % 100).toString().padStart(2, '0')
    return "$minutes:$wholeSeconds.$hundredths"
}

private val MixVolumeColor = Color(0xFF63AEFF)
private val MixEqColor = Color(0xFFFFE39A)
private val MixFilterColor = Color(0xFFFF9ECF)
private val MixEffectColor = Color.White
private val MixLoopColor = Color(0xFFFFB52E)

private const val TimelineInset = .15f
private const val TimelineSpan = 1f - 2 * TimelineInset

@Composable
private fun MixPreviewButton(previewing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier) {
        Icon(
            painterResource(if (previewing) R.drawable.espresso_stop_preview else R.drawable.play),
            contentDescription = if (previewing) "Detener vista previa" else "Escuchar transición",
        )
    }
}

@Composable
private fun TransitionTimeline(
    settings: MixSettings,
    first: AudioAnalysis?,
    second: AudioAnalysis?,
    previewing: Boolean,
    readPreviewPosition: (() -> Float?)?,
    outgoingStart: Float,
    incomingStart: Float,
    outgoingDuration: Float,
    incomingDuration: Float,
    overlapMs: Long,
    bpm: Int?,
    effectPage: Int?,
    selectStart: (lane: Int, start: Float) -> Float,
) {
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val windowHeight = with(LocalDensity.current) { windowHeightPx.toDp() }
    val effectTimelineHeight = (windowHeight * .34f).coerceIn(100.dp, 240.dp)
    val currentStarts by rememberUpdatedState(listOf(outgoingStart, incomingStart))
    val durations = listOf(outgoingDuration, incomingDuration)
    val currentDurations by rememberUpdatedState(durations)
    val onSelect by rememberUpdatedState(selectStart)
    val scheme = MaterialTheme.colorScheme
    val colors = listOf(MixEqColor, MixEqColor.copy(alpha = .63f),
        MixEqColor.copy(alpha = .38f), MixFilterColor, MixEffectColor)
    val volumeGuides = remember(settings, bpm, overlapMs) {
        listOf(settings.volumeGuide(false, bpm, overlapMs), settings.volumeGuide(true, bpm, overlapMs))
    }
    val curves = remember(settings, bpm, overlapMs) {
        val duration = overlapMs / 1000.0
        List(2) { lane ->
            List(201) { step ->
                val x = step / 200.0
                val incoming = lane == 1
                listOf(
                    settings.bassGain(incoming, x).toFloat(),
                    settings.midGain(incoming, x).toFloat(),
                    settings.trebleGain(incoming, x).toFloat(),
                    settings.filterAmount(incoming, x).toFloat(),
                    if (incoming) 0f else settings.effect.send(x * duration, duration, 60.0 / settings.mixTempo(bpm)).toFloat(),
                )
            }
        }
    }
    val gestures = if (!previewing) {
        Modifier.pointerInput(Unit) {
            detectTapGestures { point ->
                val lane = if (point.y < size.height / 2f) 0 else 1
                val fraction = (point.x / size.width - TimelineInset) / TimelineSpan
                onSelect(lane, currentStarts[lane] + fraction * currentDurations[lane])
            }
        }.pointerInput(Unit) {
            var lane = 0
            var start = 0f
            detectHorizontalDragGestures(
                onDragStart = { point ->
                    lane = if (point.y < size.height / 2f) 0 else 1
                    start = currentStarts[lane]
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    val offset = amount / (size.width * TimelineSpan) * currentDurations[lane]
                    start = onSelect(lane, start - offset)
                },
            )
        }
    } else Modifier
    Box(Modifier.clip(MaterialTheme.shapes.extraLarge)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = scheme.surfaceContainer) {
            Canvas(
                Modifier.fillMaxWidth().then(
                    if (effectPage == null) Modifier.aspectRatio(1.13f) else Modifier.height(effectTimelineHeight)
                ).semantics { contentDescription = "Ondas de salida y entrada. Toca o arrastra para elegir el fragmento." }
                    .then(gestures),
            ) {
                val left = size.width * TimelineInset
                val span = size.width * TimelineSpan
                val right = left + span
                val laneHeight = size.height / 2
                drawRoundRect(scheme.surfaceContainerHighest, Offset(left, 6.dp.toPx()),
                    Size(span, size.height - 12.dp.toPx()), CornerRadius(12.dp.toPx()))
                val loopSeconds = 60f * settings.advanced.loopBeats / settings.mixTempo(bpm) *
                    outgoingSpeedFor(settings, bpm).toFloat()
                val loopWidth = if (outgoingDuration > 0f) span * (loopSeconds / outgoingDuration).coerceIn(0f, 1f) else 0f
                val loopInset = laneHeight * .11f
                val loopStart = Offset(left, loopInset)
                val loopSize = Size(loopWidth, (laneHeight - 2 * loopInset).coerceAtLeast(0f))
                val loopCorner = CornerRadius(10.dp.toPx())
                if (loopWidth > 0f && (effectPage == null || effectPage == 4)) {
                    var x = left
                    while (x < right - .5f) {
                        drawRoundRect(MixLoopColor.copy(alpha = if (x == left) .25f else .11f),
                            Offset(x, loopInset), Size(minOf(loopWidth, right - x), loopSize.height), loopCorner)
                        x += loopWidth
                    }
                }
                val visibleBeats = (overlapMs * settings.mixTempo(bpm) / 60_000f).coerceAtLeast(1f)
                for (index in 0..visibleBeats.toInt()) {
                    val x = left + index * span / visibleBeats
                    val alpha = if (index % 4 == 0) .77f else .28f
                    drawLine(scheme.outlineVariant.copy(alpha = alpha), Offset(x, 8.dp.toPx()),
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
                            val elapsed = (x - left) / span * durations[lane]
                            val position = start + if (lane == 0 && loopSeconds > 0f && x in left..right) {
                                elapsed % loopSeconds
                            } else elapsed
                            val index = floor((position - analysis.startSeconds) / analysis.windowSeconds * samples.size).toInt()
                            val amplitude = samples.getOrNull(index) ?: continue
                            val halfHeight = amplitude * laneHeight * multiplier
                            drawLine(color.copy(alpha = if (x in left..right) color.alpha else color.alpha * .3f),
                                Offset(x, center - halfHeight), Offset(x, center + halfHeight), strokeWidth = stepWidth)
                        }
                    }
                    if (analysis != null) {
                        drawBand(analysis.waveform, MixVolumeColor.copy(alpha = .57f), .46f)
                        drawBand(analysis.bass, MixEqColor.copy(alpha = .78f), .40f)
                        drawBand(analysis.treble, scheme.onSurface.copy(alpha = .54f), .30f)
                    }
                    colors.forEachIndexed curve@{ index, color ->
                        val category = when (index) {
                            in 0..2 -> 1
                            3 -> 2
                            else -> 3
                        }
                        if (effectPage != null && effectPage != category) return@curve
                        val points = curves[lane]
                        if (overlapMs <= 0 || index == 0 && settings.eq == MixEq.None ||
                            index in 1..2 && settings.eq != MixEq.ThreeBands ||
                            index == 3 && settings.filter == MixFilter.None ||
                            index == 4 && (lane == 1 || settings.effect == MixEffect.None)
                        ) return@curve
                        val path = Path()
                        val floor = center + laneHeight * .40f
                        if (index == 0) path.moveTo(left, if (lane == 0) center else floor)
                        points.forEachIndexed { step, values ->
                            val value = values[index]
                            val y = if (index == 3) center + value * laneHeight * .40f
                                else floor - value * laneHeight * .40f
                            val x = left + span * step / points.lastIndex
                            if (step == 0 && index != 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        if (index == 4 && settings.effect.isCut) path.lineTo(right, floor)
                        drawPath(path, color, style = Stroke(width = 1.8.dp.toPx()))
                    }
                    if ((effectPage == null || effectPage == 0) && volumeGuides[lane].isNotEmpty()) {
                        val floor = center + laneHeight * .385f
                        val height = laneHeight * .77f
                        val path = Path()
                        volumeGuides[lane].forEachIndexed { index, point ->
                            val x = left + span * point.position
                            val y = floor - point.level.coerceIn(0f, 1f) * height
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, MixVolumeColor, style = Stroke(width = 1.8.dp.toPx()))
                    }
                }
                if (loopWidth > 0f && (effectPage == null || effectPage == 4)) {
                    drawRoundRect(MixLoopColor, loopStart, loopSize, loopCorner, style = Stroke(width = 2.dp.toPx()))
                }
            }
        }
        if (readPreviewPosition != null) {
            TransitionPlayhead(readPreviewPosition, Modifier.matchParentSize())
        }
    }
}

@Composable
private fun TransitionPlayhead(readPosition: () -> Float?, modifier: Modifier) {
    val position = remember { mutableFloatStateOf(Float.NaN) }
    LaunchedEffect(readPosition) {
        while (true) {
            withFrameNanos { position.floatValue = readPosition() ?: Float.NaN }
        }
    }
    Canvas(modifier.graphicsLayer()) {
        val progress = position.floatValue
        if (progress.isFinite()) {
            val x = (TimelineInset + TimelineSpan * progress) * size.width
            if (x in 0f..size.width) {
                drawLine(
                    Color.White,
                    Offset(x, 6.dp.toPx()),
                    Offset(x, size.height - 6.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                )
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
private fun EffectRow(label: String, value: String, accent: Color, enabled: Boolean, open: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { EffectAccent(accent) },
        trailingContent = { Text("$value ▾", maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 205.dp)) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = open),
    )
}

@Composable
private fun <T> EffectOptions(
    options: List<T>, selected: T, title: (T) -> String, enabled: Boolean, select: (T) -> Unit,
) {
    options.forEach { option ->
        ListItem(
            headlineContent = { Text(title(option)) },
            trailingContent = { RadioButton(selected = option == selected, onClick = null, enabled = enabled) },
            colors = ListItemDefaults.colors(containerColor =
                if (option == selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
            modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled) { select(option) },
        )
    }
}

@Composable
private fun DurationSelector(
    options: List<Int>, selected: Int, seconds: Int, enabled: Boolean, select: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val title: (Int) -> String = { if (it == 0) "$seconds s" else "$it compases" }
    FilledTonalButton(enabled = enabled, colors = ButtonDefaults.filledTonalButtonColors(
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f)), onClick = { expanded = true }) {
        Text("${title(selected)} ▾")
    }
    if (expanded) {
        ModalBottomSheet(onDismissRequest = { expanded = false }) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Compases", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(8.dp))
                EffectOptions(options, selected, title, enabled) {
                    select(it)
                    expanded = false
                }
            }
        }
    }
}

@Composable
private fun EffectAccent(color: Color) {
    Surface(shape = MaterialTheme.shapes.extraSmall, color = color) {
        Spacer(Modifier.size(width = 4.dp, height = 20.dp))
    }
}
