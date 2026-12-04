package dev.holovoice.xr.models

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class BZip2TarExtractorTest {

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    @Test
    fun bzip2DecodesRepetitiveStreamToOriginalPayload() {
        val decoded = BZip2InputStream(ByteArrayInputStream(ModelTestFixtures.PLAIN_BZ2)).use { it.readBytes() }
        assertArrayEquals(ModelTestFixtures.PLAIN_PAYLOAD, decoded)
    }

    @Test
    fun extractsSmallTarBz2WithExactBytesAndDirectories() {
        val dest = tempDir("hv_tar_small_")
        try {
            val entries = TarArchiveExtractor.extractTarBz2(
                ByteArrayInputStream(ModelTestFixtures.SMALL_TAR_BZ2),
                dest,
            )
            val names = entries.map { it.name }.toSet()
            assertTrue(names.contains("hv-fixture-pack/ten-vad.onnx"))
            assertTrue(names.contains("hv-fixture-pack/tokens.txt"))
            assertTrue(names.contains("hv-fixture-pack/sub/encoder.int8.onnx"))

            assertEquals(
                "TEN-VAD-FIXTURE-BYTES-0123456789",
                File(dest, "hv-fixture-pack/ten-vad.onnx").readText(),
            )
            assertEquals(
                "<blk> 0\n<unk> 1\n",
                File(dest, "hv-fixture-pack/tokens.txt").readText(),
            )
            val expected = ByteArray(1024) { (it % 256).toByte() }
            assertArrayEquals(
                expected,
                File(dest, "hv-fixture-pack/sub/encoder.int8.onnx").readBytes(),
            )
            assertTrue(File(dest, "hv-fixture-pack/sub").isDirectory)
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun rejectsTarEntryWithParentTraversal() {
        val dest = tempDir("hv_tar_evil_")
        val outside = File(dest.parentFile, "hv-evil-traversal-${System.nanoTime()}.txt")
        try {
            try {
                TarArchiveExtractor.extractTarBz2(
                    ByteArrayInputStream(ModelTestFixtures.EVIL_TAR_BZ2),
                    dest,
                )
                fail("Expected IOException for path traversal entry")
            } catch (expected: IOException) {
                assertTrue(expected.message!!.contains("traversal") || expected.message!!.contains("escapes"))
            }
            // Nothing must have been written outside the destination.
            assertFalse(outside.exists())
        } finally {
            dest.deleteRecursively()
            outside.delete()
        }
    }

    @Test
    fun extractsRegistryLayoutFixtureAndRegistryReportsReady() {
        // The LAYOUT fixture uses the exact OfflineModelRegistry relative paths with tiny
        // placeholder files; extraction directly into a models root must make the registry ready.
        val modelsRoot = tempDir("hv_tar_layout_")
        try {
            TarArchiveExtractor.extractTarBz2(
                ByteArrayInputStream(ModelTestFixtures.LAYOUT_TAR_BZ2),
                modelsRoot,
            )
            val pack = OfflineModelRegistry.inspectDir(modelsRoot)
            assertTrue("ready=${pack.status.missingFiles}", pack.status.ready)
            assertTrue(pack.status.vadReady)
            assertTrue(pack.status.streamingAsrReady)
            assertTrue(pack.status.senseVoiceReady)
            assertTrue(pack.status.speakerIdReady)
            assertTrue(pack.status.missingFiles.isEmpty())
            assertEquals("TEN-VAD", pack.status.activeVadName)
        } finally {
            modelsRoot.deleteRecursively()
        }
    }

    @Test
    fun rejectsNonBzip2Input() {
        val dest = tempDir("hv_tar_bad_")
        try {
            try {
                TarArchiveExtractor.extractTarBz2(ByteArrayInputStream("not a bzip2 stream".toByteArray()), dest)
                fail("Expected IOException for non-bzip2 input")
            } catch (expected: IOException) {
                assertTrue(expected.message!!.contains("BZip2") || expected.message!!.contains("bzip2"))
            }
        } finally {
            dest.deleteRecursively()
        }
    }
}
