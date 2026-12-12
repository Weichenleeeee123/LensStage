package com.lensstage.app.domain

import kotlin.math.*

/** Prop IDs. The camera can observe a visible/hidden relation as subject -1. */
internal data class BlockingIntent(val kind: String, val subject: Int, val target: Int, val via: Int? = null)
internal data class BlockingResult(val props: List<Prop>, val camera: CameraSetup, val warnings: List<String>)

// Head centres and built-in turns in tools/generate_models.py. Faces look along +Z.
private val heads = mapOf(
    Asset.STANDOFF to (V3(0f, 1.648f, .028f) to 0f),
    Asset.GLANCE to (V3(-.057f, 1.657f, .029f) to 63f),
    Asset.REACH to (V3(.114f, 1.632f, .129f) to -15f),
    Asset.SPRINT to (V3(0f, 1.458f, .412f) to 0f),
    Asset.STOOP to (V3(0f, 1.023f, .668f) to 0f),
    Asset.SEATED to (V3(0f, 1.307f, -.132f) to -18f),
    Asset.KNEEL to (V3(0f, 1.166f, -.116f) to 12f)
)

private fun V3.turn(yaw: Float): V3 {
    val a = radians(yaw)
    return V3(x * cos(a) + z * sin(a), y, z * cos(a) - x * sin(a))
}

private fun V3.side() = V3(z, 0f, -x) * (1f / hypot(x, z).coerceAtLeast(.001f))
private fun V3.distance(b: V3) = hypot(hypot(x-b.x, z-b.z), y-b.y)
private val SightProp.focus: V3 get() {
    val head = heads[prop.actorAsset]?.first ?: return bounds.center
    return prop.position + head.turn(prop.rotation.y) * prop.scale
}

private fun Prop.face(point: V3): Prop {
    val (head, turn) = heads[actorAsset] ?: return this
    var yaw = rotation.y
    // Iterate because the eye is off the pivot in a seated or leaning pose.
    repeat(3) {
        val d = point + (position + head.turn(yaw) * scale) * -1f
        if (hypot(d.x, d.z) > .02f) yaw = SliderMath.normalizeYaw(Math.toDegrees(atan2(d.x, d.z).toDouble()).toFloat() - turn)
    }
    return copy(rotation = rotation.copy(y = yaw))
}

private val kinds = setOf("facing", "visible", "hidden", "peek", "path", "frame", "occlude")

private class BlockingScene(props: List<Prop>, requests: List<BlockingIntent>) {
    val objects = props.filter { it.lamp == null }.associate { it.id to SightProp(it) }.toMutableMap()
    operator fun get(id: Int) = objects.getValue(id)

    val warnings = mutableListOf<String>()
    val intents = requests.take(32).filter { (kind, a, b, via) ->
        val camera = a == -1 && (kind == "visible" || kind == "hidden")
        val valid = kind in kinds && (camera || a in objects) && b in objects && (a != b || kind == "frame") &&
            (via == null || via in objects && via != a && via != b) && (kind != "peek" || via != null)
        if (!valid) warnings += "无效调度关系 $kind（$a、$b）"
        valid
    }

    init {
        if (requests.size > 32) warnings += "调度关系超过 32 条"
    }

    fun clear(start: V3, end: V3, from: Int, to: Int) =
        objects.none { (id, obj) -> id != from && id != to && obj.blocks(start, end) }

    private fun path(a: SightProp, b: SightProp): Boolean {
        val start = a.prop.position
        val end = b.bounds.center.copy(y = b.bounds.min.y)
        val side = (end + start * -1f).side()
        // Sample shoulder width at shin, hip and head heights to catch low curbs and lintels.
        for (height in listOf(.16f, .84f, 1.63f)) for (offset in -1..1) {
            val delta = (V3(y = height) + side * (.28f * offset)) * a.prop.scale
            if (!clear(start + delta, end + delta, a.prop.id, b.prop.id)) return false
        }
        return true
    }

    private fun peeking(a: SightProp, b: SightProp, cover: SightProp): Boolean {
        if (!clear(a.focus, b.focus, a.prop.id, b.prop.id)) return false
        val side = (b.focus + a.prop.position * -1f).side()
        val body = a.prop.position + V3(y = (a.focus.y - a.prop.position.y) * .6f)
        return (-1..1).any { cover.blocks(body + side * (it * .19f * a.prop.scale), b.focus) }
    }

    private fun placePeek(a: SightProp, b: SightProp, cover: SightProp): SightProp {
        if (peeking(a, b, cover) || a.prop.position.y > .02f || a.prop.actorAsset !in heads) return a
        val side = (b.focus + a.prop.position * -1f).side()
        // Slide only the grounded observer, within half a metre.
        for (step in 1..10) for (sign in listOf(-1, 1)) {
            val delta = side * (.05f * sign * step)
            val prop = a.prop.copy(position = a.prop.position + delta).face(b.focus)
            if (!insideStageDeck(prop)) continue
            val candidate = SightProp(prop)
            if (!peeking(candidate, b, cover)) continue
            val center = prop.position + V3(y = prop.scale * .85f)
            if (objects.any { (id, obj) -> id != prop.id && (obj.nearCamera(center) ||
                    obj.blocks(center + delta * -1f, center)) }) continue
            return candidate
        }
        return a
    }

    fun arrange() {
        for ((kind, a, b) in intents) if (kind == "facing" || kind == "peek") {
            val turned = this[a].prop.face(this[b].focus)
            if (turned != this[a].prop && insideStageDeck(turned)) objects[a] = SightProp(turned)
        }
        for ((kind, a, b, via) in intents) if (kind == "peek") {
            objects[a] = placePeek(this[a], this[b], this[checkNotNull(via)])
        }
    }

    fun checkActors() {
        for ((kind, a, b, via) in intents) {
            if (a == -1) continue
            val from = this[a]
            val to = this[b]
            val pair = "${from.prop.label}与${to.prop.label}"
            if (kind == "facing" || kind == "peek") {
                val turned = from.prop.face(to.focus)
                val diff = SliderMath.normalizeYaw(turned.rotation.y - from.prop.rotation.y)
                if (from.prop.actorAsset !in heads || abs(diff) > 6f) warnings += "${pair}未满足指定朝向"
            }
            when (kind) {
                "visible" -> if (!clear(from.focus, to.focus, a, b)) warnings += "${pair}之间的视线受阻"
                "hidden" -> if (via?.let { !this[it].blocks(from.focus, to.focus) }
                        ?: clear(from.focus, to.focus, a, b)) warnings += "${pair}之间缺少指定遮挡"
                "peek" -> if (!peeking(from, to, this[checkNotNull(via)])) warnings += "${pair}未同时满足露眼和掩身"
                "path" -> if (!path(from, to)) warnings += "${pair}之间的直线走位通道受阻"
            }
        }
    }
}

private class Composition(private val scene: BlockingScene, private val target: V3) {
    private val framed = scene.intents.filter { it.kind == "frame" }
        .flatMap { listOf(it.subject, it.target) }.distinct()
    private val hidden = scene.intents.filter { it.kind == "occlude" || it.kind == "hidden" && it.subject == -1 }
        .map { it.target }
    private val subject = scene.objects.values.filter {
        it.prop.buildRole != BuildRole.SHELL && it.bounds.distance(Bounds3(target, target)) < .01f
    }.minByOrNull { it.focus.distance(target) }
    // A head or centre point alone can fit a long lens while most of the object is cropped.
    private val framingPoints = framed.associateWith { id ->
        val item = scene[id]
        val bounds = item.bounds
        val center = bounds.center
        if (item.prop.actorAsset != null) {
            listOf(center, item.focus, item.focus + V3(y = .11f * item.prop.scale))
        } else {
            val extent = (bounds.max + bounds.min * -1f) * .44f
            listOf(center, center + V3(x = extent.x), center + V3(x = -extent.x),
                center + V3(y = extent.y), center + V3(y = -extent.y),
                center + V3(z = extent.z), center + V3(z = -extent.z))
        }
    }
    private val proximity = "机位过于贴近布景"
    private val blocked = "主目标受遮挡或在画外"

    fun issues(setup: CameraSetup): List<String> {
        val camera = setup.camera
        val eye = camera.position
        val m = Mat4.rotateEulerDeg(camera.pitch, camera.yaw, camera.roll).m
        fun contains(point: V3): Boolean {
            val d = point + eye * -1f
            fun local(i: Int) = d.x * m[i] + d.y * m[i+1] + d.z * m[i+2]
            val depth = -local(8)
            val half = depth * 18f / setup.focal
            return depth in CAMERA_NEAR..CAMERA_FAR && abs(local(0)) <= half * .95f && abs(local(4)) <= half * .53f
        }
        val errors = mutableListOf<String>()
        if (scene.objects.values.any { it.nearCamera(eye) }) errors += proximity
        val mainId = subject?.prop?.id ?: -1
        if (mainId !in hidden && (!contains(target) || !scene.clear(eye, target, -1, mainId))) errors += blocked
        fun seen(id: Int) = contains(scene[id].focus) && scene.clear(eye, scene[id].focus, -1, id)
        for ((id, points) in framingPoints) {
            val item = scene[id]
            if (!points.all(::contains) || id !in hidden && !seen(id))
                errors += "未能同框（${item.prop.label} #$id）"
        }
        for ((kind, a, b, via) in scene.intents) {
            val dest = scene[b]
            when (kind) {
                "visible" -> if (a == -1 && !seen(b)) errors += "镜头看不到${dest.prop.label}"
                "hidden" -> if (a == -1) {
                    val concealed = listOf(dest.focus, dest.bounds.center).all { point ->
                        contains(point) && (via?.let { scene[it].blocks(eye, point) } ?: !scene.clear(eye, point, -1, b))
                    }
                    if (!concealed) errors += "未能按意图藏住${dest.prop.label}"
                }
                "occlude" -> if (!contains(dest.focus) || !scene[a].blocks(eye, dest.focus))
                    errors += "${scene[a].prop.label}未遮挡${dest.prop.label}"
                "peek" -> if (!seen(a)) errors += "镜头看不到偷看的${scene[a].prop.label}"
            }
        }
        return errors
    }

    fun choose(initial: CameraSetup): CameraSetup {
        val first = initial.copy(camera = initial.camera.bounded())
        val problems = issues(first)
        if (problems.isEmpty()) return first
        val start = first.camera.position
        val center = framed.fold(target) { p, id -> p + scene[id].focus } * (1f / (framed.size + 1))
        val offset = (start + center * -1f).let { if (hypot(it.x, it.z) < .3f) V3(0f, .3f, 4f) else it }
        fun penalty(errors: List<String>) = errors.fold(0) { sum, issue -> sum + when (issue) {
            proximity -> 300
            blocked -> 100
            else -> 50
        } }
        var best = first
        var bestCost = penalty(problems).toFloat()
        val focals = listOf(first.focal, 24).distinct()
        for (angle in listOf(0f, -10f, 10f, -24f, 24f, -45f, 45f, -80f, 80f, 150f)) {
            for (delta in listOf(V3(), V3(y = .85f), V3(y = -.55f), offset * .65f)) {
                val position = Camera(center + (offset + delta).turn(angle)).bounded().position
                val camera = Camera.aimed(position, center).copy(roll = first.camera.roll)
                for (focal in focals) {
                    val change = position.distance(start) + abs(focal - first.focal) * .08f
                    if (change >= bestCost) continue
                    val candidate = CameraSetup(camera, focal)
                    val score = change + penalty(issues(candidate))
                    if (score < bestCost) {
                        best = candidate
                        bestCost = score
                    }
                }
            }
        }
        return best
    }
}

/** Validate the final, possibly edited, world transforms without altering the scene. */
internal fun inspectBlocking(
    props: List<Prop>, intents: List<BlockingIntent>, camera: CameraSetup, target: V3
): List<String> {
    val scene = BlockingScene(props, intents)
    scene.checkActors()
    return (scene.warnings + Composition(scene, target).issues(camera)).distinct()
}

internal fun solveBlocking(
    props: List<Prop>, intents: List<BlockingIntent>, initial: CameraSetup, target: V3
): BlockingResult {
    val scene = BlockingScene(props, intents)
    scene.arrange()
    scene.checkActors()
    val shots = Composition(scene, target)
    val camera = shots.choose(initial)
    val warnings = (scene.warnings + shots.issues(camera)).distinct()
    return BlockingResult(props.map { scene.objects[it.id]?.prop ?: it }, camera, warnings)
}
