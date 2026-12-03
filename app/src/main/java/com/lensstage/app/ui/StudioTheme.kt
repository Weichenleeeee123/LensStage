package com.lensstage.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val GlassPanelBrush = Brush.verticalGradient(
    listOf(Color(0xD8152024), Color(0xCC0D1418))
)
internal val GlassBorder = Color(0x40D8F4E8)
internal val GlassSectionBg = Color(0x6E1D2B30)
internal val GlassSectionBorder = Color(0x2AE2F5ED)
internal val GlassTile = Color(0xC22D3D41)
internal val GlassTileBorder = Color(0x28D8F4E8)
internal val GlassMint = Color(0xFFB8EAD4)
internal val GlassInk = Color(0xFF10191C)
internal val GlassPaper = Color(0xFFF1F1E9)
internal val GlassMuted = Color(0xFFB9C7C5)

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
