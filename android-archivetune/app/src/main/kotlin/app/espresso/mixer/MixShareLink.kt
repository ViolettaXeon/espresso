package app.espresso.mixer

import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private const val maxLinkPayload = 24_000

internal fun ProjectTrack.toOnlineTrack(): Track {
    val id = requireNotNull(videoId)
    return Track("yt:$id", title.ifBlank { id }, artist, videoId = id, duration = duration)
}

internal fun LatteProject.shareLink(): String {
    require(tracks.size >= 2 && tracks.all { it.videoId != null }) {
        "Solo se pueden compartir por enlace mezclas de YouTube Music."
    }
    val document = encode().toByteArray()
    require(document.size <= maxProjectBytes) { "La mezcla excede el tamaño permitido." }
    val buffer = ByteArrayOutputStream()
    GZIPOutputStream(buffer).use { it.write(document) }
    val payload = Base64.encodeToString(buffer.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    require(payload.length <= maxLinkPayload) { "La mezcla es demasiado larga para un enlace. Exporta un archivo .latte." }
    return "espresso://mix/$payload"
}

internal fun readMixLink(uri: Uri): LatteProject {
    require(uri.scheme == "espresso" && uri.host == "mix" && uri.pathSegments.size == 1)
    val payload = uri.lastPathSegment.orEmpty()
    require(payload.isNotEmpty() && payload.length <= maxLinkPayload)
    val compressed = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP)
    val result = ByteArrayOutputStream()
    GZIPInputStream(compressed.inputStream()).use { stream ->
        val buffer = ByteArray(8192)
        while (true) {
            val length = stream.read(buffer)
            if (length < 0) break
            require(result.size() + length <= maxProjectBytes)
            result.write(buffer, 0, length)
        }
    }
    val bytes = result.toByteArray()
    return decodeLatteProject(bytes.toString(Charsets.UTF_8)).also { project ->
        require(project.tracks.size >= 2 && project.tracks.all { it.videoId != null })
        require(project.tracks.distinctBy { it.videoId }.size == project.tracks.size)
    }
}
