package dev.holovoice.xr.models

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Streaming tar reader/extractor for the sherpa-onnx model archives. Supports the USTAR
 * headers produced by GNU tar and the common GNU long-name (`L`) / PAX (`x`) skip cases
 * used by the upstream release archives. Extraction is path-safe: absolute paths and `..`
 * segments are rejected and every target is normalized under [destDir].
 */
object TarArchiveExtractor {

    private const val HEADER_SIZE = 512
    private const val TYPE_REGULAR = '0'.code
    private const val TYPE_REGULAR_LEGACY = 0
    private const val TYPE_DIRECTORY = '5'.code
    private const val TYPE_GNU_LONGNAME = 'L'.code
    private const val TYPE_PAX_EXTENDED = 'x'.code
    private const val TYPE_PAX_GLOBAL = 'g'.code

    data class ExtractedEntry(val name: String, val file: File, val size: Long)

    /** Extracts a plain (uncompressed) tar stream. */
    fun extractTar(
        input: InputStream,
        destDir: File,
        onEntry: ((name: String, sizeBytes: Long) -> Unit)? = null,
    ): List<ExtractedEntry> {
        destDir.mkdirs()
        val destRoot = destDir.toPath().normalize()
        val extracted = mutableListOf<ExtractedEntry>()
        val header = ByteArray(HEADER_SIZE)
        var pendingLongName: String? = null

        while (true) {
            if (!readFully(input, header)) break
            if (isZeroBlock(header)) break

            val rawName = readString(header, 0, 100)
            val prefix = readString(header, 345, 155)
            var name = pendingLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            pendingLongName = null
            if (name.isEmpty()) name = rawName

            val size = parseOctal(header, 124, 12)
            val typeFlag = header[156].toInt() and 0xFF

            when (typeFlag) {
                TYPE_GNU_LONGNAME -> {
                    val longBytes = readExact(input, size)
                    pendingLongName = String(longBytes, Charsets.UTF_8).trimEnd('\u0000').trim()
                    skipPadding(input, size)
                    continue
                }
                TYPE_PAX_EXTENDED, TYPE_PAX_GLOBAL -> {
                    skipExact(input, size)
                    skipPadding(input, size)
                    continue
                }
                TYPE_DIRECTORY -> {
                    val dir = resolveSafe(destRoot, name)
                    dir.mkdirs()
                    skipPadding(input, size)
                    continue
                }
                TYPE_REGULAR, TYPE_REGULAR_LEGACY -> {
                    val target = resolveSafe(destRoot, name)
                    target.parentFile?.mkdirs()
                    onEntry?.invoke(name, size)
                    val tmp = File(target.parentFile, ".${target.name}.part")
                    tmp.outputStream().use { out ->
                        input.copyTo(out, bufferSize = 64 * 1024, limit = size)
                    }
                    skipPadding(input, size)
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    extracted.add(ExtractedEntry(name, target, size))
                }
                else -> {
                    // Symlinks, hard links, devices, fifos: never materialize special entries.
                    skipExact(input, size)
                    skipPadding(input, size)
                }
            }
        }
        return extracted
    }

    /** Extracts a `.tar.bz2` stream through [BZip2InputStream]. */
    fun extractTarBz2(
        bz2Input: InputStream,
        destDir: File,
        onEntry: ((name: String, sizeBytes: Long) -> Unit)? = null,
    ): List<ExtractedEntry> = BZip2InputStream(bz2Input).use { bz ->
        extractTar(bz, destDir, onEntry)
    }

    private fun resolveSafe(destRoot: java.nio.file.Path, entryName: String): File {
        val normalizedEntry = entryName.replace('\\', '/').trimStart('/')
        if (normalizedEntry.isEmpty()) throw IOException("Empty tar entry name")
        val segments = normalizedEntry.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == ".." }) {
            throw IOException("Unsafe tar path (parent traversal): $entryName")
        }
        val resolved = destRoot.resolve(normalizedEntry).normalize()
        if (!resolved.startsWith(destRoot)) {
            throw IOException("Tar entry escapes destination: $entryName")
        }
        return resolved.toFile()
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read == -1) return offset == 0
            offset += read
        }
        return true
    }

    private fun readExact(input: InputStream, size: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) throw IOException("Truncated tar entry (expected $size bytes)")
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun skipExact(input: InputStream, size: Long) {
        var remaining = size
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) throw IOException("Truncated tar data (expected $size bytes)")
            remaining -= read
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val padding = (HEADER_SIZE - (size % HEADER_SIZE)) % HEADER_SIZE
        if (padding > 0) skipExact(input, padding)
    }

    private fun InputStream.copyTo(out: java.io.OutputStream, bufferSize: Int, limit: Long) {
        val buffer = ByteArray(bufferSize)
        var remaining = limit
        while (remaining > 0) {
            val toRead = minOf(bufferSize.toLong(), remaining).toInt()
            val read = this.read(buffer, 0, toRead)
            if (read == -1) throw IOException("Truncated tar file entry (expected $limit bytes)")
            out.write(buffer, 0, read)
            remaining -= read
        }
        out.flush()
    }

    private fun isZeroBlock(header: ByteArray): Boolean {
        for (b in header) if (b.toInt() != 0) return false
        return true
    }

    private fun readString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(offset + length, bytes.size)
        while (end < limit && bytes[end].toInt() != 0) end++
        return String(bytes, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseOctal(bytes: ByteArray, offset: Int, length: Int): Long {
        var value = 0L
        var seenDigit = false
        val limit = minOf(offset + length, bytes.size)
        for (i in offset until limit) {
            val c = bytes[i].toInt() and 0xFF
            if (c in '0'.code..'7'.code) {
                value = value * 8 + (c - '0'.code)
                seenDigit = true
            } else if (c == 0 || c == ' '.code) {
                if (seenDigit) break
            }
        }
        return if (seenDigit) value else 0L
    }
}
