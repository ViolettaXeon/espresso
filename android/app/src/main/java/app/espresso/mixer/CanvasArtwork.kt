package app.espresso.mixer

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MIB = 1024L * 1024
private const val clipLimit = 80L * MIB

internal class CanvasArtwork(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("canvasArtwork", Context.MODE_PRIVATE)
    private val directory = File(app.cacheDir, "canvas")
    private val lock = Mutex()
    private val http = Network.client.newBuilder().followRedirects(false).callTimeout(30, TimeUnit.SECONDS).build()
    var enabled by mutableStateOf(prefs.getBoolean("enabled", false))
        private set
    var wifiOnly by mutableStateOf(prefs.getBoolean("wifiOnly", true))
        private set
    var maxMiB by mutableIntStateOf(prefs.getInt("maxMiB", 256))
        private set
    var usedBytes by mutableLongStateOf(0L)
        private set
    var providerStatus by mutableStateOf("Sin comprobar")
        private set
    var clearing by mutableStateOf(false)
        private set

    init { viewModelScope.launch { usedBytes = storage { files().sumOf(File::length) } } }

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
    }

    fun requireWifi(value: Boolean) {
        wifiOnly = value
        prefs.edit().putBoolean("wifiOnly", value).apply()
    }

    fun resize(value: Int) {
        maxMiB = value
        prefs.edit().putInt("maxMiB", value).apply()
        viewModelScope.launch { usedBytes = storage { trim(value * MIB) } }
    }

    fun checkProvider() {
        if (!enabled || providerStatus == "Comprobando…") return
        if (wifiOnly && !onWifi()) {
            providerStatus = "Esperando Wi-Fi"
            return
        }
        providerStatus = "Comprobando…"
        viewModelScope.launch {
            val available = withContext(Dispatchers.IO) {
                val request = Request.Builder().url("https://artwork.boidu.dev/health").build()
                try {
                    http.newCall(request).execute().use { it.isSuccessful }
                } catch (_: IOException) {
                    false
                }
            }
            providerStatus = if (available) "Disponible" else "No se pudo conectar"
        }
    }

    fun clear() {
        if (clearing) return
        clearing = true
        viewModelScope.launch {
            try {
                usedBytes = storage {
                    files().forEach { it.delete() }
                    files().sumOf(File::length)
                }
            } finally { clearing = false }
        }
    }

    private suspend fun <T> storage(action: () -> T): T =
        withContext(Dispatchers.IO) { lock.withLock { action() } }

    private fun files() = directory.listFiles { file -> file.extension == "mp4" }.orEmpty()

    private fun trim(limit: Long, keep: File? = null): Long {
        val clips = files()
        var size = clips.sumOf(File::length)
        for (clip in clips.sortedBy(File::lastModified)) {
            if (size <= limit) break
            if (clip == keep) continue
            val bytes = clip.length()
            if (clip.delete()) size -= bytes
        }
        return size
    }

    suspend fun resolve(track: Track): File? {
        val title = track.title.trim()
        val artist = track.artist.substringBefore('•').trim()
        if (title.isBlank() || artist.isBlank() || artist.equals("unknown artist", ignoreCase = true)) return null
        val identity = "${normalize(title)}\n${normalize(artist)}"
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val target = File(directory, "$hash.mp4")
        val onlyWifi = wifiOnly
        val limit = maxMiB * MIB
        val maxDownloadBytes = minOf(clipLimit, limit)
        val result = withContext(Dispatchers.IO) {
            lock.withLock {
                if (target.isFile && target.length() > 0) {
                    target.setLastModified(System.currentTimeMillis())
                    return@withLock target
                }
                if (onlyWifi && !onWifi()) return@withLock null
                val url = "https://artwork.boidu.dev/".toHttpUrl().newBuilder()
                    .addQueryParameter("s", title).addQueryParameter("a", artist)
                    .addQueryParameter("storefront", "us").build()
                val clip = http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    val body = response.body ?: return@use null
                    if (!response.isSuccessful || body.source().request(128 * 1024L + 1)) return@use null
                    val json = JSONObject(body.string())
                    if (normalize(json.optString("name")) != normalize(title) ||
                        normalize(json.optString("artist")) != normalize(artist)) return@use null
                    json.optString("videoUrl").toHttpUrlOrNull()
                        ?.takeIf { it.isHttps && it.host == "mvod.itunes.apple.com" && it.encodedPath.endsWith(".mp4") }
                } ?: return@withLock null
                if (onlyWifi && !onWifi()) return@withLock null
                if (!directory.isDirectory && !directory.mkdirs()) return@withLock null
                val temporary = File.createTempFile("clip-", ".part", directory)
                try {
                    http.newCall(Request.Builder().url(clip).build()).execute().use { response ->
                        val body = response.body ?: return@use false
                        if (!response.isSuccessful || body.contentLength() > maxDownloadBytes) return@use false
                        body.byteStream().use { input ->
                            temporary.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    if (onlyWifi && !onWifi()) throw IOException("Se perdió la conexión Wi-Fi")
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > maxDownloadBytes) throw IOException("Canvas demasiado grande")
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        temporary.length() > 0 && (!onlyWifi || onWifi()) &&
                            (body.contentLength() < 0 || temporary.length() == body.contentLength())
                    }.takeIf { it } ?: return@withLock null
                    currentCoroutineContext().ensureActive()
                    if (!temporary.renameTo(target)) return@withLock null
                    trim(limit, target)
                    target
                } finally { temporary.delete() }
            }
        }
        usedBytes = storage { files().sumOf(File::length) }
        return result
    }

    private fun onWifi(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

@Composable
internal fun AnimatedCover(canvas: CanvasArtwork, track: Track?, playing: Boolean, modifier: Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val foreground = lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    if (!canvas.enabled || canvas.clearing || !foreground || track == null) return
    val wifiOnly = canvas.wifiOnly
    key(track.uri, wifiOnly) {
        val clip by produceState<File?>(null) {
            try {
                value = canvas.resolve(track)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: IOException) {
                // The static cover stays visible.
            } catch (_: org.json.JSONException) {
                // The provider did not return artwork data.
            }
        }
        clip?.let { CanvasVideo(it, playing, modifier) }
    }
}

@Composable
private fun CanvasVideo(file: File, playing: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(file, context) { ExoPlayer.Builder(context).build() }
    var visible by remember(player) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { visible = true }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { visible = false }
        }
        player.addListener(listener)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
        player.prepare()
        onDispose { player.removeListener(listener); player.release() }
    }
    LaunchedEffect(player, playing) { player.playWhenReady = playing }
    AndroidView(factory = { TextureView(it).also(player::setVideoTextureView) },
        modifier = modifier.alpha(if (visible) 1f else 0f))
}

@Composable
internal fun CanvasSettings(canvas: CanvasArtwork, back: () -> Unit, modifier: Modifier) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    Column(modifier.verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(onClick = back) { Text("Volver") }
        Text("Canvas", style = MaterialTheme.typography.headlineLarge)
        ListItem(headlineContent = { Text("Usar Canvas") },
            supportingContent = { Text("Anima la portada en el reproductor. BetterLyrics busca por canción y artista.") },
            trailingContent = { Switch(canvas.enabled, canvas::enable) })
        ListItem(headlineContent = { Text("Solo por Wi-Fi") },
            supportingContent = { Text("Los clips guardados se pueden reproducir sin conexión.") },
            trailingContent = { Switch(canvas.wifiOnly, canvas::requireWifi) })
        ListItem(headlineContent = { Text("BetterLyrics") },
            supportingContent = { Text(if (canvas.enabled) canvas.providerStatus else "Canvas desactivado") },
            trailingContent = {
                TextButton(onClick = canvas::checkProvider, enabled = canvas.enabled &&
                    canvas.providerStatus != "Comprobando…") { Text("Comprobar") }
            })
        Text("Caché · ${android.text.format.Formatter.formatShortFileSize(LocalContext.current, canvas.usedBytes)} usados")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (size in listOf(64, 128, 256, 512)) FilterChip(canvas.maxMiB == size,
                { canvas.resize(size) }, label = { Text("$size MB") })
        }
        TextButton(onClick = canvas::clear, enabled = canvas.usedBytes > 0 && !canvas.clearing) {
            Text("Limpiar caché")
        }
    }
}
