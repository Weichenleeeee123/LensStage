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
private const val CAMERA_CLEARANCE = .45f

internal fun insideStageDeck(prop: Prop): Boolean {
    val bounds = propBounds(prop)
    val half = studioDeck.size * .5f
    return bounds.min.x >= -half.x && bounds.max.x <= half.x &&
        bounds.min.z >= studioDeck.center.z - half.z && bounds.max.z <= studioDeck.center.z + half.z &&
        bounds.min.y >= -.05f && bounds.max.y <= 8f
}

/** Transforms are constrained by the rotated object's footprint, including offsets from its origin. */
internal fun boundStageProp(prop: Prop, ground: Boolean = false): Prop {
    val half = studioDeck.size * .5f
    val floorMinZ = studioDeck.center.z - half.z
    val floorMaxZ = studioDeck.center.z + half.z
    val atOrigin = prop.copy(position = V3())
    val footprint = propCollisionBounds(atOrigin).reduce(Bounds3::union)
    val span = footprint.max + footprint.min * -1f
    val inset = .002f
    val fit = minOf(1f, (studioDeck.size.x - 4f * inset) / span.x.coerceAtLeast(.001f),
        (studioDeck.size.z - 4f * inset) / span.z.coerceAtLeast(.001f))
    val y = when {
        prop.lamp != null -> prop.position.y.coerceIn(1.8f, 6f)
        ground -> 0f
        else -> prop.position.y.coerceIn(0f, 4f)
    }
    return prop.copy(scale = prop.scale * fit, position = V3(
        prop.position.x.coerceIn(-half.x + inset - footprint.min.x * fit, half.x - inset - footprint.max.x * fit),
        y,
        prop.position.z.coerceIn(floorMinZ + inset - footprint.min.z * fit, floorMaxZ - inset - footprint.max.z * fit)
    ))
}

/** Carries the unapplied fraction into the next motion sample. */
internal class GestureDeltaFilter(private val response: Float = .66f) {
    private var remaining = V3()

    fun push(delta: V3): V3 {
        remaining += delta
        val applied = remaining * response
        remaining = remaining * (1f - response)
        return applied
    }

    fun clear() {
        remaining = V3()
    }

    fun drain(): V3 = remaining.also { clear() }
}

internal fun fitHero(model: Model.CodeMesh, requested: V3, yaw: Float, maxWidth: Float, maxDepth: Float, slot: HeroSlot): Prop {
    val hero = Prop(0, model, V3(), V3(y = yaw), buildRole = BuildRole.HERO)
    val b = propBounds(hero)
    val area = slot.bounds
    val width = b.max.x - b.min.x
    val depth = b.max.z - b.min.z
    val height = b.max.y - b.min.y
    val scale = minOf(
        1f, (minOf(slot.width, maxWidth) - .06f) / width.coerceAtLeast(.001f),
        (minOf(slot.depth, maxDepth) - .06f) / depth.coerceAtLeast(.001f),
        slot.height / height.coerceAtLeast(.001f)
    )
    return hero.copy(scale = scale, position = V3(
        (requested.x - b.center.x * scale).coerceIn(area.min.x - b.min.x * scale, area.max.x - b.max.x * scale),
        area.min.y - b.min.y * scale,
        (requested.z - b.center.z * scale).coerceIn(area.min.z - b.min.z * scale, area.max.z - b.max.z * scale)
    ))
}

internal fun ensureClearCameraSightline(camera: Camera, target: V3, props: List<Prop>): Camera {
    val obstacles = cameraObstacles(target, props)
    val start = camera.bounded().position
    fun clear(p: V3) = sightlineClear(p, target, obstacles)
    if (clear(start)) return Camera.aimed(start, target)

    val offsets = buildList {
        for (back in 0..27) for (up in 0..8) for (side in -8..8) {
            add(V3(side * .30f, up * .40f, back * .35f))
        }
    }.sortedBy { it.x * it.x * 2f + it.y * it.y * 1.5f + it.z * it.z }
    val retreat = offsets.asSequence().map { Camera(start + it).bounded().position }.distinct().firstOrNull(::clear)
    if (retreat != null) return Camera.aimed(retreat, target)

    // Search the rest of the deck if a rear-facing or badly placed camera cannot retreat through its corridor.
    val wider = sequence {
        for (z in 9 downTo -7) for (y in 2..6) for (x in -7..7) {
            yield(V3(x.toFloat(), y.toFloat(), z.toFloat()))
        }
    }
    return Camera.aimed(wider.firstOrNull(::clear) ?: V3(0f, 3f, 9.5f), target)
}

internal fun cameraSightlineClear(position: V3, target: V3, props: List<Prop>): Boolean =
    sightlineClear(position, target, cameraObstacles(target, props))

private data class CameraObstacle(val bounds: Bounds3, val mayFrame: Boolean)

private fun cameraObstacles(target: V3, props: List<Prop>) =
    props.filter { it.lamp == null }.flatMap { prop ->
        val framesHero = prop.buildRole == BuildRole.HERO && propBounds(prop).contains(target)
        propCollisionBounds(prop).map { CameraObstacle(it, framesHero) }
    }

private fun Bounds3.contains(point: V3) =
    point.x in min.x..max.x && point.y in min.y..max.y && point.z in min.z..max.z

private fun sightlineClear(start: V3, target: V3, obstacles: List<CameraObstacle>): Boolean {
    if (kotlin.math.hypot(start.x - target.x, start.z - target.z) < .6f) return false
    val cameraPoint = Bounds3(start, start)
    return obstacles.none { (bounds, mayFrame) ->
        bounds.distance(cameraPoint) < CAMERA_CLEARANCE || (!mayFrame && intersectsSightline(bounds, start, target))
    }
}

/** Clips the finite camera ray to the three slabs of a world-space AABB. */
private fun intersectsSightline(bounds: Bounds3, start: V3, end: V3): Boolean {
    var enter = 0f
    var exit = .999f
    fun clip(a: Float, b: Float, min: Float, max: Float): Boolean {
        val direction = b - a
        if (abs(direction) < 1e-6f) return a in min..max
        val t0 = (min - a) / direction
        val t1 = (max - a) / direction
        enter = maxOf(enter, minOf(t0, t1))
        exit = minOf(exit, maxOf(t0, t1))
        return enter <= exit
    }
    return clip(start.x, end.x, bounds.min.x, bounds.max.x) &&
        clip(start.y, end.y, bounds.min.y, bounds.max.y) &&
        clip(start.z, end.z, bounds.min.z, bounds.max.z)
}

internal fun tableDeck(props: List<Prop>, fullSet: Boolean): SetSurface {
    if (fullSet) return studioDeck
    val occupied = props.asSequence().filter { it.lamp == null }.map(::propBounds)
        .reduceOrNull(Bounds3::union) ?: return openingDeck
    val x = max(openingDeck.size.x / 2, max(abs(occupied.min.x), abs(occupied.max.x)) + .16f)
    val front = max(openingDeck.size.z / 2, occupied.max.z + .16f)
    val back = minOf(-openingDeck.size.z / 2, occupied.min.z - .16f)
    return openingDeck.copy(center = openingDeck.center.copy(z = (front + back) / 2f), size = V3(2f * x, .14f, front - back))
}

// Presentation only: the underlying camera, coordinates, deck and project stay in metres.
enum class TableView(val label: String, val zoom: Float, val depth: Float) {
    STANDARD("标准", 1f, .14f), CLOSE("近看", 1.09f, .21f), OVERVIEW("全览", .82f, .02f);

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** Local height of the physical underside in the 98 cm tall MR window. */
data class TableAlignment(val baseCm: Int = -36) {
    init { require(baseCm in -46..0) }
    fun shift(cm: Int) = copy(baseCm = (baseCm + cm).coerceIn(-46, 0))
    fun surfaceY(deck: SetSurface, scale: Float) =
        baseCm * .01f - (deck.center.y - deck.size.y * .5f) * scale
}

internal fun tableScale(props: List<Prop>, deck: SetSurface): Float {
    val half = deck.size * .5f
    val deckRadius = horizontalRadius(Bounds3(deck.center + half * -1f, deck.center + half))
    val objectRadius = props.asSequence().filter { it.lamp == null }.map { horizontalRadius(propBounds(it)) }
        .maxOrNull() ?: 0f
    return (.54f / max(deckRadius, objectRadius)).coerceIn(.038f, .21f)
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

internal fun stockLocalBounds(asset: Asset): Pair<V3, V3> = stockBounds.getValue(asset)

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
