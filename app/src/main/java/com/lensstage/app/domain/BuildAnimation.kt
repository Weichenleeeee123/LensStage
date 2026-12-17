package com.lensstage.app.domain

internal const val BUILD_LAST_TIER = 6
internal const val MAX_BUILD_BATCHES = 24

data class BuildPlayback(
    val generation: Int,
    val ids: Set<Int>,
    val fullSet: Boolean,
    val elapsed: Float = 0f,
    val staggerOrder: List<Int> = emptyList(),
) {
    val duration: Float get() = when {
        fullSet -> 1.7f
        staggerOrder.size > 1 -> 1.15f + (staggerOrder.size - 1).coerceAtMost(5) * .14f
        else -> 1.2f
    }
}

internal data class BuildGrowth(val scaleY: Float, val scaleXZ: Float, val visible: Boolean) {
    fun offsetY(pivotY: Float) = pivotY * (1f - scaleY)
}

internal fun easeBuild(progress: Float): Float {
    val remaining = 1f - progress.coerceIn(0f, 1f)
    return 1f - remaining * remaining * remaining
}

internal fun buildGrowth(playback: BuildPlayback, role: BuildRole, tier: Int, propIndex: Int = 0): BuildGrowth {
    val (start, end) = when {
        !playback.fullSet && propIndex > 0 -> {
            val s = propIndex.coerceAtMost(5) * .14f
            s to (s + 1.05f).coerceAtMost(playback.duration)
        }
        !playback.fullSet -> 0f to (if (playback.staggerOrder.size > 1) minOf(1.15f, playback.duration) else playback.duration)
        role == BuildRole.SHELL -> 0f to .90f
        role == BuildRole.HERO -> .35f to 1.45f
        else -> 1f to 1.50f
    }
    val duration = end - start
    val delay = if (tier >= BUILD_LAST_TIER) .74f else tier.coerceAtLeast(0) * .098f
    val localStart = start + duration * delay
    val localEnd = if (tier >= BUILD_LAST_TIER) end else (localStart + duration * .49f).coerceAtMost(end)
    val p = easeBuild((playback.elapsed - localStart) / (localEnd - localStart))
    return BuildGrowth(.01f + .99f * p, .88f + .12f * p, playback.elapsed >= localStart)
}

internal fun buildLightGain(playback: BuildPlayback): Float =
    easeBuild((playback.elapsed - 1.1f) / (playback.duration - 1.1f))
