package com.lensstage.app.render

import com.lensstage.app.domain.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Sole centres in the authored GLBs. The runner's trailing foot is off the ground.
private fun sole(x: Float, z: Float) = V3(x, 0f, z)
private val V3.length get() = kotlin.math.sqrt(x * x + y * y + z * z)
internal val actorSoles = mapOf(
    Asset.STANDOFF to listOf(sole(-.25f, .131f), sole(.23f, -.119f)),
    Asset.GLANCE to listOf(sole(-.18f, -.149f), sole(.15f, .311f)),
    Asset.REACH to listOf(sole(-.25f, -.099f), sole(.24f, .291f)),
    Asset.SPRINT to listOf(sole(.14f, -.469f)),
    Asset.STOOP to listOf(sole(-.19f, .001f), sole(.20f, .141f)),
    Asset.BACK_TO_BACK to listOf(sole(-.311f, -.25f), sole(-.061f, .23f), sole(.311f, .25f), sole(.061f, -.23f)),
    Asset.SEATED to listOf(sole(-.16f, .411f), sole(.18f, .471f)),
    Asset.KNEEL to listOf(sole(-.15f, -.209f), sole(.14f, -.239f))
)

private fun V3.yaw(angle: Float): V3 {
    val s = sin(radians(angle))
    val c = cos(radians(angle))
    return V3(x * c + z * s, y, z * c - x * s)
}

/** Only accept horizontal rectangular faces with a known boundary, including CodeCad stair treads. */
internal class ContactSurface(val origin: V3, val u: V3, val v: V3) {
    private val width = u.length
    private val depth = v.length

    fun clearance(point: V3): Float {
        val dx = point.x - origin.x
        val dz = point.z - origin.z
        val a = (dx * u.x + dz * u.z) / width
        val b = (dx * v.x + dz * v.z) / depth
        return minOf(a, width - a, b, depth - b)
    }
}

internal fun Model.CodeMesh.contactSurfaces() = buildList {
    for (part in parts) {
        val indices = part.indices
        val p = part.positions
        fun vertex(index: Int): V3 {
            val i = indices[index] * 3
            return V3(p[i], p[i + 1], p[i + 2])
        }
        for (i in 0..indices.size - 6 step 3) {
            if (part.normals[indices[i] * 3 + 1] < .9999f || indices[i] != indices[i + 3]) continue
            // Builder.quad emits ABC, ACD. Mirrored transforms reverse both triangles.
            val mirrored = indices[i + 1] == indices[i + 5]
            if (!mirrored && indices[i + 2] != indices[i + 4]) continue
            val a = vertex(i)
            val u = vertex(i + if (mirrored) 2 else 1) + a * -1f
            val v = vertex(i + if (mirrored) 4 else 5) + a * -1f
            val c = vertex(i + if (mirrored) 1 else 2)
            if (abs(u.y) > .0001f || abs(v.y) > .0001f || u.length < .05f || v.length < .05f) continue
            if (abs(u.x * v.x + u.z * v.z) > .0001f * u.length * v.length) continue
            if ((a + u + v + c * -1f).length > .0001f) continue
            add(ContactSurface(a, u, v))
        }
    }
}

internal data class FootContact(val lift: Float, val radius: Float)

/** Returns actor-local dimensions. A missing support must never leave a floating decal. */
internal fun footContact(
    actor: Prop, sole: V3, props: List<Prop>, surfaces: Map<Int, List<ContactSurface>>, deck: SetSurface
): FootContact? {
    if (actor.rotation.x != 0f || actor.rotation.z != 0f || actor.scale <= 0f) return null
    val foot = actor.position + sole.yaw(actor.rotation.y) * actor.scale
    var height = 0f
    var room = minOf(deck.size.x * .5f - abs(foot.x - deck.center.x), deck.size.z * .5f - abs(foot.z - deck.center.z))
    for (prop in props) {
        val faces = surfaces[prop.id] ?: continue
        if (prop.rotation.x != 0f || prop.rotation.z != 0f || prop.scale <= 0f) continue
        val local = (foot + prop.position * -1f).yaw(-prop.rotation.y) * (1f / prop.scale)
        for (face in faces) {
            val top = prop.position.y + face.origin.y * prop.scale
            if (top < height || top > foot.y + .065f * actor.scale) continue
            val clearance = face.clearance(local) * prop.scale
            if (clearance < 0f) continue
            room = if (top == height) maxOf(room, clearance) else clearance
            height = top
        }
    }
    val radius = minOf(.32f, room / actor.scale)
    if (foot.y - height > .012f * actor.scale || radius < .075f) return null
    return FootContact((height - foot.y + .005f) / actor.scale, radius)
}
