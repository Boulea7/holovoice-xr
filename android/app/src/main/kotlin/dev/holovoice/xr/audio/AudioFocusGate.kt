package dev.holovoice.xr.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * T14 — requests and observes audio focus for an active HoloVoice capture session so
 * preemption (a call, another recorder/meeting app, system focus loss) reaches the
 * [MicCoexistenceMachine] and the main-chrome mic capsule.
 *
 * HoloVoice is capture-only: it never routes the microphone to the speaker, so the focus request
 * is used as an interruption signal rather than for playback ducking. The actual microphone
 * mutual exclusion remains [HeadsetMicrophone] + [PcmAudioStreamer]; real coexistence with
 * meeting/intercom apps is verified on the headset in T06 (真机待验). Module minSdk is 32, so the
 * API 26 `AudioFocusRequest` path is the only one needed.
 */
class AudioFocusGate {

    private var request: AudioFocusRequest? = null

    /**
     * Requests long-lived speech focus. Returns true when the system granted focus.
     * Callbacks are delivered on the main looper and must be thread-safe (the controller
     * updates a StateFlow).
     */
    fun request(
        context: Context,
        onLossTransient: () -> Unit,
        onLoss: () -> Unit,
        onGain: () -> Unit,
    ): Boolean {
        val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        return runCatching {
            abandon(audioManager)
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> onLoss()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> onLossTransient()
                    AudioManager.AUDIOFOCUS_GAIN -> onGain()
                }
            }
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(listener)
                .build()
            request = focusRequest
            audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
    }

    fun abandon(context: Context) {
        val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return
        abandon(audioManager)
    }

    private fun abandon(audioManager: AudioManager) {
        val current = request ?: return
        runCatching { audioManager.abandonAudioFocusRequest(current) }
        request = null
    }
}
