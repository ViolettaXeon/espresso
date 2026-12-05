package app.espresso.mixer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class DownloadState(val label: String) {
    Queued("En cola"), Downloading("Descargando"), Completed("Guardada en Biblioteca"),
    Failed("Falló la descarga"), Cancelled("Cancelada")
}

internal data class AudioDownload(val entry: MusicEntry, val state: DownloadState, val progress: Float? = null) {
    val pending get() = state == DownloadState.Queued || state == DownloadState.Downloading
}

@Composable
internal fun DownloadScreen(library: Library, back: () -> Unit, modifier: Modifier) {
    val queue = library.audioDownloads
    val pending = queue.count(AudioDownload::pending)
    val completed = queue.count { it.state == DownloadState.Completed }
    Column(modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
            Spacer(Modifier.width(12.dp))
            Text("Descargas", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("$pending pendientes · $completed completadas")
            if (pending > 0) TextButton(onClick = library::cancelDownloads) { Text("Cancelar todo") }
        }
        if (pending > 0) {
            val transferred = queue.firstOrNull { it.state == DownloadState.Downloading }?.progress ?: 0f
            LinearProgressIndicator(progress = { (completed + transferred) / (pending + completed) }, Modifier.fillMaxWidth())
        }
        if (queue.isEmpty()) Text("Las canciones que descargues aparecerán aquí.")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(queue, key = { it.entry.id }) { item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MusicArtwork(item.entry, Modifier.size(52.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(item.entry.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(item.entry.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val progress = item.progress
                        if (item.state == DownloadState.Downloading) {
                            if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth())
                        }
                        Text(if (progress == null) item.state.label else "${item.state.label} · ${(progress * 100).roundToInt()} %",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        item.pending -> IconButton(onClick = { library.cancelDownload(item.entry.id) }) {
                            Icon(Icons.Rounded.Close, "Cancelar ${item.entry.title}")
                        }
                        item.state == DownloadState.Completed -> Icon(Icons.Rounded.Check, "Completada")
                        else -> IconButton(onClick = { library.downloadOnline(item.entry) }) {
                            Icon(Icons.Rounded.Refresh, "Reintentar ${item.entry.title}")
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
