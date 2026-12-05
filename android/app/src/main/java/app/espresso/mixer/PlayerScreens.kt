package app.espresso.mixer

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MiniPlayer(track: Track, library: Library, onArtworkBounds: (Rect) -> Unit, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(28.dp),
        color = colors.primaryContainer,
        shadowElevation = 3.dp
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 64.dp)
                .clickable(onClickLabel = "Abrir reproductor", onClick = onOpen).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerArtwork(track, Modifier.size(44.dp).onGloballyPositioned { onArtworkBounds(it.boundsInRoot()) }, RoundedCornerShape(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (track.artist.isNotBlank()) Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = { library.skip(next = false) }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.SkipPrevious, "Anterior", Modifier.size(20.dp))
            }
            FilledIconButton(onClick = library::togglePlay, modifier = Modifier.size(48.dp)) {
                PlayIcon(library.playing)
            }
            IconButton(onClick = { library.skip(next = true) }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.SkipNext, "Siguiente", Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun PlayerArtwork(track: Track?, modifier: Modifier, shape: RoundedCornerShape,
    large: Boolean = false, animation: (@Composable (Modifier) -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current.applicationContext
    val uri = track?.uri
    val fallback = uri?.takeIf { it.startsWith("espresso-youtube:///") }
        ?.let { "https://i.ytimg.com/vi/${Uri.parse(it).lastPathSegment}/hqdefault.jpg" }
    val embedded by key(uri, track?.artwork) {
        produceState<ByteArray?>(null) {
            if (uri == null || track?.artwork != null || fallback != null) return@produceState
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val metadata = MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(context, Uri.parse(uri))
                        metadata.embeddedPicture
                    } finally {
                        metadata.release()
                    }
                }.getOrNull()
            }
        }
    }
    val original = track?.artwork
    var url by remember(uri, original, large) { mutableStateOf((if (large) largeArtwork(original) else original) ?: fallback) }
    val artwork = url ?: embedded
    val loader = remember(context) { ArtworkLoader.get(context) }
    Surface(modifier.clip(shape), color = colors.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                val side = size.minDimension
                for (ring in 1..9) drawCircle(
                    colors.onPrimaryContainer.copy(alpha = .13f),
                    side * (.14f + ring * .054f),
                    style = Stroke((side * .007f).coerceAtLeast(1f))
                )
                drawCircle(colors.primary, side * .14f)
            }
            BoxWithConstraints(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, Modifier.size(maxWidth * .13f), tint = colors.onPrimary)
            }
            if (artwork != null) AsyncImage(
                artwork, null, imageLoader = loader, modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                onError = {
                    url = when (url) {
                        null, fallback -> null
                        original -> fallback
                        else -> original ?: fallback
                    }
                }
            )
            animation?.invoke(Modifier.matchParentSize())
        }
    }
}

@Composable
private fun PlayIcon(playing: Boolean) {
    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pausar" else "Reproducir")
}

@Composable
internal fun PlayerOverlay(visible: Boolean, library: Library, canvas: CanvasArtwork, miniArtwork: Rect?,
    close: () -> Unit, modifier: Modifier = Modifier) {
    val progress = remember { Animatable(if (visible) 0f else 1f) }
    var drag by remember { mutableFloatStateOf(0f) }
    var rootBounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(visible) {
        if (!visible) progress.snapTo(maxOf(progress.value, drag))
        drag = 0f
        progress.animateTo(if (visible) 0f else 1f, tween(340, easing = FastOutSlowInEasing))
    }
    if (!visible && progress.value >= 1f) return
    val fraction = maxOf(drag, progress.value)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val closeTarget = rememberUpdatedState(close)
    val coverHeight = (with(density) { rootBounds.height.toDp() } * .59f).coerceIn(230.dp, 590.dp)
    val start = Rect(rootBounds.left, rootBounds.top, rootBounds.right,
        rootBounds.top + with(density) { coverHeight.toPx() })
    val end = miniArtwork
    val morphArtwork = fraction > .005f && rootBounds.width > 0f && end != null
    val scale = lerp(1f, .92f, fraction)
    Box(modifier.fillMaxSize().onGloballyPositioned { rootBounds = it.boundsInRoot() }) {
        PlayerPage(library, canvas,
            dragHandle = Modifier.pointerInput(rootBounds.height) {
                detectVerticalDragGestures(onDragEnd = {
                    if (drag > .12f) closeTarget.value()
                    else scope.launch {
                        progress.snapTo(drag)
                        drag = 0f
                        progress.animateTo(0f, tween(200))
                    }
                }, onDragCancel = { drag = 0f }) { change, delta ->
                    change.consume()
                    drag = (drag + delta / rootBounds.height.coerceAtLeast(1f)).coerceIn(0f, .65f)
                }
            },
            close = close, morphArtwork = morphArtwork,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                translationY = (end?.center?.y?.minus(rootBounds.top) ?: size.height) * fraction * .85f
                scaleX = scale
                scaleY = scale
                alpha = (1f - fraction * 1.35f).coerceAtLeast(0f)
                shape = RoundedCornerShape((fraction * 32).dp)
                clip = fraction > 0f
            })
        if (morphArtwork) {
            val width = with(density) { lerp(start.width, end.width, fraction).toDp() }
            val height = with(density) { lerp(start.height, end.height, fraction).toDp() }
            PlayerArtwork(library.current, Modifier.offset {
                IntOffset((lerp(start.left, end.left, fraction) - rootBounds.left).roundToInt(),
                    (lerp(start.top, end.top, fraction) - rootBounds.top).roundToInt())
            }.size(width, height), RoundedCornerShape(lerp(0f, 14f, fraction).dp), large = true)
        }
    }
}

@Composable
private fun PlayerPage(library: Library, canvas: CanvasArtwork, dragHandle: Modifier,
    close: () -> Unit, morphArtwork: Boolean, modifier: Modifier) {
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    val player = library.player
    var showTimer by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showPlaylists by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            duration = player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            position = player.currentPosition.coerceIn(0, duration)
            delay(200)
        }
    }

    val colors = MaterialTheme.colorScheme
    val track = library.current
    val context = LocalContext.current
    val onlineId = track?.uri?.takeIf { it.startsWith("espresso-youtube:///") }?.substringAfterLast('/')
    val localTrack = track != null && library.tracks.any { it.uri == track.uri }
    val favorite = track?.uri in library.favorites
    BoxWithConstraints(modifier.background(colors.surface)) {
        val coverHeight = (maxHeight * .59f).coerceIn(230.dp, 590.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(coverHeight)) {
                if (!morphArtwork) PlayerArtwork(track,
                    Modifier.matchParentSize(),
                    RoundedCornerShape(0.dp), large = true) { frame ->
                    AnimatedCover(canvas, track, library.playing, frame)
                }
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .36f),
                    .24f to Color.Transparent,
                    .60f to colors.surface.copy(alpha = .18f),
                    1f to colors.surface
                )))
                Box(dragHandle.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().height(52.dp),
                    contentAlignment = Alignment.Center) {
                    Surface(onClick = close, shape = CircleShape, color = colors.surfaceContainerHigh.copy(alpha = .91f)) {
                        Box(Modifier.size(width = 50.dp, height = 38.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.KeyboardArrowDown, "Minimizar reproductor")
                        }
                    }
                }
            }
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 24.dp)
                .navigationBarsPadding().padding(bottom = 20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track?.title ?: "Espresso", style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!track?.artist.isNullOrBlank()) Text(track?.artist.orEmpty(), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (track != null) {
                        FilledTonalIconToggleButton(checked = favorite, onCheckedChange = { library.toggleFavorite(track) }) {
                            Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Me gusta")
                        }
                        Box {
                            FilledTonalIconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Rounded.MoreHoriz, "Más opciones")
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(text = { Text(if (favorite) "Quitar de Me gusta" else "Me gusta") },
                                    leadingIcon = { Icon(Icons.Rounded.FavoriteBorder, null) },
                                    onClick = { library.toggleFavorite(track); showMenu = false })
                                if (onlineId != null) {
                                    DropdownMenuItem(text = { Text("Compartir") }, leadingIcon = { Icon(Icons.Rounded.Share, null) },
                                        onClick = {
                                            showMenu = false
                                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                                .putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=$onlineId")
                                            context.startActivity(Intent.createChooser(send, "Compartir canción"))
                                        })
                                    DropdownMenuItem(text = { Text("Descargar") }, leadingIcon = { Icon(Icons.Rounded.Download, null) },
                                        onClick = {
                                            showMenu = false
                                            library.downloadOnline(MusicEntry(onlineId, track.title, track.artist, MusicKind.Song, track.artwork))
                                        })
                                }
                                if (localTrack && library.playlists.isNotEmpty()) {
                                    DropdownMenuItem(text = { Text("Añadir a la lista") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                                        onClick = { showMenu = false; showPlaylists = true })
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Información de la canción") },
                                    leadingIcon = { Icon(Icons.Rounded.Info, null) },
                                    onClick = { showMenu = false; showInfo = true })
                                DropdownMenuItem(text = { Text("Temporizador") }, leadingIcon = { Icon(Icons.Rounded.Timer, null) },
                                    onClick = { showMenu = false; showTimer = true })
                                DropdownMenuItem(text = { Text("Cola de reproducción") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
                                    onClick = { showMenu = false; showQueue = true })
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Slider(modifier = Modifier.fillMaxWidth(), value = (seeking ?: position.toFloat()).coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                    onValueChange = { seeking = it }, onValueChangeFinished = {
                        seeking?.let { library.seekTo(it.toLong()) }
                        seeking = null
                    }, valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = duration > 0)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(seeking?.toLong() ?: position), style = MaterialTheme.typography.labelLarge)
                    Text(formatTime(duration), style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { library.skip(next = false) }) { Icon(Icons.Rounded.SkipPrevious, "Anterior") }
                    FilledIconButton(onClick = library::togglePlay, modifier = Modifier.size(width = 104.dp, height = 64.dp), shape = RoundedCornerShape(24.dp)) { PlayIcon(library.playing) }
                    FilledTonalIconButton(onClick = { library.skip(next = true) }) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                    FilledTonalIconButton(onClick = { showTimer = true }) {
                        Icon(Icons.Rounded.Timer, "Temporizador de apagado")
                    }
                    FilledTonalIconButton(onClick = { showQueue = true }, enabled = library.queue.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Cola")
                    }
                    FilledTonalIconToggleButton(checked = library.shuffle, enabled = !library.mixingPlaylist,
                        onCheckedChange = { library.toggleShuffle() }) {
                        Icon(Icons.Rounded.Shuffle, "Aleatorio")
                    }
                    FilledTonalIconToggleButton(checked = library.repeat, onCheckedChange = { library.toggleRepeat() }) {
                        Icon(Icons.Rounded.Repeat, "Repetir cola")
                    }
                }
            }
        }
    }
    if (showInfo && track != null) {
        AlertDialog(onDismissRequest = { showInfo = false }, title = { Text(track.title) },
            text = { Text(listOf(track.artist, formatTime(duration)).filter(String::isNotBlank).joinToString(" · ")) },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text("Cerrar") } })
    }
    if (showPlaylists && track != null) {
        AlertDialog(onDismissRequest = { showPlaylists = false }, title = { Text("Añadir a la lista") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(library.playlists.size) { index ->
                        val playlist = library.playlists[index]
                        TextButton(onClick = {
                            library.setPlaylistTracks(playlist.id, (playlist.trackIds + track.uri).distinct())
                            showPlaylists = false
                        }) { Text(playlist.title) }
                    }
                }
            }, confirmButton = { TextButton(onClick = { showPlaylists = false }) { Text("Cerrar") } })
    }
    if (showTimer) {
        AlertDialog(onDismissRequest = { showTimer = false }, title = { Text("Temporizador de apagado") }, text = {
            Column {
                if (library.sleepMinutes != null) Text("Temporizador activo")
                for (minutes in listOf(15, 30, 45, 60)) {
                    TextButton(onClick = { library.setSleepTimer(minutes); showTimer = false }) {
                        Text("$minutes minutos")
                    }
                }
                if (library.sleepMinutes != null) TextButton(onClick = { library.setSleepTimer(null); showTimer = false }) {
                    Text("Desactivar temporizador")
                }
            }
        }, confirmButton = { TextButton(onClick = { showTimer = false }) { Text("Cerrar") } })
    }
    if (showQueue) {
        AlertDialog(onDismissRequest = { showQueue = false }, title = { Text("Cola") }, text = {
            LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(library.queue.size) { index ->
                    TrackRow(library.queue[index]) {
                        library.jumpToQueue(index)
                        showQueue = false
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Cerrar") } })
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
