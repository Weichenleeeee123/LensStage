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

private fun triangleHitT(a: V3, ab: V3, ac: V3, start: V3, ray: V3): Float? {
    val p = ray.cross(ac)
    val det = ab.dot(p)
    if (abs(det) < 1e-8f) return null
    val offset = start + a * -1f
    val u = offset.dot(p) / det
    if (u < -1e-5f || u > 1.00001f) return null
    val q = offset.cross(ab)
    val v = ray.dot(q) / det
    if (v < -1e-5f || u + v > 1.00001f) return null
    val t = ac.dot(q) / det
    return if (t > .0001f && t < .9999f) t else null
}

// CodeCad emits adjacent triangles together. Split their index ranges once per solve,
// so a ray through a doorway can skip the surrounding floors, walls and roof.
internal class SightMesh(positions: FloatArray, private val indices: IntArray, matrix: Mat4) {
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

        fun intersections(start: V3, ray: V3, firstOnly: Boolean): Int {
            if (!bounds.intersects(start, ray)) return 0
            if (left != null) {
                val hits = left.intersections(start, ray, firstOnly)
                if (firstOnly && hits != 0) return hits
                return hits + checkNotNull(right).intersections(start, ray, firstOnly)
            }
            var hits = 0
            // Double-sided Möller–Trumbore test on the finite segment.
            for (i in first until end step 3) {
                val a = vertices[indices[i]]
                val ab = vertices[indices[i+1]] + a * -1f
                val ac = vertices[indices[i+2]] + a * -1f
                if (triangleHitT(a, ab, ac, start, ray) != null) {
                    if (firstOnly) return 1
                    hits++
                }
            }
            return hits
        }

        fun closestHitT(start: V3, ray: V3, bestSoFar: Float = Float.POSITIVE_INFINITY): Float? {
            if (!bounds.intersects(start, ray)) return null
            if (left != null) {
                val lt = left.closestHitT(start, ray, bestSoFar)
                val limit = if (lt != null && lt < bestSoFar) lt else bestSoFar
                val rt = checkNotNull(right).closestHitT(start, ray, limit)
                return when {
                    lt == null -> rt
                    rt == null -> lt
                    else -> minOf(lt, rt)
                }
            }
            var best = bestSoFar
            var found = false
            for (i in first until end step 3) {
                val a = vertices[indices[i]]
                val ab = vertices[indices[i + 1]] + a * -1f
                val ac = vertices[indices[i + 2]] + a * -1f
                val t = triangleHitT(a, ab, ac, start, ray)
                if (t != null && t < best) {
                    best = t
                    found = true
                }
            }
            return if (found) best else null
        }
    }

    private val root = Node(0, indices.size)
    // Probe real edges in both directions. Extending the segment also detects flush endpoints.
    fun touches(other: SightMesh): Boolean {
        if (!root.bounds.overlaps(other.root.bounds, .002f)) return false
        fun probes(a: SightMesh, b: SightMesh): Boolean {
            for (i in a.indices.indices) {
                val start = a.vertices[a.indices[i]]
                val end = a.vertices[a.indices[if (i % 3 == 2) i - 2 else i + 1]]
                val edge = end + start * -1f
                val length = kotlin.math.sqrt(edge.dot(edge))
                if (length < 1e-6f) continue
                val pad = edge * (.002f / length)
                if (b.hits(start + pad * -1f, edge + pad * 2f)) return true
            }
            return false
        }
        return probes(this, other) || probes(other, this)
    }

    fun hits(start: V3, ray: V3) = root.intersections(start, ray, firstOnly = true) != 0
    fun crossings(start: V3, ray: V3) = root.intersections(start, ray, firstOnly = false)
    fun highestYAt(x: Float, z: Float, topY: Float, bottomY: Float): Float? {
        val dy = bottomY - topY
        if (abs(dy) < 1e-5f) return null
        val start = V3(x, topY, z)
        val ray = V3(0f, dy, 0f)
        val t = root.closestHitT(start, ray) ?: return null
        return topY + t * dy
    }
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

    /** Probe actual supporting triangles at (x, z) so props land on multi-level tabletops accurately. */
    fun topSurfaceY(x: Float, z: Float, halfW: Float = 0f, halfD: Float = 0f): Float {
        if (surfaces.isEmpty()) return bounds.max.y
        val topY = bounds.max.y + .05f
        val bottomY = bounds.min.y - .05f
        fun probe(px: Float, pz: Float): Float? = surfaces.mapNotNull { it.highestYAt(px, pz, topY, bottomY) }.maxOrNull()
        val centerY = probe(x, z)
        val rx = minOf(halfW * .45f, .07f)
        val rz = minOf(halfD * .45f, .07f)
        val offsets = if (rx > .005f || rz > .005f) {
            listOfNotNull(
                if (rx > .005f) probe(x - rx, z) else null,
                if (rx > .005f) probe(x + rx, z) else null,
                if (rz > .005f) probe(x, z - rz) else null,
                if (rz > .005f) probe(x, z + rz) else null,
            )
        } else emptyList()
        if (centerY != null) {
            return (listOf(centerY) + offsets.filter { it <= centerY + .03f }).max()
        }
        return offsets.maxOrNull() ?: bounds.max.y
    }

    /** A hollow frame or a gap between two roofs is not overhead cover. */
    fun covers(person: Bounds3): Boolean {
        val top = person.max.y
        if (bounds.max.y <= top + .02f) return false
        val origin = person.center.copy(y = top)
        val radius = minOf(.12f, (person.max.x - person.min.x) * .25f, (person.max.z - person.min.z) * .25f)
        fun hit(dx: Float, dz: Float): Boolean {
            val p = origin + V3(dx, 0f, dz)
            return blocks(p, p.copy(y = bounds.max.y + .1f))
        }
        return hit(0f, 0f) && hit(radius, 0f) && hit(-radius, 0f) && hit(0f, radius) && hit(0f, -radius)
    }

    fun nearCamera(point: V3): Boolean {
        val distance = bounds.distance(Bounds3(point, point))
        if (distance >= .35f) return false
        if (surfaces.isEmpty()) return true
        if (cameraAxes.any { blocks(point + it, point + it * -1f) }) return true
        if (distance > 0f) return false
        // Deep inside a solid all short probes can miss. Check parity on both sides of
        // an oblique line, avoiding the diagonals shared by most box-face triangles.
        val ray = V3(1f, .3571f, .6113f) * (bounds.max.x - bounds.min.x + 1f)
        fun inside(direction: V3) = surfaces.sumOf { it.crossings(point, direction) } % 2 == 1
        return inside(ray) && inside(ray * -1f)
    }

    private companion object {
        val cameraAxes = listOf(V3(x = .35f), V3(y = .35f), V3(z = .35f))
    }
}
