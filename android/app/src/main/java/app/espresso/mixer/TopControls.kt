package app.espresso.mixer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable
internal fun TopControlCapsule(content: @Composable RowScope.() -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
internal fun CollectionControls(close: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = close) { Icon(Icons.Rounded.Close, "Cerrar colección") }
        TopControlCapsule(content)
    }
}

@Composable
internal fun DownloadControl(library: Library, open: () -> Unit) {
    if (!library.downloadingOnline) return
    val downloading = library.audioDownloads.firstOrNull { it.state == DownloadState.Downloading }
    IconButton(onClick = open) {
        Box(contentAlignment = Alignment.Center) {
            val modifier = Modifier.size(35.dp)
            val progress = downloading?.progress
            if (progress == null) {
                CircularProgressIndicator(modifier, strokeWidth = 2.dp)
            } else {
                CircularProgressIndicator(progress = { progress }, modifier = modifier, strokeWidth = 2.dp,
                    trackColor = MaterialTheme.colorScheme.outlineVariant)
            }
            Icon(Icons.Rounded.Download, "Descargas", Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun AccountControl(profilePhoto: String? = null, open: () -> Unit) {
    IconButton(onClick = open) {
        Icon(Icons.Rounded.Settings, if (profilePhoto == null) "Ajustes y cuenta" else null)
        if (!profilePhoto.isNullOrBlank()) AsyncImage(profilePhoto, "Menú de cuenta",
            Modifier.size(32.dp).clip(CircleShape), contentScale = ContentScale.Crop)
    }
}
