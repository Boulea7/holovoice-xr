package dev.holovoice.xr.models

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Phases reported by [ModelSetupRunner] while installing one artifact. */
enum class InstallPhase {
    CHECKING,
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    INSTALLING,
    DONE,
    FAILED,
}

interface ModelSetupProgressListener {
    fun onArtifactPhase(
        specId: String,
        phase: InstallPhase,
        bytesRead: Long,
        totalBytes: Long,
        fraction: Float,
    )
}

/** Thrown when the user/caller cancels an install; not a failure to surface as an error. */
class ModelSetupCancelledException : IOException("Model setup cancelled")

/** Stable, localizable failure carrying a machine-readable [errorId]. */
class ModelSetupException(
    val errorId: String,
    message: String,
    cause: Throwable? = null,
    val retryable: Boolean = true,
) : IOException(message, cause)

/**
 * Blocking, testable model provisioning state machine (T23):
 *
 * 1. Skip artifacts whose required entries are already installed (loose files are checksum-checked).
 * 2. Stream the artifact to `<models>/.downloads/<file>.part` with HTTP Range resume when a
 *    partial exists; a server that ignores Range restarts the download.
 * 3. Verify size + SHA-256, then atomically rename to the verified artifact file.
 * 4. Loose files are moved into their canonical path; `tar.bz2` archives are extracted with the
 *    dependency-free [TarArchiveExtractor] and the expected top-level directory is moved into
 *    the models root.
 * 5. Validate every [ModelArtifactSpec.requiredEntries] under the models root.
 *
 * All filesystem/HTTP interactions go through [ModelHttpTransport] and [File], so the whole
 * flow is exercised by JVM unit tests with a fake transport and temporary directories.
 */
class ModelSetupRunner(
    private val modelsRoot: File,
    private val transport: ModelHttpTransport,
    private val sourceConfig: ModelSourceConfig = ModelSourceConfig.DEFAULT,
) {

    private val downloadDir = File(modelsRoot, ModelCatalog.DOWNLOAD_DIR_NAME)
    private val stagingDir = File(modelsRoot, ModelCatalog.STAGING_DIR_NAME)

    /** True when all required entries for [spec] are present and non-empty (loose files hashed). */
    fun isInstalled(spec: ModelArtifactSpec): Boolean {
        val entriesOk = spec.requiredEntries.all { rel ->
            val f = File(modelsRoot, rel)
            f.isFile && f.length() > 0L
        }
        if (!entriesOk) return false
        if (spec.kind == ModelArtifactKind.LOOSE_FILE) {
            val target = File(modelsRoot, spec.installRelativePath)
            return ModelChecksums.verify(target, spec.expectedSizeBytes, spec.sha256) == null
        }
        return true
    }

    /**
     * Installs one artifact. Blocks until done or throws [ModelSetupException] /
     * [ModelSetupCancelledException]. Progress is delivered on the calling thread.
     */
    fun installArtifact(
        spec: ModelArtifactSpec,
        listener: ModelSetupProgressListener? = null,
        isCancelled: () -> Boolean = { false },
    ) {
        if (isInstalled(spec)) {
            listener?.onArtifactPhase(spec.id, InstallPhase.DONE, spec.expectedSizeBytes, spec.expectedSizeBytes, 1f)
            return
        }
        modelsRoot.mkdirs()
        downloadDir.mkdirs()
        stagingDir.mkdirs()

        try {
            val verifiedFile = downloadArtifact(spec, listener, isCancelled)
            listener?.onArtifactPhase(spec.id, InstallPhase.VERIFYING, spec.expectedSizeBytes, spec.expectedSizeBytes, 1f)
            val verifyProblem = ModelChecksums.verify(verifiedFile, spec.expectedSizeBytes, spec.sha256)
            if (verifyProblem != null) {
                runCatching { verifiedFile.delete() }
                throw ModelSetupException("checksum", verifyProblem, retryable = true)
            }

            listener?.onArtifactPhase(spec.id, InstallPhase.EXTRACTING, 0L, spec.expectedSizeBytes, 0f)
            installVerifiedArtifact(spec, verifiedFile, listener, isCancelled)

            if (!isInstalled(spec)) {
                throw ModelSetupException(
                    "install_incomplete",
                    "Required model entries missing after install for ${spec.id}",
                    retryable = true,
                )
            }
            listener?.onArtifactPhase(spec.id, InstallPhase.DONE, spec.expectedSizeBytes, spec.expectedSizeBytes, 1f)
        } catch (c: ModelSetupCancelledException) {
            listener?.onArtifactPhase(spec.id, InstallPhase.FAILED, 0L, spec.expectedSizeBytes, 0f)
            throw c
        } catch (e: ModelSetupException) {
            listener?.onArtifactPhase(spec.id, InstallPhase.FAILED, 0L, spec.expectedSizeBytes, 0f)
            throw e
        } catch (t: Throwable) {
            listener?.onArtifactPhase(spec.id, InstallPhase.FAILED, 0L, spec.expectedSizeBytes, 0f)
            throw ModelSetupException("io", t.message ?: t::class.java.simpleName, t, retryable = true)
        }
    }

    private fun downloadArtifact(
        spec: ModelArtifactSpec,
        listener: ModelSetupProgressListener?,
        isCancelled: () -> Boolean,
    ): File {
        val partFile = File(downloadDir, "${spec.artifactFileName}.part")
        val verifiedFile = File(downloadDir, spec.artifactFileName)

        // A previously completed-but-not-renamed download is still usable after checksum.
        if (verifiedFile.isFile && ModelChecksums.verify(verifiedFile, spec.expectedSizeBytes, spec.sha256) == null) {
            return verifiedFile
        }

        val urls = ModelCatalog.resolveUrls(spec, sourceConfig)
        var lastError: Throwable? = null
        var lastSetupError: ModelSetupException? = null
        for (url in urls) {
            try {
                downloadOneUrl(spec, url, partFile, listener, isCancelled)
                val problem = ModelChecksums.verify(partFile, spec.expectedSizeBytes, spec.sha256)
                if (problem != null) {
                    runCatching { partFile.delete() }
                    throw ModelSetupException("checksum", problem, retryable = true)
                }
                Files.move(partFile.toPath(), verifiedFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                return verifiedFile
            } catch (c: ModelSetupCancelledException) {
                throw c
            } catch (e: ModelSetupException) {
                lastSetupError = e
                lastError = e
                // A bad digest on one mirror may be fixed by the next source.
                if (e.errorId != "checksum") continue
            } catch (t: Throwable) {
                lastError = t
                // Resume from the bytes already written on the next URL attempt.
            }
        }
        throw lastSetupError
            ?: ModelSetupException(
                "network",
                "Download failed for ${spec.id}: ${lastError?.message ?: "no source available"}",
                lastError,
                retryable = true,
            )
    }

    private fun downloadOneUrl(
        spec: ModelArtifactSpec,
        url: String,
        partFile: File,
        listener: ModelSetupProgressListener?,
        isCancelled: () -> Boolean,
    ) {
        val existing = if (partFile.isFile) partFile.length() else 0L
        val response = transport.open(url, rangeStart = if (existing > 0L) existing else null)
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} for $url")
            }
            val resume = resp.isPartialContent && existing > 0L && resp.rangeTotal != null
            val startOffset = if (resume) existing else 0L
            if (!resume && existing > 0L) {
                // Server ignored Range (200): restart the part from zero.
                partFile.delete()
            }
            val totalBytes = when {
                resp.rangeTotal != null -> resp.rangeTotal
                resp.contentLength > 0L -> resp.contentLength + startOffset
                spec.expectedSizeBytes > 0L -> spec.expectedSizeBytes
                else -> -1L
            }
            var bytesWritten = startOffset
            FileOutputStream(partFile, resume).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) throw ModelSetupCancelledException()
                    val read = resp.body.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    bytesWritten += read
                    val fraction = if (totalBytes > 0L) {
                        (bytesWritten.toFloat() / totalBytes).coerceIn(0f, 1f)
                    } else 0f
                    listener?.onArtifactPhase(
                        spec.id, InstallPhase.DOWNLOADING, bytesWritten, totalBytes, fraction,
                    )
                }
                out.flush()
            }
        }
    }

    private fun installVerifiedArtifact(
        spec: ModelArtifactSpec,
        verifiedFile: File,
        listener: ModelSetupProgressListener?,
        isCancelled: () -> Boolean,
    ) {
        when (spec.kind) {
            ModelArtifactKind.LOOSE_FILE -> {
                listener?.onArtifactPhase(spec.id, InstallPhase.INSTALLING, 0L, spec.expectedSizeBytes, 0f)
                val target = File(modelsRoot, spec.installRelativePath)
                target.parentFile?.mkdirs()
                Files.move(verifiedFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            ModelArtifactKind.TAR_BZ2_ARCHIVE -> {
                val stageRoot = File(stagingDir, spec.id)
                stageRoot.deleteRecursively()
                stageRoot.mkdirs()
                var lastEntryBytes = 0L
                verifiedFile.inputStream().use { input ->
                    TarArchiveExtractor.extractTarBz2(input, stageRoot) { name, size ->
                        lastEntryBytes += size
                        if (isCancelled()) throw ModelSetupCancelledException()
                        listener?.onArtifactPhase(
                            spec.id, InstallPhase.EXTRACTING, lastEntryBytes, spec.expectedSizeBytes,
                            (lastEntryBytes.toFloat() / spec.expectedSizeBytes).coerceIn(0f, 0.99f),
                        )
                    }
                }
                val topDir = spec.archiveTopDir
                    ?: throw ModelSetupException("install_incomplete", "Archive spec ${spec.id} lacks archiveTopDir")
                val stagedTop = File(stageRoot, topDir)
                if (!stagedTop.isDirectory) {
                    throw ModelSetupException(
                        "install_incomplete",
                        "Archive for ${spec.id} did not contain top-level directory $topDir",
                    )
                }
                listener?.onArtifactPhase(spec.id, InstallPhase.INSTALLING, spec.expectedSizeBytes, spec.expectedSizeBytes, 0.98f)
                val targetTop = File(modelsRoot, topDir)
                if (targetTop.exists()) targetTop.deleteRecursively()
                Files.move(stagedTop.toPath(), targetTop.toPath(), StandardCopyOption.REPLACE_EXISTING)
                // Keep the downloaded archive? Remove it now that the pack is installed to save UFS.
                runCatching { verifiedFile.delete() }
                runCatching { stageRoot.deleteRecursively() }
            }
        }
    }
}
