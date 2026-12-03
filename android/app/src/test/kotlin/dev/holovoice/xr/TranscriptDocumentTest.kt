package dev.holovoice.xr

import dev.holovoice.xr.export.ExportDraftCache
import dev.holovoice.xr.export.TranscriptDocument
import dev.holovoice.xr.export.TranscriptFormatter
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ExportFormat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant

class TranscriptDocumentTest {
    @get:Rule val temp = TemporaryFolder()
    private val start = 1_800_000_000_000L
    private val first = CaptionSegment("1", "u1", "a", "合成发言人", false, "海边的风吹过邮局。",
        "The sea breeze passed the post office.", isFinal = true, startMs = start, endMs = start + 1700)
    private val second = CaptionSegment("2", "u2", "b", "测试发言人", false, "明天九点回到滨海车站。",
        "Meet at the coast station at nine tomorrow.", isFinal = true, startMs = start + 2000, endMs = start + 3100)

    @Test fun matchesBytesDownloadedFromThePhoneForEachFormat() {
        val preview = first.copy(id = "temp", isFinal = false, startMs = start - 1000, text = "provisional")
        for (format in ExportFormat.values()) {
            val text = TranscriptFormatter.format(listOf(second, preview, first), format)
            val expected = javaClass.getResourceAsStream("/phone-exports/synthetic-captions.${format.extension}")!!
                .use { it.readBytes() }
            val output = ByteArrayOutputStream()
            TranscriptDocument.create(format, text).save { output }
            assertArrayEquals(expected, output.toByteArray())
        }
    }

    @Test fun consecutiveExportsWithinOneSecondKeepSeparateNamesAndDocuments() {
        val now = Instant.parse("2026-12-04T00:00:00Z")
        val a = TranscriptDocument.create(ExportFormat.SRT, "first", now)
        val b = TranscriptDocument.create(ExportFormat.SRT, "second", now)
        assertNotEquals(a.name, b.name)
        val dest = temp.newFolder()
        a.save { File(dest, a.name).outputStream() }
        b.save { File(dest, b.name).outputStream() }
        assertEquals("first", File(dest, a.name).readText())
        assertEquals("second", File(dest, b.name).readText())
    }

    @Test fun cancellationAndProviderFailurePreserveTheExactRetrySnapshot() {
        val cache = ExportDraftCache(temp.root)
        val draft = TranscriptDocument.create(ExportFormat.VTT, "WEBVTT\n\n双语\n")
        cache.remember(draft)
        // Cancellation chooses no destination. A recreated process can read the same private ticket.
        val restored = ExportDraftCache(temp.root).restore(draft.name)!!
        assertEquals(draft, restored)
        assertThrows(IOException::class.java) { restored.save { null } }
        assertThrows(SecurityException::class.java) { restored.save { throw SecurityException("grant revoked") } }
        assertThrows(IOException::class.java) {
            restored.save { object : ByteArrayOutputStream() { override fun close() { throw IOException("device full") } } }
        }
        assertEquals(draft, cache.restore(draft.name))
        val destination = temp.newFile("chosen-by-user.vtt")
        restored.save { destination.outputStream() }
        assertEquals(draft.text, destination.readText())
        cache.forget(draft.name)
        assertNull(cache.restore(draft.name))
        assertNull(cache.restore("../other-file"))
    }
}
