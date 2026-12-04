package dev.holovoice.xr.export

import dev.holovoice.xr.model.ExportFormat
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

enum class ExportSaveState {
    READY, PREPARING, CHOOSING, WRITING, CANCELLED, FAILED, SAVED;
    val busy get() = this == PREPARING || this == CHOOSING || this == WRITING
}

internal data class TranscriptDocument(val name: String, val format: ExportFormat, val text: String) {
    fun save(open: () -> OutputStream?) {
        val stream = open() ?: throw IOException("The document provider did not open a file.")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    companion object {
        private val clock = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT)
        private val valid = Regex("HoloVoice-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}\\.(srt|vtt|md|txt)")

        fun create(format: ExportFormat, text: String, now: Instant = Instant.now()): TranscriptDocument {
            val time = clock.format(now.atZone(ZoneId.systemDefault()))
            val suffix = UUID.randomUUID().toString().take(8)
            return TranscriptDocument("HoloVoice-$time-$suffix.${format.extension}", format, text)
        }

        fun formatForName(name: String): ExportFormat? {
            val extension = valid.matchEntire(name)?.groupValues?.get(1) ?: return null
            return ExportFormat.values().firstOrNull { it.extension == extension }
        }
    }
}

/** Only user-requested snapshots enter cache while Android's document picker can outlive the process. */
internal class ExportDraftCache(cacheDir: File) {
    private val directory = File(cacheDir, "pending-transcript-exports")

    fun remember(document: TranscriptDocument) {
        require(TranscriptDocument.formatForName(document.name) == document.format)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Export cache is unavailable.")
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val target = File(directory, document.name)
        if (target.isFile) return
        val temp = File.createTempFile("draft-", ".part", directory)
        try {
            document.save { temp.outputStream() }
            if (!temp.renameTo(target)) throw IOException("Unable to commit the private snapshot.")
        } finally {
            temp.delete()
        }
    }

    fun restore(name: String): TranscriptDocument? {
        val format = TranscriptDocument.formatForName(name) ?: return null
        val file = File(directory, name)
        return if (file.isFile) TranscriptDocument(name, format, file.readText(Charsets.UTF_8)) else null
    }

    fun forget(name: String) {
        if (TranscriptDocument.formatForName(name) != null) File(directory, name).delete()
    }
}
