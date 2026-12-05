package app.espresso.mixer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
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

internal fun LazyListScope.discoveryShelves(
    discovery: Discovery?, loading: Boolean, failed: Boolean, retry: () -> Unit, open: (MusicEntry) -> Unit
) {
    if (loading && discovery == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (failed) item {
        Text("YouTube Music no está disponible en este momento.")
        TextButton(onClick = retry) { Text("Reintentar") }
    }
    if (discovery == null) return
    val shelves = listOf("Accesos rápidos" to discovery.quick, "Mixes de canciones" to discovery.mixes,
        "Playlists populares de la comunidad" to discovery.community, "Tendencias mundiales" to discovery.trending,
        "Videos musicales nuevos" to discovery.recent)
    for ((title, entries) in shelves) if (entries.isNotEmpty()) {
        item(key = title) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (title == "Accesos rápidos" && discovery.trending.isNotEmpty()) {
                        item {
                            FilledTonalIconButton(onClick = { open(discovery.trending.random()) },
                                modifier = Modifier.size(60.dp)) {
                                Icon(Icons.Rounded.Casino, "Abrir una tendencia al azar")
                            }
                        }
                    }
                    items(entries, key = MusicEntry::id) { entry ->
                        Surface(onClick = { open(entry) }, color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(22.dp), modifier = Modifier.width(166.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(if (entry.playable) Icons.Rounded.MusicNote else Icons.Rounded.LibraryMusic, null)
                                Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(entry.subtitle.ifBlank { entry.kind.label }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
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
    external: (MusicEntry) -> Unit, download: (MusicEntry) -> Unit, modifier: Modifier) {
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
    val visible = results.filter { it.title.contains(query, true) || it.subtitle.contains(query, true) }
        .let { if (sorted) it.sortedBy { item -> item.title.lowercase() } else it }
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") } }
        item { Text(entry.title, style = MaterialTheme.typography.headlineLarge) }
        item { OutlinedButton(onClick = { external(entry) }) { Text("Abrir en YouTube Music") } }
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Buscar en esta colección") }, shape = CircleShape)
        }
        item { FilterChip(sorted, { sorted = !sorted }, label = { Text(if (sorted) "Título (A–Z)" else "Orden de lista") }) }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (status.isNotBlank()) item { Text(status) }
        items(visible, key = MusicEntry::id) { item -> OnlineRow(item, external, download) { open(item) } }
    }
}

@Composable
private fun OnlineRow(entry: MusicEntry, external: (MusicEntry) -> Unit,
    download: (MusicEntry) -> Unit, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(onClick = open, color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (entry.playable) Icons.Rounded.MusicNote else Icons.Rounded.LibraryMusic, null)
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
