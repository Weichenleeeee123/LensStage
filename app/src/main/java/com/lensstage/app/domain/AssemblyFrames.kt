package com.lensstage.app.domain

import kotlin.math.sqrt

/** Parent-space placement shared by assemblies, beams and sampled path stations. */
internal object AssemblyFrames {
    private fun length(v: V3) = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)

    fun joint(point: V3, pivot: V3, rotation: V3) =
        Mat4.translate(point.x, point.y, point.z) *
            Mat4.rotateEulerDeg(rotation.x, rotation.y, rotation.z) *
            Mat4.translate(-pivot.x, -pivot.y, -pivot.z)

    /** The local Z axis follows the segment, with local X kept horizontal. */
    fun facing(center: V3, direction: V3): Mat4 {
        val forward = direction * (1f / length(direction))
        val horizontal = sqrt(forward.x * forward.x + forward.z * forward.z)
        val right = if (horizontal == 0f) V3(1f, 0f, 0f)
            else V3(forward.z / horizontal, 0f, -forward.x / horizontal)
        val up = V3(forward.y * right.z, horizontal, -forward.y * right.x)
        return Mat4(floatArrayOf(
            right.x, right.y, right.z, 0f,
            up.x, up.y, up.z, 0f,
            forward.x, forward.y, forward.z, 0f,
            center.x, center.y, center.z, 1f
        ))
    }

    /** Keep the transformed anchor and axis lengths, but shed all parent rotation and shear. */
    fun upright(parent: Mat4, anchor: V3): Mat4 {
        val (x, y, z) = anchor
        fun scale(i: Int) = length(V3(parent.m[i], parent.m[i+1], parent.m[i+2]))
        return Mat4.translate(parent.transformX(x,y,z), parent.transformY(x,y,z), parent.transformZ(x,y,z)) *
            Mat4.scale(scale(0), scale(4), scale(8))
    }

    /** Accumulate lengths in transformed space, so a stretched path still has equal spacing. */
    fun stations(
        parent: Mat4, points: List<V3>, count: Int, closed: Boolean, follow: Boolean, line: Int
    ): List<Mat4> {
        fun worldLength(d: V3): Float {
            fun component(i: Int) = parent.m[i]*d.x + parent.m[i+4]*d.y + parent.m[i+8]*d.z
            return length(V3(component(0), component(1), component(2)))
        }
        val route = if (closed && length(points.first() + points.last() * -1f) > 1e-5f)
            points + points.first() else points
        if (closed && route.size < 4) throw CodeCadException("闭合 path 至少需要三个不同的点", line)
        val distances = DoubleArray(route.size)
        for (i in 1..route.lastIndex) {
            val delta = route[i] + route[i-1] * -1f
            val span = worldLength(delta)
            if (span < 1e-6f || !span.isFinite() || length(delta) < 1e-6f) {
                throw CodeCadException("path 第 ${i} 段过短或无效，请检查相邻点和缩放", line)
            }
            distances[i] = distances[i-1] + span
        }
        var segment = 0
        return List(count) { index ->
            val distance = distances.last() * index / (if (closed) count else count - 1)
            while (segment < route.lastIndex - 1 && distances[segment+1] <= distance) segment++
            val delta = route[segment+1] + route[segment] * -1f
            val t = (distance - distances[segment]) / (distances[segment+1] - distances[segment])
            val p = if (!closed && index == count - 1) route.last() else route[segment] + delta * t.toFloat()
            if (follow) facing(p, delta) else Mat4.translate(p.x, p.y, p.z)
        }
    }
}
