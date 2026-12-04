package dev.holovoice.xr.models

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Per-artifact UI status. */
enum class ArtifactSetupStatus {
    INSTALLED,
    PENDING,
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    INSTALLING,
    FAILED,
}

data class ArtifactSetupState(
    val id: String,
    val titleZh: String,
    val titleEn: String,
    val licenseZh: String,
    val licenseEn: String,
    val licenseUrl: String,
    val sizeBytes: Long,
    val status: ArtifactSetupStatus,
    val fraction: Float = 0f,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val errorId: String? = null,
) {
    fun title(chinese: Boolean): String = if (chinese) titleZh else titleEn
    fun license(chinese: Boolean): String = if (chinese) licenseZh else licenseEn
}

data class ModelSetupUiState(
    val licenseAccepted: Boolean = false,
    val running: Boolean = false,
    val ready: Boolean = false,
    val modelsRootPath: String? = null,
    val artifacts: List<ArtifactSetupState> = emptyList(),
    val globalErrorId: String? = null,
) {
    val installedCount: Int get() = artifacts.count { it.status == ArtifactSetupStatus.INSTALLED }
    val failedCount: Int get() = artifacts.count { it.status == ArtifactSetupStatus.FAILED }
    val pendingCount: Int get() = artifacts.count {
        it.status == ArtifactSetupStatus.PENDING || it.status == ArtifactSetupStatus.FAILED
    }
    val allInstalled: Boolean get() = artifacts.isNotEmpty() && artifacts.all { it.status == ArtifactSetupStatus.INSTALLED }
    val overallFraction: Float
        get() = if (artifacts.isEmpty()) 0f else artifacts.sumOf { it.fraction.toDouble() }.toFloat() / artifacts.size
}

/**
 * App-layer controller for [ModelSetupScreen]. Owns the coroutine scope, license acceptance
 * persistence and the [ModelSetupRunner]. Partition A's T09/T10 wiring hosts this controller
 * (or drives [ModelSetupScreen] with its own state); the public contract is the state flow
 * plus [startAll]/[retryArtifact]/[retryAll]/[cancel]/[refresh]/[close].
 */
class ModelSetupController(
    context: Context,
    private val catalog: List<ModelArtifactSpec> = ModelCatalog.ARTIFACTS,
    private val transport: ModelHttpTransport = OkHttpModelHttpTransport(),
    private val sourceConfig: ModelSourceConfig = ModelSourceConfig.DEFAULT,
) {
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runJob: Job? = null

    private val modelsRoot: File = File(
        appContext.getExternalFilesDir(null) ?: File(appContext.filesDir, ModelCatalog.MODELS_DIR_NAME),
        ModelCatalog.MODELS_DIR_NAME,
    )
    private val runner = ModelSetupRunner(modelsRoot, transport, sourceConfig)

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<ModelSetupUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    private fun buildInitialState(): ModelSetupUiState {
        val licenseAccepted = prefs.getBoolean(KEY_LICENSE_ACCEPTED, false)
        val artifacts = catalog.map { spec ->
            ArtifactSetupState(
                id = spec.id,
                titleZh = spec.group.titleZh,
                titleEn = spec.group.titleEn,
                licenseZh = spec.licenseNameZh,
                licenseEn = spec.licenseNameEn,
                licenseUrl = spec.licenseUrl,
                sizeBytes = spec.expectedSizeBytes,
                status = ArtifactSetupStatus.PENDING,
            )
        }
        return ModelSetupUiState(
            licenseAccepted = licenseAccepted,
            modelsRootPath = modelsRoot.absolutePath,
            artifacts = artifacts,
        )
    }

    /** Re-scans the models directory and refreshes installed/ready state. */
    fun refresh() {
        scope.launch {
            val pack = runCatching { OfflineModelRegistry.inspectDir(modelsRoot) }.getOrNull()
            val installedById = catalog.associateWith { spec -> runCatching { runner.isInstalled(spec) }.getOrDefault(false) }
            _state.update { current ->
                current.copy(
                    ready = pack?.status?.ready ?: false,
                    modelsRootPath = modelsRoot.absolutePath,
                    artifacts = current.artifacts.map { ui ->
                        val spec = catalog.firstOrNull { it.id == ui.id }
                        val installed = spec != null && (installedById[spec] == true)
                        when {
                            installed && ui.status != ArtifactSetupStatus.DOWNLOADING &&
                                ui.status != ArtifactSetupStatus.VERIFYING &&
                                ui.status != ArtifactSetupStatus.EXTRACTING &&
                                ui.status != ArtifactSetupStatus.INSTALLING ->
                                ui.copy(status = ArtifactSetupStatus.INSTALLED, fraction = 1f, errorId = null)
                            ui.status == ArtifactSetupStatus.FAILED && installed ->
                                ui.copy(status = ArtifactSetupStatus.INSTALLED, fraction = 1f, errorId = null)
                            else -> ui
                        }
                    },
                )
            }
        }
    }

    fun setLicenseAccepted(accepted: Boolean) {
        prefs.edit { putBoolean(KEY_LICENSE_ACCEPTED, accepted) }
        _state.update { it.copy(licenseAccepted = accepted) }
    }

    /** Starts installing every not-yet-installed artifact. Requires license acceptance. */
    fun startAll() {
        if (!_state.value.licenseAccepted || _state.value.running) return
        launchRun {
            catalog.forEach { spec ->
                if (runJob?.isActive != true) return@forEach
                if (runner.isInstalled(spec)) {
                    markInstalled(spec.id)
                    return@forEach
                }
                installOne(spec)
            }
            refresh()
        }
    }

    /** Retries a single artifact (used by per-row retry). */
    fun retryArtifact(artifactId: String) {
        if (_state.value.running) return
        val spec = catalog.firstOrNull { it.id == artifactId } ?: return
        launchRun {
            installOne(spec)
            refresh()
        }
    }

    /** Retries all artifacts currently pending/failed. */
    fun retryAll() {
        if (_state.value.running) return
        launchRun {
            catalog.forEach { spec ->
                if (runJob?.isActive != true) return@forEach
                val ui = _state.value.artifacts.firstOrNull { it.id == spec.id }
                if (ui?.status == ArtifactSetupStatus.INSTALLED) return@forEach
                installOne(spec)
            }
            refresh()
        }
    }

    /** Cancels the active run; downloaded parts are kept for resume. */
    fun cancel() {
        runJob?.cancel()
        _state.update { it.copy(running = false) }
    }

    /** Releases the controller scope; call from a Composable DisposableEffect. */
    fun close() {
        runJob?.cancel()
        scope.cancel()
    }

    private fun launchRun(block: suspend CoroutineScope.() -> Unit) {
        _state.update { it.copy(running = true, globalErrorId = null) }
        runJob = scope.launch {
            try {
                block()
            } finally {
                _state.update { it.copy(running = false) }
            }
        }
    }

    private fun installOne(spec: ModelArtifactSpec) {
        updateArtifact(spec.id) { it.copy(status = ArtifactSetupStatus.DOWNLOADING, fraction = 0f, bytesRead = 0L, errorId = null) }
        val listener = object : ModelSetupProgressListener {
            override fun onArtifactPhase(
                specId: String,
                phase: InstallPhase,
                bytesRead: Long,
                totalBytes: Long,
                fraction: Float,
            ) {
                val status = when (phase) {
                    InstallPhase.CHECKING -> ArtifactSetupStatus.PENDING
                    InstallPhase.DOWNLOADING -> ArtifactSetupStatus.DOWNLOADING
                    InstallPhase.VERIFYING -> ArtifactSetupStatus.VERIFYING
                    InstallPhase.EXTRACTING -> ArtifactSetupStatus.EXTRACTING
                    InstallPhase.INSTALLING -> ArtifactSetupStatus.INSTALLING
                    InstallPhase.DONE -> ArtifactSetupStatus.INSTALLED
                    InstallPhase.FAILED -> ArtifactSetupStatus.FAILED
                }
                updateArtifact(specId) {
                    it.copy(
                        status = status,
                        fraction = fraction.coerceIn(0f, 1f),
                        bytesRead = bytesRead,
                        totalBytes = totalBytes,
                        errorId = if (phase == InstallPhase.FAILED) it.errorId else null,
                    )
                }
                if (phase == InstallPhase.DONE) markInstalled(specId)
            }
        }
        try {
            runner.installArtifact(
                spec = spec,
                listener = listener,
                isCancelled = { runJob?.isActive != true },
            )
        } catch (c: ModelSetupCancelledException) {
            updateArtifact(spec.id) { it.copy(status = ArtifactSetupStatus.PENDING, errorId = "cancelled") }
        } catch (e: ModelSetupException) {
            updateArtifact(spec.id) { it.copy(status = ArtifactSetupStatus.FAILED, errorId = e.errorId) }
        } catch (t: Throwable) {
            updateArtifact(spec.id) { it.copy(status = ArtifactSetupStatus.FAILED, errorId = "unknown") }
        }
    }

    private fun markInstalled(id: String) {
        updateArtifact(id) { it.copy(status = ArtifactSetupStatus.INSTALLED, fraction = 1f, errorId = null) }
    }

    private fun updateArtifact(id: String, transform: (ArtifactSetupState) -> ArtifactSetupState) {
        _state.update { current ->
            current.copy(artifacts = current.artifacts.map { if (it.id == id) transform(it) else it })
        }
    }

    private companion object {
        const val PREFS_NAME = "holovoice_model_setup"
        const val KEY_LICENSE_ACCEPTED = "license_accepted_v1"
    }
}
