package dev.holovoice.xr.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..6 up to 134 bytes)
 * with zero third-party dependencies so PICO Space Pro can render scannable LAN pairing QR codes
 * directly on Compose Canvas for the Phone Companion Mic (`/companion`).
 */
object PureKotlinQrEncoder {

    data class QrMatrix(val size: Int, val modules: BooleanArray) {
        fun isDark(row: Int, col: Int): Boolean = modules[row * size + col]
    }

    // Version 1..6 ECC-L tables: (totalCodewords, dataCodewords, ecPerBlock, alignmentCenters)
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val dataCodewords: Int,
        val ecCodewords: Int,
        val blocks: Int,
        val alignCenters: IntArray,
    )

    private val specs = listOf(
        VersionSpec(1, 26, 19, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 34, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 55, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 80, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 108, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 136, 18, 2, intArrayOf(6, 34)),
    )

    fun encode(text: String): QrMatrix {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val spec = specs.firstOrNull { bytes.size <= it.dataCodewords - 2 } ?: specs.last()
        val payload = if (bytes.size > spec.dataCodewords - 2) bytes.copyOf(spec.dataCodewords - 2) else bytes
        val dataCw = buildDataCodewords(payload, spec.dataCodewords)
        val allCw = interleaveWithEcc(dataCw, spec)

        val size = spec.version * 4 + 17
        val modules = BooleanArray(size * size)
        val reserved = BooleanArray(size * size)

        fun setModule(r: Int, c: Int, dark: Boolean, reserve: Boolean = true) {
            if (r in 0 until size && c in 0 until size) {
                modules[r * size + c] = dark
                if (reserve) reserved[r * size + c] = true
            }
        }

        // Finder patterns + separators
        drawFinder(0, 0, size, ::setModule)
        drawFinder(0, size - 7, size, ::setModule)
        drawFinder(size - 7, 0, size, ::setModule)

        // Timing patterns
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            setModule(6, i, dark)
            setModule(i, 6, dark)
        }

        // Alignment patterns
        for (r in spec.alignCenters) {
            for (c in spec.alignCenters) {
                if (reserved[r * size + c]) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dark = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc)) != 1
                        setModule(r + dr, c + dc, dark)
                    }
                }
            }
        }

        // Dark module
        setModule(4 * spec.version + 9, 8, true)

        // Reserve format info strips
        for (i in 0..8) {
            if (i != 6) {
                reserved[8 * size + i] = true
                reserved[i * size + 8] = true
            }
        }
        for (i in 0..7) {
            reserved[8 * size + (size - 1 - i)] = true
            reserved[(size - 1 - i) * size + 8] = true
        }

        // Place data + ECC bits in standard upward/downward zigzag with mask 0 ((r + c) % 2 == 0)
        var bitIdx = 0
        val totalBits = allCw.size * 8
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (size - 1 downTo 0) else (0 until size)
            for (row in rows) {
                for (dx in 0..1) {
                    val c = col - dx
                    if (!reserved[row * size + c]) {
                        val rawBit = if (bitIdx < totalBits) {
                            ((allCw[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        bitIdx++
                        val masked = rawBit xor ((row + c) % 2 == 0)
                        modules[row * size + c] = masked
                    }
                }
            }
            upward = !upward
            col -= 2
        }

        // Format info for ECC Level L (01) + Mask 0 (000) -> 15-bit BCH + XOR 0x5412 = 0x77C4
        val formatBits = 0x77C4
        for (i in 0..5) setFormatBit(i, 8, (formatBits ushr (14 - i)) and 1 == 1, size, modules)
        setFormatBit(7, 8, (formatBits ushr 8) and 1 == 1, size, modules)
        setFormatBit(8, 8, (formatBits ushr 7) and 1 == 1, size, modules)
        setFormatBit(8, 7, (formatBits ushr 6) and 1 == 1, size, modules)
        for (i in 0..5) setFormatBit(8, 5 - i, (formatBits ushr (5 - i)) and 1 == 1, size, modules)

        for (i in 0..7) setFormatBit(8, size - 1 - i, (formatBits ushr (14 - i)) and 1 == 1, size, modules)
        for (i in 0..6) setFormatBit(size - 7 + i, 8, (formatBits ushr (6 - i)) and 1 == 1, size, modules)

        return QrMatrix(size, modules)
    }

    private fun setFormatBit(r: Int, c: Int, dark: Boolean, size: Int, modules: BooleanArray) {
        modules[r * size + c] = dark
    }

    private fun drawFinder(
        top: Int,
        left: Int,
        size: Int,
        setModule: (Int, Int, Boolean, Boolean) -> Unit,
    ) {
        for (dr in -1..7) {
            for (dc in -1..7) {
                val r = top + dr
                val c = left + dc
                if (r !in 0 until size || c !in 0 until size) continue
                val inOuter = dr in 0..6 && dc in 0..6
                val isBorder = dr == 0 || dr == 6 || dc == 0 || dc == 6
                val isCenter = dr in 2..4 && dc in 2..4
                setModule(r, c, inOuter && (isBorder || isCenter), true)
            }
        }
    }

    private fun buildDataCodewords(payload: ByteArray, capacity: Int): ByteArray {
        val bits = ArrayList<Int>(capacity * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        // Byte mode indicator (0100) + 8-bit length
        pushBits(0b0100, 4)
        pushBits(payload.size, 8)
        for (b in payload) pushBits(b.toInt() and 0xFF, 8)
        // Terminator up to 4 zero bits
        val maxBits = capacity * 8
        repeat(minOf(4, maxBits - bits.size)) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)

        val out = ByteArray(capacity)
        val writtenBytes = bits.size / 8
        for (i in 0 until writtenBytes) {
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i * 8 + b]
            out[i] = v.toByte()
        }
        val pads = intArrayOf(0xEC, 0x11)
        for (i in writtenBytes until capacity) {
            out[i] = pads[(i - writtenBytes) and 1].toByte()
        }
        return out
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val blockDataLen = spec.dataCodewords / spec.blocks
        val dataBlocks = List(spec.blocks) { b ->
            data.copyOfRange(b * blockDataLen, (b + 1) * blockDataLen)
        }
        val ecBlocks = dataBlocks.map { rsComputeEcc(it, spec.ecCodewords) }

        val result = ByteArray(spec.totalCodewords)
        var idx = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.blocks) {
                result[idx++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecCodewords) {
            for (b in 0 until spec.blocks) {
                result[idx++] = ecBlocks[b][i]
            }
        }
        return result
    }

    private fun rsComputeEcc(data: ByteArray, ecLen: Int): ByteArray {
        val gen = rsGeneratorPoly(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = rem[i] xor gfMul(gen[i], factor)
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = IntArray(degree)
        poly[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            val next = IntArray(degree)
            for (j in 0 until degree) {
                next[j] = gfMul(poly[j], root)
                if (j + 1 < degree) next[j] = next[j] xor poly[j + 1]
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a and 0xFF
        var y = b and 0xFF
        var z = 0
        repeat(8) {
            if ((y and 1) != 0) z = z xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return z
    }
}

@Composable
fun ScannableQrCodeCard(
    content: String,
    modifier: Modifier = Modifier,
    qrSize: Dp = 216.dp,
) {
    val matrix = remember(content) { PureKotlinQrEncoder.encode(content) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFFF6F9FF))
            .padding(14.dp),
    ) {
        Canvas(modifier = Modifier.size(qrSize)) {
            val quiet = 2
            val total = matrix.size + quiet * 2
            val cell = size.width / total.toFloat()
            for (r in 0 until matrix.size) {
                for (c in 0 until matrix.size) {
                    if (matrix.isDark(r, c)) {
                        drawRect(
                            color = Color(0xFF0A101F),
                            topLeft = Offset((c + quiet) * cell, (r + quiet) * cell),
                            size = Size(cell + 0.5f, cell + 0.5f),
                        )
                    }
                }
            }
        }
    }
}
