@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.espresso.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException

internal fun LazyListScope.discoveryShelves(
    discovery: Discovery?, loading: Boolean, error: String?, retry: () -> Unit,
    open: (MusicEntry) -> Unit, external: (MusicEntry) -> Unit, download: (MusicEntry) -> Unit
) {
    if (loading && discovery == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (error != null) item {
        Text(error)
        TextButton(onClick = retry) { Text("Reintentar") }
    }
    if (discovery == null) return
    val shelves = listOf("Accesos rápidos" to discovery.quick, "Mixes de canciones" to discovery.mixes,
        "Playlists populares de la comunidad" to discovery.community, "Tendencias mundiales" to discovery.trending,
        "Álbumes nuevos" to discovery.recent)
    for ((index, shelf) in shelves.withIndex()) {
        val (title, entries) = shelf
        if (entries.isEmpty() && (index != 0 || discovery.trending.isEmpty())) continue
        item(key = title) {
            DiscoveryShelf(title, entries, index, discovery.trending, open, external, download)
        }
    }
}

@Composable
private fun DiscoveryShelf(title: String, entries: List<MusicEntry>, index: Int, trending: List<MusicEntry>,
    open: (MusicEntry) -> Unit, external: (MusicEntry) -> Unit, download: (MusicEntry) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (entries.isNotEmpty()) FilledIconButton(onClick = { expanded = true }) {
                Icon(Icons.Rounded.ChevronRight, "Ver todo: $title")
            }
        }
        when (index) {
            0 -> QuickGrid(entries, trending, open)
            1, 3 -> {
                val pages = entries.chunked(4)
                val pager = rememberPagerState { pages.size }
                HorizontalPager(pager, contentPadding = PaddingValues(end = 23.dp), pageSpacing = 10.dp) { page ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        pages[page].forEach { entry ->
                            OnlineRow(entry, external, download, compact = true) { open(entry) }
                        }
                    }
                }
            }
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(entries, key = MusicEntry::id) { entry ->
                    CoverTile(entry, Modifier.width(if (index == 4) 184.dp else 120.dp)
                        .aspectRatio(if (index == 4) 16f / 9f else 1f)) { open(entry) }
                }
            }
        }
    }
    if (expanded) {
        ModalBottomSheet(onDismissRequest = { expanded = false }) {
            Text(title, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries, key = MusicEntry::id) { entry ->
                    OnlineRow(entry, external, download) {
                        expanded = false
                        open(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickGrid(entries: List<MusicEntry>, trending: List<MusicEntry>, open: (MusicEntry) -> Unit) {
    val slots = entries.toMutableList<MusicEntry?>()
    if (trending.isNotEmpty()) slots.add(minOf(8, slots.size), null)
    val pages = slots.chunked(9)
    val pager = rememberPagerState { pages.size }
    HorizontalPager(pager, pageSpacing = 12.dp) { page ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val tiles = pages[page]
            repeat(3) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { column ->
                        val tile = row * 3 + column
                        val modifier = Modifier.weight(1f).aspectRatio(1f)
                        if (tile >= tiles.size) {
                            Spacer(modifier)
                        } else {
                            val entry = tiles[tile]
                            if (entry == null) DiceTile(modifier) { open(trending.random()) }
                            else CoverTile(entry, modifier) { open(entry) }
                        }
                    }
                }
            }
        }
    }
    if (pages.size > 1) Row(Modifier.fillMaxWidth().semantics {
        stateDescription = "Página ${pager.currentPage + 1} de ${pages.size}"
    }, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(pages.size) { page ->
            Box(Modifier.size(6.dp).background(
                if (page == pager.currentPage) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant, CircleShape))
        }
    }
}

@Composable
private fun DiceTile(modifier: Modifier, open: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSecondaryContainer
    Canvas(modifier.clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.secondaryContainer)
        .clickable(role = Role.Button, onClickLabel = "Reproducir una canción en tendencia al azar", onClick = open)) {
        val side = size.minDimension
        for ((x, y) in listOf(.30f to .30f, .70f to .30f, .50f to .50f, .30f to .70f, .70f to .70f)) {
            drawCircle(color, side * .061f, Offset(size.width * x, size.height * y))
        }
    }
}

@Composable
private fun CoverTile(entry: MusicEntry, modifier: Modifier, open: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(15.dp)).clickable(role = Role.Button, onClick = open)) {
        MusicArtwork(entry, Modifier.matchParentSize(), rounded = false)
        Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .86f))))
            .padding(start = 7.dp, end = 7.dp, top = 22.dp, bottom = 6.dp)) {
            Text(entry.title, color = Color.White, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun largeArtwork(url: String?): String? {
    if (url == null) return null
    val host = android.net.Uri.parse(url).host ?: return url
    if (!(host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com"))) return url
    return url.replace(Regex("=w[0-9]+-h[0-9]+"), "=w1024-h1024")
        .replace(Regex("=s[0-9]+(?=-|$)"), "=s1024")
}

@Composable
internal fun MusicArtwork(entry: MusicEntry, modifier: Modifier, rounded: Boolean = true,
    collectionTracks: List<MusicEntry>? = null, highResolution: Boolean = false) {
    val frame = if (rounded) modifier.clip(RoundedCornerShape(12.dp)) else modifier
    val fallback = if (entry.playable) "https://i.ytimg.com/vi/${entry.id}/hqdefault.jpg" else null
    val original = entry.artwork
    var source by remember(entry.id, original, highResolution) {
        mutableStateOf((if (highResolution) largeArtwork(original) else original) ?: fallback)
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val loader = remember(context.applicationContext) { ArtworkLoader.get(context.applicationContext) }
    val covers by produceState(emptyList<MusicEntry>(), entry.id, source, collectionTracks) {
        if (source != null || entry.playable) return@produceState
        value = collectionTracks?.filter(MusicEntry::playable)?.take(4) ?: try {
            MusicCatalog.coverTracks(entry)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }
    }
    Box(frame.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(if (entry.playable) Icons.Rounded.MusicNote else Icons.Rounded.LibraryMusic, null)
        val cover = source
        when {
            cover != null -> AsyncImage(cover, null, imageLoader = loader, modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop, onError = {
                    source = when (cover) {
                        fallback -> null
                        original -> fallback
                        else -> original ?: fallback
                    }
                })
            covers.size == 4 -> Column(Modifier.matchParentSize()) {
                covers.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        row.forEach { track -> MusicArtwork(track, Modifier.weight(1f).fillMaxHeight(), rounded = false) }
                    }
                }
            }
            covers.isNotEmpty() -> MusicArtwork(covers.first(), Modifier.matchParentSize(), rounded = false)
        }
    }
}

internal object ArtworkLoader {
    private var loader: coil.ImageLoader? = null

    @Synchronized
    fun get(context: android.content.Context): coil.ImageLoader =
        loader ?: coil.ImageLoader.Builder(context).okHttpClient(Network.client).build().also { loader = it }
}
