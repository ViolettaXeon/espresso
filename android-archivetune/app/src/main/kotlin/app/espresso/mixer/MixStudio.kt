@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.espresso.mixer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.rukamori.archivetune.LocalPlayerAwareWindowInsets
import moe.rukamori.archivetune.LocalPlayerConnection

@Composable
internal fun MixStudio(back: () -> Unit) {
    val library: Library = viewModel()
    val upstream = LocalPlayerConnection.current?.player
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var transition by rememberSaveable { mutableStateOf<Int?>(null) }
    val playlist = library.playlists.find { it.id == playlistId } ?: library.playlists.lastOrNull()
    val items = playlist?.trackIds.orEmpty().mapNotNull(library.tracks.associateBy(Track::uri)::get)
    val importAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), library::importAudio)
    val importProject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(library::importProject) }
    val exportProject = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null && playlist != null) library.exportProject(playlist, it)
    }
    DisposableEffect(library) { onDispose { library.stopPlayback() } }
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(LocalPlayerAwareWindowInsets.current),
        contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            TextButton(onClick = back) { Text("Volver") }
            Text("Mezclador de Espresso", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                FilledTonalButton(onClick = { importAudio.launch(arrayOf("audio/*")) }, enabled = !library.importing, modifier = Modifier.weight(1f), shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = 8.dp, bottomEnd = 8.dp)) {
                    Text("Importar audio")
                }
                FilledTonalButton(onClick = { importProject.launch(arrayOf("*/*")) }, enabled = !library.importing, modifier = Modifier.weight(1f), shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 28.dp, bottomEnd = 28.dp)) {
                    Text("Abrir .latte")
                }
            }
        }
        itemsIndexed(library.playlists, key = { _, list -> list.id }) { _, list ->
            FilterChip(playlist?.id == list.id, { playlistId = list.id }, label = { Text(list.title) })
        }
        item { TextButton(onClick = { creating = true }) { Text("Nueva lista de mezcla") } }
        if (playlist != null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { upstream?.pause(); library.playMixed(playlist, items) },
                        enabled = items.size >= 2 && !library.playing, modifier = Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight)) { Text("Reproducir mezcla") }
                    TextButton(onClick = { editing = true }) { Text("Editar lista") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = library::togglePlay, enabled = library.mixingPlaylist) {
                        Text(if (library.playing) "Pausar" else "Continuar")
                    }
                    TextButton(onClick = library::stopPlayback, enabled = library.mixingPlaylist) { Text("Detener") }
                    TextButton(onClick = { exportProject.launch("Espresso.latte") }, enabled = items.isNotEmpty()) { Text("Guardar .latte") }
                }
                library.current?.takeIf { library.mixingPlaylist }?.let { Text(it.title) }
            }
            itemsIndexed(items, key = { _, track -> track.uri }) { index, track ->
                ListItem(headlineContent = { Text(track.title) }, supportingContent = { Text(track.artist) },
                    modifier = Modifier.clip(MaterialTheme.shapes.large),
                    leadingContent = { Text("${index + 1}", color = MaterialTheme.colorScheme.primary) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    trailingContent = {
                        if (index < items.lastIndex) TextButton(onClick = {
                            upstream?.pause()
                            transition = index
                        }) { Text("Transición") }
                    })
            }
        }
        library.message?.let { item { Text(it) } }
    }
    if (creating) AlertDialog(onDismissRequest = { creating = false }, title = { Text("Nueva lista de mezcla") },
        text = { OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton(onClick = {
            library.createPlaylist(title)
            playlistId = library.playlists.lastOrNull()?.id
            title = ""
            creating = false
        }, enabled = title.isNotBlank()) { Text("Crear") } })
    if (editing && playlist != null) {
        var selection by rememberSaveable(playlist.id) { mutableStateOf(ArrayList(playlist.trackIds)) }
        val tracks = library.tracks.associateBy(Track::uri)
        val ordered = selection.mapNotNull(tracks::get) + library.tracks.filter { it.uri !in selection }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("Pistas de la mezcla") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(ordered, key = { _, track -> track.uri }) { _, track ->
                        val index = selection.indexOf(track.uri)
                        Row {
                            Checkbox(index >= 0, { selected ->
                                selection = ArrayList(if (selected) selection + track.uri else selection - track.uri)
                            })
                            Text(track.title, Modifier.weight(1f))
                            if (index > 0) TextButton(onClick = {
                                selection = ArrayList(selection).apply { add(index - 1, removeAt(index)) }
                            }) { Text("Subir") }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = {
                library.setPlaylistTracks(playlist.id, selection)
                editing = false
            }) { Text("Guardar") } })
    }
    val index = transition
    if (playlist != null && index != null && index >= 0 && index < items.lastIndex)
        MixDialog(playlist, items[index], items[index + 1], library) { transition = null }
}
