package dev.holovoice.xr.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.LocalContentColor
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.TextFieldDefaults
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import dev.holovoice.xr.R
import dev.holovoice.xr.model.ComputeTier

object HoloVoiceTokens {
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

    // Surfaces retain enough white to keep captions readable against a changing room.
    val Window = Color(0xFAF9FAFB)
    val GlassSurface = Color(0xEDFFFFFF)
    val GlassSurfaceElevated = Color(0xF7FFFFFF)
    val GlassModalSurface = Color(0xFFFCFCFD)
    val GlassSurfaceSubtle = Color(0xF2F6F7F8)
    val SlateGlassChip = Color(0xFFEFF1F2)
    val ChipTextLight = Color(0xFF343B42)
    val InputFieldContainer = Color(0xFFF2F4F5)
    val InputPlaceholder = Color(0xFF59646D)
    val PrimaryCtaContainer = Color(0xFF24323B)
    val PrimaryCtaContent = Color.White
    val GlassGalgameArc = Color(0xEBEFF1F3)
    val GlassBorder = Color(0x262B3740)
    val GlassBorderActive = Color(0x66495761)

    val SelfSky = Color(0xFF30566B)
    val SelfSkyContainer = Color(0xFFE6ECEF)
    val LiveEmerald = Color(0xFF226450)
    val LiveEmeraldContainer = Color(0xFFE5F0EB)
    val SpeakerViolet = Color(0xFF4B5367)
    val SpeakerVioletContainer = Color(0xFFEAECF0)
    val AttentionAmber = Color(0xFF76521B)
    val AttentionAmberContainer = Color(0xFFF4EEE2)
    val DangerRose = Color(0xFF903C3B)
    val DangerRoseContainer = Color(0xFFF7EBE9)

    val TextPrimary = Color(0xFF20272C)
    val TextSecondary = Color(0xFF475159)
    val TextMetadata = Color(0xFF53606A)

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
        val color = runCatching {
            when (cleaned.length) {
                6 -> Color(("FF$cleaned").toLong(16))
                8 -> Color(cleaned.toLong(16))
                else -> fallback
            }
        }.getOrDefault(fallback).copy(alpha = 1f)
        // Legacy speaker profiles may carry pastel colors selected for dark panels.
        return if (color.luminance() <= 0.16f) color
        else Color(color.red * 0.44f, color.green * 0.44f, color.blue * 0.44f)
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

@Composable
fun HoloVoiceTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholderText: String? = null,
    singleLine: Boolean = true,
    secret: Boolean = false,
) {
    val fieldShape = RoundedCornerShape(HoloVoiceTokens.ChipCorner)
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .heightIn(min = HoloVoiceTokens.HitMin)
            .border(1.dp, HoloVoiceTokens.GlassBorderActive.copy(alpha = 0.50f), fieldShape),
        placeholder = placeholderText?.let { label ->
            {
                Text(
                    text = label,
                    style = HoloVoiceTokens.MetadataLabel,
                    color = HoloVoiceTokens.InputPlaceholder,
                    maxLines = 1,
                )
            }
        },
        textStyle = HoloVoiceTokens.TranslationBody.copy(color = HoloVoiceTokens.TextPrimary),
        singleLine = singleLine,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        cornerRadius = HoloVoiceTokens.ChipCorner,
        colors = TextFieldDefaults.textFieldColors(
            textColor = HoloVoiceTokens.TextPrimary,
            backgroundColor = HoloVoiceTokens.InputFieldContainer,
            focusedColor = HoloVoiceTokens.SelfSky,
            placeholderColor = HoloVoiceTokens.InputPlaceholder,
            errorColor = HoloVoiceTokens.DangerRose,
        ),
    )
}
