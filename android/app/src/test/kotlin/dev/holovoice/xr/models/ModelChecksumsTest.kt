package dev.holovoice.xr.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class ModelChecksumsTest {

    @Test
    fun sha256HexMatchesKnownVector() {
        val digest = ModelChecksums.sha256Hex(ByteArrayInputStream("abc".toByteArray()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)
    }

    @Test
    fun verifyAcceptsMatchingSizeAndDigest() {
        val dir = Files.createTempDirectory("hv_checksum_").toFile()
        try {
            val file = File(dir, "model.onnx").apply { writeBytes("model-bytes".toByteArray()) }
            val sha = ModelChecksums.sha256Hex(file)
            assertNull(ModelChecksums.verify(file, file.length(), sha))
            // Uppercase digest is accepted.
            assertNull(ModelChecksums.verify(file, file.length(), sha.uppercase()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun verifyRejectsSizeAndDigestMismatchAndEmptyFile() {
        val dir = Files.createTempDirectory("hv_checksum_bad_").toFile()
        try {
            val file = File(dir, "model.onnx").apply { writeBytes("model-bytes".toByteArray()) }
            assertTrue(ModelChecksums.verify(file, 999L, null)!!.contains("size mismatch"))
            assertTrue(
                ModelChecksums.verify(file, file.length(), "0".repeat(64))!!.contains("SHA-256 mismatch"),
            )
            val empty = File(dir, "empty.onnx")
            empty.createNewFile()
            assertTrue(ModelChecksums.verify(empty, 0L, null)!!.contains("missing or empty"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
