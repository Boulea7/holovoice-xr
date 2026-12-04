package dev.holovoice.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * T18 — launcher icon brand redo guards. The runtime visual quality and the PICO
 * PackageManager three-layer readback are real-device acceptance (T06); these JVM
 * tests lock the resource contract that CI's pixel checks and the launcher manifest
 * rely on: adaptive XML references, the multi-density PNG set with exact dimensions,
 * the CI-locked 1024 master's opaque inscribed circle, and the PXRC 3D/SDF array
 * references staying consistent. PNG decoding uses a tiny stdlib-only reader so the
 * test does not depend on java.desktop ImageIO being on the unit-test classpath.
 */
class IconResourceTest {

    private val resDir: File by lazy {
        listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("../app/src/main/res"),
        ).firstOrNull { it.isDirectory }
            ?: error("res directory not found; user.dir=${System.getProperty("user.dir")}")
    }

    @Test
    fun adaptiveIconReferencesNewVectorLayers() {
        val adaptive = File(resDir, "mipmap-anydpi-v26/ic_spatial_launcher.xml")
        assertTrue("adaptive icon xml must exist", adaptive.isFile)
        val doc = parseXml(adaptive)
        val root = doc.documentElement
        assertEquals("adaptive-icon", root.tagName)

        val background = doc.getElementsByTagName("background").item(0) as Element
        val foreground = doc.getElementsByTagName("foreground").item(0) as Element
        val monochrome = doc.getElementsByTagName("monochrome").item(0) as Element
        assertDrawableRefExists(background.getAttribute("android:drawable"), "background")
        assertDrawableRefExists(foreground.getAttribute("android:drawable"), "foreground")
        assertDrawableRefExists(monochrome.getAttribute("android:drawable"), "monochrome")
    }

    @Test
    fun newBrandVectorsAreWellFormedAndCarryTheMark() {
        val foreground = File(resDir, "drawable/ic_spatial_launcher_foreground.xml")
        val background = File(resDir, "drawable/ic_spatial_launcher_background.xml")
        val monochrome = File(resDir, "drawable/ic_spatial_launcher_monochrome.xml")
        listOf(
            Triple(foreground, 10, "foreground mark"),
            Triple(background, 1, "background gradient"),
            Triple(monochrome, 7, "monochrome glyph"),
        ).forEach { (file, minPaths, _label) ->
            assertTrue("${file.name} must exist", file.isFile)
            val doc = parseXml(file)
            assertEquals("vector", doc.documentElement.tagName)
            assertEquals("108", doc.documentElement.getAttribute("android:viewportWidth"))
            assertEquals("108", doc.documentElement.getAttribute("android:viewportHeight"))
            val paths = doc.getElementsByTagName("path")
            assertTrue("${file.name} must contain at least $minPaths paths", paths.length >= minPaths)
        }

        val fg = foreground.readText()
        // Radar rings, cyan blip/bars and the deep caption-line ink must all be present.
        assertTrue(fg.contains("#F28FA6EE"))   // outer radar ring (0.95 alpha baked)
        assertTrue(fg.contains("#E67CC7F2"))   // inner radar ring (0.9 alpha baked)
        assertTrue(fg.contains("#FF67E8F9"))   // radar blip
        assertTrue(fg.contains("#FF6FE3F7"))   // center audio bar
        assertTrue(fg.contains("#FFF3F9FC"))   // subtitle bubble
        assertTrue(fg.contains("#FF12303F"))   // caption lines

        val bg = background.readText()
        assertTrue(bg.contains("<gradient"))
        assertTrue(bg.contains("#FF4A7C8C") && bg.contains("#FF171C8F"))

        val mono = monochrome.readText()
        assertTrue(mono.contains("#FFFFFFFF"))
        assertTrue(mono.contains("android:fillType=\"evenOdd\""))
    }

    @Test
    fun densityPngsShipAtExpectedPixelSizes() {
        val expected = mapOf(
            "mipmap-mdpi" to 48,
            "mipmap-hdpi" to 72,
            "mipmap-xhdpi" to 96,
            "mipmap-xxhdpi" to 144,
            "mipmap-xxxhdpi" to 1024,
            "mipmap-nodpi" to 512,
        )
        expected.forEach { (dir, size) ->
            val png = File(resDir, "$dir/ic_spatial_launcher.png")
            assertTrue("$dir/ic_spatial_launcher.png must exist", png.isFile)
            val (w, h) = pngDimensions(png)
            assertEquals("$dir width", size, w)
            assertEquals("$dir height", size, h)
        }
    }

    @Test
    fun masterPngKeepsOpaqueInscribedCircleWithTransparentCorners() {
        // Mirrors the E-owned CI PXRC icon check (center 511.5, radius 500) for the
        // A-redrawn 1024 master so the workflow pixel gate stays green.
        val master = File(resDir, "mipmap-xxxhdpi/ic_spatial_launcher.png")
        val png = decodeRgbaPng(master)
        assertEquals(1024, png.width)
        assertEquals(1024, png.height)

        fun alpha(x: Int, y: Int): Int = png.alpha(x, y)
        // Center and CI-circle edge samples must be fully opaque.
        listOf(
            512 to 512,
            12 to 512,
            1011 to 512,
            512 to 12,
            512 to 1011,
            188 to 188,
            835 to 835,
        ).forEach { (x, y) ->
            assertEquals("circle pixel ($x,$y) must be opaque", 255, alpha(x, y))
        }
        // Outside the badge circle the corners stay transparent (circular badge).
        listOf(
            2 to 2,
            1021 to 2,
            2 to 1021,
            1021 to 1021,
        ).forEach { (x, y) ->
            assertEquals("corner pixel ($x,$y) must be transparent", 0, alpha(x, y))
        }
    }

    @Test
    fun threeDLayerArraysReferenceExisting1024Pngs() {
        val arrays = File(resDir, "values/drawables_3d.xml")
        assertTrue("drawables_3d.xml must exist", arrays.isFile)
        val doc = parseXml(arrays)
        val items = doc.getElementsByTagName("item")
        val refs = (0 until items.length).map { items.item(it).textContent.trim() }
        val expected = listOf(
            "@drawable/icon_3d_layer_2",
            "@drawable/icon_3d_layer_1",
            "@drawable/icon_3d_layer_0",
            "@drawable/icon_3d_sdf_2",
            "@drawable/icon_3d_sdf_1",
            "@drawable/icon_3d_sdf_0",
        )
        assertEquals(expected, refs)
        expected.forEach { ref ->
            val name = ref.removePrefix("@drawable/")
            val png = File(resDir, "drawable/$name.png")
            assertTrue("$ref must resolve to drawable/$name.png", png.isFile)
            val (w, h) = pngDimensions(png)
            assertEquals("$name must stay 1024 wide (CI PXRC lock)", 1024, w)
            assertEquals("$name must stay 1024 tall (CI PXRC lock)", 1024, h)
        }
    }

    @Test
    fun manifestDeclaresLauncherIconAnd3dArrays() {
        val manifest = File(resDir, "../AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must be reachable from res dir", manifest.isFile)
        val text = manifest.readText()
        assertTrue(text.contains("android:icon=\"@mipmap/ic_spatial_launcher\""))
        assertTrue(text.contains("android:roundIcon=\"@mipmap/ic_spatial_launcher\""))
        assertTrue(text.contains("android:name=\"icon.3d.list\""))
        assertTrue(text.contains("android:resource=\"@array/icon_3d_list\""))
        assertTrue(text.contains("android:name=\"icon.sdf.list\""))
        assertTrue(text.contains("android:resource=\"@array/icon_sdf_list\""))
    }

    private fun assertDrawableRefExists(ref: String, layer: String) {
        assertTrue("$layer drawable ref must be a @drawable/ reference: $ref", ref.startsWith("@drawable/"))
        val name = ref.removePrefix("@drawable/")
        val vector = File(resDir, "drawable/$name.xml")
        assertTrue("$layer references existing drawable $name", vector.isFile)
    }

    private fun parseXml(file: File) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    // ---- Minimal PNG reader (8-bit; dimensions from IHDR, RGBA decode for pixels) ----

    private fun pngDimensions(file: File): Pair<Int, Int> {
        val data = file.readBytes()
        checkPngSignature(data, file)
        var pos = 8
        while (pos + 8 <= data.size) {
            val length = u32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            val chunk = pos + 8
            if (type == "IHDR") return u32(data, chunk) to u32(data, chunk + 4)
            pos = chunk + length + 4
        }
        error("IHDR not found in ${file.name}")
    }

    private fun decodeRgbaPng(file: File): DecodedPng {
        val data = file.readBytes()
        checkPngSignature(data, file)
        var pos = 8
        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = 0
        val idat = ByteArrayOutputStream()
        while (pos + 8 <= data.size) {
            val length = u32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            val chunk = pos + 8
            if (type == "IHDR") {
                width = u32(data, chunk)
                height = u32(data, chunk + 4)
                bitDepth = data[chunk + 8].toInt() and 0xFF
                colorType = data[chunk + 9].toInt() and 0xFF
            } else if (type == "IDAT") {
                idat.write(data, chunk, length)
            }
            pos = chunk + length + 4
        }
        require(bitDepth == 8 && colorType == 6) {
            "IconResourceTest decoder supports 8-bit RGBA only; ${file.name} is bit=$bitDepth color=$colorType"
        }
        val inflated = run {
            val inflater = Inflater()
            try {
                inflater.setInput(idat.toByteArray())
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buf)
                    if (n == 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } finally {
                inflater.end()
            }
        }

        val channels = 4
        val bpp = channels
        val rowBytes = width * channels
        val pixels = ByteArray(width * height * channels)
        var previous = ByteArray(rowBytes)
        var rawPos = 0
        for (y in 0 until height) {
            val filter = inflated[rawPos].toInt() and 0xFF
            rawPos++
            val line = ByteArray(rowBytes)
            System.arraycopy(inflated, rawPos, line, 0, rowBytes)
            rawPos += rowBytes
            when (filter) {
                0 -> Unit
                1 -> { // Sub
                    for (i in bpp until rowBytes) {
                        line[i] = ((line[i].toInt() and 0xFF) + (line[i - bpp].toInt() and 0xFF))
                            .and(0xFF).toByte()
                    }
                }
                2 -> { // Up
                    for (i in 0 until rowBytes) {
                        line[i] = ((line[i].toInt() and 0xFF) + (previous[i].toInt() and 0xFF))
                            .and(0xFF).toByte()
                    }
                }
                3 -> { // Average
                    for (i in 0 until rowBytes) {
                        val a = if (i >= bpp) line[i - bpp].toInt() and 0xFF else 0
                        val b = previous[i].toInt() and 0xFF
                        line[i] = ((line[i].toInt() and 0xFF) + (a + b) / 2).and(0xFF).toByte()
                    }
                }
                4 -> { // Paeth
                    for (i in 0 until rowBytes) {
                        val a = if (i >= bpp) line[i - bpp].toInt() and 0xFF else 0
                        val b = previous[i].toInt() and 0xFF
                        val c = if (i >= bpp) previous[i - bpp].toInt() and 0xFF else 0
                        val p = a + b - c
                        val pa = kotlin.math.abs(p - a)
                        val pb = kotlin.math.abs(p - b)
                        val pc = kotlin.math.abs(p - c)
                        val pr = when {
                            pa <= pb && pa <= pc -> a
                            pb <= pc -> b
                            else -> c
                        }
                        line[i] = ((line[i].toInt() and 0xFF) + pr).and(0xFF).toByte()
                    }
                }
                else -> error("Unsupported PNG filter $filter in ${file.name}")
            }
            System.arraycopy(line, 0, pixels, y * rowBytes, rowBytes)
            previous = line
        }
        return DecodedPng(width, height, pixels)
    }

    private class DecodedPng(val width: Int, val height: Int, private val rgba: ByteArray) {
        fun alpha(x: Int, y: Int): Int = rgba[(y * width + x) * 4 + 3].toInt() and 0xFF
    }

    private fun checkPngSignature(data: ByteArray, file: File) {
        val sig = "\u0089PNG\r\n\u001A\n".toByteArray(Charsets.ISO_8859_1)
        assertTrue("${file.name} must be a PNG", data.size >= 8 && sig.indices.all { data[it] == sig[it] })
    }

    private fun u32(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)
}
