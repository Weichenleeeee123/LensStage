package com.lensstage.app.render

import com.lensstage.app.domain.BuildRole
import com.lensstage.app.domain.Model

/**
 * Model-space plaster wash. Sample a shared grey ramp using height and face orientation.
 * The height range belongs to the complete mesh, not each material or construction tier.
 * This keeps adjoining panels continuous and doesn't change outlines or collision meshes.
 */
internal class PlasterRelief(mesh: Model.CodeMesh, role: BuildRole) {
    private val foot: Float
    private val inverseHeight: Float
    private val value = when (role) {
        BuildRole.SHELL -> .60f
        BuildRole.HERO -> 1f
        BuildRole.DRESSING -> .88f
    }

    init {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (part in mesh.parts) {
            for (i in 1 until part.positions.size step 3) {
                low = minOf(low, part.positions[i])
                high = maxOf(high, part.positions[i])
            }
        }
        foot = low
        inverseHeight = if (high - low > .001f) 1f / (high - low) else 0f
    }

    fun coordinate(y: Float, normalY: Float): Float {
        val height = if (inverseHeight == 0f) 1f else ((y - foot) * inverseHeight).coerceIn(0f, 1f)
        val up = normalY.coerceIn(-1f, 1f)
        val face = .81f + .19f * up + .17f * minOf(0f, up)
        return value * face * (.65f + .35f * height)
    }

    companion object {
        const val WIDTH = 64
        // Linear-light diffuse values. Keep some bounce even on the darkest soffits.
        fun ramp() = IntArray(WIDTH) { i ->
            val u = i.toFloat() / (WIDTH - 1)
            val grey = (56 + 199 * u).toInt()
            0xff000000.toInt() or (grey * 0x010101)
        }
    }
}
