package com.lensstage.app.domain

import kotlin.math.abs

private fun Bounds3.intersects(start: V3, ray: V3): Boolean {
    var near = .0001f
    var far = .9999f
    fun slab(p: Float, d: Float, lo: Float, hi: Float): Boolean {
        if (abs(d) < 1e-7f) return p in lo..hi
        val t = (lo - p) / d
        val u = (hi - p) / d
        near = maxOf(near, minOf(t, u))
        far = minOf(far, maxOf(t, u))
        return near <= far
    }
    return slab(start.x, ray.x, min.x, max.x) && slab(start.y, ray.y, min.y, max.y) &&
        slab(start.z, ray.z, min.z, max.z)
}

private fun V3.cross(b: V3) = V3(y*b.z - z*b.y, z*b.x - x*b.z, x*b.y - y*b.x)
private fun V3.dot(b: V3) = x*b.x + y*b.y + z*b.z

// CodeCad emits adjacent triangles together. Split their index ranges once per solve,
// so a ray through a doorway can skip the surrounding floors, walls and roof.
private class SightMesh(positions: FloatArray, private val indices: IntArray, matrix: Mat4) {
    private val vertices = Array(positions.size / 3) { i ->
        val x = positions[i*3]
        val y = positions[i*3 + 1]
        val z = positions[i*3 + 2]
        V3(matrix.transformX(x,y,z), matrix.transformY(x,y,z), matrix.transformZ(x,y,z))
    }

    private inner class Node(val first: Int, val end: Int) {
        private val split = first + (end - first) / 6 * 3
        private val left: Node? = if (end - first > 48) Node(first, split) else null
        private val right: Node? = if (left != null) Node(split, end) else null
        val bounds: Bounds3 = if (left != null) left.bounds.union(checkNotNull(right).bounds) else {
            val builder = Bounds3.Builder()
            for (i in first until end) {
                val p = vertices[indices[i]]
                builder.include(p.x, p.y, p.z)
            }
            builder.build()
        }

        fun hits(start: V3, ray: V3): Boolean {
            if (!bounds.intersects(start, ray)) return false
            if (left != null) return left.hits(start, ray) || checkNotNull(right).hits(start, ray)
            // Double-sided Möller–Trumbore test on the finite segment.
            for (i in first until end step 3) {
                val a = vertices[indices[i]]
                val ab = vertices[indices[i+1]] + a * -1f
                val ac = vertices[indices[i+2]] + a * -1f
                val p = ray.cross(ac)
                val det = ab.dot(p)
                if (abs(det) < 1e-8f) continue
                val offset = start + a * -1f
                val u = offset.dot(p) / det
                if (u < -1e-5f || u > 1.00001f) continue
                val q = offset.cross(ab)
                val v = ray.dot(q) / det
                if (v < -1e-5f || u + v > 1.00001f) continue
                if (ac.dot(q) / det in .0001f.. .9999f) return true
            }
            return false
        }
    }

    private val root = Node(0, indices.size)
    fun hits(start: V3, ray: V3) = root.hits(start, ray)
}

/** Read-only spatial queries. Never conflate a mesh's bounding box with a filled volume. */
internal class SightProp(val prop: Prop) {
    val bounds = propBounds(prop)
    private val surfaces: List<SightMesh> = buildList {
        val model = prop.model
        val r = prop.rotation
        val matrix = Mat4.translate(prop.position.x, prop.position.y, prop.position.z) *
            Mat4.rotateEulerDeg(r.x, r.y, r.z) * Mat4.scale(prop.scale, prop.scale, prop.scale)
        if (model is Model.CodeMesh) {
            for (part in model.parts) if (part.indices.isNotEmpty()) {
                add(SightMesh(part.positions, part.indices, matrix))
            }
        } else if (model is Model.Stock && model.asset == Asset.ARCH) {
            // Same aperture and dimensions as the built-in GLB.
            val arch = MeshPrimitives.arch(2.10f, 2.69f, .38f, .25f)
            add(SightMesh(arch.positions, arch.indices, matrix))
        }
    }

    fun blocks(start: V3, end: V3): Boolean {
        val ray = end + start * -1f
        return bounds.intersects(start, ray) && (surfaces.isEmpty() || surfaces.any { it.hits(start, ray) })
    }

    fun nearCamera(point: V3): Boolean {
        if (bounds.distance(Bounds3(point, point)) >= .35f) return false
        if (surfaces.isEmpty()) return true
        return cameraAxes.any { blocks(point + it, point + it * -1f) }
    }

    private companion object {
        val cameraAxes = listOf(V3(x = .35f), V3(y = .35f), V3(z = .35f))
    }
}
