package dev.holovoice.xr.models

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Streaming SHA-256 / size verification for downloaded model artifacts (T23).
 * Digests in [ModelCatalog] are lowercase hex SHA-256 of the exact upstream bytes.
 */
object ModelChecksums {

    private const val BUFFER_SIZE = 64 * 1024

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHexLower()
    }

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    /**
     * Verifies [file] against the expected size (when non-null/positive) and SHA-256
     * (when non-blank). Returns null on success or a human-readable (locale-independent)
     * mismatch reason.
     */
    fun verify(file: File, expectedSizeBytes: Long, expectedSha256: String?): String? {
        if (!file.isFile || file.length() == 0L) {
            return "artifact missing or empty: ${file.name}"
        }
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            return "size mismatch for ${file.name}: expected $expectedSizeBytes bytes, got ${file.length()}"
        }
        val expected = expectedSha256?.trim()?.lowercase()
        if (!expected.isNullOrEmpty()) {
            val actual = runCatching { sha256Hex(file) }.getOrElse {
                return "could not hash ${file.name}: ${it.message ?: it::class.java.simpleName}"
            }
            if (!actual.equals(expected, ignoreCase = true)) {
                return "SHA-256 mismatch for ${file.name}: expected $expected, got $actual"
            }
        }
        return null
    }

    private fun ByteArray.toHexLower(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
