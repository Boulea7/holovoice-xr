package dev.holovoice.xr.platform

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivityRef = WeakReference(this)

        registerBackInterception()
        reportCurrentPermissions()
        SpatialAnchoringCoordinator.shared.start(this, HoloVoiceController.shared)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        activeActivityRef = WeakReference(this)
        reportCurrentPermissions()
    }

    override fun onDestroy() {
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
            if (permissions.contains(Manifest.permission.RECORD_AUDIO)) {
                HoloVoiceController.shared.onMicrophonePermissionResult(isGranted(Manifest.permission.RECORD_AUDIO))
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

        fun requestMicrophonePermission(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))

        fun requestCameraPermission(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.CAMERA))

        fun requestAllCorePermissions(): Boolean =
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))

        private fun requestPermissions(permissions: Array<String>): Boolean {
            val activity = activeActivityRef.get() ?: return false
            if (activity.isFinishing || activity.isDestroyed) return false
            val permission = permissions.singleOrNull()
            val prompts = activity.getSharedPreferences("permission_prompts", MODE_PRIVATE)
            if (permission != null && prompts.getBoolean(permission, false) &&
                !activity.isGranted(permission) && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            ) {
                activity.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", activity.packageName, null)))
                return true
            }
            if (permission != null) prompts.edit().putBoolean(permission, true).apply()
            ActivityCompat.requestPermissions(activity, permissions, REQ_RUNTIME_PERMISSIONS)
            return true
        }
    }
}
