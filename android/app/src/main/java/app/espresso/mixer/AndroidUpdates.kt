package app.espresso.mixer

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val releasesUrl = "https://api.github.com/repos/ViolettaXeon/espresso/releases?per_page=30"
private const val maxApkBytes = 96L * 1024 * 1024

internal data class AndroidRelease(val tag: String, val apk: String, val updatedAt: Instant,
    val sha256: String, val bytes: Long, val notes: String) {
    val notesUrl get() = "https://github.com/ViolettaXeon/espresso/releases/tag/$tag"
}

class AndroidUpdates(private val app: Application) : AndroidViewModel(app) {
    private val http = Network.client.newBuilder().callTimeout(90, TimeUnit.SECONDS).build()
    private val packages = app.packageManager
    private val signaturesFlag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
    @Suppress("DEPRECATION")
    private val installed = packages.getPackageInfo(app.packageName, signaturesFlag)

    val version = installed.versionName.orEmpty()
    private val preferences = app.getSharedPreferences("androidUpdates", 0)
    internal var offeredRelease by mutableStateOf<AndroidRelease?>(null)
        private set
    private var checkedOnLaunch = false
    private var requestingPermission = false
    var latestTag by mutableStateOf<String?>(null)
        private set
    var notesUrl by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf("Listo para buscar actualizaciones.")
        private set
    var lastCheck by mutableStateOf<Instant?>(null)
        private set
    var active by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var pendingApk by mutableStateOf<File?>(null)
        private set

    fun checkOnLaunch() {
        if (checkedOnLaunch) return
        checkedOnLaunch = true
        check(manual = false)
    }

    fun check(manual: Boolean = true) {
        if (active || pendingApk != null) return
        active = true
        progress = null
        status = "Buscando actualizaciones…"
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { findRelease() }
                latestTag = release?.tag
                notesUrl = release?.notesUrl
                lastCheck = Instant.now()
                if (release == null) {
                    status = "Todavía no hay una compilación de Android publicada."
                    return@launch
                }
                if (release.updatedAt.toEpochMilli() <= installed.lastUpdateTime) {
                    status = "No hay un APK publicado después de esta instalación."
                    return@launch
                }

                if (!manual && preferences.getString("ignoredTag", null) == release.tag) {
                    status = "Hay una actualización que decidiste ignorar."
                    return@launch
                }
                offeredRelease = release
                status = "Nueva actualización disponible."
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                status = Network.connectionMessage(app) ?: Network.failureMessage(error, "GitHub")
                    ?: "No se pudo buscar la actualización."
            } catch (_: Exception) {
                status = "No se pudo comprobar la actualización."
            } finally {
                active = false
            }
        }
    }

    fun ignoreOffer() {
        val tag = offeredRelease?.tag ?: return
        preferences.edit().putString("ignoredTag", tag).apply()
        offeredRelease = null
        status = "Actualización ignorada. Puedes buscarla de nuevo en Configuración."
    }

    fun downloadOffer() {
        val release = offeredRelease ?: return
        if (active || pendingApk != null) return
        offeredRelease = null
        active = true
        val notification = UpdateNotification(app)
        viewModelScope.launch {
            try {
                status = "Descargando actualización…"
                notification?.progress(null)
                val candidate = withContext(Dispatchers.IO) { download(release, notification) }
                if (candidate == null) {
                    status = "Espresso ya está actualizado."
                } else {
                    status = "Actualización verificada. Abriendo el instalador de Android…"
                    pendingApk = candidate
                    notification?.ready()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                status = Network.connectionMessage(app) ?: Network.failureMessage(error, "GitHub") ?: "No se pudo comprobar o descargar la actualización. Inténtalo de nuevo."
            } catch (_: Exception) {
                status = "No se pudo comprobar la actualización."
            } finally {
                notification?.finish()
                active = false
                progress = null
            }
        }
    }

    fun requestInstallPermission(): Boolean {
        if (requestingPermission) return false
        requestingPermission = true
        return true
    }

    fun permissionFlowFinished() { requestingPermission = false }

    fun installerOpened() {
        UpdateNotification(app).clearReady()
        pendingApk = null
        status = "Completa la actualización en el instalador de Android."
    }

    fun installerUnavailable(message: String) {
        UpdateNotification(app).clearReady()
        pendingApk = null
        status = message
    }

    private fun findRelease(): AndroidRelease? {
        val request = Request.Builder().url(releasesUrl).header("Accept", "application/vnd.github+json").build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("GitHub devolvió HTTP ${response.code}.")
            val body = response.body ?: throw IOException("GitHub no devolvió los datos de la versión.")
            if (body.source().request(2L * 1024 * 1024 + 1)) throw IOException("La lista de versiones es demasiado grande.")
            val releases = JSONArray(body.string())
            (0 until releases.length()).asSequence().mapNotNull { index ->
                val release = releases.optJSONObject(index) ?: return@mapNotNull null
                val tag = release.optString("tag_name")
                if (release.optBoolean("draft") || !tag.matches(Regex("midnightly-[0-9]+"))) return@mapNotNull null
                val assets = release.optJSONArray("assets") ?: return@mapNotNull null
                val name = "Espresso-$tag-android.apk"
                val asset = (0 until assets.length()).asSequence().mapNotNull(assets::optJSONObject)
                    .firstOrNull { it.optString("name") == name && it.optString("state") == "uploaded" }
                    ?: return@mapNotNull null
                val digest = asset.optString("digest").removePrefix("sha256:")
                val size = asset.optLong("size")
                if (!digest.matches(Regex("[a-fA-F0-9]{64}")) || size !in 1..maxApkBytes) return@mapNotNull null
                val updated = Instant.parse(asset.getString("updated_at"))
                AndroidRelease(tag, "https://github.com/ViolettaXeon/espresso/releases/download/$tag/$name",
                    updated, digest, size, release.optString("body").take(24_000))
            }.maxByOrNull { it.tag.substringAfterLast('-').toLongOrNull() ?: 0 }
        }
    }

    private suspend fun download(release: AndroidRelease, notification: UpdateNotification?): File? {
        val folder = File(app.cacheDir, "updates")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No se pudo preparar la descarga.")
        val pending = File.createTempFile("espresso-", ".apk", folder)
        val final = File(folder, "Espresso.apk")
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url(release.apk).build()).execute().use { response ->
                val body = response.body
                if (response.code != 200 || body == null) throw IOException("GitHub no entregó el APK completo.")
                body.byteStream().use { input ->
                    pending.outputStream().buffered().use { output ->
                        var received = 0L
                        var reportAt = 0L
                        val buffer = ByteArray(65_536)
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > release.bytes) throw IOException("El tamaño del APK no coincide.")
                            hash.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            if (received >= reportAt) {
                                withContext(Dispatchers.Main.immediate) {
                                    progress = received.toFloat() / release.bytes
                                    notification?.progress(progress)
                                }
                                reportAt = received + 262_144
                            }
                        }
                        if (received != release.bytes) throw IOException("La descarga quedó incompleta.")
                    }
                }
            }

            withContext(Dispatchers.Main.immediate) {
                status = "Verificando actualización…"
                progress = 1f
                notification?.progress(1f, verifying = true)
            }
            val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (!digest.equals(release.sha256, ignoreCase = true)) throw IOException("El APK no coincide con la suma SHA-256 publicada.")
            @Suppress("DEPRECATION")
            val archive = packages.getPackageArchiveInfo(pending.path, signaturesFlag)
                ?: throw IOException("Android no pudo leer el APK descargado.")
            if (archive.packageName != app.packageName || archive.signers().isEmpty() ||
                archive.signers() != installed.signers()) throw IOException("El paquete o la firma no coinciden con Espresso.")
            if (archive.code() <= installed.code()) return null
            if (!pending.renameTo(final)) throw IOException("No se pudo preparar el APK para instalarlo.")
            return final
        } finally {
            pending.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.code(): Long =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun PackageInfo.signers(): Set<String> = (if (Build.VERSION.SDK_INT >= 28)
        signingInfo?.apkContentsSigners else signatures).orEmpty().map { it.toCharsString() }.toSet()
}
