package com.lensstage.app.domain

import kotlin.math.abs
import kotlin.math.sqrt

/** Closed loft of corresponding planar contours. The first section defines a 2D projection
 * for all cap triangulation, independent of which way the model is facing. */
internal object SectionLoft {
    private operator fun V3.minus(p: V3) = V3(x-p.x, y-p.y, z-p.z)
    private infix fun V3.dot(p: V3) = x*p.x + y*p.y + z*p.z
    private infix fun V3.cross(p: V3) = V3(y*p.z-z*p.y, z*p.x-x*p.z, x*p.y-y*p.x)
    private fun V3.length() = sqrt(this dot this)

    private fun areaVector(ring: List<V3>): V3 {
        val origin = ring.first()
        var sum = V3()
        for (i in 1 until ring.lastIndex) sum += (ring[i]-origin) cross (ring[i+1]-origin)
        return sum
    }

    private fun intersects(a: V3, b: V3, c: V3, d: V3, axis: V3): Boolean {
        fun side(p: V3, q: V3, r: V3) = ((q-p) cross (r-p)) dot axis
        fun onEdge(p: V3, q: V3, r: V3) = abs(side(p,q,r)) < 1e-8f && ((p-r) dot (q-r)) <= 0f
        return (side(a,b,c)*side(a,b,d) < 0f && side(c,d,a)*side(c,d,b) < 0f) ||
            onEdge(a,b,c) || onEdge(a,b,d) || onEdge(c,d,a) || onEdge(c,d,b)
    }

    /** Keep the three supplied hinge points on the mid-plane, even if winding is reversed. */
    fun facet(a: V3, b: V3, c: V3, thickness: Float, line: Int): RawGeometry {
        val normal = (b-a) cross (c-a)
        val area = normal.length()
        if (area < 1e-6f) throw CodeCadException("facet 需要三个不共线的不同顶点", line)
        if (thickness < .0001f) throw CodeCadException("facet 厚度至少 0.0001 米", line)
        val half = normal * (.5f * thickness / area)
        val points = listOf(a,b,c)
        return build(listOf(points.map { it-half }, points.map { it+half }), line)
    }

    private fun centroid(ring: List<V3>): V3 {
        var x = 0f; var y = 0f; var z = 0f
        for (p in ring) { x += p.x; y += p.y; z += p.z }
        val inv = 1f / ring.size
        return V3(x * inv, y * inv, z * inv)
    }

    private fun radiusOf(ring: List<V3>): Float {
        val c = centroid(ring)
        return ring.maxOf { (it - c).length() }
    }

    private fun cleanClosingDuplicate(ring: List<V3>): List<V3> =
        if (ring.size >= 4 && (ring.first() - ring.last()).length() < 1e-4f) ring.dropLast(1) else ring

    fun build(rawSections: List<List<V3>>, line: Int): RawGeometry {
        fun invalid(message: String): Nothing = throw CodeCadException("loft $message", line)
        val sections = rawSections.map(::cleanClosingDuplicate)
        val count = sections.first().size
        val apexFlags = sections.map { radiusOf(it) < 2e-4f }
        if (apexFlags.drop(1).dropLast(1).any { it }) invalid("中间截面退化为一点，无法放样")
        val refIndex = sections.indices.firstOrNull { !apexFlags[it] } ?: invalid("首截面面积为零或顶点顺序错误")
        val area = areaVector(sections[refIndex])
        if (area.length() < 1e-6f) invalid("首截面面积为零或顶点顺序错误")
        val pathDir = centroid(sections.last()) - centroid(sections.first())
        val reverse = (pathDir dot area) < 0f
        val axis = area * ((if (reverse) -1f else 1f) / area.length())
        val rings = if (reverse) sections.map { it.asReversed() } else sections
        val hasApex = apexFlags.first() || apexFlags.last()
        var previous = Float.NEGATIVE_INFINITY
        for ((index, ring) in rings.withIndex()) {
            val label = "第 ${index+1} 个截面"
            if (ring.size != count) invalid("$label 顶点数应为 $count，请让各截面逐点对应")
            val isApex = apexFlags[index]
            val station = axis dot (if (isApex) centroid(ring) else ring.first())
            if (station - previous < 1e-5f) invalid("$label 与前一截面重合或顺序反转")
            previous = station
            if (isApex) continue
            if (ring.any { abs((axis dot it) - station) > 5e-3f }) {
                invalid("$label 不平整或不平行；每圈可固定同一轴的坐标")
            }
            if ((axis dot areaVector(ring)) < 1e-6f) invalid("$label 面积过小或绕序不一致")
            for (i in ring.indices) {
                if ((ring[i]-ring[(i+1)%count]).length() < 1e-5f) invalid("$label 存在重合顶点，无需重复首点")
                for (j in i+2 until count) {
                    if (i == 0 && j == count-1) continue
                    if (intersects(ring[i], ring[i+1], ring[j], ring[(j+1)%count], axis)) invalid("$label 存在自交")
                }
            }
        }
        val refRing = rings[refIndex]
        val edge = refRing[1] - refRing[0]
        val u = edge * (1f / edge.length())
        val v = axis cross u
        fun project(ring: List<V3>) = ring.map { p ->
            val offset = p-ring.first()
            (offset dot u) to (offset dot v)
        }
        val mesh = MeshPrimitives.Builder()
        fun face(a: V3, b: V3, c: V3) {
            val n = (b-a) cross (c-a)
            if (n.length() < 1e-7f) {
                if (hasApex && ((b-a).length() < 1e-4f || (c-b).length() < 1e-4f || (c-a).length() < 1e-4f)) return
                invalid("存在退化三角形，请检查相邻截面的顶点对应和尺寸")
            }
            val un = n * (1f / n.length())
            fun vertex(p: V3) = mesh.vertex(p.x, p.y, p.z, un.x, un.y, un.z)
            mesh.tri(vertex(a), vertex(b), vertex(c))
        }
        fun cap(ring: List<V3>, first: Boolean, isApex: Boolean) {
            if (isApex) return
            for ((a,b,c) in MeshPrimitives.earClipTriangulate(project(ring))) {
                val normal = (ring[b]-ring[a]) cross (ring[c]-ring[a])
                if ((axis dot normal) <= 0) invalid("端面无法三角化，请检查自交或共线点")
                if (first) face(ring[a], ring[c], ring[b]) else face(ring[a], ring[b], ring[c])
            }
        }
        cap(rings.first(), first = true, isApex = apexFlags.first())
        for (k in 0 until rings.lastIndex) {
            val lower = rings[k]
            val upper = rings[k+1]
            val bothRegular = !apexFlags[k] && !apexFlags[k+1]
            for (i in lower.indices) {
                val j = (i+1)%count
                if (bothRegular && ((lower[j]-lower[i]) + (upper[j]-upper[i])).length() < 1e-6f) {
                    invalid("相邻截面折叠，请对齐起点与顶点顺序")
                }
                face(lower[i], lower[j], upper[j])
                face(lower[i], upper[j], upper[i])
            }
        }
        cap(rings.last(), first = false, isApex = apexFlags.last())
        return mesh.build()
    }
}
