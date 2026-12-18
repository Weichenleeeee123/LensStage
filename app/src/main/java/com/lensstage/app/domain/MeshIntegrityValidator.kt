package com.lensstage.app.domain

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Bounds3(val min: V3, val max: V3) {
    val center get() = (min + max) * .5f
    val volume get() = (max.x - min.x).toDouble() * (max.y - min.y) * (max.z - min.z)

    fun union(other: Bounds3) = Bounds3(
        V3(min(min.x, other.min.x), min(min.y, other.min.y), min(min.z, other.min.z)),
        V3(max(max.x, other.max.x), max(max.y, other.max.y), max(max.z, other.max.z))
    )

    fun translated(delta: V3) = Bounds3(min + delta, max + delta)

    private fun gap(a0: Float, a1: Float, b0: Float, b1: Float) = max(0f, max(b0 - a1, a0 - b1))

    // A negative margin requires actual penetration on every axis.
    fun overlaps(other: Bounds3, margin: Float = 0f) =
        minOf(max.x, other.max.x) - maxOf(min.x, other.min.x) >= -margin &&
            minOf(max.y, other.max.y) - maxOf(min.y, other.min.y) >= -margin &&
            minOf(max.z, other.max.z) - maxOf(min.z, other.min.z) >= -margin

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
    private const val LEGACY_TOLERANCE = .08f
    private const val LEGACY_GROUND = .15f
    private const val LEGACY_ISOLATION_DISTANCE = .12f
    private const val MAX_GENERATED_GAP = .04f
    private const val STRICT_GROUND = .06f

    data class Part(val bounds: Bounds3, val floating: Boolean, val line: Int)

    fun validate(parts: List<Part>, strict: Boolean = false, groundShift: Float = 0f, deepestLine: Int = 0) {
        val structural = parts.filterNot { it.floating }
        if (structural.isEmpty()) return
        val ground = if (strict) STRICT_GROUND else LEGACY_GROUND
        if (structural.size == 1) {
            val single = structural[0]
            if (strict && single.bounds.min.y > ground) {
                throw CodeCadException(
                    "检测到 1 个悬空碎片（第${single.line}行），中心坐标 ${point(single.bounds.center)}，主体包围盒 无接地部件。" +
                        "请将主构件落地于 y=0（底部 <= 0.06m）或用 rod/beam/stack {} 连接。",
                    single.line
                )
            }
            return
        }
        val reached = BooleanArray(structural.size)
        val queue = ArrayDeque<Int>()
        for ((i, part) in structural.withIndex()) {
            if (part.bounds.min.y <= ground) {
                reached[i] = true
                queue.addLast(i)
            }
        }
        while (queue.isNotEmpty()) {
            val present = structural[queue.removeFirst()].bounds
            for (i in structural.indices) {
                if (reached[i]) continue
                val next = structural[i].bounds
                val connected = if (strict) present.distance(next) <= MAX_GENERATED_GAP + 1e-6f
                    else present.overlaps(next, 2f * LEGACY_TOLERANCE)
                if (connected) {
                    reached[i] = true
                    queue.addLast(i)
                }
            }
        }
        val detached = structural.filterIndexed { i, _ -> !reached[i] }
        if (detached.isEmpty()) {
            if (strict) checkCollapsedStack(structural)
            return
        }
        val main = structural.filterIndexed { i, _ -> reached[i] }.map { it.bounds }
        if (!strict) {
            val isolated = detached.filter { part -> main.isEmpty() || main.all { it.distance(part.bounds) > LEGACY_ISOLATION_DISTANCE } }
            val detachedVolume = detached.sumOf { it.bounds.volume }
            val totalVolume = structural.sumOf { it.bounds.volume }
            if (detachedVolume <= totalVolume * .25 && isolated.isEmpty()) return
        }
        val range = main.reduceOrNull(Bounds3::union)?.let { "${point(it.min)} … ${point(it.max)}" } ?: "无接地部件"
        val centers = detached.joinToString { point(it.bounds.center) }
        val details = if (strict) {
            "（" + detached.take(4).joinToString("; ") { part ->
                val minGap = main.minOfOrNull { it.distance(part.bounds) } ?: part.bounds.min.y
                val nearest = main.minByOrNull { it.distance(part.bounds) }
                val dx = if (nearest != null) max(0f, max(nearest.min.x - part.bounds.max.x, part.bounds.min.x - nearest.max.x)) else 0f
                val dy = if (nearest != null) max(0f, max(nearest.min.y - part.bounds.max.y, part.bounds.min.y - nearest.max.y)) else 0f
                val dz = if (nearest != null) max(0f, max(nearest.min.z - part.bounds.max.z, part.bounds.min.z - nearest.max.z)) else 0f
                val deltaHint = when {
                    nearest == null -> "→全体未接地，外包 grounded { ... } 或将底部 y 下移${fmt(part.bounds.min.y)}m 至 y=0"
                    dx > .04f || dz > .04f ->
                        "，与最近主体(${point(nearest.min)}…${point(nearest.max)})存在水平脱节(dx=${fmt(dx)}m,dy=${fmt(dy)}m,dz=${fmt(dz)}m)→移向${point(nearest.center)}或用 rod/beam 连回立柱/主梁，或删去多余悬空小件"
                    part.bounds.min.y > nearest.max.y + .001f ->
                        "，高出最近主体顶y=${fmt(nearest.max.y)}→y下移约${fmt(part.bounds.min.y - nearest.max.y + .02f)}m"
                    part.bounds.max.y < nearest.min.y - .001f ->
                        "，低于最近主体底y=${fmt(nearest.min.y)}→y上移约${fmt(nearest.min.y - part.bounds.max.y + .02f)}m"
                    else ->
                        "→向(${fmt(nearest.center.x)},${fmt(nearest.center.y)},${fmt(nearest.center.z)})靠拢约${fmt(minGap + .02f)}m"
                }
                "第${part.line}行(底y=${fmt(part.bounds.min.y)})距主体=${fmt(minGap)}m$deltaHint"
            } + "，间距须 <= 0.04m）"
        } else ""
        val hint = if (strict) {
            "请使用 rod/beam 或 stack {} 连接，或调整 translate/at 坐标使部件咬合支撑面（间距 <= 0.04m）。"
        } else {
            "请使用 stack {}、roof(...) 或 lantern(...)，或调整坐标使部件与主体连接。"
        }
        val shiftNote = if (strict && groundShift > .05f && deepestLine > 0) {
            " 注意：第${deepestLine}行构件原始底面在 y=-${fmt(groundShift)}m，系统自动整体上移了 +${fmt(groundShift)}m！" +
                "这通常是因为该行 box/cylinder/frustum 误把底面 y 写成了中心 y，请将第${deepestLine}行 y 改为 baseY + h/2（不要只下调上方横梁/屋顶）。"
        } else ""
        throw CodeCadException(
            "检测到 ${detached.size} 个悬空碎片$details，中心坐标 $centers。主体包围盒 $range。$hint$shiftNote",
            detached.first().line
        )
    }

    private fun checkCollapsedStack(structural: List<Part>) {
        if (structural.size < 3) return
        fun intersectionVolume(a: Bounds3, b: Bounds3): Double {
            val dx = (min(a.max.x, b.max.x) - max(a.min.x, b.min.x)).coerceAtLeast(0f)
            val dy = (min(a.max.y, b.max.y) - max(a.min.y, b.min.y)).coerceAtLeast(0f)
            val dz = (min(a.max.z, b.max.z) - max(a.min.z, b.min.z)).coerceAtLeast(0f)
            return dx.toDouble() * dy * dz
        }
        val anchors = structural.filter { it.bounds.min.y <= STRICT_GROUND && (it.bounds.max.y - it.bounds.min.y) >= .25f && it.bounds.volume > .0005 }
        for (outer in anchors) {
            val swallowed = structural.filter { inner ->
                inner.line != outer.line &&
                    inner.bounds.volume > .0005 &&
                    abs(inner.bounds.center.y - outer.bounds.center.y) <= .04f &&
                    hypot(inner.bounds.center.x - outer.bounds.center.x, inner.bounds.center.z - outer.bounds.center.z) <= .08f &&
                    intersectionVolume(inner.bounds, outer.bounds) >= inner.bounds.volume * .85
            }
            val distinctLines = swallowed.map { it.line }.distinct().sorted()
            if (distinctLines.size >= 2) {
                throw CodeCadException(
                    "检测到第 ${distinctLines.joinToString("、")} 行构件在 y=0 原点高度重叠吞没（疑似漏写 stack(0.02) 或 translate(x, baseY + h/2, z)）。请用 stack(0.02) { ... } 垂直堆叠各层，或显式 translate 分开各构件高度。",
                    distinctLines.first(),
                )
            }
        }
    }

    private fun fmt(v: Float) = String.format(Locale.ROOT, "%.3f", v)
    private fun point(p: V3) = String.format(Locale.ROOT, "(%.2f, %.2f, %.2f)", p.x, p.y, p.z)
}
