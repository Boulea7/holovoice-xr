package dev.holovoice.xr.audio

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.RuntimeStrings

/**
 * Android 16 / PICO OS 6 `FOREGROUND_SERVICE_MICROPHONE` keeper service so real `AudioRecord`
 * capture stays alive reliably across Full Space, Shared Space, and background window focus changes.
 *
 * Declared in `AndroidManifest.xml` as:
 * `<service android:name=".audio.HoloVoiceAudioService" android:exported="false" android:foregroundServiceType="microphone" />`
 */
class HoloVoiceAudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        val label = intent?.getStringExtra(EXTRA_TIER_LABEL).orEmpty()
            .ifBlank { getString(R.string.tier_on_device) }
        val notification = buildNotification(label)
        val started = runCatching {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            true
        }.getOrDefault(false)

        isRunning = started
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            RuntimeStrings.audioChannelName(this),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = RuntimeStrings.audioChannelDescription(this@HoloVoiceAudioService)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(tierLabel: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(RuntimeStrings.audioServiceNotificationText(tierLabel, this))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    companion object {
        private const val CHANNEL_ID = "holovoice_mic_capture"
        private const val NOTIFICATION_ID = 9488
        private const val ACTION_START = "dev.holovoice.xr.audio.ACTION_START"
        private const val ACTION_STOP = "dev.holovoice.xr.audio.ACTION_STOP"
        private const val EXTRA_TIER_LABEL = "tier_label"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context, tierLabel: String = RuntimeStrings.tierLabel(ComputeTier.ON_DEVICE_OFFLINE, context)): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
            val intent = Intent(context, HoloVoiceAudioService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TIER_LABEL, tierLabel)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HoloVoiceAudioService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
            isRunning = false
        }
    }
}
