package dev.holovoice.xr.models

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Minimal, dependency-free BZip2 decompressor (T23) used to install the upstream
 * `*.tar.bz2` model archives inside the app without adding a compression library
 * (the app module only ships JUnit/coroutines test deps and cannot add Apache Commons
 * Compress without a build-file change owned by partition E).
 *
 * The bit-level algorithm is the canonical bzip2 format (MSB-first bit packing,
 * canonical Huffman tables, inverse move-to-front, inverse Burrows-Wheeler via the
 * cumulative `tt` permutation, and the second-stage run expansion). Block CRCs are not
 * re-checked here because callers verify the whole archive with SHA-256 before extraction
 * and validate the installed required entries; malformed streams still fail with
 * [IOException] or produce a failed check/registry resolution.
 *
 * Supports the standard non-randomized blocks produced by `bzip2`/libbzip2 (including the
 * k2-fsa release archives). Concatenated streams are not needed (each catalog artifact is
 * one archive).
 */
class BZip2InputStream(private val source: InputStream) : InputStream() {

    private val bitReader = BitReader(source)

    private var blockSize100k = 0
    private var headerRead = false
    private var firstBlockLoaded = false
    private var finished = false
    private var closed = false

    // Per-block decoding buffers.
    private var ll8 = ByteArray(0)
    private var tt = IntArray(0)
    private val unzftab = IntArray(256)
    private val cftab = IntArray(257)
    private val inUse = BooleanArray(256)
    private val seqToUnseq = ByteArray(256)
    private val mtfYy = CharArray(256)
    private val huffmanTables = arrayOfNulls<HuffmanTable>(6)

    // Output state machine.
    private var state = STATE_START_BLOCK
    private var last = -1
    private var origPtr = 0
    private var suI2 = 0
    private var suJ2 = 0
    private var suCount = 0
    private var suCh2 = 256
    private var suChPrev = 256
    private var suZ = 0
    private var suTPos = 0

    /** Number of compressed bytes pulled from the underlying stream (for progress). */
    val compressedBytesRead: Long get() = bitReader.bytesRead

    override fun read(): Int {
        if (closed) throw IOException("BZip2 stream closed")
        if (finished) return -1
        return try {
            nextOutputByte()
        } catch (e: EOFException) {
            throw IOException("Truncated bzip2 stream", e)
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed) throw IOException("BZip2 stream closed")
        var written = 0
        while (written < len) {
            val v = read()
            if (v < 0) break
            b[off + written] = v.toByte()
            written++
        }
        return if (written == 0) -1 else written
    }

    override fun close() {
        closed = true
        runCatching { source.close() }
    }

    // ---- Output state machine -------------------------------------------------

    private fun nextOutputByte(): Int {
        while (true) {
            when (state) {
                STATE_EOF -> {
                    finished = true
                    return -1
                }
                STATE_START_BLOCK -> {
                    if (!firstBlockLoaded) {
                        firstBlockLoaded = true
                        if (!loadNextBlock()) {
                            state = STATE_EOF
                            finished = true
                            return -1
                        }
                    }
                    return setupBlock()
                }
                STATE_NO_RAND_B -> return setupNoRandPartB()
                STATE_NO_RAND_C -> return setupNoRandPartC()
                STATE_NO_RAND_A -> {
                    // End of the current block's BWT walk: load the next block and continue.
                    if (!loadNextBlock()) {
                        state = STATE_EOF
                        finished = true
                        return -1
                    }
                    state = STATE_START_BLOCK
                    return setupBlock()
                }
                else -> throw IOException("Unsupported bzip2 block state $state (randomized blocks are not supported)")
            }
        }
    }

    private fun setupBlock(): Int {
        if (state == STATE_EOF) return -1
        val ttLen = last + 1
        if (tt.size < ttLen) tt = IntArray(ttLen)
        cftab[0] = 0
        System.arraycopy(unzftab, 0, cftab, 1, 256)
        var c = cftab[0]
        for (i in 1..256) {
            c += cftab[i]
            cftab[i] = c
        }
        for (i in 0..last) {
            val idx = cftab[ll8[i].toInt() and 0xFF]++
            if (idx < 0 || idx >= ttLen) throw IOException("Corrupt bzip2 BWT permutation")
            tt[idx] = i
        }
        if (origPtr < 0 || origPtr >= tt.size) throw IOException("Corrupt bzip2 original pointer")
        suTPos = tt[origPtr]
        suCount = 0
        suI2 = 0
        suCh2 = 256
        return setupNoRandPartA()
    }

    private fun setupNoRandPartA(): Int {
        if (suI2 <= last) {
            suChPrev = suCh2
            val ch = ll8[suTPos].toInt() and 0xFF
            suCh2 = ch
            if (suTPos < 0 || suTPos >= tt.size) throw IOException("Corrupt bzip2 BWT walk")
            suTPos = tt[suTPos]
            suI2++
            state = STATE_NO_RAND_B
            return ch
        }
        state = STATE_NO_RAND_A
        return nextOutputByte()
    }

    private fun setupNoRandPartB(): Int {
        if (suCh2 != suChPrev) {
            suCount = 1
            return setupNoRandPartA()
        }
        suCount++
        if (suCount >= 4) {
            suZ = ll8[suTPos].toInt() and 0xFF
            if (suTPos < 0 || suTPos >= tt.size) throw IOException("Corrupt bzip2 RLE2 count")
            suTPos = tt[suTPos]
            suJ2 = 0
            state = STATE_NO_RAND_C
            return setupNoRandPartC()
        }
        return setupNoRandPartA()
    }

    private fun setupNoRandPartC(): Int {
        if (suJ2 < suZ) {
            val ch = suCh2
            suJ2++
            state = STATE_NO_RAND_C
            return ch
        }
        suI2++
        suCount = 0
        state = STATE_NO_RAND_A
        return setupNoRandPartA()
    }

    // ---- Block/header decoding ------------------------------------------------

    /** Reads the stream header once. */
    private fun ensureHeader() {
        if (headerRead) return
        val m0 = bitReader.readBits(8)
        val m1 = bitReader.readBits(8)
        val m2 = bitReader.readBits(8)
        if (m0 != 'B'.code || m1 != 'Z'.code || m2 != 'h'.code) {
            throw IOException("Not a bzip2 stream (missing BZh magic)")
        }
        val sizeDigit = bitReader.readBits(8)
        if (sizeDigit < '1'.code || sizeDigit > '9'.code) {
            throw IOException("Invalid bzip2 block size digit: $sizeDigit")
        }
        blockSize100k = sizeDigit - '0'.code
        ll8 = ByteArray(blockSize100k * BASE_BLOCK_SIZE)
        headerRead = true
    }

    /**
     * Parses the next block (or EOS). Returns true when a block was decoded into [ll8]/[last],
     * false at the end-of-stream marker.
     */
    private fun loadNextBlock(): Boolean {
        ensureHeader()
        while (true) {
            val m0 = bitReader.readBits(8)
            val m1 = bitReader.readBits(8)
            val m2 = bitReader.readBits(8)
            val m3 = bitReader.readBits(8)
            val m4 = bitReader.readBits(8)
            val m5 = bitReader.readBits(8)
            if (m0 == EOS_MAGIC_0 && m1 == EOS_MAGIC_1 && m2 == EOS_MAGIC_2 &&
                m3 == EOS_MAGIC_3 && m4 == EOS_MAGIC_4 && m5 == EOS_MAGIC_5
            ) {
                bitReader.readBits(32) // combined CRC; archive SHA-256 is the integrity gate
                return false
            }
            if (m0 == BLOCK_MAGIC_0 && m1 == BLOCK_MAGIC_1 && m2 == BLOCK_MAGIC_2 &&
                m3 == BLOCK_MAGIC_3 && m4 == BLOCK_MAGIC_4 && m5 == BLOCK_MAGIC_5
            ) {
                break
            }
            throw IOException("Bad bzip2 block header magic")
        }

        bitReader.readBits(32) // stored block CRC
        val randomized = bitReader.readBits(1) == 1
        if (randomized) {
            throw IOException("Randomized bzip2 blocks are not supported by the in-app extractor")
        }

        origPtr = bitReader.readBits(24)
        decodeTablesAndMtf()
        return true
    }

    private fun decodeTablesAndMtf() {
        // ---- Symbol mapping table ----
        // NOTE: the 16 group-presence bits are read individually in symbol order; the first
        // wire bit is group 0 and is assembled at integer bit 0 (the canonical bzip2 quirk;
        // reading them as one MSB-first 16-bit integer would reverse the group order).
        var inUse16 = 0
        for (i in 0..15) {
            if (bitReader.readBits(1) == 1) inUse16 = inUse16 or (1 shl i)
        }
        inUse.fill(false)
        for (i in 0..15) {
            if ((inUse16 shr i) and 1 == 1) {
                val base = i shl 4
                for (j in 0..15) {
                    if (bitReader.readBits(1) == 1) inUse[base + j] = true
                }
            }
        }
        var nInUse = 0
        for (i in 0..255) {
            if (inUse[i]) seqToUnseq[nInUse++] = i.toByte()
        }
        val alphaSize = nInUse + 2

        // ---- Selectors (unary + MTF) ----
        val nGroups = bitReader.readBits(3)
        if (nGroups < 2 || nGroups > 6) throw IOException("Invalid bzip2 group count: $nGroups")
        val nSelectors = bitReader.readBits(15)
        val selectorMtf = IntArray(nSelectors)
        for (i in 0 until nSelectors) {
            var j = 0
            while (bitReader.readBits(1) == 1) j++
            selectorMtf[i] = j
        }
        val pos = IntArray(nGroups) { it }
        val selectors = IntArray(nSelectors)
        for (i in 0 until nSelectors) {
            var v = selectorMtf[i]
            if (v < 0 || v >= nGroups) throw IOException("Corrupt bzip2 selector MTF index")
            val tmp = pos[v]
            while (v > 0) {
                pos[v] = pos[v - 1]
                v--
            }
            pos[0] = tmp
            selectors[i] = tmp
        }

        // ---- Huffman code lengths + tables ----
        for (g in 0 until nGroups) {
            var curr = bitReader.readBits(5)
            val lengths = IntArray(alphaSize)
            for (i in 0 until alphaSize) {
                while (bitReader.readBits(1) == 1) {
                    curr += if (bitReader.readBits(1) == 1) -1 else 1
                }
                if (curr < 1 || curr > MAX_CODE_LEN) {
                    throw IOException("Invalid bzip2 Huffman code length $curr")
                }
                lengths[i] = curr
            }
            huffmanTables[g] = HuffmanTable(lengths)
        }

        // ---- Inverse MTF + RUNA/RUNB expansion into ll8 ----
        for (i in 0..255) {
            mtfYy[i] = i.toChar()
            unzftab[i] = 0
        }
        val eob = nInUse + 1
        var groupPos = GROUP_SIZE - 1
        var groupNo = 0
        var zt = selectors[0]
        var decoder: HuffmanTable = huffmanTables[zt] ?: throw IOException("Missing bzip2 Huffman table $zt")
        var nextSym = decoder.decode(bitReader)
        var lastShadow = -1

        fun advanceGroup() {
            if (groupPos == 0) {
                groupPos = GROUP_SIZE - 1
                groupNo++
                if (groupNo >= selectors.size) throw IOException("Bzip2 selector group overflow")
                zt = selectors[groupNo]
                decoder = huffmanTables[zt] ?: throw IOException("Missing bzip2 Huffman table $zt")
            } else {
                groupPos--
            }
        }

        while (nextSym != eob) {
            if (nextSym == RUNA || nextSym == RUNB) {
                var s = -1
                var n = 1
                while (nextSym == RUNA || nextSym == RUNB) {
                    if (nextSym == RUNA) s += n else s += n shl 1
                    n = n shl 1
                    advanceGroup()
                    nextSym = decoder.decode(bitReader)
                }
                if (s < 0 || s + 1 > ll8.size) throw IOException("Bzip2 run expansion overrun")
                val yy0 = mtfYy[0].code
                if (yy0 >= seqToUnseq.size) throw IOException("Corrupt bzip2 MTF symbol")
                val ch = seqToUnseq[yy0].toInt() and 0xFF
                unzftab[ch] += s + 1
                val from = ++lastShadow
                lastShadow += s
                if (lastShadow >= ll8.size) throw IOException("Bzip2 block overrun while expanding RLE")
                ll8.fill(ch.toByte(), from, lastShadow + 1)
            } else {
                if (++lastShadow >= ll8.size) throw IOException("Bzip2 block overrun in MTF")
                if (nextSym - 1 >= mtfYy.size) throw IOException("Corrupt bzip2 Huffman symbol $nextSym")
                val tmp = mtfYy[nextSym - 1]
                val seqIndex = tmp.code
                if (seqIndex >= seqToUnseq.size) throw IOException("Corrupt bzip2 MTF entry")
                val ch = seqToUnseq[seqIndex].toInt() and 0xFF
                unzftab[ch]++
                ll8[lastShadow] = ch.toByte()
                if (nextSym <= 16) {
                    for (j in nextSym - 1 downTo 1) mtfYy[j] = mtfYy[j - 1]
                } else {
                    System.arraycopy(mtfYy, 0, mtfYy, 1, nextSym - 1)
                }
                mtfYy[0] = tmp
                advanceGroup()
                nextSym = decoder.decode(bitReader)
            }
        }
        last = lastShadow
    }

    /** MSB-first bit reader over the underlying byte stream. */
    private class BitReader(private val input: InputStream) {
        private var bitBuffer = 0L
        private var bitCount = 0
        var bytesRead = 0L
            private set

        fun readBits(n: Int): Int {
            if (n == 0) return 0
            while (bitCount < n) {
                val b = input.read()
                if (b == -1) throw EOFException("unexpected end of bzip2 bit stream")
                bytesRead++
                bitBuffer = (bitBuffer shl 8) or (b.toLong() and 0xFFL)
                bitCount += 8
            }
            val shift = bitCount - n
            val value = ((bitBuffer shr shift) and ((1L shl n) - 1)).toInt()
            bitCount -= n
            bitBuffer = bitBuffer and ((1L shl bitCount) - 1)
            return value
        }
    }

    /** Canonical Huffman decoder backed by a binary trie. */
    private class HuffmanTable(codeLengths: IntArray) {
        private val child0 = ArrayList<Int>()
        private val child1 = ArrayList<Int>()
        private val leafSymbol = ArrayList<Int>()
        private val root: Int

        init {
            root = newNode()
            val maxLen = codeLengths.maxOrNull() ?: 0
            val counts = IntArray(maxLen + 1)
            for (len in codeLengths) if (len in 1..maxLen) counts[len]++
            val nextCode = IntArray(maxLen + 1)
            var code = 0
            for (bits in 1..maxLen) {
                code = (code + counts[bits - 1]) shl 1
                nextCode[bits] = code
            }
            for (sym in codeLengths.indices) {
                val len = codeLengths[sym]
                if (len <= 0) continue
                var c = nextCode[len]
                nextCode[len]++
                var node = root
                for (bitPos in len - 1 downTo 0) {
                    val bit = (c shr bitPos) and 1
                    node = if (bit == 0) {
                        if (child0[node] == -1) child0[node] = newNode()
                        child0[node]
                    } else {
                        if (child1[node] == -1) child1[node] = newNode()
                        child1[node]
                    }
                }
                leafSymbol[node] = sym
            }
        }

        private fun newNode(): Int {
            child0.add(-1)
            child1.add(-1)
            leafSymbol.add(-1)
            return child0.size - 1
        }

        fun decode(reader: BitReader): Int {
            var node = root
            while (true) {
                val bit = reader.readBits(1)
                node = if (bit == 0) child0[node] else child1[node]
                if (node < 0) throw IOException("Invalid bzip2 Huffman code")
                val sym = leafSymbol[node]
                if (sym >= 0) return sym
            }
        }
    }

    companion object {
        private const val BASE_BLOCK_SIZE = 100_000
        private const val MAX_CODE_LEN = 20
        private const val GROUP_SIZE = 50
        private const val RUNA = 0
        private const val RUNB = 1

        private const val STATE_EOF = 0
        private const val STATE_START_BLOCK = 1
        private const val STATE_NO_RAND_A = 5
        private const val STATE_NO_RAND_B = 6
        private const val STATE_NO_RAND_C = 7

        // Block magic 0x314159265359 ("1AY&SY") as six bytes.
        private const val BLOCK_MAGIC_0 = 0x31
        private const val BLOCK_MAGIC_1 = 0x41
        private const val BLOCK_MAGIC_2 = 0x59
        private const val BLOCK_MAGIC_3 = 0x26
        private const val BLOCK_MAGIC_4 = 0x53
        private const val BLOCK_MAGIC_5 = 0x59

        // End-of-stream magic 0x177245385090.
        private const val EOS_MAGIC_0 = 0x17
        private const val EOS_MAGIC_1 = 0x72
        private const val EOS_MAGIC_2 = 0x45
        private const val EOS_MAGIC_3 = 0x38
        private const val EOS_MAGIC_4 = 0x50
        private const val EOS_MAGIC_5 = 0x90
    }
}
