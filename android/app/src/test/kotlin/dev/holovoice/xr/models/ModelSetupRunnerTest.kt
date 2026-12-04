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

class ModelSetupRunnerTest {

    private fun tempModelsRoot(): File = Files.createTempDirectory("hv_runner_").toFile()

    private fun sha256(bytes: ByteArray): String = ModelChecksums.sha256Hex(ByteArrayInputStream(bytes))

    private fun looseSpec(
        id: String = "tiny-loose",
        payload: ByteArray = "hello-model-bytes-0123456789".toByteArray(),
        sha: String? = sha256(payload),
        size: Long = payload.size.toLong(),
        installRelativePath: String = "$id.onnx",
        requiredEntries: List<String> = listOf("$id.onnx"),
        urls: List<String> = listOf("https://models.test/$id.onnx"),
    ): ModelArtifactSpec = ModelArtifactSpec(
        id = id,
        group = ModelComponentGroup.VAD,
        kind = ModelArtifactKind.LOOSE_FILE,
        artifactFileName = "$id.onnx",
        urls = urls,
        expectedSizeBytes = size,
        sha256 = sha,
        installRelativePath = installRelativePath,
        requiredEntries = requiredEntries,
        licenseNameZh = "测试许可",
        licenseNameEn = "Test license",
        licenseUrl = "https://license.test/$id",
    )

    /** Fake transport serving an in-memory payload with optional Range support. */
    private class FakeTransport(
        private val payload: ByteArray,
        private val supportRange: Boolean = true,
        private val httpCode: Int = 200,
        private val throwOnOpen: IOException? = null,
    ) : ModelHttpTransport {
        val rangeRequests = mutableListOf<Long?>()
        var openCount = 0

        override fun open(url: String, rangeStart: Long?): ModelHttpResponse {
            openCount++
            rangeRequests.add(rangeStart)
            throwOnOpen?.let { throw it }
            val start = if (supportRange && rangeStart != null && rangeStart > 0L) rangeStart.toInt() else 0
            if (start >= payload.size) {
                return ModelHttpResponse(416, 0L, payload.size.toLong(), ByteArrayInputStream(ByteArray(0)))
            }
            val slice = payload.copyOfRange(start, payload.size)
            val code = if (start > 0) 206 else httpCode
            return ModelHttpResponse(
                code = code,
                contentLength = slice.size.toLong(),
                rangeTotal = payload.size.toLong(),
                body = ByteArrayInputStream(slice),
            )
        }
    }

    private class RecordingListener : ModelSetupProgressListener {
        val phases = mutableListOf<InstallPhase>()
        var lastFraction = 0f
        var maxBytes = 0L
        override fun onArtifactPhase(specId: String, phase: InstallPhase, bytesRead: Long, totalBytes: Long, fraction: Float) {
            phases.add(phase)
            lastFraction = fraction
            maxBytes = maxOf(maxBytes, bytesRead)
        }
    }

    @Test
    fun downloadsVerifiesAndInstallsLooseFile() {
        val root = tempModelsRoot()
        try {
            val payload = "ten-vad-fixture-bytes".toByteArray()
            val spec = looseSpec(payload = payload)
            val transport = FakeTransport(payload)
            val listener = RecordingListener()
            val runner = ModelSetupRunner(root, transport)

            runner.installArtifact(spec, listener)

            val installed = File(root, spec.installRelativePath)
            assertTrue(installed.isFile)
            assertArrayEquals(payload, installed.readBytes())
            assertTrue(runner.isInstalled(spec))
            assertTrue(listener.phases.contains(InstallPhase.DOWNLOADING))
            assertTrue(listener.phases.last() == InstallPhase.DONE)
            assertTrue(listener.maxBytes >= payload.size)
            assertEquals(1f, listener.lastFraction, 0.001f)
            // No part/verified leftovers for a loose install (verified file is moved to target).
            assertFalse(File(root, ".downloads/tiny-loose.onnx.part").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun checksumMismatchFailsWithChecksumErrorAndKeepsNoTarget() {
        val root = tempModelsRoot()
        try {
            val spec = looseSpec(sha = "0".repeat(64))
            val runner = ModelSetupRunner(root, FakeTransport("correct-bytes".toByteArray()))
            try {
                runner.installArtifact(spec)
                fail("Expected checksum failure")
            } catch (e: ModelSetupException) {
                assertEquals("checksum", e.errorId)
                assertTrue(e.retryable)
            }
            assertFalse(File(root, spec.installRelativePath).exists())
            // The bad part is discarded so a retry starts fresh.
            assertFalse(File(root, ".downloads/tiny-loose.onnx.part").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun resumesFromExistingPartUsingRangeRequestAndAppends() {
        val root = tempModelsRoot()
        try {
            val payload = (0..99).map { it.toByte() }.toByteArray()
            val spec = looseSpec(payload = payload)
            val downloads = File(root, ".downloads").apply { mkdirs() }
            val part = File(downloads, "${spec.artifactFileName}.part")
            val prefix = payload.copyOfRange(0, 10)
            part.writeBytes(prefix)

            val transport = FakeTransport(payload, supportRange = true)
            val runner = ModelSetupRunner(root, transport)
            runner.installArtifact(spec)

            assertEquals(listOf(10L), transport.rangeRequests)
            assertArrayEquals(payload, File(root, spec.installRelativePath).readBytes())
            assertTrue(runner.isInstalled(spec))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun serverIgnoringRangeRestartsDownloadFromZero() {
        val root = tempModelsRoot()
        try {
            val payload = "abcdefghij".toByteArray()
            val spec = looseSpec(payload = payload)
            val downloads = File(root, ".downloads").apply { mkdirs() }
            File(downloads, "${spec.artifactFileName}.part").writeBytes("STALE".toByteArray())

            val transport = FakeTransport(payload, supportRange = false)
            val runner = ModelSetupRunner(root, transport)
            runner.installArtifact(spec)

            // Runner asked for a range but the fake server answers 200 full content.
            assertEquals(listOf(5L), transport.rangeRequests)
            assertArrayEquals(payload, File(root, spec.installRelativePath).readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun networkFailureIsReportedAsNetworkError() {
        val root = tempModelsRoot()
        try {
            val spec = looseSpec()
            val transport = FakeTransport("x".toByteArray(), throwOnOpen = IOException("connection refused"))
            val runner = ModelSetupRunner(root, transport)
            try {
                runner.installArtifact(spec)
                fail("Expected network failure")
            } catch (e: ModelSetupException) {
                assertEquals("network", e.errorId)
            }
            assertFalse(File(root, spec.installRelativePath).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun httpErrorStatusIsReportedAsNetworkError() {
        val root = tempModelsRoot()
        try {
            val spec = looseSpec()
            val transport = FakeTransport("x".toByteArray(), httpCode = 503)
            val runner = ModelSetupRunner(root, transport)
            try {
                runner.installArtifact(spec)
                fail("Expected HTTP failure")
            } catch (e: ModelSetupException) {
                assertEquals("network", e.errorId)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cancellationStopsTheRun() {
        val root = tempModelsRoot()
        try {
            val payload = ByteArray(1024) { it.toByte() }
            val spec = looseSpec(payload = payload)
            val runner = ModelSetupRunner(root, FakeTransport(payload))
            try {
                runner.installArtifact(spec, isCancelled = { true })
                fail("Expected cancellation")
            } catch (e: ModelSetupCancelledException) {
                // expected
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveArtifactDownloadsVerifiesExtractsAndMovesTopDirIntoPlace() {
        val root = tempModelsRoot()
        try {
            val archive = ModelTestFixtures.SMALL_TAR_BZ2
            val top = "hv-fixture-pack"
            val spec = ModelArtifactSpec(
                id = "small-pack",
                group = ModelComponentGroup.STREAMING_ASR,
                kind = ModelArtifactKind.TAR_BZ2_ARCHIVE,
                artifactFileName = "small.tar.bz2",
                urls = listOf("https://models.test/small.tar.bz2"),
                expectedSizeBytes = archive.size.toLong(),
                sha256 = sha256(archive),
                installRelativePath = top,
                archiveTopDir = top,
                requiredEntries = listOf(
                    "$top/ten-vad.onnx",
                    "$top/tokens.txt",
                    "$top/sub/encoder.int8.onnx",
                ),
                licenseNameZh = "归档许可",
                licenseNameEn = "Archive license",
                licenseUrl = "https://license.test/archive",
            )
            val runner = ModelSetupRunner(root, FakeTransport(archive))
            val listener = RecordingListener()
            runner.installArtifact(spec, listener)

            assertTrue(File(root, "$top/ten-vad.onnx").isFile)
            assertEquals(
                "TEN-VAD-FIXTURE-BYTES-0123456789",
                File(root, "$top/ten-vad.onnx").readText(),
            )
            assertTrue(runner.isInstalled(spec))
            assertTrue(listener.phases.contains(InstallPhase.EXTRACTING))
            assertTrue(listener.phases.last() == InstallPhase.DONE)
            // Verified archive is removed after a successful archive install.
            assertFalse(File(root, ".downloads/small.tar.bz2").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun alreadyInstalledArtifactIsSkippedWithoutHttp() {
        val root = tempModelsRoot()
        try {
            val payload = "already-there".toByteArray()
            val spec = looseSpec(payload = payload)
            File(root, spec.installRelativePath).parentFile?.mkdirs()
            File(root, spec.installRelativePath).writeBytes(payload)
            val transport = FakeTransport(payload)
            val runner = ModelSetupRunner(root, transport)
            val listener = RecordingListener()

            runner.installArtifact(spec, listener)

            assertEquals(0, transport.openCount)
            assertEquals(InstallPhase.DONE, listener.phases.last())
        } finally {
            root.deleteRecursively()
        }
    }
}
