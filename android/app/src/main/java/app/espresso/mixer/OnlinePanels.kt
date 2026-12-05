package app.espresso.mixer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun rememberOpenMusic(showError: () -> Unit): (MusicEntry) -> Unit {
    val context = LocalContext.current
    return { entry ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.link)))
        } catch (_: ActivityNotFoundException) {
            showError()
        }
    }
}

@Composable
internal fun OnlineSearch(open: (MusicEntry) -> Unit, external: (MusicEntry) -> Unit,
    download: (MusicEntry) -> Unit, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(MusicKind.All) }
    var results by remember { mutableStateOf<List<MusicEntry>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var repeat by remember { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val submit = {
        submitted = query.trim()
        repeat++
        focus.clearFocus()
    }

    LaunchedEffect(submitted, kind, repeat) {
        results = emptyList()
        status = ""
        if (submitted.isBlank()) return@LaunchedEffect
        loading = true
        try {
            results = MusicCatalog.search(submitted, kind)
            if (results.isEmpty()) status = "Sin resultados."
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            status = Network.failureMessage(error, "YouTube Music") ?: "No se pudo consultar YouTube Music."
        } finally {
            loading = false
        }
    }

    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Buscar en YouTube Music") }, shape = CircleShape,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = { IconButton(onClick = submit, enabled = query.isNotBlank()) { Icon(Icons.Rounded.Search, "Buscar") } })
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MusicKind.entries.forEach { option ->
                    FilterChip(selected = kind == option, onClick = { kind = option }, label = { Text(option.label) })
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (status.isNotBlank()) item { Text(status) }
        items(results, key = MusicEntry::id) { entry -> OnlineRow(entry, external, download) { open(entry) } }
    }
}

@Composable
internal fun OnlineCollection(entry: MusicEntry, back: () -> Unit, open: (MusicEntry) -> Unit,
    external: (MusicEntry) -> Unit, download: (MusicEntry) -> Unit,
    playCollection: (List<MusicEntry>, Boolean) -> Unit, modifier: Modifier) {
    var results by remember(entry.id) { mutableStateOf<List<MusicEntry>>(emptyList()) }
    var status by remember(entry.id) { mutableStateOf("") }
    var loading by remember(entry.id) { mutableStateOf(true) }
    var query by rememberSaveable(entry.id) { mutableStateOf("") }
    var sorted by rememberSaveable(entry.id) { mutableStateOf(false) }
    LaunchedEffect(entry.id) {
        try {
            results = MusicCatalog.browse(entry)
            if (results.isEmpty()) status = "Sin canciones disponibles."
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            status = "No se pudo abrir esta colección."
        } finally {
            loading = false
        }
    }
    var searchOpen by rememberSaveable(entry.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val ordered = if (sorted) results.sortedBy { it.title.lowercase() } else results
    val visible = ordered.filter { it.title.contains(query, true) || it.subtitle.contains(query, true) }
    val playable = ordered.filter(MusicEntry::playable)
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de la colección") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Abrir en YouTube Music") }, onClick = { menu = false; external(entry) })
                    }
                }
            }
        }
        item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                MusicArtwork(entry, Modifier.widthIn(max = 440.dp).fillMaxWidth().aspectRatio(1f)
                    .clip(RoundedCornerShape(26.dp)), rounded = false, collectionTracks = results.takeIf { !loading })
            }
        }
        item {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    if (entry.subtitle.isNotBlank()) Text(entry.subtitle, color = MaterialTheme.colorScheme.primary)
                    val type = when (entry.kind) {
                        MusicKind.Album -> "Álbum"
                        MusicKind.Artist -> "Artista"
                        else -> "Playlist"
                    }
                    Text(if (playable.isEmpty()) type else "$type · ${playable.size} pistas",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (entry.kind != MusicKind.Artist || playable.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FilledTonalButton(onClick = { playCollection(playable, true) }, enabled = playable.isNotEmpty(),
                    modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Shuffle, null)
                    Spacer(Modifier.width(5.dp))
                    Text("Aleatorio", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = { playCollection(playable, false) }, enabled = playable.isNotEmpty(),
                    modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Spacer(Modifier.width(5.dp))
                    Text("Reproducir todo", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { sorted = !sorted }) {
                    Text(if (sorted) "Título (A–Z)" else "Orden de lista")
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 5.dp))
                }
                FilledTonalIconToggleButton(checked = searchOpen, onCheckedChange = {
                    searchOpen = it
                    if (!it) query = ""
                }) { Icon(Icons.Rounded.Search, "Buscar en la colección") }
            }
        }
        if (searchOpen) item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Buscar en esta colección") }, shape = CircleShape)
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (status.isNotBlank()) item { Text(status) }
        if (!loading && query.isNotBlank() && visible.isEmpty()) item { Text("Sin coincidencias.") }
        items(visible, key = MusicEntry::id) { item -> OnlineRow(item, external, download) { open(item) } }
    }
}

@Composable
internal fun OnlineRow(entry: MusicEntry, external: (MusicEntry) -> Unit,
    download: (MusicEntry) -> Unit, compact: Boolean = false, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(onClick = open, color = if (compact) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(if (compact) 4.dp else 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MusicArtwork(entry, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(entry.subtitle.ifBlank { entry.kind.label }, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (entry.playable) {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Más opciones") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Descargar audio") }, onClick = {
                            menu = false
                            download(entry)
                        })
                        DropdownMenuItem(text = { Text("Abrir en YouTube Music") }, onClick = {
                            menu = false
                            external(entry)
                        })
                    }
                }
            } else Icon(Icons.Rounded.ChevronRight, "Ver colección")
        }
    }
}
