package com.lensstage.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.domain.SliderMath
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import kotlin.math.abs
import kotlin.math.roundToInt

internal val GlassPanelBrush = Brush.verticalGradient(
    listOf(Color(0xE60B0B0D), Color(0xDA050507))
)
internal val GlassBorder = Color(0x38FFFFFF)
internal val GlassSectionBg = Color(0x8A141417)
internal val GlassSectionBorder = Color(0x1EFFFFFF)
internal val GlassTile = Color(0xCC1F1F24)
internal val GlassTileBorder = Color(0x24FFFFFF)
internal val GlassMint = Color(0xFFF7F7F8)
internal val GlassInk = Color(0xFF09090B)
internal val GlassPaper = Color(0xFFF5F5F7)
internal val GlassMuted = Color(0xFF8E8E93)
internal val GlassOnline = Color(0xFFF5F5F7)
internal val GlassCrimson = Color(0xFFE53935)
internal val GlassAmber = Color(0xFFFFC56D)
internal val GlassCyan = Color(0xFF6CD4FF)

internal val HapticPress: HandControllerHapticType = HandControllerHapticType.Press
internal val HapticStrong: HandControllerHapticType = HandControllerHapticType(level = 200, frequency = 420, duration = 28)
internal val HapticStep: HandControllerHapticType = HandControllerHapticType.Step

internal val MonoNumStyle = TextStyle(fontFeatureSettings = "tnum")

internal fun Modifier.glassPanel(
    radius: Dp = 22.dp,
    borderColor: Color = GlassBorder
): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(GlassPanelBrush)
    .border(1.dp, borderColor, RoundedCornerShape(radius))

internal fun Modifier.glassCard(radius: Dp = 14.dp): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(GlassSectionBg)
    .border(1.dp, GlassSectionBorder, RoundedCornerShape(radius))

/** Shared PICO OS 6 hover highlight + synchronized controller haptic feedback + click handling. */
internal fun Modifier.spatialClickable(
    enabled: Boolean = true,
    hapticType: HandControllerHapticType = HapticPress,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    this
        .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = enabled)
        .controllerHapticFeedback(type = hapticType, interactionSource = interactionSource)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
}

@Composable
internal fun PulsingDot(
    color: Color,
    active: Boolean,
    size: Dp = 10.dp,
    modifier: Modifier = Modifier
) {
    val alpha = if (active) {
        val transition = rememberInfiniteTransition(label = "pulse-dot")
        val animated by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 520, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulse-alpha"
        )
        animated
    } else {
        1f
    }
    Box(
        modifier
            .size(size)
            .alpha(alpha)
            .background(color, CircleShape)
    )
}

@Composable
internal fun StatusPill(
    text: String,
    accent: Color = GlassMint,
    pulsing: Boolean = false,
    modifier: Modifier = Modifier,
    audioLevel: Float? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = 14.sp,
) {
    Row(
        modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xC20D0D10))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (audioLevel != null) {
            val volume by animateFloatAsState(kotlin.math.sqrt(audioLevel.coerceIn(0f, 1f)), tween(110), label = "voice-level")
            Row(Modifier.height(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (gain in listOf(.55f, 1f, .8f, .45f)) {
                    Box(Modifier.width(3.dp).height((3f + 11f * volume * gain).dp).background(accent, CircleShape))
                }
            }
        } else if (pulsing) {
            PulsingDot(accent, active = true, size = 8.dp)
        } else {
            Box(Modifier.size(7.dp).background(accent, CircleShape))
        }
        Text(
            text = text,
            color = accent,
            fontSize = fontSize,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Wide spatial slider built for XR pinch-drag and tap precision.
 * Keeps drag and tap in separate pointerInput modifiers per PICO Spatial gesture guidance.
 */
@Composable
internal fun SpatialSlider(
    label: String,
    valueText: String,
    value: Float,
    min: Float,
    max: Float,
    step: Float = 0f,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onValueChange: (Float, Any?) -> Unit
) {
    val fraction = SliderMath.valueToFraction(value, min, max)
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var dragFraction by remember { mutableFloatStateOf(fraction) }
    var lastHapticVal by remember { mutableFloatStateOf(value) }
    val currentFraction by rememberUpdatedState(fraction)
    val onChangeState by rememberUpdatedState(onValueChange)
    val haptic = LocalHandControllerHaptic.current

    LaunchedEffect(fraction) {
        dragFraction = fraction
    }

    fun emitValue(targetFraction: Float, gesture: Any? = null) {
        val mapped = SliderMath.fractionToValue(targetFraction, min, max, step)
        val stepThreshold = if (step > 0f) step * 0.5f else (max - min) * 0.05f
        if (abs(mapped - lastHapticVal) >= stepThreshold) {
            lastHapticVal = mapped
            runCatching { haptic.feedback(HapticStep, HandController.Right) }
        }
        onChangeState(mapped, gesture)
    }

    Row(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x70121215))
            .border(1.dp, GlassTileBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)
    ) {
        Text(
            label,
            color = GlassMuted,
            fontSize = if (compact) 14.sp else 16.sp,
            modifier = Modifier.width(if (compact) 34.dp else 46.dp),
            maxLines = 1
        )
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .spatialHoverEffect(SpatialHoverStyle.Highlight)
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(min, max, step) {
                    detectTapGestures { offset ->
                        val nextFrac = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                        dragFraction = nextFrac
                        emitValue(nextFrac)
                    }
                }
                .pointerInput(min, max, step) {
                    val store = com.lensstage.app.state.LensStageStore
                    var gesture: Any? = null
                    fun endGesture() {
                        store.commitGestureUndo(gesture)
                        gesture = null
                    }
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                gesture = store.beginGestureUndo()
                                dragFraction = if (trackWidthPx > 1f) (offset.x / trackWidthPx).coerceIn(0f, 1f) else currentFraction
                            },
                            onDragEnd = ::endGesture,
                            onDragCancel = ::endGesture,
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragFraction = (dragFraction + dragAmount / trackWidthPx).coerceIn(0f, 1f)
                                emitValue(dragFraction, gesture)
                            }
                        )
                    } finally { endGesture() }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0x33FFFFFF))
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                        .background(GlassMint)
                )
            }
            Box(
                Modifier
                    .offset {
                        val travel = (trackWidthPx - 20.dp.toPx()).coerceAtLeast(0f)
                        IntOffset((travel * fraction).roundToInt(), 0)
                    }
                    .size(20.dp)
                    .spatialHoverEffect(SpatialHoverStyle.Highlight)
                    .clip(CircleShape)
                    .background(GlassPaper)
                    .border(2.dp, GlassInk, CircleShape)
            )
        }
        Text(
            valueText,
            color = GlassPaper,
            fontSize = if (compact) 14.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = MonoNumStyle,
            maxLines = 1,
            modifier = Modifier.widthIn(min = if (compact) 46.dp else 72.dp)
        )
    }
}
