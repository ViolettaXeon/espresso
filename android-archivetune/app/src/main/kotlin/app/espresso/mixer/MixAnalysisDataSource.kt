package app.espresso.mixer

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

@OptIn(UnstableApi::class)
internal suspend fun <T> withOnlineMixFile(
    context: Context,
    factory: DataSource.Factory,
    videoId: String,
    useFile: suspend (Uri) -> T,
): T {
    // MediaExtractor needs random access, including indexes at the end of MP4/WebM files.
    // The playback source and its cache are designed for sequential streaming.
    val file = File.createTempFile("mix-wave-", ".audio", context.cacheDir)
    val maxBytes = 32L * 1024 * 1024
    try {
        withTimeout(45_000) {
            withContext(Dispatchers.IO) {
                val source = factory.createDataSource()
                try {
                    val uri = Uri.parse(videoId)
                    val length = source.open(DataSpec.Builder().setUri(uri).setKey(videoId).build())
                    if (length > maxBytes) throw IOException("La pista supera el límite de análisis.")
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var transferred = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer, 0, buffer.size)
                            if (count == C.RESULT_END_OF_INPUT) break
                            transferred += count
                            if (transferred > maxBytes) throw IOException("La pista supera el límite de análisis.")
                            output.write(buffer, 0, count)
                        }
                    }
                } finally {
                    source.close()
                }
            }
        }
        return useFile(Uri.fromFile(file))
    } finally {
        file.delete()
    }
}
