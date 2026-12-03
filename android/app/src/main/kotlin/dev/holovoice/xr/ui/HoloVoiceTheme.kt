package dev.holovoice.xr.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.LocalContentColor
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ComputeTier

/**
 * Calibrated visionOS -> PICO OS 6 Cloud Crystal spatial design tokens:
 * - Single-layer translucent glass surfaces (never opaque #FFFFFF or #000000 slabs)
 * - Minimum >= 60dp interactive hit targets, >= 16dp spacing, >= 24dp destructive separation
 * - Concentric corner radii (outer 28dp -> card 22dp -> pill 16dp)
 * - Calm Medium+ spatial typography (>= 17sp body, >= 14sp metadata)
 */
object HoloVoiceTokens {
    // Ergonomic spatial geometry
    val HitMin = 60.dp
    val GapMin = 16.dp
    val DestructiveGap = 24.dp
    val GlyphSize = 20.dp
    val GlyphSmall = 18.dp
    val GlyphChevron = 22.dp
    val OuterCorner = 28.dp
    val InnerCorner = 22.dp
    val ChipCorner = 16.dp
    val PillCorner = 999.dp

    // Cloud Crystal calibrated glass layers (strictly translucent, zero solid slabs)
    val GlassSurface = Color(0x28121B2E)
    val GlassSurfaceElevated = Color(0x3F17233B)
    val GlassSurfaceSubtle = Color(0x1CFFFFFF)
    val GlassGalgameArc = Color(0x580F172A)
    val GlassBorder = Color(0x38FFFFFF)
    val GlassBorderActive = Color(0x887DD3FC)

    // Semantic accents
    val SelfSky = Color(0xFF38BDF8)
    val SelfSkyContainer = Color(0x3338BDF8)
    val LiveEmerald = Color(0xFF34D399)
    val LiveEmeraldContainer = Color(0x2E34D399)
    val SpeakerViolet = Color(0xFFA78BFA)
    val SpeakerVioletContainer = Color(0x30A78BFA)
    val AttentionAmber = Color(0xFFF59E0B)
    val AttentionAmberContainer = Color(0x33F59E0B)
    val DangerRose = Color(0xFFFB7185)
    val DangerRoseContainer = Color(0x33FB7185)

    // High-contrast readable text on glass
    val TextPrimary = Color(0xFFF4F8FF)
    val TextSecondary = Color(0xFFD0DCF0)
    val TextMetadata = Color(0xFFA8BCD8)

    // Typography: strictly >= 17sp body Medium+ and >= 14sp metadata Medium+
    val TitleSpatial = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    )

    val CaptionFinal = TextStyle(
        fontSize = 19.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Medium,
    )

    val CaptionGalgame = TextStyle(
        fontSize = 21.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Medium,
    )

    val CaptionPartial = TextStyle(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Medium,
        fontStyle = FontStyle.Italic,
    )

    val TranslationBody = TextStyle(
        fontSize = 17.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
    )

    val MetadataLabel = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    )

    val NameplateLabel = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )

    fun parseSpeakerColor(hex: String, fallback: Color = SpeakerViolet): Color {
        val cleaned = hex.trim().removePrefix("#")
        return runCatching {
            when (cleaned.length) {
                6 -> Color(("FF$cleaned").toLong(16))
                8 -> Color(cleaned.toLong(16))
                else -> fallback
            }
        }.getOrDefault(fallback)
    }

    fun tierAccentColor(tier: ComputeTier): Color = when (tier) {
        ComputeTier.ON_DEVICE_OFFLINE -> LiveEmerald
        ComputeTier.MAC_LAN -> SelfSky
        ComputeTier.PHONE_COMPANION -> AttentionAmber
        ComputeTier.CLOUD_REALTIME -> SpeakerViolet
    }

    fun tierContainerColor(tier: ComputeTier): Color = when (tier) {
        ComputeTier.ON_DEVICE_OFFLINE -> LiveEmeraldContainer
        ComputeTier.MAC_LAN -> SelfSkyContainer
        ComputeTier.PHONE_COMPANION -> AttentionAmberContainer
        ComputeTier.CLOUD_REALTIME -> SpeakerVioletContainer
    }

    @StringRes
    fun tierLabelRes(tier: ComputeTier): Int = when (tier) {
        ComputeTier.ON_DEVICE_OFFLINE -> R.string.tier_on_device
        ComputeTier.MAC_LAN -> R.string.tier_mac_lan
        ComputeTier.PHONE_COMPANION -> R.string.tier_phone_companion
        ComputeTier.CLOUD_REALTIME -> R.string.tier_cloud_realtime
    }
}

/**
 * Purposeful PICO 6DoF controller haptic feedback helper (zero hover buzz; triggers only on
 * deliberate lock/enrollment confirmation actions).
 */
class HoloVoiceHaptics(
    private val triggerConfirm: () -> Unit,
) {
    fun confirmAction() = triggerConfirm()
}

@Composable
fun rememberHoloVoiceHaptics(): HoloVoiceHaptics {
    val haptic = LocalHandControllerHaptic.current
    return remember(haptic) {
        HoloVoiceHaptics {
            runCatching {
                haptic.feedback(HandControllerHapticType.Press, HandController.Right)
            }
        }
    }
}

@Composable
fun SpatialGlyph(
    @DrawableRes iconRes: Int,
    contentDescription: String? = null,
    tint: Color = LocalContentColor.current,
    glyphSize: Dp = HoloVoiceTokens.GlyphSize,
) {
    Icon(
        painter = painterResource(iconRes),
        contentDescription = contentDescription,
        modifier = Modifier.size(glyphSize),
        tint = tint,
    )
}
