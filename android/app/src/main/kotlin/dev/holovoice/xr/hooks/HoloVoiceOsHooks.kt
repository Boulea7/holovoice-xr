package dev.holovoice.xr.hooks

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.pico.spatial.ui.platform.containers.openStage
import com.pico.spatial.ui.platform.containers.openWindowContainer
import dev.holovoice.xr.MR_FULL_STAGE_ID
import dev.holovoice.xr.TRANSCRIPT_POPOUT_WINDOW_ID

/**
 * Safe PICO OS 6 App Functions, deep links, and multi-window / Full Stage spatial container routing.
 */
object HoloVoiceOsHooks {
    const val ACTION_OPEN_SPATIAL_MR = "dev.holovoice.xr.ACTION_OPEN_SPATIAL_MR"
    const val ACTION_OPEN_GALGAME = "dev.holovoice.xr.ACTION_OPEN_GALGAME"
    const val ACTION_OPEN_TRANSCRIPT = "dev.holovoice.xr.ACTION_OPEN_TRANSCRIPT"
    const val ACTION_ENROLL_VOICE = "dev.holovoice.xr.ACTION_ENROLL_VOICE"
    const val ACTION_OPEN_COMPANION = "dev.holovoice.xr.ACTION_OPEN_COMPANION"

    /**
     * Canonical bilingual privacy policy document (contract A-T10 / D-T07). The source lives in
     * the public MIT repository at `docs/PRIVACY.md`; once the operator publishes the finalized
     * policy at the store-required hosted URL (see store/PRIVACY_HOSTING.md, placeholders in
     * docs/PRIVACY.md), replace this constant with that HTTPS URL (GitHub Pages / own domain).
     * The row only opens the system browser; no account or internal address is involved.
     */
    const val PRIVACY_POLICY_URL =
        "https://github.com/Boulea7/holovoice-xr/blob/main/docs/PRIVACY.md"

    sealed interface Command {
        data object OpenSpatialMr : Command
        data object OpenGalgame : Command
        data object OpenTranscript : Command
        data object EnrollVoice : Command
        data object OpenCompanion : Command
        data class ConnectDaemon(val daemonUrl: String, val token: String? = null) : Command
    }

    fun resolveIntent(intent: Intent?): Command? {
        if (intent == null) return null
        val uri: Uri? = intent.data
        if (uri != null && uri.scheme.equals("holovoice", ignoreCase = true)) {
            return when (uri.host?.lowercase()) {
                "spatial", "mr" -> Command.OpenSpatialMr
                "galgame", "vn" -> Command.OpenGalgame
                "transcript", "feishu" -> Command.OpenTranscript
                "enroll", "voiceprint" -> Command.EnrollVoice
                "companion", "phone" -> Command.OpenCompanion
                "connect" -> {
                    val url = uri.getQueryParameter("url").orEmpty().trim()
                    val token = uri.getQueryParameter("token")?.trim()?.takeIf { it.isNotEmpty() }
                    if (url.isNotEmpty()) Command.ConnectDaemon(url, token) else Command.OpenSpatialMr
                }
                else -> Command.OpenSpatialMr
            }
        }
        return when (intent.action) {
            ACTION_OPEN_SPATIAL_MR -> Command.OpenSpatialMr
            ACTION_OPEN_GALGAME -> Command.OpenGalgame
            ACTION_OPEN_TRANSCRIPT -> Command.OpenTranscript
            ACTION_ENROLL_VOICE -> Command.EnrollVoice
            ACTION_OPEN_COMPANION -> Command.OpenCompanion
            else -> null
        }
    }

    fun openDetachedTranscriptWindow(context: Context): Boolean = runCatching {
        context.openWindowContainer(
            id = TRANSCRIPT_POPOUT_WINDOW_ID,
            tag = "holovoice_transcript_popout",
        )
        true
    }.getOrDefault(false)

    suspend fun openFullMrStage(context: Context): Boolean = runCatching {
        context.openStage(id = MR_FULL_STAGE_ID)
        true
    }.getOrDefault(false)

    /** Opens an external HTTPS page in the system browser; returns false when no handler exists. */
    fun openExternalUrl(context: Context, url: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** Opens the full bilingual privacy policy (contract A-T10). */
    fun openPrivacyPolicy(context: Context): Boolean = openExternalUrl(context, PRIVACY_POLICY_URL)
}
