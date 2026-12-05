package app.espresso.mixer

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.withContext

@Composable
internal fun MiniPlayer(track: Track, library: Library, onOpen: () -> Unit) {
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
                PlayerArtwork(track, Modifier.size(44.dp), RoundedCornerShape(14.dp))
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
    animation: (@Composable (Modifier) -> Unit)? = null) {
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
    var url by remember(uri, track?.artwork) { mutableStateOf(track?.artwork ?: fallback) }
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
                onError = { if (url != null && url != fallback) url = fallback }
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
internal fun PlayerPage(library: Library, canvas: CanvasArtwork, back: () -> Unit, modifier: Modifier) {
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    val player = library.player
    var showTimer by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            duration = player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            position = player.currentPosition.coerceIn(0, duration)
            delay(200)
        }
    }

    val colors = MaterialTheme.colorScheme
    val track = library.current
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = back, modifier = Modifier.align(Alignment.Start)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver")
        }
        Spacer(Modifier.height(12.dp))
        PlayerArtwork(track, Modifier.widthIn(max = 320.dp).fillMaxWidth(.78f).aspectRatio(1f),
            RoundedCornerShape(42.dp)) { frame ->
            AnimatedCover(canvas, track, library.playing, frame)
        }
        Spacer(Modifier.height(18.dp))
        Text(track?.title ?: "Espresso", modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (track != null && track.artist.isNotBlank()) Text(track.artist, modifier = Modifier.padding(top = 4.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (track != null) {
            val favorite = track.uri in library.favorites
            IconToggleButton(checked = favorite, onCheckedChange = { library.toggleFavorite(track) }) {
                Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Me gusta")
            }
        }
        Spacer(Modifier.height(10.dp))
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
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { library.skip(next = false) }) { Icon(Icons.Rounded.SkipPrevious, "Anterior") }
            FilledIconButton(onClick = library::togglePlay, modifier = Modifier.size(78.dp)) { PlayIcon(library.playing) }
            FilledTonalIconButton(onClick = { library.skip(next = true) }) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton(onClick = { showTimer = true }) {
                Icon(Icons.Rounded.Timer, "Temporizador de apagado")
            }
            FilledTonalIconButton(onClick = { showQueue = true }, enabled = library.queue.isNotEmpty()) {
                Icon(Icons.Rounded.QueueMusic, "Cola")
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
