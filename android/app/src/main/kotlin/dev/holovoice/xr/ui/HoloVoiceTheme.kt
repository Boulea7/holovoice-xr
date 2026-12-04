package dev.holovoice.xr.ui

import android.app.UiModeManager
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.colorspace.ColorSpaces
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
    val Window = Color(0xCDE9EFF1)
    val GlassSurface = Color(0xD9F5F8F9)
    val GlassSurfaceElevated = Color(0xF2F9FBFC)
    val GlassModalSurface = Color(0xF4F8FAFA)
    val GlassSurfaceSubtle = Color(0xF2F6F7F8)
    val SlateGlassChip = Color(0xA9DCE4E8)
    val ChipTextLight = Color(0xFF343B42)
    val InputFieldContainer = Color(0xFFF2F4F5)
    val InputPlaceholder = Color(0xFF59646D)
    // QR paper/ink stay neutral Cloud Crystal tones with enough contrast for scanner reliability.
    val QrPaper = Color(0xFFF7FAFC)
    val QrInk = Color(0xFF20272C)
    val PrimaryCtaContainer = Color(0xFF24323B)
    val PrimaryCtaContent = Color.White
    val GlassGalgameArc = Color(0xEBEFF1F3)
    val Separator = Color(0xB9DFE5E8)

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
        // Preserve the speaker's hue while keeping their name legible on the light caption surface.
        val luminance = color.luminance()
        val maxLuminance = 0.16f
        if (luminance <= maxLuminance) return color
        val linear = color.convert(ColorSpaces.LinearSrgb)
        val scale = maxLuminance / luminance
        return linear.copy(red = linear.red * scale, green = linear.green * scale, blue = linear.blue * scale)
            .convert(ColorSpaces.Srgb)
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

@Composable
internal fun highContrastControls(): Boolean {
    if (Build.VERSION.SDK_INT < 34) return false
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(UiModeManager::class.java) } ?: return false
    val contrast = remember(manager) { mutableStateOf(manager.contrast) }
    DisposableEffect(manager) {
        val listener = UiModeManager.ContrastChangeListener { contrast.value = it }
        manager.addContrastChangeListener(context.mainExecutor, listener)
        onDispose { manager.removeContrastChangeListener(listener) }
    }
    return contrast.value >= 0.5f
}

// The window compositor supplies the backdrop. The fill and rim share a fixed upper-left light.
private val surfaceLight = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.46f),
    0.42f to Color.White.copy(alpha = 0.13f),
    0.78f to Color.Transparent,
    1f to Color(0x0F9EBCC6),
)
private val surfaceRim = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.92f),
    0.29f to Color.White.copy(alpha = 0.36f),
    0.65f to Color.Transparent,
    1f to Color.White.copy(alpha = 0.30f),
)

internal fun Modifier.spatialGlass(shape: Shape, base: Color, lift: Dp = 0.dp): Modifier {
    val surface = if (lift > 0.dp) shadow(
        lift, shape, clip = false, ambientColor = Color(0x27445F6B), spotColor = Color(0x35415D69),
    ) else this
    return surface.clip(shape).background(base).background(surfaceLight).border(1.dp, surfaceRim, shape)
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
            .spatialGlass(fieldShape, HoloVoiceTokens.InputFieldContainer),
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
            backgroundColor = Color.Transparent,
            focusedColor = HoloVoiceTokens.SelfSky,
            placeholderColor = HoloVoiceTokens.InputPlaceholder,
            errorColor = HoloVoiceTokens.DangerRose,
        ),
    )
}
