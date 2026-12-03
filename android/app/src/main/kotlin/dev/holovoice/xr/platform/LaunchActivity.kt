package dev.holovoice.xr.platform

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import dev.holovoice.xr.R
import dev.holovoice.xr.export.TranscriptDocument
import dev.holovoice.xr.hooks.HoloVoiceOsHooks
import dev.holovoice.xr.model.DisplayMode
import dev.holovoice.xr.spatial.SpatialAnchoringCoordinator
import dev.holovoice.xr.state.HoloVoiceController
import java.lang.ref.WeakReference

/**
 * Spatial Launcher Activity handling:
 * 1. Real Android runtime `ActivityCompat.requestPermissions` for `RECORD_AUDIO` and `CAMERA`
 *    (plus optional PICO spatial permissions) with zero silent demo fallbacks.
 * 2. Deep links (`holovoice://`) and PICO OS 6 App Function intents.
 * 3. Android 13+ `OnBackInvokedCallback` so 6DoF Space Controller Y/B cleanly closes modals instead of exiting.
 */
class LaunchActivity : SpatialLaunchActivity() {

    private var backInvokedCallback: OnBackInvokedCallback? = null
    private var exportTicket: String? = null
    private val saveTranscript = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val name = exportTicket ?: return@registerForActivityResult
        exportTicket = null
        HoloVoiceController.shared.onExportDestination(
            name, result.data?.data, cancelled = result.resultCode == Activity.RESULT_CANCELED,
            approved = result.resultCode == Activity.RESULT_OK,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivityRef = WeakReference(this)
        exportTicket = savedInstanceState?.getString("transcriptPickerTicket")

        registerBackInterception()
        reportCurrentPermissions()
        SpatialAnchoringCoordinator.shared.start(this, HoloVoiceController.shared)
        handleIncomingIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        exportTicket?.let { outState.putString("transcriptPickerTicket", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        activeActivityRef = WeakReference(this)
        reportCurrentPermissions()
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            exportTicket?.let { HoloVoiceController.shared.onExportDestination(it, null, cancelled = true, approved = false) }
            exportTicket = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { cb ->
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
            }
        }
        if (activeActivityRef.get() === this) {
            activeActivityRef = WeakReference(null)
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RUNTIME_PERMISSIONS) {
            reportCurrentPermissions()
            if (permissions.isEmpty() || Manifest.permission.RECORD_AUDIO in permissions) {
                HoloVoiceController.shared.onMicrophonePermissionResult(isGranted(Manifest.permission.RECORD_AUDIO))
            }
            if (grantResults.isEmpty() || grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
                Toast.makeText(this, R.string.perm_access_disabled_hint, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun registerBackInterception() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback {
                val consumed = SpatialAnchoringCoordinator.shared.handleBackDismiss(HoloVoiceController.shared)
                if (!consumed) {
                    finish()
                }
            }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb,
            )
        }
    }

    private fun reportCurrentPermissions() {
        val micGranted = isGranted(Manifest.permission.RECORD_AUDIO)
        val cameraGranted = isGranted(Manifest.permission.CAMERA)
        HoloVoiceController.shared.onPermissionsUpdated(
            micGranted = micGranted,
            cameraGranted = cameraGranted,
        )
        SpatialAnchoringCoordinator.shared.onPermissionsChanged(
            context = this,
            cameraGranted = cameraGranted,
            controller = HoloVoiceController.shared,
        )
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun handleIncomingIntent(intent: Intent?) {
        val controller = HoloVoiceController.shared
        when (val cmd = HoloVoiceOsHooks.resolveIntent(intent)) {
            HoloVoiceOsHooks.Command.OpenSpatialMr -> controller.switchMode(DisplayMode.SPATIAL_MR)
            HoloVoiceOsHooks.Command.OpenGalgame -> controller.switchMode(DisplayMode.GALGAME_VN)
            HoloVoiceOsHooks.Command.OpenTranscript -> controller.switchMode(DisplayMode.FEISHU_CALM)
            HoloVoiceOsHooks.Command.EnrollVoice -> controller.openVoiceprintModal()
            HoloVoiceOsHooks.Command.OpenCompanion -> SpatialAnchoringCoordinator.shared.openCompanionModal(controller)
            is HoloVoiceOsHooks.Command.ConnectDaemon -> {
                controller.openProviderModal()
                controller.updateProviderDraft {
                    it.copy(
                        draftDaemonUrl = cmd.daemonUrl,
                        draftPairingToken = cmd.token ?: it.draftPairingToken,
                    )
                }
            }
            null -> Unit
        }
    }

    companion object {
        private const val REQ_RUNTIME_PERMISSIONS = 9488
        @Volatile
        private var activeActivityRef: WeakReference<LaunchActivity?> = WeakReference(null)

        internal fun chooseExportDestination(document: TranscriptDocument): Boolean {
            val host = foregroundActivity() ?: return false
            if (host.exportTicket != null) return false
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(document.format.mimeType).putExtra(Intent.EXTRA_TITLE, document.name)
            host.exportTicket = document.name
            return try {
                host.saveTranscript.launch(intent)
                true
            } catch (_: RuntimeException) {
                host.exportTicket = null
                false
            }
        }

        fun requestMicrophonePermission(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))

        fun requestCameraPermission(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.CAMERA))

        fun requestAllCorePermissions(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))

        fun openAppSettings() {
            val activity = foregroundActivity() ?: return
            val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
            try {
                activity.startActivity(details)
            } catch (_: ActivityNotFoundException) {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }

        private fun foregroundActivity(): LaunchActivity? =
            activeActivityRef.get()?.takeUnless { it.isFinishing || it.isDestroyed }

        private fun requestPermissions(permissions: Array<String>): Boolean {
            val activity = foregroundActivity() ?: return false
            ActivityCompat.requestPermissions(activity, permissions, REQ_RUNTIME_PERMISSIONS)
            return true
        }
    }
}
