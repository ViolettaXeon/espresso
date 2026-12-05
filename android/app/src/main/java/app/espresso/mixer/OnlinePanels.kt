package app.espresso.mixer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
    download: (MusicEntry) -> Unit, recommendations: List<MusicEntry>, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(MusicKind.All) }
    var results by remember { mutableStateOf<List<MusicEntry>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var repeat by remember { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("search", android.content.Context.MODE_PRIVATE) }
    var history by remember {
        mutableStateOf(runCatching {
            val saved = org.json.JSONArray(prefs.getString("history", "[]"))
            List(saved.length(), saved::getString)
        }.getOrDefault(emptyList()))
    }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    val editing = query.trim() != submitted
    fun saveHistory(values: List<String>) {
        history = values
        prefs.edit().putString("history", org.json.JSONArray(values).toString()).apply()
    }
    fun submit(value: String) {
        val clean = value.trim().take(200)
        if (clean.isBlank()) return
        query = clean
        submitted = clean
        saveHistory((listOf(clean) + history.filterNot { it.equals(clean, true) }).take(25))
        repeat++
        focus.clearFocus()
    }
    LaunchedEffect(query, editing) {
        suggestions = emptyList()
        if (!editing || query.trim().length < 2) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        suggestions = try { MusicCatalog.suggestions(query.trim()) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { emptyList() }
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit(query) }),
                trailingIcon = { IconButton(onClick = { submit(query) }, enabled = query.isNotBlank()) { Icon(Icons.Rounded.Search, "Buscar") } })
        }
        when {
            editing && query.isNotBlank() -> {
                item {
                    FilledTonalButton(onClick = { submit(query) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Buscar «${query.trim()}»", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val matches = (history.filter { it.contains(query.trim(), true) } + suggestions)
                    .distinctBy(String::lowercase).take(8)
                if (matches.isNotEmpty()) item { Text("Sugerencias", style = MaterialTheme.typography.titleMedium) }
                items(matches, key = { "suggestion:$it" }) { suggestion ->
                    ListItem(headlineContent = { Text(suggestion) },
                        leadingContent = { Icon(Icons.Rounded.Search, null) },
                        modifier = Modifier.fillMaxWidth().clickable { submit(suggestion) })
                }
            }
            query.isBlank() -> {
                if (history.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Búsquedas recientes", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { saveHistory(emptyList()) }) { Text("Borrar") }
                        }
                    }
                    items(history.take(6), key = { "history:$it" }) { term ->
                        ListItem(headlineContent = { Text(term) }, leadingContent = { Icon(Icons.Rounded.History, null) },
                            modifier = Modifier.fillMaxWidth().clickable { submit(term) })
                    }
                }
                if (recommendations.isNotEmpty()) item { Text("Para explorar", style = MaterialTheme.typography.titleLarge) }
                items(recommendations.filter { it.kind != MusicKind.Video }.take(8), key = MusicEntry::id) { entry ->
                    OnlineRow(entry, external, download) { open(entry) }
                }
            }
            else -> {
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MusicKind.entries.forEach { option ->
                            FilterChip(selected = kind == option, onClick = { kind = option }, label = { Text(option.label) })
                        }
                    }
                }
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (status.isNotBlank()) item { Text(status) }
                results.firstOrNull()?.let { top ->
                    item {
                        Text("Resultado destacado", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Surface(onClick = { open(top) }, shape = RoundedCornerShape(26.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                MusicArtwork(top, Modifier.size(88.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(top.kind.label, style = MaterialTheme.typography.labelMedium)
                                    Text(top.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    if (top.subtitle.isNotBlank()) Text(top.subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (top.playable) IconButton(onClick = { download(top) }) {
                            Icon(Icons.Rounded.Download, "Descargar ${top.title}")
                        } else Icon(Icons.Rounded.ChevronRight, null)
                            }
                        }
                    }
                }
                items(results.drop(1), key = MusicEntry::id) { entry -> OnlineRow(entry, external, download) { open(entry) } }
            }
        }
    }
}

@Composable
internal fun OnlineCollection(entry: MusicEntry, back: () -> Unit, open: (MusicEntry) -> Unit,
    external: (MusicEntry) -> Unit, download: (MusicEntry) -> Unit,
    downloadCollection: (List<MusicEntry>) -> Unit,
    playCollection: (List<MusicEntry>, Boolean, Int) -> Unit, modifier: Modifier,
    downloadControl: @Composable () -> Unit) {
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
    val album = entry.kind == MusicKind.Album
    val albumArtist = entry.subtitle.split('•').map(String::trim)
        .firstOrNull { it.isNotBlank() && it !in listOf("Album", "Álbum", "EP", "Single") && !it.all(Char::isDigit) }.orEmpty()
    val albumTracks = if (album) results.mapIndexed { index, item ->
        item.copy(trackNumber = item.trackNumber ?: index + 1, subtitle = item.subtitle.ifBlank { albumArtist })
    } else results
    val ordered = if (sorted) albumTracks.sortedBy { it.title.lowercase() } else albumTracks
    val visible = ordered.filter { it.title.contains(query, true) || it.subtitle.contains(query, true) }
    val playable = ordered.filter(MusicEntry::playable)
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        stickyHeader {
            Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(22.dp)) {
                Column {
                    CollectionControls(back) {
                        IconToggleButton(checked = searchOpen, onCheckedChange = {
                            searchOpen = it
                            if (!it) query = ""
                        }) { Icon(Icons.Rounded.Search, "Buscar en la colección") }
                        IconToggleButton(checked = sorted, onCheckedChange = { sorted = it }) {
                            Icon(Icons.AutoMirrored.Rounded.Sort, "Ordenar pistas por título")
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Rounded.MoreHoriz, "Opciones de la colección")
                            }
                            DropdownMenu(menu, { menu = false }) {
                                if (playable.isNotEmpty()) DropdownMenuItem(text = { Text("Descargar todas las pistas") },
                                    onClick = { menu = false; downloadCollection(playable) })
                                DropdownMenuItem(text = { Text("Abrir en YouTube Music") },
                                    onClick = { menu = false; external(entry) })
                            }
                        }
                        downloadControl()
                    }
                    if (searchOpen) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("Buscar en la colección") }, shape = CircleShape)
                }
            }
        }
        if (album) item {
            val colors = MaterialTheme.colorScheme
            Box(Modifier.fillMaxWidth().heightIn(max = 520.dp).aspectRatio(1.05f)) {
                MusicArtwork(entry, Modifier.matchParentSize(), rounded = false, highResolution = true)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0.16f to Color.Transparent, 1f to colors.surface
                )))
                Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    if (albumArtist.isNotBlank()) Text(albumArtist, color = colors.primary)
                    entry.subtitle.split('•').map(String::trim).lastOrNull { it.matches(Regex("[0-9]{4}")) }
                        ?.let { Text(it, color = colors.onSurfaceVariant) }
                }
            }
        }
        if (!album) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                MusicArtwork(entry, Modifier.widthIn(max = 440.dp).fillMaxWidth().aspectRatio(1f)
                    .clip(RoundedCornerShape(26.dp)), rounded = false, collectionTracks = results.takeIf { !loading })
            }
        }
        if (!album) item {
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
        if (album) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { playCollection(playable, true, 0) }, enabled = playable.isNotEmpty()) {
                    Icon(Icons.Rounded.Shuffle, "Aleatorio")
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = { playCollection(playable, false, 0) }, enabled = playable.isNotEmpty()) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Spacer(Modifier.width(5.dp))
                    Text("Reproducir")
                }
                Spacer(Modifier.width(10.dp))
                FilledTonalIconButton(onClick = { downloadCollection(playable) }, enabled = playable.isNotEmpty()) {
                    Icon(Icons.Rounded.Download, "Descargar álbum")
                }
            }
        }
        if (!album && (entry.kind != MusicKind.Artist || playable.isNotEmpty())) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FilledTonalButton(onClick = { playCollection(playable, true, 0) }, enabled = playable.isNotEmpty(),
                    modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Shuffle, null)
                    Spacer(Modifier.width(5.dp))
                    Text("Aleatorio", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = { playCollection(playable, false, 0) }, enabled = playable.isNotEmpty(),
                    modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Spacer(Modifier.width(5.dp))
                    Text("Reproducir todo", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (status.isNotBlank()) item { Text(status) }
        if (!loading && query.isNotBlank() && visible.isEmpty()) item { Text("Sin coincidencias.") }
        items(visible, key = MusicEntry::id) { item ->
            if (album) OnlineRow(item, external, download, compact = true, albumTrack = true) {
                playCollection(playable, false, playable.indexOf(item))
            } else OnlineRow(item, external, download) { open(item) }
        }
    }
}

@Composable
internal fun OnlineRow(entry: MusicEntry, external: (MusicEntry) -> Unit,
    download: (MusicEntry) -> Unit, compact: Boolean = false, albumTrack: Boolean = false, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(onClick = open, color = if (compact) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(if (compact) 4.dp else 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (albumTrack) Text(entry.trackNumber?.toString().orEmpty(), Modifier.width(28.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else MusicArtwork(entry, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                val title = if (albumTrack && entry.explicit) "🅴 ${entry.title}" else entry.title
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = if (albumTrack) 1 else 2,
                    overflow = TextOverflow.Ellipsis)
                Text(entry.subtitle.ifBlank { entry.kind.label }, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (albumTrack) entry.duration?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    if (albumTrack) HorizontalDivider(Modifier.padding(start = 44.dp))
}
