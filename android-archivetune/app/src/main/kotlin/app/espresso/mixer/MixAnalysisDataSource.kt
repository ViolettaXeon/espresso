package app.espresso.mixer

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

@OptIn(UnstableApi::class)
internal class MixAnalysisDataSource(
    private val factory: DataSource.Factory,
    private val videoId: String,
) : MediaDataSource() {
    private var source: DataSource? = null
    private var position = 0L
    private var length = -1L
    private var transferred = 0L
    private var opens = 0

    private fun open(offset: Long): DataSource {
        source?.close()
        source = null
        if (++opens > 96) throw IOException("Too many seeks for waveform analysis")
        val dataSource = factory.createDataSource()
        source = dataSource
        val available = dataSource.open(
            DataSpec.Builder().setUri(Uri.parse(videoId)).setPosition(offset).setKey(videoId).build(),
        )
        position = offset
        if (available >= 0 && length < 0) length = offset + available
        return dataSource
    }

    @Synchronized
    override fun getSize(): Long {
        if (source == null) open(0)
        return length
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (length >= 0 && position >= length) return -1
        val remaining = 8L * 1024 * 1024 - transferred
        if (remaining <= 0) throw IOException("Waveform analysis byte limit reached")
        val input = source?.takeIf { this.position == position } ?: open(position)
        val count = input.read(buffer, offset, minOf(size.toLong(), remaining).toInt())
        if (count > 0) {
            this.position += count
            transferred += count
        }
        return count
    }

    @Synchronized
    override fun close() {
        source?.close()
        source = null
    }
}
