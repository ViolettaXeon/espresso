// SPDX-License-Identifier: GPL-3.0-only
package espresso.youtube

import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import io.ktor.client.HttpClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

private const val MAX_AUDIO_BYTES = 512L * 1024 * 1024
private const val DEFAULT_CHUNK = 512L * 1024
private val contentRangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

internal class MediaFailure(val code: String) : IllegalStateException()

internal fun saveDirectAudio(
    http: OkHttpClient, url: String, headers: Map<String, String>, knownSize: Long?, chunkSize: Long, file: Path,
) {
    var total = knownSize?.takeIf { it > 0 }
    var position = 0L
    val block = chunkSize.takeIf { it > 0 }?.coerceAtMost(DEFAULT_CHUNK) ?: DEFAULT_CHUNK
    Files.newOutputStream(file).buffered().use { output ->
        do {
            if (total != null && total > MAX_AUDIO_BYTES) throw MediaFailure("SIZE")
            val end = minOf(position + block - 1, (total ?: MAX_AUDIO_BYTES) - 1)
            val builder = Request.Builder().url(url)
            for ((name, value) in headers) {
                if (!name.equals("Range", ignoreCase = true)) builder.header(name, value)
            }
            builder.header("Range", "bytes=$position-$end")
            builder.header("Accept-Encoding", "identity")
            http.newCall(builder.build()).execute().use { response ->
                if (response.code != 200 && response.code != 206) throw MediaFailure("HTTP_${response.code}")
                val body = response.body ?: throw MediaFailure("INCOMPLETE")
                val type = body.contentType()
                if (type != null && type.type !in setOf("audio", "video") &&
                    !(type.type == "application" && type.subtype == "octet-stream"))
                    throw MediaFailure("FORMAT")

                if (response.code == 206) {
                    val range = response.header("Content-Range")?.let(contentRangePattern::matchEntire)
                        ?: throw MediaFailure("RANGE")
                    val (first, last, size) = range.destructured.toList().map { it.toLongOrNull() ?: throw MediaFailure("RANGE") }
                    if (first != position || last !in first..end || size <= last || size > MAX_AUDIO_BYTES ||
                        (total != null && total != size)) throw MediaFailure("RANGE")
                    total = size
                    val count = body.byteStream().use { copyBounded(it, output, last - first + 1) }
                    if (count != last - first + 1) throw MediaFailure("INCOMPLETE")
                    position += count
                } else {
                    if (position != 0L) throw MediaFailure("RANGE")
                    val expected = total ?: body.contentLength().takeIf { it >= 0 }
                    if (expected != null && expected > MAX_AUDIO_BYTES) throw MediaFailure("SIZE")
                    position = body.byteStream().use { copyBounded(it, output, expected ?: MAX_AUDIO_BYTES) }
                    if (expected != null && expected != position) throw MediaFailure("INCOMPLETE")
                    total = position
                }
            }
        } while (total?.let { position < it } != false)
    }
    if (position == 0L) throw MediaFailure("INCOMPLETE")
}

private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        copied += count
        if (copied > limit) throw MediaFailure("RANGE")
        output.write(buffer, 0, count)
    }
    return copied
}

@OptIn(ExperimentalSabrApi::class)
internal suspend fun saveSabrAudio(http: HttpClient, stream: ExtractedStream, file: Path) {
    val bootstrap = stream.sabrBootstrap ?: throw MediaFailure("TRANSPORT")
    val expected = bootstrap.contentLengthBytes ?: stream.contentLengthBytes
    if (expected != null && expected !in 1..MAX_AUDIO_BYTES) throw MediaFailure("SIZE")
    val ranges = TreeMap<Long, Long>()
    RandomAccessFile(file.toFile(), "rw").use { output ->
        SabrAudioStream(http, bootstrap).chunks().collect { chunk ->
            var first = chunk.startRange
            var end = chunk.endRangeExclusive
            if (first < 0 || end > MAX_AUDIO_BYTES || end - first != chunk.data.size.toLong() ||
                (expected != null && end > expected)) throw MediaFailure("RANGE")
            if (chunk.data.isEmpty()) return@collect
            output.seek(first)
            output.write(chunk.data)
            ranges.floorEntry(first)?.takeIf { it.value >= first }?.let {
                first = it.key
                end = maxOf(end, it.value)
                ranges.remove(it.key)
            }
            while (true) {
                val next = ranges.ceilingEntry(first)?.takeIf { it.key <= end } ?: break
                end = maxOf(end, next.value)
                ranges.remove(next.key)
            }
            ranges[first] = end
        }
        val size = ranges[0L]
        if (ranges.size != 1 || size == null || size <= 0 || (expected != null && expected != size))
            throw MediaFailure("INCOMPLETE")
    }
}
