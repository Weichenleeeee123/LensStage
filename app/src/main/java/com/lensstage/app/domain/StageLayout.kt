package com.lensstage.app.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal val studioDeck = SetSurface(V3(0f, -.07f, -.75f), V3(14f, .14f, 12f), .32f)
internal val openingDeck = SetSurface(V3(0f, -.07f, 0f), V3(5.15f, .14f, 3.55f), .32f)
internal const val CAMERA_NEAR = .05f
internal const val CAMERA_FAR = 80f
internal const val SPOT_NEAR = .04f
internal const val SPOT_RANGE = 23f
internal const val SPOT_INNER = 19f
internal const val SPOT_OUTER = 41f

internal fun tableDeck(props: List<Prop>, fullSet: Boolean): SetSurface {
    if (fullSet) return studioDeck
    val occupied = props.asSequence().filter { it.lamp == null }.map(::propBounds)
        .reduceOrNull(Bounds3::union) ?: return openingDeck
    val x = max(openingDeck.size.x / 2, max(abs(occupied.min.x), abs(occupied.max.x)) + .16f)
    val front = max(openingDeck.size.z / 2, occupied.max.z + .16f)
    val back = minOf(-openingDeck.size.z / 2, occupied.min.z - .16f)
    return openingDeck.copy(center = openingDeck.center.copy(z = (front + back) / 2f), size = V3(2f * x, .14f, front - back))
}

internal fun tableScale(props: List<Prop>, deck: SetSurface): Float {
    val half = deck.size * .5f
    val deckRadius = horizontalRadius(Bounds3(deck.center + half * -1f, deck.center + half))
    val objectRadius = props.asSequence().filter { it.lamp == null }.map { horizontalRadius(propBounds(it)) }
        .maxOrNull() ?: 0f
    return (.34f / max(deckRadius, objectRadius)).coerceIn(.025f, .135f)
}

private fun horizontalRadius(bounds: Bounds3): Float {
    val x = max(abs(bounds.min.x), abs(bounds.max.x))
    val z = max(abs(bounds.min.z), abs(bounds.max.z))
    return sqrt(x * x + z * z)
}

internal fun freePropPosition(model: Model.CodeMesh, props: List<Prop>): V3? {
    val clearance = .12f
    val target = propBounds(Prop(0, model, V3()))
    val occupied = props.filter { it.lamp == null }.flatMap(::propCollisionBounds)
    val half = studioDeck.size * .5f
    val minX = studioDeck.center.x - half.x - target.min.x + clearance
    val maxX = studioDeck.center.x + half.x - target.max.x - clearance
    val minZ = studioDeck.center.z - half.z - target.min.z + clearance
    val maxZ = studioDeck.center.z + half.z - target.max.z - clearance
    if (minX > maxX || minZ > maxZ) return null

    val preferred = V3(-target.center.x, 0f, .9f - target.center.z)
    fun samples(min: Float, max: Float, preferred: Float) =
        ((0..((max - min) / .25f).toInt()).map { min + it * .25f } + max + preferred.coerceIn(min, max)).distinct()
    val xs = samples(minX, maxX, preferred.x)
    val zs = samples(minZ, maxZ, preferred.z)
    return xs.flatMap { x -> zs.map { z -> V3(x, 0f, z) } }
        .sortedBy { p -> (p.x - preferred.x) * (p.x - preferred.x) + (p.z - preferred.z) * (p.z - preferred.z) }
        .firstOrNull { p ->
            val placed = target.translated(p)
            occupied.none { placed.overlaps(it, clearance) }
        }
}

internal fun propCollisionBounds(prop: Prop): List<Bounds3> {
    val emitted = (prop.model as? Model.CodeMesh)?.emissionBounds.orEmpty()
    if (emitted.isEmpty()) return listOf(propBounds(prop))
    val matrix = poseMatrix(prop.position, prop.rotation, V3(1f, 1f, 1f) * prop.scale)
    return emitted.map { bounds ->
        Bounds3.Builder().also { it.includeCorners(matrix, bounds.min, bounds.max) }.build()
    }
}

private fun poseMatrix(position: V3, rotation: V3, scale: V3) =
    Mat4.translate(position.x, position.y, position.z) * Mat4.rotateEulerDeg(rotation.x, rotation.y, rotation.z) *
        Mat4.scale(scale.x, scale.y, scale.z)

private fun Bounds3.Builder.includeTransformed(matrix: Mat4, x: Float, y: Float, z: Float) =
    include(matrix.transformX(x, y, z), matrix.transformY(x, y, z), matrix.transformZ(x, y, z))

private fun Bounds3.Builder.includeCorners(matrix: Mat4, min: V3, max: V3) {
    for (x in listOf(min.x, max.x)) for (y in listOf(min.y, max.y)) for (z in listOf(min.z, max.z)) {
        includeTransformed(matrix, x, y, z)
    }
}

/** Uses authored GLB bounds for stock props and compiled vertices for CodeCad mesh bounds. */
internal fun propBounds(prop: Prop): Bounds3 {
    val bounds = Bounds3.Builder()
    val pose = poseMatrix(prop.position, prop.rotation, V3(1f, 1f, 1f) * prop.scale)
    fun primitive(node: Primitive, parent: Mat4) {
        val matrix = parent * poseMatrix(node.position, node.rotation, node.size)
        if (node.shape != Solid.GROUP) bounds.includeCorners(matrix, V3(-.5f, -.5f, -.5f), V3(.5f, .5f, .5f))
        node.children.forEach { primitive(it, matrix) }
    }
    when (val model = prop.model) {
        is Model.CodeMesh -> for (part in model.parts) {
            val p = part.positions
            for (i in p.indices step 3) bounds.includeTransformed(pose, p[i], p[i + 1], p[i + 2])
        }
        is Model.Blueprint -> primitive(model.root, pose)
        is Model.Stock -> {
            val (min, max) = stockBounds.getValue(model.asset)
            bounds.includeCorners(pose, min, max)
        }
    }
    return bounds.build()
}

// Rounded outward from the untransformed mesh POSITION accessor bounds.
private val stockBounds = mapOf(
    Asset.STANDOFF to (V3(-.35f, 0f, -.26f) to V3(.36f, 1.80f, .29f)),
    Asset.GLANCE to (V3(-.54f, 0f, -.29f) to V3(.28f, 1.81f, .45f)),
    Asset.REACH to (V3(-.48f, 0f, -.24f) to V3(.55f, 2.01f, .43f)),
    Asset.SPRINT to (V3(-.34f, 0f, -.61f) to V3(.33f, 1.61f, .80f)),
    Asset.STOOP to (V3(-.32f, 0f, -.14f) to V3(.31f, 1.17f, .79f)),
    Asset.BACK_TO_BACK to (V3(-.47f, 0f, -.36f) to V3(.47f, 1.80f, .36f)),
    Asset.SEATED to (V3(-.32f, 0f, -.28f) to V3(.31f, 1.46f, .61f)),
    Asset.KNEEL to (V3(-.35f, 0f, -.38f) to V3(.36f, 1.32f, .34f)),
    Asset.ARCH to (V3(-1.06f, 0f, -.20f) to V3(1.06f, 2.69f, .20f)),
    Asset.BLINDS to (V3(-1.18f, 0f, -.11f) to V3(1.18f, 2.27f, .11f)),
    Asset.STREETLAMP to (V3(-.23f, 0f, -.23f) to V3(.71f, 2.60f, .23f)),
    Asset.TABLE to (V3(-.96f, 0f, -.44f) to V3(.96f, .90f, .44f)),
    Asset.AMBER to (V3(-.19f, -.20f, 0f) to V3(.19f, .16f, .33f)),
    Asset.CYAN to (V3(-.22f, -.23f, 0f) to V3(.22f, .20f, .33f)),
    Asset.SOFT to (V3(-.25f, -.26f, 0f) to V3(.25f, .23f, .33f))
)
