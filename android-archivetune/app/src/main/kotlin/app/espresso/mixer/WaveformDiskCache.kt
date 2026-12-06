package app.espresso.mixer

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

internal class WaveformDiskCache(private val directory: File) {
    data class Entry(val analysis: AudioAnalysis, val complete: Boolean)

    fun read(identity: String): Entry? = synchronized(lock) {
        val file = fileFor(identity)
        if (!file.isFile) return@synchronized null
        val now = System.currentTimeMillis()
        val entry = runCatching {
            check(file.length() in 1..maxEntryBytes && now - file.lastModified() <= maxAgeMs)
            DataInputStream(file.inputStream().buffered()).use { input ->
                val version = input.readInt()
                check(version in 1..formatVersion)
                val complete = input.readBoolean()
                val bpm = input.readInt().takeIf { it in 40..240 }
                val start = input.readFloat()
                val length = input.readFloat()
                val duration = input.readFloat()
                check(start.isFinite() && start >= 0f && length.isFinite() && length > 0f)
                val waveform = input.readBand()
                check(waveform.isNotEmpty())
                val bass = input.readBand()
                val treble = input.readBand()
                val phase = if (version >= 2) input.readDouble().takeIf(Double::isFinite) else null
                Entry(AudioAnalysis(bpm, waveform, bass, treble,
                    start, length, duration.takeIf { it.isFinite() && it > 0f }, phase), complete)
            }
        }.getOrNull()
        if (entry == null) file.delete() else file.setLastModified(now)
        entry
    }

    fun write(identity: String, entry: Entry) = synchronized(lock) {
        val analysis = entry.analysis
        if (analysis.waveform.isEmpty()) return@synchronized
        runCatching {
            val previous = read(identity)
            if (previous != null && !entry.complete &&
                (previous.complete || previous.analysis.windowSeconds >= analysis.windowSeconds)) return@runCatching
            directory.mkdirs()
            val target = fileFor(identity)
            val temporary = File.createTempFile("wave-", ".tmp", directory)
            try {
                DataOutputStream(temporary.outputStream().buffered()).use { output ->
                    output.writeInt(formatVersion)
                    output.writeBoolean(entry.complete)
                    output.writeInt(analysis.bpm ?: 0)
                    output.writeFloat(analysis.startSeconds)
                    output.writeFloat(analysis.windowSeconds)
                    output.writeFloat(analysis.trackSeconds ?: -1f)
                    output.writeBand(analysis.waveform)
                    output.writeBand(analysis.bass)
                    output.writeBand(analysis.treble)
                    output.writeDouble(analysis.beatPhaseMs ?: Double.NaN)
                }
                check(temporary.renameTo(target))
                trim()
            } finally {
                temporary.delete()
            }
        }
        Unit
    }

    private fun fileFor(identity: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.wave")
    }

    private fun trim() {
        val now = System.currentTimeMillis()
        val files = directory.listFiles().orEmpty().filter { file ->
            if (now - file.lastModified() > maxAgeMs) file.delete()
            file.extension == "wave" && file.isFile
        }
        var bytes = files.sumOf(File::length)
        for (file in files.sortedBy(File::lastModified)) {
            if (bytes <= maxCacheBytes) break
            val size = file.length()
            if (file.delete()) bytes -= size
        }
    }

    private fun DataInputStream.readBand(): List<Float> {
        val count = readInt()
        check(count in 0..maxBandPoints)
        return List(count) { readFloat().also { check(it in 0f..1f) } }
    }

    private fun DataOutputStream.writeBand(samples: List<Float>) {
        check(samples.size <= maxBandPoints)
        writeInt(samples.size)
        samples.forEach(::writeFloat)
    }

    private companion object {
        val lock = Any()
        const val formatVersion = 2
        const val maxBandPoints = 16_384
        const val maxEntryBytes = 256L * 1024
        const val maxCacheBytes = 24L * 1024 * 1024
        const val maxAgeMs = 30L * 24 * 60 * 60 * 1000
    }
}
