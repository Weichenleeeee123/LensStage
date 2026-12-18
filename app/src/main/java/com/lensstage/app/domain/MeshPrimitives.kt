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
    internal class Builder {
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
        val n = segs.coerceIn(3, 64)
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

    /** Revolves a 2D (r, y) profile 360 degrees around +Y axis with crease normal splitting and optional hollow walls. */
    fun lathe(
        profile2D: List<Pair<Float, Float>>,
        segments: Int = 24,
        open: Boolean = false,
        thickness: Float = 0f
    ): RawGeometry {
        if (profile2D.size < 2) throw CodeCadException("lathe 截面至少需要 2 个点")
        val cleaned = mutableListOf<Pair<Float, Float>>()
        for (pt in profile2D) {
            val p = pt.first.coerceAtLeast(0f) to pt.second
            if (cleaned.isEmpty() ||
                abs(cleaned.last().first - p.first) + abs(cleaned.last().second - p.second) > 1e-5f
            ) {
                cleaned += p
            }
        }
        if (cleaned.size < 2) throw CodeCadException("lathe 截面至少需要 2 个不重合点")
        val segs = segments.coerceIn(6, 64)

        val upwardSum = (0 until cleaned.lastIndex).sumOf { i ->
            val dy = cleaned[i + 1].second - cleaned[i].second
            if (dy > 1e-5f) 1L else if (dy < -1e-5f) -1L else 0L
        }
        val prof = if (upwardSum < 0L) cleaned.reversed() else cleaned

        fun segNormal(a: Pair<Float, Float>, bPt: Pair<Float, Float>): Pair<Float, Float> {
            val dr = bPt.first - a.first
            val dy = bPt.second - a.second
            val len = sqrt(dr * dr + dy * dy).coerceAtLeast(1e-6f)
            return (dy / len) to (-dr / len)
        }

        val segNormals = Array(prof.size - 1) { i -> segNormal(prof[i], prof[i + 1]) }
        val b = Builder()

        fun emitRevolutionWall(
            pts: List<Pair<Float, Float>>,
            normals2D: Array<Pair<Float, Float>>,
            invertSide: Boolean
        ) {
            for (i in 0 until pts.lastIndex) {
                val nCur = normals2D[i]
                fun blendedNormal(idx: Int): Pair<Float, Float> {
                    val otherIdx = if (idx == i) i - 1 else i + 1
                    val neighbor = normals2D.getOrNull(otherIdx) ?: return nCur
                    val d = nCur.first * neighbor.first + nCur.second * neighbor.second
                    if (d < 0.72f) return nCur
                    val nx = (nCur.first + neighbor.first) * 0.5f
                    val ny = (nCur.second + neighbor.second) * 0.5f
                    val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-5f)
                    return (nx / nl) to (ny / nl)
                }
                val (r0, y0) = pts[i]
                val (r1, y1) = pts[i + 1]
                val (nr0, ny0) = blendedNormal(i).let { if (invertSide) -it.first to -it.second else it }
                val (nr1, ny1) = blendedNormal(i + 1).let { if (invertSide) -it.first to -it.second else it }
                val ring0 = IntArray(segs + 1) { s ->
                    val u = (2.0 * PI * s / segs).toFloat()
                    val cu = cos(u); val su = -sin(u)
                    b.vertex(r0 * cu, y0, r0 * su, nr0 * cu, ny0, nr0 * su)
                }
                val ring1 = IntArray(segs + 1) { s ->
                    val u = (2.0 * PI * s / segs).toFloat()
                    val cu = cos(u); val su = -sin(u)
                    b.vertex(r1 * cu, y1, r1 * su, nr1 * cu, ny1, nr1 * su)
                }
                for (s in 0 until segs) {
                    when {
                        r0 <= 1e-4f && r1 <= 1e-4f -> Unit
                        r0 <= 1e-4f -> {
                            if (invertSide) b.tri(ring0[s], ring1[s], ring1[s + 1])
                            else b.tri(ring0[s], ring1[s + 1], ring1[s])
                        }
                        r1 <= 1e-4f -> {
                            if (invertSide) b.tri(ring0[s], ring1[s], ring0[s + 1])
                            else b.tri(ring0[s], ring0[s + 1], ring1[s])
                        }
                        invertSide -> b.quad(ring0[s], ring1[s], ring1[s + 1], ring0[s + 1])
                        else -> b.quad(ring0[s], ring0[s + 1], ring1[s + 1], ring1[s])
                    }
                }
            }
        }

        fun emitDiscCap(r: Float, y: Float, ny: Float) {
            if (r <= 1e-4f) return
            val center = b.vertex(0f, y, 0f, 0f, ny, 0f)
            val rim = IntArray(segs + 1) { s ->
                val u = (2.0 * PI * s / segs).toFloat()
                b.vertex(r * cos(u), y, -r * sin(u), 0f, ny, 0f)
            }
            for (s in 0 until segs) {
                if (ny > 0f) b.tri(center, rim[s], rim[s + 1])
                else b.tri(center, rim[s + 1], rim[s])
            }
        }

        fun emitRimBridge(outerPt: Pair<Float, Float>, innerPt: Pair<Float, Float>, isTop: Boolean) {
            val dr = innerPt.first - outerPt.first
            val dy = innerPt.second - outerPt.second
            val l = sqrt(dr * dr + dy * dy).coerceAtLeast(1e-6f)
            var nr = if (isTop) -dy / l else dy / l
            var ny = if (isTop) dr / l else -dr / l
            if (isTop && ny < 0f && abs(dr) > abs(dy)) { nr = -nr; ny = -ny }
            if (!isTop && ny > 0f && abs(dr) > abs(dy)) { nr = -nr; ny = -ny }
            val rOut = IntArray(segs + 1) { s ->
                val u = (2.0 * PI * s / segs).toFloat()
                val cu = cos(u); val su = -sin(u)
                b.vertex(outerPt.first * cu, outerPt.second, outerPt.first * su, nr * cu, ny, nr * su)
            }
            val rIn = IntArray(segs + 1) { s ->
                val u = (2.0 * PI * s / segs).toFloat()
                val cu = cos(u); val su = -sin(u)
                b.vertex(innerPt.first * cu, innerPt.second, innerPt.first * su, nr * cu, ny, nr * su)
            }
            for (s in 0 until segs) {
                val p0 = rOut[s]; val p1 = rOut[s + 1]; val p2 = rIn[s + 1]; val p3 = rIn[s]
                if (isTop) b.quad(p0, p1, p2, p3) else b.quad(p0, p3, p2, p1)
            }
        }

        if (!open && thickness <= 0f) {
            emitRevolutionWall(prof, segNormals, invertSide = false)
            emitDiscCap(prof.first().first, prof.first().second, -1f)
            emitDiscCap(prof.last().first, prof.last().second, 1f)
            return b.build()
        }

        val maxR = prof.maxOf { it.first }.coerceAtLeast(0.02f)
        val t = (if (thickness > 0f) thickness else maxR * 0.14f).coerceIn(0.004f, maxR * 0.45f)
        val inner = ArrayList<Pair<Float, Float>>(prof.size)
        for (i in prof.indices) {
            val (r, y) = prof[i]
            val nIn = when (i) {
                0 -> -segNormals[0].first to -segNormals[0].second
                prof.lastIndex -> -segNormals.last().first to -segNormals.last().second
                else -> {
                    val ax = -(segNormals[i - 1].first + segNormals[i].first)
                    val ay = -(segNormals[i - 1].second + segNormals[i].second)
                    val al = sqrt(ax * ax + ay * ay)
                    if (al < 1e-4f) (-segNormals[i].first to -segNormals[i].second)
                    else {
                        val ux = ax / al; val uy = ay / al
                        val cosHalf = (ux * (-segNormals[i].first) + uy * (-segNormals[i].second)).coerceAtLeast(0.45f)
                        (ux / cosHalf) to (uy / cosHalf)
                    }
                }
            }
            if (r <= 1e-4f) {
                inner += 0f to (y + nIn.second * t)
            } else if (i == 0 || i == prof.lastIndex) {
                val inwardSign = if (nIn.first < 0f) -1f else 1f
                val rIn = (r + inwardSign * t).coerceAtLeast(0.002f)
                inner += rIn to y
            } else {
                inner += (r + nIn.first * t).coerceAtLeast(0.002f) to (y + nIn.second * t)
            }
        }
        val innerSegNormals = Array(inner.size - 1) { i -> segNormal(inner[i], inner[i + 1]) }
        emitRevolutionWall(prof, segNormals, invertSide = false)
        emitRevolutionWall(inner, innerSegNormals, invertSide = true)
        if (prof.first().first > 1e-4f) emitRimBridge(prof.first(), inner.first(), isTop = false)
        if (prof.last().first > 1e-4f) emitRimBridge(prof.last(), inner.last(), isTop = true)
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

    @JvmName("placedGeo")
    fun placed(geo: RawGeometry, transform: Mat4): RawGeometry = geo.placed(transform)

    private fun RawGeometry.placed(transform: Mat4): RawGeometry {
        val positions = positions.copyOf()
        val normals = normals.copyOf()
        val nMat = transform.inverseTranspose3x3()
        val flip = transform.det3x3() < 0f
        for (i in positions.indices step 3) {
            val x = positions[i]; val y = positions[i + 1]; val z = positions[i + 2]
            positions[i] = transform.transformX(x, y, z)
            positions[i + 1] = transform.transformY(x, y, z)
            positions[i + 2] = transform.transformZ(x, y, z)
            val nx = normals[i]; val ny = normals[i + 1]; val nz = normals[i + 2]
            val tnx = nMat[0] * nx + nMat[1] * ny + nMat[2] * nz
            val tny = nMat[3] * nx + nMat[4] * ny + nMat[5] * nz
            val tnz = nMat[6] * nx + nMat[7] * ny + nMat[8] * nz
            val nl = sqrt(tnx * tnx + tny * tny + tnz * tnz).coerceAtLeast(1e-6f)
            normals[i] = tnx / nl; normals[i + 1] = tny / nl; normals[i + 2] = tnz / nl
        }
        val idx = indices.copyOf()
        if (flip) {
            for (i in idx.indices step 3) {
                val tmp = idx[i + 1]; idx[i + 1] = idx[i + 2]; idx[i + 2] = tmp
            }
        }
        return RawGeometry(positions, normals, idx)
    }

    fun axisTransform(axis: String): Mat4 = when (axis.lowercase()) {
        "y" -> Mat4.identity()
        "z" -> Mat4.rotateEulerDeg(90f, 0f, 0f)
        "x" -> Mat4.rotateEulerDeg(0f, 0f, -90f)
        else -> error("Invalid axis '$axis'")
    }

    fun taperRod(start: V3, end: V3, rb: Float, rt: Float, segs: Int, overlap: Float): RawGeometry {
        val d = end + start * -1f
        val length = sqrt(d.x * d.x + d.y * d.y + d.z * d.z)
        val cyl = cylinder(rb, rt, length + 2f * overlap, segs)
        val frame = AssemblyFrames.facing((start + end) * .5f, d) * Mat4.rotateEulerDeg(90f, 0f, 0f)
        return cyl.placed(frame)
    }

    fun disc(r: Float, thickness: Float, axis: String, segs: Int): RawGeometry =
        cylinder(r, r, thickness, segs).placed(axisTransform(axis))

    fun ring(majorR: Float, minorR: Float, axis: String, segs: Int): RawGeometry =
        torus(majorR, minorR, segs).placed(axisTransform(axis))

    fun roundedBox(w: Float, h: Float, d: Float, radius: Float): RawGeometry {
        val maxB = minOf(w, h, d) * 0.35f
        val b = radius.coerceIn(minOf(0.001f, maxB), maxB)
        val ox = w * 0.5f; val oy = h * 0.5f; val oz = d * 0.5f
        val ix = (ox - b).coerceAtLeast(0f)
        val iy = (oy - b).coerceAtLeast(0f)
        val iz = (oz - b).coerceAtLeast(0f)
        val mesh = Builder()
        fun sub(a: V3, q: V3) = V3(a.x - q.x, a.y - q.y, a.z - q.z)
        fun cross(a: V3, q: V3) = V3(a.y * q.z - a.z * q.y, a.z * q.x - a.x * q.z, a.x * q.y - a.y * q.x)
        fun dot(a: V3, q: V3) = a.x * q.x + a.y * q.y + a.z * q.z

        fun addTri(a: V3, bPt: V3, c: V3, outwardHint: V3) {
            var n = cross(sub(bPt, a), sub(c, a))
            val nl = sqrt(dot(n, n))
            if (nl < 1e-8f) return
            n = n * (1f / nl)
            val flip = dot(n, outwardHint) < 0f
            if (flip) n = n * -1f
            val i0 = mesh.vertex(a.x, a.y, a.z, n.x, n.y, n.z)
            val i1 = mesh.vertex(bPt.x, bPt.y, bPt.z, n.x, n.y, n.z)
            val i2 = mesh.vertex(c.x, c.y, c.z, n.x, n.y, n.z)
            if (flip) mesh.tri(i0, i2, i1) else mesh.tri(i0, i1, i2)
        }

        fun addQuad(p0: V3, p1: V3, p2: V3, p3: V3) {
            val center = (p0 + p1 + p2 + p3) * 0.25f
            var n = cross(sub(p1, p0), sub(p2, p0))
            val nl = sqrt(dot(n, n))
            if (nl < 1e-8f) return
            n = n * (1f / nl)
            val flip = dot(n, center) < 0f
            if (flip) n = n * -1f
            val i0 = mesh.vertex(p0.x, p0.y, p0.z, n.x, n.y, n.z)
            val i1 = mesh.vertex(p1.x, p1.y, p1.z, n.x, n.y, n.z)
            val i2 = mesh.vertex(p2.x, p2.y, p2.z, n.x, n.y, n.z)
            val i3 = mesh.vertex(p3.x, p3.y, p3.z, n.x, n.y, n.z)
            if (flip) mesh.quad(i0, i3, i2, i1) else mesh.quad(i0, i1, i2, i3)
        }

        for (sx in listOf(-1f, 1f)) {
            addQuad(V3(sx * ox, -iy, -iz), V3(sx * ox, -iy, iz), V3(sx * ox, iy, iz), V3(sx * ox, iy, -iz))
        }
        for (sy in listOf(-1f, 1f)) {
            addQuad(V3(-ix, sy * oy, -iz), V3(ix, sy * oy, -iz), V3(ix, sy * oy, iz), V3(-ix, sy * oy, iz))
        }
        for (sz in listOf(-1f, 1f)) {
            addQuad(V3(-ix, -iy, sz * oz), V3(ix, -iy, sz * oz), V3(ix, iy, sz * oz), V3(-ix, iy, sz * oz))
        }
        for (sy in listOf(-1f, 1f)) for (sz in listOf(-1f, 1f)) {
            addQuad(V3(-ix, sy * oy, sz * iz), V3(ix, sy * oy, sz * iz), V3(ix, sy * iy, sz * oz), V3(-ix, sy * iy, sz * oz))
        }
        for (sx in listOf(-1f, 1f)) for (sz in listOf(-1f, 1f)) {
            addQuad(V3(sx * ox, -iy, sz * iz), V3(sx * ox, iy, sz * iz), V3(sx * ix, iy, sz * oz), V3(sx * ix, -iy, sz * oz))
        }
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            addQuad(V3(sx * ox, sy * iy, -iz), V3(sx * ox, sy * iy, iz), V3(sx * ix, sy * oy, iz), V3(sx * ix, sy * oy, -iz))
        }
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) for (sz in listOf(-1f, 1f)) {
            val px = V3(sx * ox, sy * iy, sz * iz)
            val py = V3(sx * ix, sy * oy, sz * iz)
            val pz = V3(sx * ix, sy * iy, sz * oz)
            addTri(px, py, pz, (px + py + pz) * (1f / 3f))
        }
        return mesh.build()
    }

    fun wedge(w: Float, h: Float, d: Float): RawGeometry =
        extrude(listOf(-d * 0.5f to 0f, d * 0.5f to 0f, -d * 0.5f to h), w)
            .placed(Mat4.rotateEulerDeg(0f, -90f, 0f))

    fun arcTube(center: V3, r: Float, startDeg: Float, endDeg: Float, tubeR: Float, axis: String, segs: Int): RawGeometry {
        val steps = (kotlin.math.ceil(abs(endDeg - startDeg) / 12f).toInt()).coerceIn(6, 48)
        val pts = List(steps + 1) { i ->
            val deg = startDeg + (endDeg - startDeg) * (i.toFloat() / steps)
            val rad = Math.toRadians(deg.toDouble()).toFloat()
            val c = r * cos(rad); val s = r * sin(rad)
            when (axis.lowercase()) {
                "z" -> V3(center.x + c, center.y + s, center.z)
                "x" -> V3(center.x, center.y + c, center.z + s)
                "y" -> V3(center.x + c, center.y, center.z + s)
                else -> error("Invalid axis '$axis'")
            }
        }
        return tube(pts, tubeR, segs)
    }

    fun dome(r: Float, h: Float, segs: Int, thickness: Float): RawGeometry {
        val cols = segs.coerceIn(8, 64)
        val lat = (cols / 2).coerceIn(6, 20)
        val outer = (0..lat).map { k ->
            val phi = (PI * 0.5 * k / lat).toFloat()
            (r * cos(phi)) to (h * sin(phi))
        }
        return if (thickness > 0f) {
            lathe(outer, cols, open = true, thickness = thickness.coerceIn(0.004f, minOf(r, h) * 0.45f))
        } else {
            lathe(outer, cols, open = false, thickness = 0f)
        }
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
        val frame = AssemblyFrames.facing((start + end) * .5f, end + start * -1f)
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

    /** Parametric ceramic pot + soil + arched broad leaves anchored cleanly at y = 0. */
    fun plantParts(potR: Float, potH: Float, plantH: Float, leaves: Int = 10): Triple<RawGeometry, RawGeometry, RawGeometry> {
        val rPot = potR.coerceIn(.05f, 1.5f)
        val hPot = potH.coerceIn(.06f, 2.5f)
        val hPlant = plantH.coerceAtLeast(hPot * 1.35f)
        val count = leaves.coerceIn(4, 24)
        val footR = rPot * .66f
        val rimR = rPot * 1.07f
        val wallT = maxOf(.012f, rPot * .085f).coerceAtMost(rPot * .25f)
        val pot = lathe(
            listOf(
                0f to 0f,
                footR to 0f,
                rPot * .94f to hPot * .84f,
                rimR to hPot * .86f,
                rimR to hPot,
            ),
            segments = 14,
            open = true,
            thickness = wallT,
        )
        val soil = cylinder(rPot * .84f, rPot * .86f, hPot * .24f, 12)
            .placed(Mat4.translate(0f, hPot * .74f, 0f))

        val leafParts = buildList {
            val crownSpan = hPlant - hPot * .78f
            val baseY = hPot * .72f
            val golden = 2.3999632f
            for (i in 0 until count) {
                val tier = i.toFloat() / maxOf(1, count - 1)
                val azimuth = i * golden
                val reach = rPot * (.58f + .65f * sqrt(tier)) + crownSpan * (.12f + .26f * tier)
                val archH = crownSpan * (.98f - .42f * tier)
                val tipDrop = crownSpan * (.05f + .16f * tier)
                val bladeW = maxOf(rPot * .32f, crownSpan * (.16f - .04f * tier))
                val b = Builder()
                val steps = 4
                val cam = bladeW * .18f
                val spinePts = Array(steps + 1) { s ->
                    val u = s.toFloat() / steps
                    val rr = u * reach
                    val yy = baseY + archH * sin(u * PI * .72).toFloat() - tipDrop * u * u
                    val hw = bladeW * sin(clamp01(u * .85f + .15f) * PI * .88).toFloat()
                    Triple(rr, yy, hw)
                }
                fun addStrip(nySign: Float) {
                    val rows = Array(steps + 1) { s ->
                        val (rr, yy, hw) = spinePts[s]
                        val camber = if (s in 1 until steps) cam else 0f
                        val l = b.vertex(rr, yy - camber * .35f, -hw, 0f, nySign, 0f)
                        val m = b.vertex(rr, yy + camber * .65f, 0f, 0f, nySign, 0f)
                        val rIdx = b.vertex(rr, yy - camber * .35f, hw, 0f, nySign, 0f)
                        intArrayOf(l, m, rIdx)
                    }
                    for (s in 0 until steps) {
                        val a = rows[s]; val c = rows[s + 1]
                        if (nySign > 0f) {
                            b.quad(a[0], a[1], c[1], c[0])
                            b.quad(a[1], a[2], c[2], c[1])
                        } else {
                            b.quad(a[0], c[0], c[1], a[1])
                            b.quad(a[1], c[1], c[2], a[2])
                        }
                    }
                }
                addStrip(1f)
                addStrip(-1f)
                add(b.build().placed(Mat4.rotateEulerDeg(0f, Math.toDegrees(azimuth.toDouble()).toFloat(), 0f)))
            }
        }
        return Triple(pot, soil, combine(leafParts))
    }

    /** Parametric multi-limb tree with tapered trunk, spreading boughs, and faceted low-poly canopy clusters. */
    fun treeParts(trunkR: Float, trunkH: Float, crownR: Float, crownH: Float, branches: Int = 5): Pair<RawGeometry, RawGeometry> {
        val rTrunk = trunkR.coerceIn(.04f, 1.2f)
        val hTrunk = trunkH.coerceIn(.4f, 6.0f)
        val rCrown = crownR.coerceIn(.35f, 4.5f)
        val hCrown = crownH.coerceIn(.4f, 4.5f)
        val bCount = branches.coerceIn(3, 8)
        val golden = 2.3999632f

        val barkParts = mutableListOf(
            cylinder(rTrunk * 1.25f, rTrunk * .58f, hTrunk, 10).placed(Mat4.translate(0f, hTrunk * .5f, 0f)),
            cylinder(rTrunk * 1.72f, rTrunk * 1.12f, hTrunk * .14f, 10).placed(Mat4.translate(0f, hTrunk * .07f, 0f)),
        )
        val canopyParts = mutableListOf<RawGeometry>()

        fun leafCluster(cx: Float, cy: Float, cz: Float, rx: Float, ry: Float, rz: Float, seed: Int): RawGeometry {
            val cols = 7
            val rows = 4
            val b = Builder()
            val grid = Array(rows + 1) { row ->
                val phi = PI * row / rows
                val sinP = sin(phi).toFloat()
                val cosP = cos(phi).toFloat()
                IntArray(cols + 1) { col ->
                    val theta = 2.0 * PI * col / cols
                    val cIdx = col % cols
                    val ripple = if (row == 0 || row == rows) 1f
                        else 1f + .16f * sin(seed * 1.7f + cIdx * 2.3f + row * 1.4f)
                    val vx = cos(theta).toFloat() * sinP * rx * ripple
                    val vy = cosP * ry * ripple
                    val vz = -sin(theta).toFloat() * sinP * rz * ripple
                    b.vertex(cx + vx, cy + vy, cz + vz, vx / rx, vy / ry, vz / rz)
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

        // Crown core perched overlapping the top of the trunk.
        canopyParts += leafCluster(0f, hTrunk + hCrown * .44f, 0f, rCrown * .62f, hCrown * .48f, rCrown * .62f, 0)
        for (i in 0 until bCount) {
            val frac = i.toFloat() / bCount
            val angle = frac * (2f * PI.toFloat()) + .35f
            val ca = cos(angle); val sa = sin(angle)
            val forkY = hTrunk * (.62f + .26f * ((i % 3) / 2f))
            val tipR = rCrown * (.54f + .24f * ((i * 2) % 3) / 2f)
            val tipY = hTrunk + hCrown * (.24f + .32f * ((i + 1) % 3) / 2f)
            val endPt = V3(ca * tipR, tipY, sa * tipR)
            barkParts += taperRod(V3(0f, forkY, 0f), endPt, rTrunk * .46f, rTrunk * .16f, 7, .02f)

            val lobeR = rCrown * (.42f + .08f * (i % 2))
            val lobeH = hCrown * (.34f + .06f * ((i + 1) % 2))
            canopyParts += leafCluster(endPt.x, endPt.y + lobeH * .25f, endPt.z, lobeR, lobeH, lobeR, i + 1)

            val upperAngle = angle + golden * .35f
            val upR = rCrown * .38f
            val upY = hTrunk + hCrown * (.64f + .16f * (i % 2))
            canopyParts += leafCluster(
                cos(upperAngle) * upR, upY, sin(upperAngle) * upR,
                rCrown * .38f, hCrown * .30f, rCrown * .38f, i + 17,
            )
        }
        return combine(barkParts) to combine(canopyParts)
    }

    private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    private fun dist(a: V3, b: V3): Float {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

internal class MeshCollector(
    private val maxVertices: Int = 18_000,
    private val maxTriangles: Int = 32_000,
    private val strictIntegrity: Boolean = false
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

    // Store indices, not bounds. A surrounding stack or grounded block may still move them.
    private val groups = mutableMapOf<String, MutableList<Int>>()
    private val joints = linkedMapOf<Set<String>, Int>()
    private var namedUntil = 0

    fun nameParts(name: String, start: Int, line: Int) {
        if (start == partCount || start < namedUntil) throw CodeCadException("part 不可为空或互相嵌套", line)
        groups.getOrPut(name) { mutableListOf() }.addAll(start until partCount)
        namedUntil = partCount
    }

    fun requireJoint(a: String, b: String, line: Int) {
        if (a == b) throw CodeCadException("join 需要两个不同的部件", line)
        joints[setOf(a,b)] = line
        if (joints.size > 24) throw CodeCadException("关键连接最多 24 对", line)
    }

    private fun validateJoints() {
        val meshes = mutableMapOf<Int, SightMesh>()
        fun mesh(id: Int) = meshes.getOrPut(id) {
            val e = emissions[id]
            val pos = FloatArray(e.end - e.start) { e.batch.pos[e.start + it] }
            val idx = IntArray(e.lastIndex - e.firstIndex) { e.batch.idx[e.firstIndex + it] - e.start / 3 }
            SightMesh(pos, idx, Mat4.identity())
        }
        for ((labels, line) in joints) {
            val (a,b) = labels.map { name ->
                groups[name] ?: throw CodeCadException("连接缺少 part(\"$name\")", line, joints.keys.toSet())
            }
            if (a.none { i -> b.any { j ->
                emissions[i].part.bounds.overlaps(emissions[j].part.bounds, .002f) && mesh(i).touches(mesh(j))
            } }) {
                throw CodeCadException("连接 ${labels.joinToString(" ↔ ")} 未接触，请共用端点并相交 0.005m，不要删除 join", line, joints.keys.toSet())
            }
        }
    }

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
        val deepest = emissions.filterNot { it.part.floating }.minByOrNull { it.part.bounds.min.y }
        val minY = deepest?.part?.bounds?.min?.y ?: emissions.minOf { it.part.bounds.min.y }
        val groundShift = if (minY < -.05f) -minY else 0f
        val deepestLine = deepest?.part?.line ?: 0
        moveY(0, -minY)
        validateJoints()
        MeshIntegrityValidator.validate(emissions.map { it.part }, strict = strictIntegrity, groundShift = groundShift, deepestLine = deepestLine)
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
        return CompileReport(parts, totalVertices, totalTriangles, millis, emissions.map { it.part.bounds },
            joints = joints.keys.toSet())
    }

    private fun groupingCost(a: BuildBatch, b: BuildBatch): Float {
        val first = a.material.color ?: V3(a.material.shade, a.material.shade, a.material.shade)
        val second = b.material.color ?: V3(b.material.shade, b.material.shade, b.material.shade)
        val delta = first + second * -1f
        return abs(a.tier - b.tier) * .42f + delta.x * delta.x + delta.y * delta.y + delta.z * delta.z +
            abs(a.material.emissive - b.material.emissive)
    }

}
