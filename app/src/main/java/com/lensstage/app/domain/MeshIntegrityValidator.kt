package com.lensstage.app.domain

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal data class Bounds3(val min: V3, val max: V3) {
    val center get() = (min + max) * .5f
    val volume get() = (max.x - min.x).toDouble() * (max.y - min.y) * (max.z - min.z)

    fun union(other: Bounds3) = Bounds3(
        V3(min(min.x, other.min.x), min(min.y, other.min.y), min(min.z, other.min.z)),
        V3(max(max.x, other.max.x), max(max.y, other.max.y), max(max.z, other.max.z))
    )

    fun translated(delta: V3) = Bounds3(min + delta, max + delta)

    private fun gap(a0: Float, a1: Float, b0: Float, b1: Float) = max(0f, max(b0 - a1, a0 - b1))

    fun overlaps(other: Bounds3, margin: Float = 0f) =
        gap(min.x, max.x, other.min.x, other.max.x) <= margin &&
            gap(min.y, max.y, other.min.y, other.max.y) <= margin &&
            gap(min.z, max.z, other.min.z, other.max.z) <= margin

    fun distance(other: Bounds3): Float {
        val dx = gap(min.x, max.x, other.min.x, other.max.x)
        val dy = gap(min.y, max.y, other.min.y, other.max.y)
        val dz = gap(min.z, max.z, other.min.z, other.max.z)
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    class Builder {
        private var minX = Float.POSITIVE_INFINITY
        private var minY = Float.POSITIVE_INFINITY
        private var minZ = Float.POSITIVE_INFINITY
        private var maxX = Float.NEGATIVE_INFINITY
        private var maxY = Float.NEGATIVE_INFINITY
        private var maxZ = Float.NEGATIVE_INFINITY

        fun include(x: Float, y: Float, z: Float) {
            minX = min(minX, x)
            minY = min(minY, y)
            minZ = min(minZ, z)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
            maxZ = max(maxZ, z)
        }

        fun build() = Bounds3(V3(minX, minY, minZ), V3(maxX, maxY, maxZ))
    }
}

internal object MeshIntegrityValidator {
    private const val TOLERANCE = .08f
    private const val GROUND = .15f
    private const val ISOLATION_DISTANCE = .12f

    data class Part(val bounds: Bounds3, val floating: Boolean, val line: Int)

    fun validate(parts: List<Part>) {
        val structural = parts.filterNot { it.floating }
        if (structural.size < 2) return
        val reached = BooleanArray(structural.size)
        val queue = ArrayDeque<Int>()
        for ((i, part) in structural.withIndex()) {
            if (part.bounds.min.y <= GROUND) {
                reached[i] = true
                queue.addLast(i)
            }
        }
        while (queue.isNotEmpty()) {
            val present = structural[queue.removeFirst()].bounds
            for (i in structural.indices) {
                if (!reached[i] && present.overlaps(structural[i].bounds, 2 * TOLERANCE)) {
                    reached[i] = true
                    queue.addLast(i)
                }
            }
        }
        val detached = structural.filterIndexed { i, _ -> !reached[i] }
        if (detached.isEmpty()) return
        val main = structural.filterIndexed { i, _ -> reached[i] }.map { it.bounds }
        val detachedVolume = detached.sumOf { it.bounds.volume }
        val totalVolume = structural.sumOf { it.bounds.volume }
        if (detachedVolume <= totalVolume * .25 &&
            detached.none { part -> main.all { it.distance(part.bounds) > ISOLATION_DISTANCE } }
        ) return
        val range = main.reduceOrNull(Bounds3::union)?.let { "${point(it.min)} … ${point(it.max)}" } ?: "无接地部件"
        val centers = detached.joinToString { point(it.bounds.center) }
        throw CodeCadException(
            "检测到 ${detached.size} 个悬空碎片，中心坐标 $centers。主体包围盒 $range。" +
                "请使用 stack {}、roof(...) 或 lantern(...)，或调整坐标使部件与主体连接。",
            detached.first().line
        )
    }

    private fun point(p: V3) = String.format(Locale.ROOT, "(%.2f, %.2f, %.2f)", p.x, p.y, p.z)
}
