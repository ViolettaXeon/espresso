package app.espresso.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class LibraryFilter(val label: String) {
    Tracks("Canciones"), Playlists("Listas de reproducción"), Artists("Artistas")
}

private enum class LibraryShelf(val title: String, val subtitle: String, val icon: ImageVector, val tint: Long) {
    Favorites("Me gusta", "Canciones favoritas", Icons.Rounded.Favorite, 0xFFE891C0),
    Downloads("Descargado", "Canciones sin conexión", Icons.Rounded.Download, 0xFFFFBF61),
    Top("Mi top 100", "Tus canciones más escuchadas", Icons.Rounded.TrendingUp, 0xFFA8DF90),
    Cache("En caché", "No disponible", Icons.Rounded.Sync, 0xFF9FA5DB),
    Uploads("Subidas", "No disponible", Icons.Rounded.CloudUpload, 0xFF81C4EE)
}

@Composable
internal fun LibraryPage(library: Library, import: () -> Unit, create: () -> Unit,
    importProject: () -> Unit, open: (String) -> Unit, modifier: Modifier) {
    var filter by rememberSaveable { mutableStateOf<LibraryFilter?>(null) }
    var shelf by rememberSaveable { mutableStateOf<LibraryShelf?>(null) }
    var artist by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var grid by rememberSaveable { mutableStateOf(true) }
    var alphabetical by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val displayShelves = filter == null && shelf == null && artist == null && query.isBlank()
    val allTracks = (library.tracks + library.history.map(PlayHistory::track)).distinctBy(Track::uri)
    val tracks = when (shelf) {
        LibraryShelf.Favorites -> allTracks.filter { it.uri in library.favorites }
        LibraryShelf.Downloads -> library.tracks.filter(library::downloaded)
        LibraryShelf.Top -> library.history.sortedByDescending(PlayHistory::times).take(100).map(PlayHistory::track)
        else -> library.tracks
    }.filter {
        (artist == null || it.artist == artist) && (it.title.contains(query, true) || it.artist.contains(query, true))
    }.let { if (alphabetical) it.sortedBy { track -> track.title.lowercase() } else it }
    val playlists = library.playlists.filter { it.title.contains(query, true) }
        .let { if (alphabetical) it.sortedBy { list -> list.title.lowercase() } else it.asReversed() }
    val artists = library.tracks.map(Track::artist).distinct().filter { it.contains(query, true) }.sorted()

    Column(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in LibraryFilter.entries) FilterChip(selected = filter == option, onClick = {
                filter = if (filter == option) null else option
                shelf = null
                artist = null
            }, label = { Text(option.label) })
        }
        if (shelf != null || artist != null) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { shelf = null; artist = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
            Text(shelf?.title ?: artist.orEmpty(), style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FilledTonalButton(onClick = { alphabetical = !alphabetical }, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(if (alphabetical) "Título (A–Z)" else "Fecha de incorporación", maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
            }
            FilledTonalIconToggleButton(search, { search = it; if (!it) query = "" }) {
                Icon(Icons.Rounded.Search, "Buscar en biblioteca")
            }
            IconToggleButton(!grid, { grid = false }) { Icon(Icons.Rounded.ViewList, "Vista de lista") }
            IconToggleButton(grid, { grid = true }) { Icon(Icons.Rounded.GridView, "Vista de cuadrícula") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de biblioteca") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Importar audio") }, enabled = !library.importing,
                        onClick = { menu = false; import() })
                    DropdownMenuItem(text = { Text("Abrir proyecto .latte") }, enabled = !library.importing,
                        onClick = { menu = false; importProject() })
                }
            }
        }
        if (search) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Buscar en biblioteca") })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (displayShelves && grid) {
                items(LibraryShelf.entries.chunked(3)) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (option in row) ShelfTile(option, Modifier.weight(1f)) { shelf = option }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else if (displayShelves) {
                items(LibraryShelf.entries) { option ->
                    FilledTonalButton(onClick = { shelf = option },
                        enabled = option !in setOf(LibraryShelf.Cache, LibraryShelf.Uploads)) { Text(option.title) }
                }
            }
            if (shelf == null && artist == null && (filter == null || filter == LibraryFilter.Playlists)) {
                items(playlists, key = Playlist::id) { playlist ->
                    Surface(onClick = { open(playlist.id) }, color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.QueueMusic, null)
                            Column {
                                Text(playlist.title, fontWeight = FontWeight.Bold)
                                Text("${playlist.trackIds.size} pistas", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (filter == LibraryFilter.Artists && artist == null && shelf == null) {
                items(artists) { name -> TextButton(onClick = { artist = name }) { Text(name) } }
            }
            if (!displayShelves && (filter == null || filter == LibraryFilter.Tracks || shelf != null || artist != null)) {
                if (tracks.isEmpty() && (shelf != null || filter == LibraryFilter.Tracks)) item { Text("Sin canciones para mostrar.") }
                items(tracks, key = Track::uri) { track -> TrackRow(track) { library.play(tracks, tracks.indexOf(track)) } }
            }
        }
        ExtendedFloatingActionButton(onClick = create, modifier = Modifier.align(Alignment.End).padding(bottom = 6.dp),
            icon = { Icon(Icons.Rounded.Add, null) }, text = { Text("Nueva lista de reproducción") })
    }
}

@Composable
private fun ShelfTile(shelf: LibraryShelf, modifier: Modifier, open: () -> Unit) {
    val color = Color(shelf.tint)
    val enabled = shelf !in setOf(LibraryShelf.Cache, LibraryShelf.Uploads)
    Surface(onClick = open, enabled = enabled, color = Color.Transparent, modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Surface(shape = RoundedCornerShape(14.dp), color = color, modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                Box(contentAlignment = Alignment.Center) {
                    Canvas(Modifier.matchParentSize()) {
                        drawCircle(Color.White.copy(alpha = .24f), size.width * .61f, Offset(size.width, 0f))
                        drawCircle(Color.Black.copy(alpha = .10f), size.width * .74f, Offset(0f, size.height))
                    }
                    Icon(shelf.icon, null, Modifier.size(35.dp), tint = Color(0xFF312837))
                }
            }
            Text(shelf.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shelf.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun HistoryPage(library: Library, back: () -> Unit, modifier: Modifier) {
    val tracks = library.history.map(PlayHistory::track)
    LazyColumn(modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") } }
        item { Text("Historial", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        if (tracks.isEmpty()) item { Text("Las canciones que reproduzcas aparecerán aquí.") }
        items(tracks, key = Track::uri) { track -> TrackRow(track) { library.play(tracks, tracks.indexOf(track)) } }
    }
}
