package com.lensstage.app.domain

enum class FinderMode(val label: String) {
    IMMERSIVE("画框"), MONITOR("监视器"), CLEAN("纯净");
    fun next() = entries[(ordinal + 1) % entries.size]

    // An optical camera detached from the viewer cannot be represented by a head-fixed outline.
    fun effective(framing: FramingMode) =
        if (this == IMMERSIVE && framing == FramingMode.LOCKED) MONITOR else this
}

internal fun finderBounds(focal: Int, scope: Boolean, distance: Float): FrustumDimensions {
    val box = cameraFrustum(focal, distance)
    return if (scope) box.copy(halfHeight = box.halfWidth / SCOPE_ASPECT) else box
}

internal fun controlsInSight(clean: Boolean, pitch: Float?, visible: Boolean): Boolean =
    !clean || pitch == null || !pitch.isFinite() || pitch < if (visible) -5f else -15f
