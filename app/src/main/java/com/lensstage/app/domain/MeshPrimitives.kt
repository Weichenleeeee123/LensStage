package com.lensstage.app.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class RawGeometry(
    val positions: FloatArray,
    val normals: FloatArray,
    val indices: IntArray
)

/** Column-major 4x4 affine matrix with inverse-transpose 3x3 normal transformation. */
internal class Mat4(val m: FloatArray) {
    operator fun times(o: Mat4): Mat4 {
        val out = FloatArray(16)
        val a = m
        val b = o.m
        for (c in 0..3) {
            val b0 = b[c * 4]
            val b1 = b[c * 4 + 1]
            val b2 = b[c * 4 + 2]
            val b3 = b[c * 4 + 3]
            for (r in 0..3) {
                out[c * 4 + r] = a[r] * b0 + a[4 + r] * b1 + a[8 + r] * b2 + a[12 + r] * b3
            }
        }
        return Mat4(out)
    }

    fun det3x3(): Float {
        val a00 = m[0]; val a10 = m[1]; val a20 = m[2]
        val a01 = m[4]; val a11 = m[5]; val a21 = m[6]
        val a02 = m[8]; val a12 = m[9]; val a22 = m[10]
        return a00 * (a11 * a22 - a12 * a21) -
            a01 * (a10 * a22 - a12 * a20) +
            a02 * (a10 * a21 - a11 * a20)
    }

    fun inverseTranspose3x3(): FloatArray {
        val a00 = m[0]; val a10 = m[1]; val a20 = m[2]
        val a01 = m[4]; val a11 = m[5]; val a21 = m[6]
        val a02 = m[8]; val a12 = m[9]; val a22 = m[10]
        val c00 = a11 * a22 - a12 * a21
        val c10 = -(a01 * a22 - a02 * a21)
        val c20 = a01 * a12 - a02 * a11
        val c01 = -(a10 * a22 - a12 * a20)
        val c11 = a00 * a22 - a02 * a20
        val c21 = -(a00 * a12 - a02 * a10)
        val c02 = a10 * a21 - a11 * a20
        val c12 = -(a00 * a21 - a01 * a20)
        val c22 = a00 * a11 - a01 * a10
        val det = a00 * c00 + a01 * c01 + a02 * c02
        if (abs(det) < 1e-12f) {
            return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        }
        val inv = 1f / det
        // Return row-wise transpose of inverse directly as 3x3 for normal vector multiply
        return floatArrayOf(
            c00 * inv, c01 * inv, c02 * inv,
            c10 * inv, c11 * inv, c12 * inv,
            c20 * inv, c21 * inv, c22 * inv
        )
    }

    fun transformX(x: Float, y: Float, z: Float) = m[0] * x + m[4] * y + m[8] * z + m[12]
    fun transformY(x: Float, y: Float, z: Float) = m[1] * x + m[5] * y + m[9] * z + m[13]
    fun transformZ(x: Float, y: Float, z: Float) = m[2] * x + m[6] * y + m[10] * z + m[14]

    companion object {
        fun identity() = Mat4(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f
            )
        )

        fun translate(x: Float, y: Float, z: Float) = Mat4(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                x, y, z, 1f
            )
        )

        fun scale(sx: Float, sy: Float, sz: Float) = Mat4(
            floatArrayOf(
                sx, 0f, 0f, 0f,
                0f, sy, 0f, 0f,
                0f, 0f, sz, 0f,
                0f, 0f, 0f, 1f
            )
        )

        fun rotateEulerDeg(rx: Float, ry: Float, rz: Float): Mat4 {
            val px = radians(rx)
            val py = radians(ry)
            val pz = radians(rz)
            val cx = cos(px); val sx = sin(px)
            val cy = cos(py); val sy = sin(py)
            val cz = cos(pz); val sz = sin(pz)
            val mRx = Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, cx, sx, 0f, 0f, -sx, cx, 0f, 0f, 0f, 0f, 1f))
            val mRy = Mat4(floatArrayOf(cy, 0f, -sy, 0f, 0f, 1f, 0f, 0f, sy, 0f, cy, 0f, 0f, 0f, 0f, 1f))
            val mRz = Mat4(floatArrayOf(cz, sz, 0f, 0f, -sz, cz, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
            return mRy * mRx * mRz
        }
    }
}

/** Pure-Kotlin parametric & freeform 3D mesh generators + Ear-Clipping / Bishop Frame sweep. */
internal object MeshPrimitives {
    private class Builder {
        val pos = mutableListOf<Float>()
        val norm = mutableListOf<Float>()
        val idx = mutableListOf<Int>()

        fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float): Int {
            val index = pos.size / 3
            pos.add(x); pos.add(y); pos.add(z)
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
            norm.add(nx / len); norm.add(ny / len); norm.add(nz / len)
            return index
        }

        fun tri(a: Int, b: Int, c: Int) {
            idx.add(a); idx.add(b); idx.add(c)
        }

        fun quad(a: Int, b: Int, c: Int, d: Int) {
            tri(a, b, c)
            tri(a, c, d)
        }

        fun build() = RawGeometry(pos.toFloatArray(), norm.toFloatArray(), idx.toIntArray())
    }

    fun box(w: Float, h: Float, d: Float) = slab(-w/2, w/2, -h/2, h/2, d)

    private fun slab(
        x0: Float, x1: Float, y0: Float, y1: Float, depth: Float,
        left: Boolean = true, right: Boolean = true, bottom: Boolean = true, top: Boolean = true
    ): RawGeometry {
        val hz = depth * .5f
        val b = Builder()
        fun face(
            p0: Triple<Float, Float, Float>, p1: Triple<Float, Float, Float>,
            p2: Triple<Float, Float, Float>, p3: Triple<Float, Float, Float>,
            nx: Float, ny: Float, nz: Float
        ) {
            val i0 = b.vertex(p0.first, p0.second, p0.third, nx, ny, nz)
            val i1 = b.vertex(p1.first, p1.second, p1.third, nx, ny, nz)
            val i2 = b.vertex(p2.first, p2.second, p2.third, nx, ny, nz)
            val i3 = b.vertex(p3.first, p3.second, p3.third, nx, ny, nz)
            b.quad(i0, i1, i2, i3)
        }
        face(Triple(x0, y0, hz), Triple(x1, y0, hz), Triple(x1, y1, hz), Triple(x0, y1, hz), 0f, 0f, 1f)
        face(Triple(x1, y0, -hz), Triple(x0, y0, -hz), Triple(x0, y1, -hz), Triple(x1, y1, -hz), 0f, 0f, -1f)
        if (right) face(Triple(x1, y0, hz), Triple(x1, y0, -hz), Triple(x1, y1, -hz), Triple(x1, y1, hz), 1f, 0f, 0f)
        if (left) face(Triple(x0, y0, -hz), Triple(x0, y0, hz), Triple(x0, y1, hz), Triple(x0, y1, -hz), -1f, 0f, 0f)
        if (top) face(Triple(x0, y1, hz), Triple(x1, y1, hz), Triple(x1, y1, -hz), Triple(x0, y1, -hz), 0f, 1f, 0f)
        if (bottom) face(Triple(x0, y0, -hz), Triple(x1, y0, -hz), Triple(x1, y0, hz), Triple(x0, y0, hz), 0f, -1f, 0f)
        return b.build()
    }

    data class Opening(val left: Float, val right: Float, val bottom: Float, val top: Float)

    /** A shared cut grid keeps adjoining edges identical. Emit only exterior faces and keep
     * separate collision bounds for solid cells so actors can pass through a door. */
    fun panel(width: Float, height: Float, depth: Float, openings: List<Opening>): Sequence<RawGeometry> = sequence {
        val xs = (listOf(-width/2, width/2) + openings.flatMap { listOf(it.left, it.right) }).distinct().sorted()
        val ys = (listOf(0f, height) + openings.flatMap { listOf(it.bottom, it.top) }).distinct().sorted()
        val cells = Array(xs.lastIndex) { BooleanArray(ys.lastIndex) { true } }
        for (hole in openings) {
            val rows = ys.indexOf(hole.bottom) until ys.indexOf(hole.top)
            for (x in xs.indexOf(hole.left) until xs.indexOf(hole.right)) {
                for (y in rows) cells[x][y] = false
            }
        }
        fun solid(x: Int, y: Int) = cells.getOrNull(x)?.getOrNull(y) == true
        for (x in cells.indices) for (y in cells[x].indices) {
            if (cells[x][y]) yield(slab(
                xs[x], xs[x+1], ys[y], ys[y+1], depth,
                left = !solid(x-1, y), right = !solid(x+1, y),
                bottom = !solid(x, y-1), top = !solid(x, y+1)
            ))
        }
    }

    fun cylinder(rBottom: Float, rTop: Float, h: Float, segs: Int = 24): RawGeometry {
        val n = segs.coerceIn(6, 64)
        val hy = h * 0.5f
        val dr = rBottom - rTop
        val b = Builder()
        val ring = mutableListOf<Pair<Int, Int>>()
        for (i in 0..n) {
            val u = (2.0 * PI * i / n).toFloat()
            val c = cos(u); val s = -sin(u)
            val vb = b.vertex(rBottom * c, -hy, rBottom * s, c * h, dr, s * h)
            val vt = b.vertex(rTop * c, hy, rTop * s, c * h, dr, s * h)
            ring.add(vb to vt)
        }
        for (i in 0 until n) {
            val (b0, t0) = ring[i]
            val (b1, t1) = ring[i + 1]
            b.quad(b0, b1, t1, t0)
        }
        if (rTop > 1e-4f) {
            val center = b.vertex(0f, hy, 0f, 0f, 1f, 0f)
            val cap = (0..n).map { i ->
                val u = (2.0 * PI * i / n).toFloat()
                b.vertex(rTop * cos(u), hy, -rTop * sin(u), 0f, 1f, 0f)
            }
            for (i in 0 until n) b.tri(center, cap[i], cap[i + 1])
        }
        if (rBottom > 1e-4f) {
            val center = b.vertex(0f, -hy, 0f, 0f, -1f, 0f)
            val cap = (0..n).map { i ->
                val u = (2.0 * PI * i / n).toFloat()
                b.vertex(rBottom * cos(u), -hy, -rBottom * sin(u), 0f, -1f, 0f)
            }
            for (i in 0 until n) b.tri(center, cap[i + 1], cap[i])
        }
        return b.build()
    }

    fun cone(r: Float, h: Float, segs: Int = 24): RawGeometry = cylinder(r, 0f, h, segs)

    fun sphere(r: Float, segs: Int = 20): RawGeometry {
        val cols = segs.coerceIn(8, 48)
        val rows = (cols / 2).coerceIn(6, 24)
        val b = Builder()
        val grid = Array(rows + 1) { row ->
            val phi = (PI * row / rows).toFloat()
            val sp = sin(phi); val cp = cos(phi)
            IntArray(cols + 1) { col ->
                val theta = (2.0 * PI * col / cols).toFloat()
                val nx = sp * cos(theta)
                val ny = cp
                val nz = -sp * sin(theta)
                b.vertex(r * nx, r * ny, r * nz, nx, ny, nz)
            }
        }
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val a = grid[row][col]
                val c = grid[row][col + 1]
                val d = grid[row + 1][col + 1]
                val bIdx = grid[row + 1][col]
                if (row != 0) b.tri(a, bIdx, c)
                if (row != rows - 1) b.tri(c, bIdx, d)
            }
        }
        return b.build()
    }

    fun torus(majorR: Float, minorR: Float, segs: Int = 28): RawGeometry {
        val majorN = segs.coerceIn(8, 64)
        val minorN = (majorN / 2).coerceIn(8, 32)
        val b = Builder()
        val grid = Array(majorN + 1) { i ->
            val u = (2.0 * PI * i / majorN).toFloat()
            val cu = cos(u); val su = -sin(u)
            IntArray(minorN + 1) { j ->
                val v = (2.0 * PI * j / minorN).toFloat()
                val cv = cos(v); val sv = sin(v)
                val nx = cu * cv
                val ny = sv
                val nz = su * cv
                val rad = majorR + minorR * cv
                b.vertex(cu * rad, minorR * sv, su * rad, nx, ny, nz)
            }
        }
        for (i in 0 until majorN) {
            for (j in 0 until minorN) {
                val a = grid[i][j]
                val bIdx = grid[i + 1][j]
                val c = grid[i + 1][j + 1]
                val d = grid[i][j + 1]
                b.quad(a, bIdx, c, d)
            }
        }
        return b.build()
    }

    /** Extrudes an arbitrary simple 2D polygon (convex or concave) symmetrically along Z [-depth/2, +depth/2]. */
    fun extrude(polygon2D: List<Pair<Float, Float>>, depth: Float): RawGeometry {
        val cleaned = mutableListOf<Pair<Float, Float>>()
        for (p in polygon2D) {
            if (cleaned.isEmpty() || abs(cleaned.last().first - p.first) + abs(cleaned.last().second - p.second) > 1e-5f) {
                cleaned.add(p)
            }
        }
        if (cleaned.size >= 2 &&
            abs(cleaned.first().first - cleaned.last().first) + abs(cleaned.first().second - cleaned.last().second) < 1e-5f
        ) {
            cleaned.removeAt(cleaned.lastIndex)
        }
        if (cleaned.size < 3) throw CodeCadException("extrude 多边形至少需要 3 个不重合顶点")

        // Normalize to CCW winding via signed area
        var area = 0f
        for (i in cleaned.indices) {
            val a = cleaned[i]
            val c = cleaned[(i + 1) % cleaned.size]
            area += a.first * c.second - c.first * a.second
        }
        if (abs(area) < 1e-6f) throw CodeCadException("extrude 多边形面积不能为 0")
        val poly = if (area > 0f) cleaned else cleaned.reversed()

        val triangles = earClipTriangulate(poly)
        val hz = depth * 0.5f
        val b = Builder()

        // Front cap (+Z)
        val frontVerts = poly.map { (x, y) -> b.vertex(x, y, hz, 0f, 0f, 1f) }
        for (t in triangles) b.tri(frontVerts[t.first], frontVerts[t.second], frontVerts[t.third])

        // Back cap (-Z)
        val backVerts = poly.map { (x, y) -> b.vertex(x, y, -hz, 0f, 0f, -1f) }
        for (t in triangles) b.tri(backVerts[t.first], backVerts[t.third], backVerts[t.second])

        // Hard-edged side walls (CCW outer normal in XY is (dy, -dx))
        for (i in poly.indices) {
            val p0 = poly[i]
            val p1 = poly[(i + 1) % poly.size]
            val dx = p1.first - p0.first
            val dy = p1.second - p0.second
            val nx = dy
            val ny = -dx
            val f0 = b.vertex(p0.first, p0.second, hz, nx, ny, 0f)
            val b0 = b.vertex(p0.first, p0.second, -hz, nx, ny, 0f)
            val b1 = b.vertex(p1.first, p1.second, -hz, nx, ny, 0f)
            val f1 = b.vertex(p1.first, p1.second, hz, nx, ny, 0f)
            b.quad(f0, b0, b1, f1)
        }
        return b.build()
    }

    private fun cross2D(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    private fun pointInTri(
        px: Float, py: Float,
        ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float
    ): Boolean {
        val c1 = cross2D(ax, ay, bx, by, px, py)
        val c2 = cross2D(bx, by, cx, cy, px, py)
        val c3 = cross2D(cx, cy, ax, ay, px, py)
        return c1 >= -1e-6f && c2 >= -1e-6f && c3 >= -1e-6f
    }

    internal fun earClipTriangulate(poly: List<Pair<Float, Float>>): List<Triple<Int, Int, Int>> {
        val indices = poly.indices.toMutableList()
        val result = mutableListOf<Triple<Int, Int, Int>>()
        var guard = poly.size * poly.size + 16
        while (indices.size > 3 && --guard > 0) {
            var clipped = false
            val n = indices.size
            for (k in 0 until n) {
                val iPrev = indices[(k + n - 1) % n]
                val iCurr = indices[k]
                val iNext = indices[(k + 1) % n]
                val a = poly[iPrev]; val b = poly[iCurr]; val c = poly[iNext]
                if (cross2D(a.first, a.second, b.first, b.second, c.first, c.second) <= 1e-6f) continue
                var containsOther = false
                for (m in 0 until n) {
                    val idx = indices[m]
                    if (idx == iPrev || idx == iCurr || idx == iNext) continue
                    val p = poly[idx]
                    if (pointInTri(p.first, p.second, a.first, a.second, b.first, b.second, c.first, c.second)) {
                        containsOther = true
                        break
                    }
                }
                if (!containsOther) {
                    result.add(Triple(iPrev, iCurr, iNext))
                    indices.removeAt(k)
                    clipped = true
                    break
                }
            }
            if (!clipped) break
        }
        if (indices.size == 3) {
            result.add(Triple(indices[0], indices[1], indices[2]))
        } else if (indices.size > 3) {
            // Fallback fan for nearly-collinear degenerate polygons
            for (k in 1 until indices.lastIndex) {
                result.add(Triple(indices[0], indices[k], indices[k + 1]))
            }
        }
        return result
    }

    /** Revolves a 2D (r, y) profile 360 degrees around +Y axis with smooth outward normals. */
    fun lathe(profile2D: List<Pair<Float, Float>>, segments: Int = 24): RawGeometry {
        if (profile2D.size < 2) throw CodeCadException("lathe 截面至少需要 2 个点")
        val prof = profile2D.map { it.first.coerceAtLeast(0f) to it.second }
        val segs = segments.coerceIn(6, 64)
        val b = Builder()

        // Ensure side normals point outward from the Y axis
        val segNormals = Array(prof.size - 1) { i ->
            val dr = prof[i + 1].first - prof[i].first
            val dy = prof[i + 1].second - prof[i].second
            val len = sqrt(dr * dr + dy * dy).coerceAtLeast(1e-6f)
            // If profile advances upward (+dy), outward normal has +nr = +dy, ny = -dr
            (dy / len) to (-dr / len)
        }
        val upwardCount = (0 until prof.size - 1).sumOf { i ->
            if (prof[i + 1].second >= prof[i].second) 1L else -1L
        }
        val sign = if (upwardCount >= 0L) 1f else -1f

        val profNormals = Array(prof.size) { i ->
            val nr: Float
            val ny: Float
            when (i) {
                0 -> {
                    nr = segNormals[0].first * sign
                    ny = segNormals[0].second * sign
                }
                prof.lastIndex -> {
                    nr = segNormals.last().first * sign
                    ny = segNormals.last().second * sign
                }
                else -> {
                    nr = (segNormals[i - 1].first + segNormals[i].first) * 0.5f * sign
                    ny = (segNormals[i - 1].second + segNormals[i].second) * 0.5f * sign
                }
            }
            val len = sqrt(nr * nr + ny * ny)
            if (len < 1e-5f) 1f to 0f else (nr / len) to (ny / len)
        }

        val rings = Array(prof.size) { pIdx ->
            val (r, y) = prof[pIdx]
            val (nr, ny) = profNormals[pIdx]
            IntArray(segs + 1) { sIdx ->
                val u = (2.0 * PI * sIdx / segs).toFloat()
                val cu = cos(u); val su = -sin(u)
                b.vertex(r * cu, y, r * su, nr * cu, ny, nr * su)
            }
        }

        for (pIdx in 0 until prof.lastIndex) {
            for (sIdx in 0 until segs) {
                val a = rings[pIdx][sIdx]
                val bIdx = rings[pIdx][sIdx + 1]
                val c = rings[pIdx + 1][sIdx + 1]
                val d = rings[pIdx + 1][sIdx]
                if (sign >= 0f) {
                    b.quad(a, bIdx, c, d)
                } else {
                    b.quad(a, d, c, bIdx)
                }
            }
        }

        // Auto-cap open bottom/top rims where r > 0
        val bottom = prof.first()
        if (bottom.first > 1e-4f) {
            val nyCap = if (sign >= 0f) -1f else 1f
            val center = b.vertex(0f, bottom.second, 0f, 0f, nyCap, 0f)
            val rim = IntArray(segs + 1) { sIdx ->
                val u = (2.0 * PI * sIdx / segs).toFloat()
                b.vertex(bottom.first * cos(u), bottom.second, -bottom.first * sin(u), 0f, nyCap, 0f)
            }
            for (sIdx in 0 until segs) {
                if (nyCap < 0f) b.tri(center, rim[sIdx + 1], rim[sIdx])
                else b.tri(center, rim[sIdx], rim[sIdx + 1])
            }
        }
        val top = prof.last()
        if (top.first > 1e-4f) {
            val nyCap = if (sign >= 0f) 1f else -1f
            val center = b.vertex(0f, top.second, 0f, 0f, nyCap, 0f)
            val rim = IntArray(segs + 1) { sIdx ->
                val u = (2.0 * PI * sIdx / segs).toFloat()
                b.vertex(top.first * cos(u), top.second, -top.first * sin(u), 0f, nyCap, 0f)
            }
            for (sIdx in 0 until segs) {
                if (nyCap > 0f) b.tri(center, rim[sIdx], rim[sIdx + 1])
                else b.tri(center, rim[sIdx + 1], rim[sIdx])
            }
        }
        return b.build()
    }

    /** Sweeps a circular cross-section along an arbitrary 3D polyline using Parallel Transport (Bishop Frame). */
    fun tube(points3D: List<V3>, radius: Float, segments: Int = 16): RawGeometry {
        val pts = mutableListOf<V3>()
        for (p in points3D) {
            if (pts.isEmpty() || dist(pts.last(), p) > 1e-5f) pts.add(p)
        }
        if (pts.size < 2) throw CodeCadException("tube 路径至少需要 2 个不重合 3D 控制点")
        val segs = segments.coerceIn(6, 48)

        fun normalize(v: V3): V3 {
            val l = sqrt(v.x * v.x + v.y * v.y + v.z * v.z).coerceAtLeast(1e-6f)
            return V3(v.x / l, v.y / l, v.z / l)
        }

        fun cross(a: V3, b: V3) = V3(
            a.y * b.z - a.z * b.y,
            a.z * b.x - a.x * b.z,
            a.x * b.y - a.y * b.x
        )

        fun dot(a: V3, b: V3) = a.x * b.x + a.y * b.y + a.z * b.z

        fun rotateByAxisAngle(v: V3, axis: V3, angleRad: Float): V3 {
            val c = cos(angleRad); val s = sin(angleRad)
            val axv = cross(axis, v)
            val dv = dot(axis, v)
            return V3(
                v.x * c + axv.x * s + axis.x * dv * (1f - c),
                v.y * c + axv.y * s + axis.y * dv * (1f - c),
                v.z * c + axv.z * s + axis.z * dv * (1f - c)
            )
        }

        val tangents = Array(pts.size) { i ->
            val dir = when (i) {
                0 -> pts[1] + (pts[0] * -1f)
                pts.lastIndex -> pts.last() + (pts[pts.lastIndex - 1] * -1f)
                else -> {
                    val tPrev = normalize(pts[i] + (pts[i - 1] * -1f))
                    val tNext = normalize(pts[i + 1] + (pts[i] * -1f))
                    val sum = tPrev + tNext
                    if (dot(sum, sum) > 1e-6f) sum else tNext
                }
            }
            normalize(dir)
        }

        // Initial reference normal orthogonal to T[0]
        val t0 = tangents[0]
        val upHint = if (abs(t0.y) < 0.9f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)
        var curNormal = normalize(cross(t0, upHint))
        var curBinormal = normalize(cross(t0, curNormal))

        val b = Builder()
        val rings = Array(pts.size) { i ->
            if (i > 0) {
                val prevT = tangents[i - 1]
                val nextT = tangents[i]
                val d = dot(prevT, nextT).coerceIn(-1f, 1f)
                if (d < 0.99998f) {
                    val axisRaw = cross(prevT, nextT)
                    val axisLen = sqrt(dot(axisRaw, axisRaw))
                    if (axisLen > 1e-5f) {
                        val axis = V3(axisRaw.x / axisLen, axisRaw.y / axisLen, axisRaw.z / axisLen)
                        val angle = kotlin.math.acos(d.toDouble()).toFloat()
                        curNormal = normalize(rotateByAxisAngle(curNormal, axis, angle))
                    } else if (d < 0f) {
                        curNormal = curNormal * -1f
                    }
                    curBinormal = normalize(cross(nextT, curNormal))
                }
            }
            val p = pts[i]
            IntArray(segs + 1) { j ->
                val a = (2.0 * PI * j / segs).toFloat()
                val ca = cos(a); val sa = sin(a)
                val nx = curNormal.x * ca + curBinormal.x * sa
                val ny = curNormal.y * ca + curBinormal.y * sa
                val nz = curNormal.z * ca + curBinormal.z * sa
                b.vertex(p.x + nx * radius, p.y + ny * radius, p.z + nz * radius, nx, ny, nz)
            }
        }

        for (i in 0 until pts.lastIndex) {
            for (j in 0 until segs) {
                b.quad(rings[i][j], rings[i][j + 1], rings[i + 1][j + 1], rings[i + 1][j])
            }
        }

        // Start cap (normal -t0) & End cap (normal +tangents.last())
        fun capAt(pointIdx: Int, capNormal: V3, reverse: Boolean) {
            val p = pts[pointIdx]
            val c = b.vertex(p.x, p.y, p.z, capNormal.x, capNormal.y, capNormal.z)
            val rim = IntArray(segs + 1) { j ->
                val src = rings[pointIdx][j]
                b.vertex(b.pos[src * 3], b.pos[src * 3 + 1], b.pos[src * 3 + 2], capNormal.x, capNormal.y, capNormal.z)
            }
            for (j in 0 until segs) {
                if (reverse) b.tri(c, rim[j + 1], rim[j])
                else b.tri(c, rim[j], rim[j + 1])
            }
        }
        capAt(0, t0 * -1f, reverse = true)
        capAt(pts.lastIndex, tangents.last(), reverse = false)
        return b.build()
    }

    private fun RawGeometry.placed(transform: Mat4): RawGeometry {
        val positions = positions.copyOf()
        val normals = normals.copyOf()
        for (i in positions.indices step 3) {
            val (x, y, z) = V3(positions[i], positions[i + 1], positions[i + 2])
            positions[i] = transform.transformX(x, y, z)
            positions[i + 1] = transform.transformY(x, y, z)
            positions[i + 2] = transform.transformZ(x, y, z)
            val (nx, ny, nz) = V3(normals[i], normals[i + 1], normals[i + 2])
            normals[i] = transform.transformX(nx, ny, nz) - transform.m[12]
            normals[i + 1] = transform.transformY(nx, ny, nz) - transform.m[13]
            normals[i + 2] = transform.transformZ(nx, ny, nz) - transform.m[14]
        }
        return RawGeometry(positions, normals, indices)
    }

    private fun combine(parts: List<RawGeometry>): RawGeometry {
        val positions = FloatArray(parts.sumOf { it.positions.size })
        val normals = FloatArray(positions.size)
        val indices = IntArray(parts.sumOf { it.indices.size })
        var vertexOffset = 0
        var indexOffset = 0
        for (part in parts) {
            part.positions.copyInto(positions, vertexOffset)
            part.normals.copyInto(normals, vertexOffset)
            for (index in part.indices) indices[indexOffset++] = vertexOffset / 3 + index
            vertexOffset += part.positions.size
        }
        return RawGeometry(positions, normals, indices)
    }

    private fun centeredBox(w: Float, h: Float, d: Float, x: Float, y: Float, z: Float = 0f) =
        box(w, h, d).placed(Mat4.translate(x, y, z))

    /** Local +Z follows the span. Keep the width horizontal, including for vertical posts. */
    fun beam(start: V3, end: V3, width: Float, depth: Float, overlap: Float): RawGeometry {
        val length = dist(start, end)
        val forward = (end + start * -1f) * (1f / length)
        val horizontal = sqrt(forward.x * forward.x + forward.z * forward.z)
        val right = if (horizontal == 0f) V3(1f, 0f, 0f)
            else V3(forward.z / horizontal, 0f, -forward.x / horizontal)
        val up = V3(forward.y * right.z, horizontal, -forward.y * right.x)
        val center = (start + end) * .5f
        val frame = Mat4(floatArrayOf(
            right.x, right.y, right.z, 0f,
            up.x, up.y, up.z, 0f,
            forward.x, forward.y, forward.z, 0f,
            center.x, center.y, center.z, 1f
        ))
        return box(width, depth, length + 2f * overlap).placed(frame)
    }

    fun roof(sides: Int, radius: Float, height: Float, flare: Float, overhang: Float): RawGeometry {
        val edgeSamples = 8
        val rings = 10
        val samples = sides * edgeSamples
        val eaveRadius = radius + overhang
        val vertices = mutableListOf<V3>()
        val triangles = mutableListOf<Int>()
        val corners = List(sides) { side ->
            val angle = 2.0 * PI * side / sides
            V3(cos(angle).toFloat(), 0f, sin(angle).toFloat())
        }
        for (ring in 0 until rings) {
            val t = ring.toFloat() / rings
            for (i in 0 until samples) {
                val side = i / edgeSamples
                val along = (i % edgeSamples).toFloat() / edgeSamples
                val edge = corners[side] * (1f - along) + corners[(side + 1) % sides] * along
                val upturn = (2f * along - 1f) * (2f * along - 1f)
                val y = height * (t * t + flare * upturn * (1f - t))
                vertices += V3(edge.x * eaveRadius * (1f - t), y, edge.z * eaveRadius * (1f - t))
            }
        }
        val peak = vertices.size
        vertices += V3(0f, height, 0f)
        fun face(a: Int, b: Int, c: Int) { triangles.addAll(listOf(a, b, c)) }
        for (ring in 0 until rings) {
            for (i in 0 until samples) {
                val next = (i + 1) % samples
                val a = ring * samples + i
                val b = ring * samples + next
                if (ring == rings - 1) face(a, peak, b)
                else {
                    val c = (ring + 1) * samples + i
                    val d = (ring + 1) * samples + next
                    face(a, c, b)
                    face(b, c, d)
                }
            }
        }
        val underside = vertices.size
        vertices += vertices.take(samples)
        val center = vertices.size
        vertices += V3()
        for (i in 0 until samples) face(center, underside + i, underside + (i + 1) % samples)

        val normals = Array(vertices.size) { V3() }
        for (i in triangles.indices step 3) {
            val a = triangles[i]
            val b = triangles[i + 1]
            val c = triangles[i + 2]
            val u = vertices[b] + vertices[a] * -1f
            val v = vertices[c] + vertices[a] * -1f
            val normal = V3(u.y * v.z - u.z * v.y, u.z * v.x - u.x * v.z, u.x * v.y - u.y * v.x)
            normals[a] += normal
            normals[b] += normal
            normals[c] += normal
        }
        val builder = Builder()
        for ((i, vertex) in vertices.withIndex()) {
            val n = normals[i]
            val length = sqrt(n.x * n.x + n.y * n.y + n.z * n.z)
            val unit = if (length > 0f) n * (1f / length) else V3(0f, 1f, 0f)
            builder.vertex(vertex.x, vertex.y, vertex.z, unit.x, unit.y, unit.z)
        }
        for (i in triangles.indices step 3) builder.tri(triangles[i], triangles[i + 1], triangles[i + 2])
        return builder.build()
    }

    fun pillar(radius: Float, height: Float) = lathe(listOf(
        1.45f * radius to 0f, 1.45f * radius to .06f * height,
        1.15f * radius to .10f * height, radius to .13f * height,
        .87f * radius to .86f * height, 1.12f * radius to .90f * height,
        1.38f * radius to .94f * height, 1.38f * radius to height
    ), 20)

    fun arch(width: Float, height: Float, depth: Float, thickness: Float): RawGeometry {
        val outer = width / 2f
        val inner = outer - thickness
        val spring = height - outer
        val profile = buildList {
            if (spring > 1e-5f) add(outer to 0f)
            for (i in 0..24) {
                val angle = PI * i / 24
                add((outer * cos(angle)).toFloat() to spring + (outer * sin(angle)).toFloat())
            }
            if (spring > 1e-5f) {
                add(-outer to 0f)
                add(-inner to 0f)
            }
            for (i in 24 downTo 0) {
                val angle = PI * i / 24
                add((inner * cos(angle)).toFloat() to spring + (inner * sin(angle)).toFloat())
            }
            if (spring > 1e-5f) add(inner to 0f)
        }
        return extrude(profile, depth)
    }

    fun stairs(width: Float, height: Float, depth: Float, steps: Int): RawGeometry {
        val profile = buildList {
            add(-depth / 2f to 0f)
            for (i in 0 until steps) {
                val y = height * (i + 1) / steps
                add(-depth / 2f + depth * i / steps to y)
                add(-depth / 2f + depth * (i + 1) / steps to y)
            }
            add(depth / 2f to 0f)
        }
        return extrude(profile, width).placed(Mat4.rotateEulerDeg(0f, -90f, 0f))
    }

    fun wall(width: Float, height: Float, depth: Float, columns: Int, door: Boolean): RawGeometry {
        val bays = columns + if (door) 1 else 0
        if (bays == 0) return centeredBox(width, height, depth, 0f, height / 2f)
        val bay = width / bays
        val opening = bay * .64f
        val pier = (bay - opening) / 2f
        return combine(buildList {
            for (i in 0 until bays) {
                val left = -width / 2f + i * bay
                val isDoor = door && i == bays / 2
                val bottom = if (isDoor) 0f else height * .35f
                val top = height * if (isDoor) .78f else .75f
                add(centeredBox(pier, height, depth, left + pier / 2f, height / 2f))
                add(centeredBox(pier, height, depth, left + bay - pier / 2f, height / 2f))
                if (bottom > 0f) add(centeredBox(opening, bottom, depth, left + bay / 2f, bottom / 2f))
                add(centeredBox(opening, height - top, depth, left + bay / 2f, (height + top) / 2f))
            }
        })
    }

    fun lantern(radius: Float, height: Float, cord: Float): Pair<RawGeometry, RawGeometry> {
        val cap = .12f * height
        val frame = combine(buildList {
            if (cord > 0f) add(cylinder(.09f * radius, .09f * radius, cord, 12).placed(Mat4.translate(0f, -cord / 2f, 0f)))
            add(cylinder(.59f * radius, .49f * radius, cap, 20).placed(Mat4.translate(0f, -cord - cap / 2f, 0f)))
            add(cylinder(.49f * radius, .59f * radius, cap, 20).placed(Mat4.translate(0f, -cord - height + cap / 2f, 0f)))
        })
        val body = lathe(listOf(
            .52f * radius to -cord - height + cap, .87f * radius to -cord - .76f * height,
            radius to -cord - .53f * height, .91f * radius to -cord - .29f * height,
            .52f * radius to -cord - cap
        ), 24)
        return frame to body
    }

    fun gableRoof(width: Float, height: Float, depth: Float, overhang: Float): RawGeometry {
        val edge = width / 2f + overhang
        return extrude(listOf(-edge to 0f, edge to 0f, 0f to height), depth + 2f * overhang)
    }

    private fun dist(a: V3, b: V3): Float {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

internal class MeshCollector(
    private val maxVertices: Int = 18_000,
    private val maxTriangles: Int = 32_000
) {
    private data class MatKey(val shadeQ: Int, val colorKey: Int, val emissiveQ: Int)
    private class Batch(val shade: Float, val color: V3?, val emissive: Float) {
        val pos = mutableListOf<Float>()
        val norm = mutableListOf<Float>()
        val idx = mutableListOf<Int>()
    }

    private data class Emission(
        val batch: Batch,
        val start: Int,
        val end: Int,
        val firstIndex: Int,
        val lastIndex: Int,
        var part: MeshIntegrityValidator.Part
    )

    private class BuildBatch(val material: Batch, var tier: Int) {
        val pieces = mutableListOf<Emission>()
        var vertices = 0
            private set

        fun add(piece: Emission) {
            pieces += piece
            vertices += (piece.end - piece.start) / 3
        }

        fun makePart(): MeshPart {
            val positions = FloatArray(vertices * 3)
            val normals = FloatArray(positions.size)
            val indices = IntArray(pieces.sumOf { it.lastIndex - it.firstIndex })
            var nextVertex = 0
            var nextIndex = 0
            for (piece in pieces) {
                val source = piece.batch
                val base = nextVertex / 3 - piece.start / 3
                for (i in piece.start until piece.end) {
                    positions[nextVertex] = source.pos[i]
                    normals[nextVertex++] = source.norm[i]
                }
                for (i in piece.firstIndex until piece.lastIndex) indices[nextIndex++] = source.idx[i] + base
            }
            return MeshPart(positions, normals, indices, material.shade, material.color, material.emissive, tier,
                pieces.minOf { it.part.bounds.min.y })
        }
    }

    private val batches = linkedMapOf<MatKey, Batch>()
    private val emissions = mutableListOf<Emission>()
    val partCount get() = emissions.size

    fun boundsFrom(start: Int): Bounds3? = emissions.subList(start, emissions.size)
        .map { it.part.bounds }.reduceOrNull(Bounds3::union)

    fun moveY(start: Int, delta: Float) {
        if (delta == 0f) return
        for (emission in emissions.subList(start, emissions.size)) {
            for (i in emission.start + 1 until emission.end step 3) {
                emission.batch.pos[i] += delta
            }
            val part = emission.part
            emission.part = part.copy(bounds = part.bounds.translated(V3(y = delta)))
        }
    }
    var totalVertices = 0
        private set
    var totalTriangles = 0
        private set

    fun emit(geo: RawGeometry, mat: Mat4, shade: Float, color: V3?, emissive: Float, line: Int, floating: Boolean) {
        val vCount = geo.positions.size / 3
        val tCount = geo.indices.size / 3
        if (totalVertices + vCount > maxVertices) {
            throw CodeCadException("模型顶点数超限 (${totalVertices + vCount} > $maxVertices)", line)
        }
        if (totalTriangles + tCount > maxTriangles) {
            throw CodeCadException("模型三角面超限 (${totalTriangles + tCount} > $maxTriangles)", line)
        }

        val cKey = color?.let {
            ((it.x * 255f).toInt().coerceIn(0, 255) shl 16) or
                ((it.y * 255f).toInt().coerceIn(0, 255) shl 8) or
                (it.z * 255f).toInt().coerceIn(0, 255)
        } ?: -1
        val key = MatKey((shade * 100f).toInt(), cKey, (emissive * 100f).toInt())
        val batch = batches.getOrPut(key) { Batch(shade, color, emissive) }
        val base = batch.pos.size / 3
        val nMat = mat.inverseTranspose3x3()
        val flipWinding = mat.det3x3() < 0f

        val bounds = Bounds3.Builder()
        var i = 0
        while (i < geo.positions.size) {
            val px = geo.positions[i]
            val py = geo.positions[i + 1]
            val pz = geo.positions[i + 2]
            val wx = mat.transformX(px, py, pz)
            val wy = mat.transformY(px, py, pz)
            val wz = mat.transformZ(px, py, pz)
            if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) {
                throw CodeCadException("产生非有限坐标", line)
            }
            bounds.include(wx, wy, wz)
            batch.pos.add(wx); batch.pos.add(wy); batch.pos.add(wz)

            val nx = geo.normals[i]
            val ny = geo.normals[i + 1]
            val nz = geo.normals[i + 2]
            val tnx = nMat[0] * nx + nMat[1] * ny + nMat[2] * nz
            val tny = nMat[3] * nx + nMat[4] * ny + nMat[5] * nz
            val tnz = nMat[6] * nx + nMat[7] * ny + nMat[8] * nz
            val nLen = sqrt(tnx * tnx + tny * tny + tnz * tnz).coerceAtLeast(1e-6f)
            batch.norm.add(tnx / nLen); batch.norm.add(tny / nLen); batch.norm.add(tnz / nLen)
            i += 3
        }

        val firstIndex = batch.idx.size
        var t = 0
        while (t < geo.indices.size) {
            val a = base + geo.indices[t]
            val b = base + geo.indices[t + 1]
            val c = base + geo.indices[t + 2]
            if (flipWinding) {
                batch.idx.add(a); batch.idx.add(c); batch.idx.add(b)
            } else {
                batch.idx.add(a); batch.idx.add(b); batch.idx.add(c)
            }
            t += 3
        }

        val part = MeshIntegrityValidator.Part(bounds.build(), floating, line)
        emissions += Emission(batch, base * 3, batch.pos.size, firstIndex, batch.idx.size, part)
        totalVertices += vCount
        totalTriangles += tCount
    }

    fun build(startNanos: Long): CompileReport {
        if (batches.isEmpty() || totalTriangles == 0) {
            throw CodeCadException("建模代码未输出任何几何体")
        }
        val minY = emissions.filterNot { it.part.floating }.minOfOrNull { it.part.bounds.min.y }
            ?: emissions.minOf { it.part.bounds.min.y }
        moveY(0, -minY)
        MeshIntegrityValidator.validate(emissions.map { it.part })
        val bottom = emissions.minOf { it.part.bounds.min.y }
        val highestBase = emissions.filter { it.batch.emissive <= .5f }.maxOfOrNull { it.part.bounds.min.y } ?: bottom
        val span = (highestBase - bottom).coerceAtLeast(.001f)
        val grouped = linkedMapOf<Pair<Batch, Int>, BuildBatch>()
        for (piece in emissions) {
            val tier = if (piece.batch.emissive > .5f) BUILD_LAST_TIER else {
                (((piece.part.bounds.min.y - bottom) / span) * (BUILD_LAST_TIER - 1)).roundToInt().coerceIn(0, BUILD_LAST_TIER - 1)
            }
            grouped.getOrPut(piece.batch to tier) { BuildBatch(piece.batch, tier) }.add(piece)
        }
        val buildBatches = grouped.values.toMutableList()
        while (buildBatches.size > MAX_BUILD_BATCHES) {
            // Preserve the largest surfaces. Small accents share the closest existing material and reveal tier.
            val emissiveCount = buildBatches.count { it.tier == BUILD_LAST_TIER }
            val regularCount = buildBatches.size - emissiveCount
            val spare = buildBatches.asSequence()
                .filter { if (it.tier == BUILD_LAST_TIER) emissiveCount > 1 else regularCount > 1 }
                .minBy { it.vertices }
            buildBatches.remove(spare)
            val neighbor = buildBatches.asSequence()
                .filter { (it.tier == BUILD_LAST_TIER) == (spare.tier == BUILD_LAST_TIER) }
                .minBy { groupingCost(spare, it) }
            spare.pieces.forEach(neighbor::add)
            neighbor.tier = minOf(neighbor.tier, spare.tier)
        }
        val parts = buildBatches.map(BuildBatch::makePart)
        val millis = (System.nanoTime() - startNanos) / 1_000_000.0
        return CompileReport(parts, totalVertices, totalTriangles, millis, emissions.map { it.part.bounds })
    }

    private fun groupingCost(a: BuildBatch, b: BuildBatch): Float {
        val first = a.material.color ?: V3(a.material.shade, a.material.shade, a.material.shade)
        val second = b.material.color ?: V3(b.material.shade, b.material.shade, b.material.shade)
        val delta = first + second * -1f
        return abs(a.tier - b.tier) * .42f + delta.x * delta.x + delta.y * delta.y + delta.z * delta.z +
            abs(a.material.emissive - b.material.emissive)
    }

}
