package dev.holovoice.xr.models

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import dev.holovoice.xr.model.RuntimeStrings

// Self-contained Cloud Crystal light tokens matching the app's HoloVoiceTokens palette
// (duplicated here so the models package screen has no write/compile dependency on partition A).
private val ScreenBg = Color(0xFFF4F8FA)
private val CardSurface = Color(0xF2F9FBFC)
private val CardRim = Color(0xFFDFE7EA)
private val TextPrimary = Color(0xFF20272C)
private val TextSecondary = Color(0xFF475159)
private val TextMetadata = Color(0xFF53606A)
private val PrimaryCta = Color(0xFF24323B)
private val PrimaryCtaContent = Color.White
private val AccentEmerald = Color(0xFF226450)
private val EmeraldContainer = Color(0xFFE5F0EB)
private val DangerRose = Color(0xFF903C3B)
private val DangerContainer = Color(0xFFF7EBE9)
private val TrackColor = Color(0xFFDCE4E8)
private val CheckedBox = Color(0xFF24323B)

/**
 * Public, self-contained model setup screen for partition A's T09 first-run guide and T10
 * settings page to host. The controller-bound overload is the simplest entry point:
 *
 * ```
 * ModelSetupScreen(onClose = { /* navigate back */ })
 * ```
 *
 * The state-driven [ModelSetupScreenContent] is available for hosts that own their own
 * ViewModel/state. All user-facing copy is bilingual via [ModelSetupCopy] (zh/en follows the
 * system locale through [RuntimeStrings.isChinese]).
 *
 * Device verification (download on a fresh-install emulator/headset, screenshots) is tracked
 * as 真机/模拟器待验 in the T23 task; the state machine and extraction are covered by JVM tests.
 */
@Composable
fun ModelSetupScreen(
    modifier: Modifier = Modifier,
    controller: ModelSetupController = rememberModelSetupController(),
    onClose: (() -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    val chinese = RuntimeStrings.isChinese(LocalContext.current)
    ModelSetupScreenContent(
        state = state,
        copy = ModelSetupCopy.forLanguage(chinese),
        onLicenseAcceptedChange = controller::setLicenseAccepted,
        onStart = controller::startAll,
        onRetryArtifact = controller::retryArtifact,
        onRetryAll = controller::retryAll,
        onCancel = controller::cancel,
        onClose = onClose,
        modifier = modifier,
    )
}

@Composable
fun rememberModelSetupController(): ModelSetupController {
    val context = LocalContext.current
    val controller = remember { ModelSetupController(context) }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    return controller
}

@Composable
fun ModelSetupScreenContent(
    state: ModelSetupUiState,
    copy: ModelSetupCopy,
    onLicenseAcceptedChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onRetryArtifact: (String) -> Unit,
    onRetryAll: () -> Unit,
    onCancel: () -> Unit,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ScreenBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = copy.title,
            fontSize = 24.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
        )
        Text(
            text = copy.subtitle,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = TextSecondary,
        )

        InfoCard {
            Text(copy.storageHint, fontSize = 13.sp, lineHeight = 19.sp, color = TextMetadata)
            Spacer(Modifier.height(6.dp))
            Text(copy.advancedHint, fontSize = 13.sp, lineHeight = 19.sp, color = TextMetadata)
        }

        if (state.ready || state.allInstalled) {
            BannerCard(container = EmeraldContainer, accent = AccentEmerald, text = copy.readyBanner)
        } else {
            BannerCard(container = Color(0xFFF4EEE2), accent = Color(0xFF76521B), text = copy.notReadyBanner)
        }

        // License confirmation gate.
        InfoCard {
            Text(copy.licenseTitle, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Spacer(Modifier.height(10.dp))
            state.artifacts.forEach { artifact ->
                LicenseRow(
                    artifact = artifact,
                    copy = copy,
                    chinese = isChineseCopy(copy),
                    onOpenUrl = { url -> openUrl(context, url) },
                )
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            LicenseCheckboxRow(
                checked = state.licenseAccepted,
                label = copy.licenseCheckbox,
                onToggle = { onLicenseAcceptedChange(!state.licenseAccepted) },
            )
        }

        // Per-artifact progress / status.
        state.artifacts.forEach { artifact ->
            ArtifactCard(
                artifact = artifact,
                copy = copy,
                chinese = isChineseCopy(copy),
                onRetry = { onRetryArtifact(artifact.id) },
            )
        }

        if (state.running) {
            ProgressTrack(fraction = state.overallFraction, label = "${copy.percentFormat.format((state.overallFraction * 100).toInt())}")
        }

        // Action row.
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                state.running -> {
                    ActionButton(text = copy.cancel, onClick = onCancel, primary = false, modifier = Modifier.weight(1f))
                }
                state.allInstalled || state.ready -> {
                    if (onClose != null) {
                        ActionButton(text = copy.done, onClick = onClose, primary = true, modifier = Modifier.weight(1f))
                    }
                }
                state.failedCount > 0 -> {
                    ActionButton(
                        text = copy.retryAll,
                        onClick = onRetryAll,
                        primary = true,
                        enabled = state.licenseAccepted,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> {
                    val sizeLabel = copy.sizeFormat.format(ModelCatalog.totalDownloadBytes / (1024.0 * 1024.0))
                    ActionButton(
                        text = copy.startWithSize.format(sizeLabel),
                        onClick = onStart,
                        primary = true,
                        enabled = state.licenseAccepted,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (onClose != null && !state.running && !(state.allInstalled || state.ready)) {
                ActionButton(text = copy.close, onClick = onClose, primary = false, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(CardSurface)
            .border(1.dp, CardRim, RoundedCornerShape(22.dp))
            .padding(18.dp),
    ) {
        content()
    }
}

@Composable
private fun BannerCard(container: Color, accent: Color, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(container)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(10.dp).clip(RoundedCornerShape(999.dp)).background(accent),
        )
        Spacer(Modifier.width(10.dp))
        Text(text = text, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
    }
}

@Composable
private fun LicenseRow(
    artifact: ArtifactSetupState,
    copy: ModelSetupCopy,
    chinese: Boolean,
    onOpenUrl: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "${artifact.title(chinese)} · ${copy.sizeFormat.format(artifact.sizeBytes / (1024.0 * 1024.0))}",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
        )
        Text(
            text = artifact.license(chinese),
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = TextSecondary,
        )
        Text(
            text = "${copy.licenseLinksHint} ${artifact.licenseUrl}",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = Color(0xFF30566B),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onOpenUrl(artifact.licenseUrl) }
                .padding(vertical = 2.dp),
        )
    }
}

@Composable
private fun LicenseCheckboxRow(checked: Boolean, label: String, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightInMinHit()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (checked) CheckedBox else Color.Transparent)
                .border(1.5.dp, if (checked) CheckedBox else TextMetadata, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Text(text = "✓", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(text = label, fontSize = 14.sp, lineHeight = 20.sp, color = TextPrimary)
    }
}

@Composable
private fun ArtifactCard(
    artifact: ArtifactSetupState,
    copy: ModelSetupCopy,
    chinese: Boolean,
    onRetry: () -> Unit,
) {
    val active = artifact.status == ArtifactSetupStatus.DOWNLOADING ||
        artifact.status == ArtifactSetupStatus.VERIFYING ||
        artifact.status == ArtifactSetupStatus.EXTRACTING ||
        artifact.status == ArtifactSetupStatus.INSTALLING
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(CardSurface)
            .border(1.dp, CardRim, RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = artifact.title(chinese),
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
                val statusText = when (artifact.status) {
                    ArtifactSetupStatus.INSTALLED -> copy.installed
                    ArtifactSetupStatus.PENDING -> copy.pending
                    ArtifactSetupStatus.DOWNLOADING -> "${copy.downloading} ${copy.percentFormat.format((artifact.fraction * 100).toInt())}"
                    ArtifactSetupStatus.VERIFYING -> copy.verifying
                    ArtifactSetupStatus.EXTRACTING -> copy.extracting
                    ArtifactSetupStatus.INSTALLING -> copy.installing
                    ArtifactSetupStatus.FAILED -> copy.errorText(artifact.errorId)
                }
                Text(
                    text = statusText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = when (artifact.status) {
                        ArtifactSetupStatus.INSTALLED -> AccentEmerald
                        ArtifactSetupStatus.FAILED -> DangerRose
                        else -> TextMetadata
                    },
                )
            }
            if (artifact.status == ArtifactSetupStatus.FAILED) {
                ActionButton(text = copy.retry, onClick = onRetry, primary = false, modifier = Modifier)
            } else if (artifact.status == ArtifactSetupStatus.INSTALLED) {
                Text(text = "✓", color = AccentEmerald, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (active) {
            Spacer(Modifier.height(10.dp))
            ProgressTrack(fraction = artifact.fraction, label = null)
        }
    }
}

@Composable
private fun ProgressTrack(fraction: Float, label: String?) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(TrackColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(PrimaryCta),
            )
        }
        if (label != null) {
            Spacer(Modifier.height(4.dp))
            Text(label, fontSize = 12.sp, color = TextMetadata)
        }
    }
}

@Composable
private fun ActionButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightInMinHit(),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) PrimaryCta else CardSurface,
            contentColor = if (primary) PrimaryCtaContent else TextPrimary,
        ),
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) PrimaryCtaContent else TextPrimary,
        )
    }
}

private fun Modifier.heightInMinHit(): Modifier = this.then(Modifier.heightIn(min = 56.dp))

private fun isChineseCopy(copy: ModelSetupCopy): Boolean =
    copy.title == ModelSetupCopy.forLanguage(true).title

private fun openUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
