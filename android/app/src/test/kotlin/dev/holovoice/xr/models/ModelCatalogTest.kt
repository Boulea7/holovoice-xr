package dev.holovoice.xr.models

import dev.holovoice.xr.models.OfflineModelRegistry as Registry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun catalogDeclaresAllFiveVerifiedArtifactsWithValidManifest() {
        val ids = ModelCatalog.ARTIFACTS.map { it.id }
        assertEquals(
            listOf("ten-vad", "silero-vad", "x-asr-streaming", "sensevoice", "campplus"),
            ids,
        )
        for (spec in ModelCatalog.ARTIFACTS) {
            assertTrue("${spec.id} must have https urls", spec.urls.all { it.startsWith("https://") })
            assertTrue("${spec.id} size positive", spec.expectedSizeBytes > 0L)
            val digest = spec.sha256
            assertNotNull("${spec.id} sha256", digest)
            assertTrue("${spec.id} sha256 is 64 hex", digest!!.matches(Regex("[0-9a-f]{64}")))
            assertTrue("${spec.id} has required entries", spec.requiredEntries.isNotEmpty())
            assertTrue("${spec.id} has license url", spec.licenseUrl.startsWith("https://"))
        }
        // The manifest covers the documented ~315 MiB download.
        assertTrue(ModelCatalog.totalDownloadBytes > 330_000_000L)
        assertTrue(ModelCatalog.totalDownloadBytes < 340_000_000L)
    }

    @Test
    fun catalogPathsMatchTheRegistryLayout() {
        val ten = ModelCatalog.byId("ten-vad")!!
        assertEquals(Registry.TEN_VAD_FILE, ten.installRelativePath)
        assertEquals(listOf(Registry.TEN_VAD_FILE), ten.requiredEntries)

        val silero = ModelCatalog.byId("silero-vad")!!
        assertEquals(Registry.SILERO_VAD_FILE, silero.installRelativePath)

        val xasr = ModelCatalog.byId("x-asr-streaming")!!
        assertEquals(ModelArtifactKind.TAR_BZ2_ARCHIVE, xasr.kind)
        assertEquals("${Registry.XASR_DIR}.tar.bz2", xasr.artifactFileName)
        assertEquals(Registry.XASR_DIR, xasr.archiveTopDir)
        assertEquals(
            listOf(
                "${Registry.XASR_DIR}/${Registry.XASR_ENCODER}",
                "${Registry.XASR_DIR}/${Registry.XASR_DECODER}",
                "${Registry.XASR_DIR}/${Registry.XASR_JOINER}",
                "${Registry.XASR_DIR}/${Registry.XASR_TOKENS}",
                "${Registry.XASR_DIR}/${Registry.XASR_BPE}",
            ),
            xasr.requiredEntries,
        )

        val sense = ModelCatalog.byId("sensevoice")!!
        assertEquals(Registry.SENSEVOICE_DIR, sense.archiveTopDir)
        assertEquals(
            listOf(
                "${Registry.SENSEVOICE_DIR}/${Registry.SENSEVOICE_MODEL}",
                "${Registry.SENSEVOICE_DIR}/${Registry.SENSEVOICE_TOKENS}",
            ),
            sense.requiredEntries,
        )

        val camp = ModelCatalog.byId("campplus")!!
        assertEquals(Registry.CAMPPLUS_FILE, camp.installRelativePath)
    }

    @Test
    fun verifiedChecksumsMatchTheRecordedUpstreamArtifacts() {
        // Values recorded from the verified local cache on 2026-12-04 (see
        // docs/OFFLINE_MODELS_AND_LATENCY.md size table).
        assertEquals("718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206", ModelCatalog.byId("ten-vad")!!.sha256)
        assertEquals("6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396", ModelCatalog.byId("silero-vad")!!.sha256)
        assertEquals("53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b", ModelCatalog.byId("campplus")!!.sha256)
        assertEquals("fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74", ModelCatalog.byId("x-asr-streaming")!!.sha256)
        assertEquals("7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63", ModelCatalog.byId("sensevoice")!!.sha256)
    }

    @Test
    fun sourceConfigSupportsMirrorPrefixAndPerArtifactOverrides() {
        val spec = ModelCatalog.byId("ten-vad")!!
        assertEquals(spec.urls, ModelCatalog.resolveUrls(spec, ModelSourceConfig.DEFAULT))

        val mirror = ModelSourceConfig(mirrorBaseUrl = "https://models.holovoice.test/mirror/")
        val mirrored = ModelCatalog.resolveUrls(spec, mirror)
        assertEquals(
            "https://models.holovoice.test/mirror/asr-models/${Registry.TEN_VAD_FILE}",
            mirrored.single(),
        )

        val override = ModelSourceConfig(overrides = mapOf("ten-vad" to listOf("https://cdn.example/ten.onnx")))
        assertEquals(listOf("https://cdn.example/ten.onnx"), ModelCatalog.resolveUrls(spec, override))

        // Overrides take precedence over a mirror.
        val both = ModelSourceConfig(
            mirrorBaseUrl = "https://mirror.example/",
            overrides = mapOf("ten-vad" to listOf("https://cdn.example/ten.onnx")),
        )
        assertEquals(listOf("https://cdn.example/ten.onnx"), ModelCatalog.resolveUrls(spec, both))
    }

    @Test
    fun componentTitlesAreBilingual() {
        val group = ModelComponentGroup.SENSEVOICE
        assertEquals("多语种精修与情绪 SenseVoice", group.title(true))
        assertEquals("Multilingual SenseVoice", group.title(false))
    }
}
