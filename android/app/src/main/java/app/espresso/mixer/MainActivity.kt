@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.espresso.mixer

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.C
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var updateRequest by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_UPDATES) updateRequest++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent.action == OPEN_UPDATES) updateRequest++
        setContent { EspressoTheme { Espresso(viewModel(), viewModel(), updateRequest) } }
    }
}

@Composable
private fun EspressoTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFFF4B8D4), onPrimary = Color(0xFF492638),
            surface = Color(0xFF1D141B), surfaceContainer = Color(0xFF2B1F27),
            primaryContainer = Color(0xFF5F3A50), onPrimaryContainer = Color(0xFFFFD8EA))
        else -> lightColorScheme(primary = Color(0xFF804B66), onPrimary = Color.White,
            surface = Color(0xFFFFF8FA), surfaceContainer = Color(0xFFF5E8EE),
            primaryContainer = Color(0xFFFFD8EA), onPrimaryContainer = Color(0xFF351326))
    }
    MaterialExpressiveTheme(colorScheme = scheme, content = content)
}

private enum class Section(val label: String, val icon: ImageVector) {
    Home("Inicio", Icons.Rounded.Home),
    Search("Buscar", Icons.Rounded.Search),
    Library("Biblioteca", Icons.Rounded.LibraryMusic)
}

@Composable
private fun Espresso(library: Library, updates: AndroidUpdates, updateRequest: Int) {
    var section by rememberSaveable { mutableStateOf(Section.Home) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var fullPlayer by rememberSaveable { mutableStateOf(false) }
    var newPlaylist by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var accountMenu by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var updatePage by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(updateRequest) {
        if (updateRequest > 0) {
            fullPlayer = false
            accountMenu = false
            showHistory = false
            settings = true
            updatePage = true
        }
    }
    UpdateInstaller(updates, library::notify)
    LaunchedEffect(Unit) { updates.checkOnLaunch() }
    val collections = remember { mutableStateListOf<MusicEntry>() }
    val collection = collections.lastOrNull()
    val external = rememberOpenMusic { library.notify("No hay una aplicación para abrir YouTube Music.") }
    val openMusic: (MusicEntry) -> Unit = { entry ->
        if (entry.playable) library.playOnline(entry) else collections.add(entry)
    }
    val playlist = library.playlists.find { it.id == playlistId }
    val openAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), library::importAudio)
    val import = { openAudio.launch(arrayOf("audio/*")) }
    val openProject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(library::importProject)
    }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(library.message) {
        library.message?.let { snackbar.showSnackbar(it); library.clearMessage() }
    }
    LaunchedEffect(section) {
        if (section == Section.Home) while (true) {
            library.loadDiscovery()
            delay(2 * 60 * 60 * 1000L)
        }
    }
    BackHandler(fullPlayer || showHistory || settings || updatePage || playlist != null || collection != null || section != Section.Home) {
        when {
            fullPlayer -> fullPlayer = false
            showHistory -> showHistory = false
            updatePage -> updatePage = false
            settings -> settings = false
            playlist != null -> playlistId = null
            collection != null -> collections.removeAt(collections.lastIndex)
            else -> section = Section.Home
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (!fullPlayer && !showHistory && !settings && !updatePage && playlist == null && collection == null) {
                val showWordmark = section == Section.Home
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp),
                    horizontalArrangement = if (showWordmark) Arrangement.SpaceBetween else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (showWordmark) {
                        Image(
                            painter = painterResource(R.drawable.espresso_wordmark),
                            contentDescription = "Espresso",
                            modifier = Modifier.width(148.dp).aspectRatio(1672f / 941f).semantics { heading() }
                        )
                    }
                    if (section == Section.Library) {
                        Text("Biblioteca", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold)
                    }
                    Row {
                        IconButton(onClick = { showHistory = true }) { Icon(Icons.Rounded.History, "Historial") }
                        IconButton(onClick = {}, enabled = false) { Icon(Icons.Rounded.Groups, "Together") }
                        IconButton(onClick = { accountMenu = true }) {
                            Icon(Icons.Rounded.AccountCircle, "Menú de cuenta")
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (!fullPlayer && !showHistory && !settings && !updatePage) Column {
                library.current?.let { MiniPlayer(it, library, onOpen = { fullPlayer = true }) }
                FloatingNavigation(section) { item ->
                    section = item
                    playlistId = null
                    collections.clear()
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val page = Modifier.widthIn(max = 700.dp).fillMaxSize()
            when {
                fullPlayer -> PlayerPage(library, { fullPlayer = false }, page)
                showHistory -> HistoryPage(library, { showHistory = false }, page)
                updatePage -> UpdatesScreen(updates, { updatePage = false }, page)
                settings -> SettingsScreen({ updatePage = true }, { settings = false }, page)
                playlist != null -> PlaylistPage(playlist, library, { playlistId = null }, page)
                collection != null -> OnlineCollection(collection, { collections.removeAt(collections.lastIndex) },
                    openMusic, external, library::downloadOnline, library::playOnlineCollection, page)
                section == Section.Home -> HomePage(library, openMusic, external, page)
                section == Section.Library -> LibraryPage(library, import, { newPlaylist = true },
                    { openProject.launch(arrayOf("*/*")) }, { playlistId = it }, page)
                else -> SearchPage(library, openMusic, external, page)
            }
            if (library.downloadingOnline || library.importing) {
                val progress = library.downloadProgress
                if (library.downloadingOnline && progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
    if (!updatePage && updates.active && updates.progress != null) {
        AlertDialog(onDismissRequest = {}, title = { Text("Actualizando Espresso") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(updates.status)
                UpdateProgress(updates.progress)
            }
        }, confirmButton = {})
    }
    if (accountMenu) {
        AccountMenu(updates.version, dismiss = { accountMenu = false }) {
            accountMenu = false
            settings = true
        }
    }
    if (newPlaylist) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newPlaylist = false }, title = { Text("Nueva playlist") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true) },
            confirmButton = { TextButton(onClick = { library.createPlaylist(name); newPlaylist = false },
                enabled = name.isNotBlank()) { Text("Crear") } },
            dismissButton = { TextButton(onClick = { newPlaylist = false }) { Text("Cancelar") } }
        )
    }
}

@Composable
private fun FloatingNavigation(selected: Section, navigate: (Section) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(shape = CircleShape, color = colors.surfaceContainerHigh, shadowElevation = 8.dp) {
            Row(Modifier.padding(5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(Section.Home, Section.Library).forEach { item ->
                    val active = selected == item
                    Row(
                        Modifier.height(48.dp).clip(CircleShape)
                            .background(if (active) colors.secondaryContainer else Color.Transparent)
                            .selectable(selected = active, role = Role.Tab, onClick = { navigate(item) })
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant
                        if (active) Icon(item.icon, null, Modifier.size(20.dp), tint = tint)
                        Text(item.label, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
        val searching = selected == Section.Search
        Surface(shape = CircleShape, shadowElevation = 8.dp,
            color = if (searching) colors.secondaryContainer else colors.surfaceContainerHigh) {
            Box(Modifier.size(58.dp)
                .selectable(selected = searching, role = Role.Tab, onClick = { navigate(Section.Search) }),
                contentAlignment = Alignment.Center) {
                Icon(Section.Search.icon, Section.Search.label,
                    tint = if (searching) colors.onSecondaryContainer else colors.onSurface)
            }
        }
    }
}

@Composable
private fun PageHeader(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black)
        if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HomePage(library: Library, openMusic: (MusicEntry) -> Unit, external: (MusicEntry) -> Unit, modifier: Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        discoveryShelves(library.discovery, library.discoveryLoading, library.discoveryError,
            { library.loadDiscovery(retry = true) }, openMusic, external, library::downloadOnline)
        if (library.tracks.isNotEmpty()) {
            item {
                FilledTonalButton(onClick = { library.play(library.tracks, library.tracks.indices.random(), shuffled = true) }) {
                    Icon(Icons.Rounded.Shuffle, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Escuchar al azar")
                }
            }
            item { Text("Agregadas recientemente", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
            val recent = library.tracks.takeLast(8).asReversed()
            items(recent, key = Track::uri) { track -> TrackRow(track) { library.play(recent, recent.indexOf(track)) } }
        }
    }
}

@Composable
private fun SearchField(value: String, change: (String) -> Unit, label: String) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = CircleShape)
}

private fun Track.matches(query: String) = title.contains(query, true) || artist.contains(query, true)

@Composable
private fun SearchPage(library: Library, openMusic: (MusicEntry) -> Unit, external: (MusicEntry) -> Unit, modifier: Modifier) {
    var online by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!online, { online = false }, label = { Text("Biblioteca") })
            FilterChip(online, { online = true }, label = { Text("YouTube Music") })
        }
        if (online) OnlineSearch(openMusic, external, library::downloadOnline, Modifier.weight(1f))
        else LocalSearch(library, Modifier.weight(1f))
    }
}

@Composable
private fun LocalSearch(library: Library, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = library.tracks.filter { it.matches(query.trim()) }
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PageHeader("Buscar", "Encuentra canciones en tu biblioteca.") }
        item { SearchField(query, { query = it }, "Canción o artista") }
        if (results.isEmpty()) item { Text("Sin canciones para mostrar.") }
        items(results, key = Track::uri) { track -> TrackRow(track) { library.play(results, results.indexOf(track)) } }
    }
}

@Composable
private fun PlaylistPage(playlist: Playlist, library: Library, back: () -> Unit, modifier: Modifier) {
    var query by rememberSaveable(playlist.id) { mutableStateOf("") }
    var alphabetical by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var editing by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var mixing by rememberSaveable(playlist.id) { mutableStateOf<String?>(null) }
    val saveProject = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { library.exportProject(playlist, it) }
    }
    val tracksByUri = library.tracks.associateBy(Track::uri)
    val original = playlist.trackIds.mapNotNull(tracksByUri::get)
    val nextTrack = original.zipWithNext().associate { (first, second) -> first.uri to second }
    val queue = if (alphabetical) original.sortedBy { it.title.lowercase(Locale.getDefault()) } else original
    val visible = queue.filter { it.matches(query.trim()) }

    var searching by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de la playlist") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Editar canciones") }, onClick = { menu = false; editing = true })
                        DropdownMenuItem(text = { Text("Reproducir mezcla") }, enabled = original.size >= 2,
                            onClick = { menu = false; library.playMixed(playlist, original) })
                        DropdownMenuItem(text = { Text("Guardar proyecto .latte") }, enabled = !library.importing, onClick = {
                            menu = false
                            val name = playlist.title.map { if (it.isLetterOrDigit() || it in "-_ ") it else '_' }.joinToString("")
                            saveProject.launch("$name.latte")
                        })
                    }
                }
            }
        }
        item {
            Surface(Modifier.fillMaxWidth().aspectRatio(1f), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(80.dp))
                }
            }
        }
        item {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(16.dp)) { PageHeader(playlist.title, "${queue.size} canciones") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { library.play(queue, queue.indices.random(), shuffled = true) },
                    modifier = Modifier.weight(1f), enabled = queue.isNotEmpty()) {
                    Icon(Icons.Rounded.Shuffle, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Aleatorio", maxLines = 1)
                }
                Button(onClick = { library.play(queue) }, modifier = Modifier.weight(1f), enabled = queue.isNotEmpty()) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Reproducir", maxLines = 1)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                FilterChip(alphabetical, { alphabetical = !alphabetical },
                    label = { Text(if (alphabetical) "Título (A–Z)" else "Orden de lista") })
                FilledTonalIconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                    Icon(Icons.Rounded.Search, "Buscar en la playlist")
                }
            }
        }
        if (searching) item { SearchField(query, { query = it }, "Buscar en la playlist") }
        if (visible.isEmpty()) item { Text(if (queue.isEmpty()) "Agrega canciones de tu biblioteca." else "Sin coincidencias.") }
        items(visible, key = Track::uri) { track ->
            val editMix: (() -> Unit)? = if (track.uri in nextTrack) ({ mixing = track.uri }) else null
            TrackRow(track, editMix = editMix) { library.play(queue, queue.indexOf(track)) }
        }
    }
    if (editing) PlaylistEditor(playlist, library) { editing = false }
    val first = mixing?.let(tracksByUri::get)
    val second = mixing?.let(nextTrack::get)
    if (first != null && second != null) {
        MixDialog(playlist, first, second, library) { mixing = null }
    }
}

@Composable
private fun PlaylistEditor(playlist: Playlist, library: Library, close: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf(ArrayList(playlist.trackIds)) }
    AlertDialog(
        onDismissRequest = close, title = { Text("Canciones de la playlist") },
        text = {
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                if (library.tracks.isEmpty()) item { Text("Importa audio desde Biblioteca.") }
                val tracksByUri = library.tracks.associateBy(Track::uri)
                val ordered = selected.mapNotNull(tracksByUri::get) + library.tracks.filter { it.uri !in selected }
                items(ordered, key = Track::uri) { track ->
                    val position = selected.indexOf(track.uri)
                    val checked = position >= 0
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, { include ->
                            selected = ArrayList(if (include) selected + track.uri else selected - track.uri)
                        })
                        Text(track.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (checked) {
                            IconButton(enabled = position > 0, onClick = {
                                selected = ArrayList(selected).apply { add(position - 1, removeAt(position)) }
                            }) { Icon(Icons.Rounded.KeyboardArrowUp, "Subir ${track.title}") }
                            IconButton(enabled = position < selected.lastIndex, onClick = {
                                selected = ArrayList(selected).apply { add(position + 1, removeAt(position)) }
                            }) { Icon(Icons.Rounded.KeyboardArrowDown, "Bajar ${track.title}") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { library.setPlaylistTracks(playlist.id, selected.toList()); close() }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancelar") } }
    )
}

@Composable
internal fun TrackRow(track: Track, editMix: (() -> Unit)? = null, play: () -> Unit) {
    Surface(onClick = play, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.MusicNote, null) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(track.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (editMix != null) IconButton(onClick = editMix) {
                Icon(Icons.Rounded.Tune, "Editar transición")
            }
            Icon(Icons.Rounded.PlayArrow, null)
        }
    }
}

@Composable
private fun MiniPlayer(track: Track, library: Library, onOpen: () -> Unit) {
    Surface(Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "Abrir reproductor", onClick = onOpen).padding(8.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            FilledIconButton(onClick = library::togglePlay) { PlayIcon(library.playing) }
            IconButton(onClick = { library.skip(next = true) }) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
        }
    }
}

@Composable
private fun PlayIcon(playing: Boolean) {
    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pausar" else "Reproducir")
}

@Composable
private fun PlayerPage(library: Library, back: () -> Unit, modifier: Modifier) {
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

    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        IconButton(onClick = back, modifier = Modifier.align(Alignment.Start)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.size(260.dp), shape = RoundedCornerShape(52.dp), color = colors.primaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.matchParentSize()) {
                    for (ring in 1..8) drawCircle(colors.primary.copy(alpha = .16f),
                        size.minDimension * (.10f + ring * .055f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    drawCircle(colors.primary, size.minDimension * .14f)
                }
                Icon(Icons.Rounded.MusicNote, null, Modifier.size(32.dp), tint = colors.onPrimary)
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(library.current?.title ?: "Espresso", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(library.current?.artist.orEmpty(), color = colors.onSurfaceVariant)
            library.current?.let { track ->
                val favorite = track.uri in library.favorites
                IconToggleButton(checked = favorite, onCheckedChange = { library.toggleFavorite(track) }) {
                    Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Me gusta")
                }
            }
        }
        Slider(value = (seeking ?: position.toFloat()).coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
            onValueChange = { seeking = it }, onValueChangeFinished = {
                seeking?.let { library.seekTo(it.toLong()) }
                seeking = null
            }, valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = duration > 0)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(seeking?.toLong() ?: position))
            Text(formatTime(duration))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { library.skip(next = false) }) { Icon(Icons.Rounded.SkipPrevious, "Anterior") }
            FilledIconButton(onClick = library::togglePlay, modifier = Modifier.size(76.dp)) { PlayIcon(library.playing) }
            FilledTonalIconButton(onClick = { library.skip(next = true) }) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
        }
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
