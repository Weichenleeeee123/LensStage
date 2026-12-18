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

internal fun sightFocusPoint(prop: Prop): V3 {
    val head = heads[prop.actorAsset]?.first ?: return propBounds(prop).center
    return prop.position + head.turn(prop.rotation.y) * prop.scale
}

private fun Prop.face(point: V3): Prop {
    val (head, turn) = heads[actorAsset] ?: return this
    // In gaze coordinates the target and the off-centre eye have the same lateral
    // offset. Solve directly: iteration oscillates for a leaning actor at close range.
    val d = point + position * -1f
    val distance = hypot(d.x,d.z)
    if (distance < .02f) return this
    val lateral = head.turn(-turn).x * scale
    val angle = atan2(d.x,d.z) - asin((lateral / distance).coerceIn(-1f,1f))
    return copy(rotation = rotation.copy(y = SliderMath.normalizeYaw(Math.toDegrees(angle.toDouble()).toFloat() - turn)))
}

private val kinds = setOf("facing", "visible", "hidden", "peek", "path", "frame", "occlude", "under", "behind")

private class BlockingScene(props: List<Prop>, requests: List<BlockingIntent>, context: BlockingScene? = null) {
    val objects: MutableMap<Int, SightProp> = context?.objects ?:
        props.filter { it.lamp == null }.associate { it.id to SightProp(it) }.toMutableMap()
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

    private val relations = context?.intents ?: intents
    // Single-relation diagnostics still need to know who stands inside an open structure.
    fun occupantsOf(id: Int) = relations.filter { it.kind == "under" && it.target == id }
        .mapTo(mutableSetOf()) { it.subject }

    fun clear(start: V3, end: V3, from: Int, to: Int) =
        objects.none { (id, obj) -> id != from && id != to && obj.blocks(start, end) }

    private fun approach(start: V3, target: SightProp, scale: Float): List<Pair<V3,V3>> {
        val bounds = target.bounds
        val end = bounds.center.copy(y = target.bounds.min.y)
        val width = bounds.max.x - bounds.min.x
        val depth = bounds.max.z - bounds.min.z
        // Approach a thin portal squarely for the final stride. Test both legs,
        // including the threshold, so diagonal arrivals do not run through a jamb.
        val normal = when {
            target.prop.actorAsset != null -> null
            width > depth * 3f -> V3(z = sign(start.z - end.z))
            depth > width * 3f -> V3(x = sign(start.x - end.x))
            else -> null
        }
        if (normal != null) {
            val run = (start.x - end.x)*normal.x + (start.z - end.z)*normal.z
            if (run > .65f * scale) {
                val turn = end + normal * (.6f * scale)
                return corridor(start,turn,scale) + corridor(turn,end,scale)
            }
        }
        return corridor(start,end,scale)
    }

    private fun corridor(p: V3, q: V3, scale: Float): List<Pair<V3,V3>> = buildList {
        val side = (q + p * -1f).side()
        for (height in listOf(.12f,.42f,.84f,1.22f,1.63f)) for (offset in -2..2) {
            val d = (V3(y = height) + side * (.16f * offset)) * scale
            add(p + d to q + d)
        }
    }

    private fun path(a: SightProp, b: SightProp): Boolean {
        val start = a.prop.position
        val end = b.bounds.center.copy(y = b.bounds.min.y)
        fun walk(lines: List<Pair<V3,V3>>) = lines.all { (from,to) ->
            clear(from,to,a.prop.id,b.prop.id)
        }
        if (walk(approach(start,b,a.prop.scale))) return true
        // A concealed actor can step out from cover before walking towards the reader.
        if (relations.none { it.kind == "peek" && it.subject == a.prop.id && it.target == b.prop.id }) return false
        val side = (end + start * -1f).side()
        return listOf(.5f, -.5f, .9f, -.9f).any {
            val corner = start + side * it
            insideStageDeck(a.prop.copy(position = corner)) &&
                walk(corridor(start,corner,a.prop.scale)) && walk(approach(corner,b,a.prop.scale))
        }
    }

    private fun peeking(a: SightProp, b: SightProp, cover: SightProp): Boolean {
        if (!clear(a.focus, b.focus, a.prop.id, b.prop.id)) return false
        val side = (b.focus + a.prop.position * -1f).side()
        val body = a.prop.position + V3(y = (a.focus.y - a.prop.position.y) * .6f)
        return (-1..1).any { cover.blocks(body + side * (it * .19f * a.prop.scale), b.focus) }
    }

    private fun placePeek(a: SightProp, b: SightProp, cover: SightProp): SightProp {
        if (peeking(a, b, cover) || a.prop.actorAsset !in heads) return a
        // Allow movement on raised floors, without stepping off the supported surface.
        val floor = if (a.bounds.min.y > .02f) objects.values.firstOrNull {
            it.prop.id != a.prop.id && abs(it.bounds.max.y - a.bounds.min.y) < .01f &&
                it.blocks(a.prop.position + V3(y = .02f), a.prop.position + V3(y = -.03f))
        } ?: return a else null
        fun supported(p: Prop) = floor == null ||
            floor.blocks(p.position + V3(y = .02f), p.position + V3(y = -.03f))
        val side = (b.focus + a.prop.position * -1f).side()
        // Slide only the grounded observer, within half a metre.
        for (step in 1..10) for (sign in listOf(-1, 1)) {
            val delta = side * (.05f * sign * step)
            val prop = a.prop.copy(position = a.prop.position + delta).face(b.focus)
            if (!insideStageDeck(prop) || !supported(prop)) continue
            val candidate = SightProp(prop)
            if (!peeking(candidate, b, cover)) continue
            val center = prop.position + V3(y = prop.scale * .85f)
            if (objects.any { (id, obj) -> id != prop.id && (obj.nearCamera(center) ||
                    obj.blocks(center + delta * -1f, center)) }) continue
            return candidate
        }
        if (a.prop.direction == null) return a
        // Extend the two silhouette tangents from the reader past the cover. Bounds
        // propose positions only: the mesh must actually mask the body and clear the eyes.
        val origin = a.prop.position
        val eye = b.focus.copy(y = origin.y)
        val bounds = cover.bounds
        val rays = listOf(bounds.min.x, bounds.max.x).flatMap { x ->
            listOf(bounds.min.z, bounds.max.z).map { z -> V3(x, origin.y, z) + eye * -1f }
        }
        var best = a
        var distance = 3f
        for (ray in rays) {
            val normal = ray.side()
            if (hypot(ray.x, ray.z) < .01f) continue
            val projections = rays.map { it.x * normal.x + it.z * normal.z }
            if (projections.min() < -.001f && projections.max() > .001f) continue
            val outward = normal * (if (projections.sum() < 0f) 1f else -1f)
            val along = ray * (1f / hypot(ray.x, ray.z))
            for (step in 1..16) for (offset in listOf(.16f, .12f, .08f, .04f, 0f, -.04f)) {
                val at = eye + ray + along * (.1f * step) + outward * (offset * a.prop.scale)
                val travel = origin.distance(at)
                if (travel > distance) continue
                val prop = a.prop.copy(position = at).face(b.focus)
                if (!insideStageDeck(prop) || !supported(prop)) continue
                val candidate = SightProp(prop)
                if (!peeking(candidate, b, cover) || !fitsByCover(candidate, cover, origin)) continue
                best = candidate
                distance = travel
            }
        }
        return best
    }

    private fun fitsByCover(candidate: SightProp, cover: SightProp, origin: V3): Boolean {
        val prop = candidate.prop
        val at = prop.position
        val hip = V3(y = .9f * prop.scale)
        if (objects.any { (id, obj) -> id != prop.id && id != cover.prop.id &&
                obj.bounds.max.y > candidate.bounds.min.y + .01f &&
                (obj.bounds.distance(candidate.bounds) < .01f || obj.blocks(origin + hip, at + hip)) }) return false
        if (cover.bounds.distance(candidate.bounds) > 0f) return true
        // The turned GLANCE pose has a wide, empty corner in its world AABB.
        // Keep the whole torso outside the shelf envelope, even between boards.
        if (prop.actorAsset != Asset.GLANCE ||
            cover.bounds.distance(Bounds3(at, at + hip)) < .19f * prop.scale) return false
        // Probe the extended hands and rear foot from the authored GLANCE pose.
        return listOf(V3(-.48f, 1.12f, -.16f), V3(.08f, 1.13f, .32f), V3(-.18f, .1f, -.21f)).all {
            val point = at + it.turn(prop.rotation.y) * prop.scale
            cover.bounds.distance(Bounds3(point, point)) >= .08f * prop.scale && !cover.blocks(at + hip, point)
        }
    }

    private fun unnoticed(reader: SightProp, observer: SightProp, via: Int?): Boolean {
        val turn = heads[reader.prop.actorAsset]?.second ?: return false
        val peek = relations.firstOrNull { it.kind == "peek" && it.subject == observer.prop.id &&
            it.target == reader.prop.id && (via == null || it.via == via) } ?: return false
        // Eye-to-eye visibility is reciprocal. A peek escapes notice only outside
        // the reader's 120-degree attention cone, with the specified cover in use.
        val gaze = V3(z = 1f).turn(reader.prop.rotation.y + turn)
        val d = observer.focus + reader.focus * -1f
        return d.x * gaze.x + d.z * gaze.z < .5f * hypot(d.x, d.z) &&
            peeking(observer, reader, this[checkNotNull(peek.via)])
    }

    fun arrange(room: V3? = null) {
        fun covered(item: SightProp) = intents.all { link ->
            link.kind != "under" || link.subject != item.prop.id || this[link.target].covers(item.bounds)
        }
        fun keepBehind(cand: Prop, candFocus: V3, actorId: Int) = intents.all { link ->
            if (link.kind != "behind" || link.target != actorId) return@all true
            val gaze = V3(z = 1f).turn(cand.rotation.y + (heads[cand.actorAsset]?.second ?: 0f))
            val d = this[link.subject].bounds.center + candFocus * -1f
            d.x * gaze.x + d.z * gaze.z < -.05f
        }
        for ((kind, a, b) in intents) if (kind == "facing" || kind == "peek") {
            val prev = this[a]
            val targetFocus = this[b].focus
            val turned = prev.prop.face(targetFocus)
            if (turned != prev.prop && insideStageDeck(turned)) {
                val solids = objects.values.filter {
                    it.prop.id != prev.prop.id && it.prop.actorAsset == null &&
                        it.prop.buildRole != BuildRole.SHELL &&
                        it.bounds.min.y < prev.bounds.max.y && it.bounds.max.y > prev.bounds.min.y
                }
                val turnedSight = SightProp(turned)
                val newHits = solids.filter { s ->
                    s.bounds.overlaps(turnedSight.bounds, -.01f) && !s.bounds.overlaps(prev.bounds, -.01f)
                }
                var resolved = turnedSight
                if (newHits.isNotEmpty() || !covered(turnedSight)) {
                    // If every retreat is blocked, keep the safe pose and report the unmet facing intent.
                    resolved = prev
                    val blocker = newHits.firstOrNull()?.bounds?.center ?: targetFocus
                    val awayX = prev.prop.position.x - blocker.x
                    val awayZ = prev.prop.position.z - blocker.z
                    val len = hypot(awayX, awayZ)
                    val (ux, uz) = if (len > .02f) (awayX / len) to (awayZ / len) else {
                        val fb = prev.prop.position + targetFocus * -1f
                        val fl = hypot(fb.x, fb.z).coerceAtLeast(.02f)
                        (fb.x / fl) to (fb.z / fl)
                    }
                    val dirs = listOf(ux to uz, 0f to 1f, 0f to -1f, 1f to 0f, -1f to 0f)
                    var found = false
                    for (step in 1..20) {
                        if (found) break
                        val dist = .05f * step
                        for ((dxDir, dzDir) in dirs) {
                            val cand = prev.prop.copy(position = prev.prop.position + V3(dxDir * dist, 0f, dzDir * dist))
                                .face(targetFocus)
                            if (!insideStageDeck(cand)) continue
                            val candSight = SightProp(cand)
                            val cb = candSight.bounds
                            if (room != null && (cb.min.x < -room.x * .5f + .07f || cb.max.x > room.x * .5f - .07f ||
                                    cb.min.z < studioDeck.center.z - room.z * .5f + .07f || cb.max.z > studioDeck.center.z + room.z * .5f - .07f)
                            ) continue
                            if (covered(candSight) && keepBehind(cand, candSight.focus, a) &&
                                solids.none { it.bounds.overlaps(cb, -.01f) }
                            ) {
                                resolved = candSight
                                found = true
                                break
                            }
                        }
                    }
                }
                objects[a] = resolved
            }
        }
        for ((kind, a, b, via) in intents) if (kind == "peek") {
            val candidate = placePeek(this[a], this[b], this[checkNotNull(via)])
            if (covered(candidate)) objects[a] = candidate
        }
    }

    /** Shift only loose dressing, after actor turns. Roll back if a route remains
     * blocked or the change sacrifices an existing intentional occlusion. */
    fun clearRoutes(movable: Set<Int>, room: V3?) {
        if (movable.isEmpty()) return
        val routes = intents.filter { it.subject >= 0 && it.kind in setOf("path","visible","peek") }
        if (routes.isEmpty()) return
        fun rays(link: BlockingIntent): List<Pair<V3,V3>> {
            val a = this[link.subject]
            val b = this[link.target]
            val start = a.prop.position
            return if (link.kind == "path") approach(start,b,a.prop.scale)
                else listOf(a.focus to b.focus)
        }
        val all = routes.associateWith(::rays)
        val half = (room ?: studioDeck.size) * .5f
        val fixed = intents.filterNot { it.kind == "frame" }
            .flatMap { listOfNotNull(it.subject,it.target,it.via) }.toSet()
        fun protected(a: SightProp) = intents.any { link ->
            link.kind == "hidden" && link.subject >= 0 &&
                a.blocks(this[link.subject].focus,this[link.target].focus)
        }
        for ((link, lines) in all) {
            val blockers = objects.values.filter { item ->
                item.prop.id != link.subject && item.prop.id != link.target &&
                    lines.any { (p,q) -> item.blocks(p,q) }
            }
            if (blockers.isEmpty() || blockers.any { it.prop.id !in movable || it.prop.id in fixed ||
                    it.prop.actorAsset != null || it.bounds.min.y > .22f || protected(it) }) continue
            val normal = (lines.first().second + lines.first().first * -1f).side()
            for (item in blockers) {
                val id = item.prop.id
                val base = if (item.bounds.min.y > .005f) objects.values.firstOrNull { other ->
                    abs(other.bounds.max.y - item.bounds.min.y) < .005f &&
                        other.bounds.overlaps(item.bounds,.005f)
                } ?: break else null
                val delta = (1..16).asSequence().flatMap { step ->
                    sequenceOf(normal * (step * .125f),normal * (-step * .125f))
                }.firstOrNull { shift ->
                    val b = item.bounds.translated(shift)
                    if (base != null && !base.blocks(b.center.copy(y=b.min.y+.02f), b.center.copy(y=b.min.y-.02f)))
                        return@firstOrNull false
                    if (b.min.x < -half.x || b.max.x > half.x ||
                        b.min.z < studioDeck.center.z - half.z || b.max.z > studioDeck.center.z + half.z)
                        return@firstOrNull false
                    if (objects.any { (key,other) -> key != id && other.bounds.max.y > b.min.y + .02f &&
                            other.bounds.overlaps(b,.045f) }) return@firstOrNull false
                    // Query the original triangle tree in translated coordinates.
                    val inverse = shift * -1f
                    all.values.none { route -> route.any { (p,q) -> item.blocks(p + inverse,q + inverse) } }
                } ?: break
                objects[id] = SightProp(item.prop.copy(position = item.prop.position + delta))
            }
            if (blockers.any { objects[it.prop.id] === it }) {
                for (item in blockers) objects[item.prop.id] = item
            }
        }
    }

    /** For a mounted sight target, search along its wall, never off it. Keep actors,
     * physical anchors, camera occluders and explicitly constrained orientations fixed. */
    fun adjustWallTargets(axes: Map<Int,V3>, room: V3?) {
        if (room == null || axes.isEmpty()) return
        for ((id,axis) in axes) {
            val item = this[id]
            val observers = intents.filter { it.kind == "visible" && it.target == id && it.subject >= 0 }
            if (observers.isEmpty() || observers.all { clear(this[it.subject].focus,item.focus,it.subject,id) }) continue
            if (intents.any { it.via == id || (it.subject == id || it.target == id) &&
                (it.kind !in setOf("frame","visible") || it.subject == -1) }) continue
            fun actorIssues() = BlockingScene(emptyList(),intents,this).apply { checkActors() }.warnings.toSet()
            val initial = actorIssues()
            val shifts = (1..16).flatMap { listOf(axis * (.125f * it),axis * (-.125f * it)) }
            for (delta in shifts) {
                val b = item.bounds.translated(delta)
                if (b.min.x < -room.x/2+.07f || b.max.x > room.x/2-.07f ||
                    b.min.z < studioDeck.center.z-room.z/2+.07f ||
                    b.max.z > studioDeck.center.z+room.z/2-.07f) continue
                if (objects.any { (key, other) -> key != id && other.prop.buildRole != BuildRole.SHELL &&
                        other.bounds.max.y > b.min.y+.02f && b.overlaps(other.bounds,.03f) }) continue
                if (!observers.all { clear(this[it.subject].focus,b.center,it.subject,id) }) continue
                objects[id] = SightProp(item.prop.copy(position = item.prop.position + delta))
                val after = actorIssues()
                if (after.size < initial.size && initial.containsAll(after)) break
                objects[id] = item
            }
        }
    }

    private fun clearToTarget(from: SightProp, to: SightProp, a: Int, b: Int): Boolean {
        if (clear(from.focus, to.focus, a, b)) return true
        val bnd = to.bounds
        if (to.prop.actorAsset == null) {
            val topPoint = V3(bnd.center.x, maxOf(to.focus.y, bnd.max.y - .015f), bnd.center.z)
            if (clear(from.focus, topPoint, a, b)) return true
        }
        val w = bnd.max.x - bnd.min.x
        val d = bnd.max.z - bnd.min.z
        if (to.prop.actorAsset != null || bnd.max.y - bnd.min.y > .35f || minOf(w, d) < 3f) return false
        val surfaceY = bnd.max.y + .05f
        for (sx in listOf(-.32f, .32f)) for (sz in listOf(-.32f, .32f)) {
            if (clear(from.focus, V3(bnd.center.x + sx * w, surfaceY, bnd.center.z + sz * d), a, b)) return true
        }
        return false
    }

    /** If a free actor's sightline to an explicit visible target is blocked by scenery, nudge nearby while preserving layout and support. */
    fun unblockActors(room: V3?) {
        val dirs = listOf(
            1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f,
            .7071f to .7071f, .7071f to -.7071f, -.7071f to .7071f, -.7071f to -.7071f,
        )
        for (id in objects.keys.toList()) {
            val orig = objects[id] ?: continue
            if (orig.prop.actorAsset == null) continue
            val hasBlockedSight = intents.any {
                it.kind == "visible" && it.subject >= 0 && (it.subject == id || it.target == id) &&
                    !clearToTarget(this[it.subject], this[it.target], it.subject, it.target)
            }
            if (!hasBlockedSight) continue
            if (intents.any {
                    (it.subject == id && it.kind in setOf("peek", "hidden")) ||
                        (it.target == id && it.kind in setOf("peek", "hidden"))
                }
            ) continue
            val underCovers = intents.filter { it.kind == "under" && it.subject == id }.map { this[it.target] }
            val underCoverIds = underCovers.mapTo(mutableSetOf()) { it.prop.id }
            val initial = BlockingScene(emptyList(), intents, this).apply { checkActors() }.warnings.toSet()
            val faceTarget = intents.firstOrNull { it.kind == "facing" && it.subject == id }?.target
            var solved = false
            for (dist in listOf(.35f, .70f, 1.05f, 1.40f, 1.85f, 2.35f)) {
                if (solved) break
                for ((ux, uz) in dirs) {
                    var candProp = orig.prop.copy(position = orig.prop.position + V3(ux * dist, 0f, uz * dist))
                    if (faceTarget != null) candProp = candProp.face(this[faceTarget].focus)
                    if (!insideStageDeck(candProp)) continue
                    var candSight = SightProp(candProp)
                    var cb = candSight.bounds
                    if (orig.bounds.min.y > .025f && objects.values.none {
                            it.prop.id != id && abs(it.bounds.max.y - orig.bounds.min.y) <= .02f && it.bounds.overlaps(cb, .01f)
                        }) {
                        if (orig.bounds.min.y > .22f) continue
                        val floorY = objects.values.filter { other ->
                            other.prop.id != id && other.prop.actorAsset == null &&
                                other.bounds.max.y in .005f.. .15f &&
                                cb.max.x > other.bounds.min.x && cb.min.x < other.bounds.max.x &&
                                cb.max.z > other.bounds.min.z && cb.min.z < other.bounds.max.z
                        }.maxOfOrNull { it.bounds.max.y } ?: 0f
                        candProp = candProp.copy(position = candProp.position.copy(y = orig.prop.position.y - orig.bounds.min.y + floorY))
                        if (faceTarget != null) candProp = candProp.face(this[faceTarget].focus)
                        if (!insideStageDeck(candProp)) continue
                        candSight = SightProp(candProp)
                        cb = candSight.bounds
                    }
                    if (room != null && (cb.min.x < -room.x * .5f + .07f || cb.max.x > room.x * .5f - .07f ||
                            cb.min.z < studioDeck.center.z - room.z * .5f + .07f || cb.max.z > studioDeck.center.z + room.z * .5f - .07f ||
                            cb.max.y > room.y)) continue
                    if (underCovers.any { !it.covers(cb) }) continue
                    if (underCovers.any { cover ->
                            listOf(.45f, .95f, 1.45f).any { h ->
                                val y = cb.min.y + h * candProp.scale
                                cover.blocks(orig.prop.position.copy(y = y), candProp.position.copy(y = y)) ||
                                    cover.blocks(V3(cb.min.x, y, candProp.position.z), V3(cb.max.x, y, candProp.position.z)) ||
                                    cover.blocks(V3(candProp.position.x, y, cb.min.z), V3(candProp.position.x, y, cb.max.z))
                            }
                        }) continue
                    if (objects.values.any { other ->
                            other.prop.id != id && other.prop.id !in underCoverIds &&
                                other.bounds.max.y > cb.min.y + .025f && cb.overlaps(other.bounds, .07f)
                        }) continue
                    objects[id] = candSight
                    val after = BlockingScene(emptyList(), intents, this).apply { checkActors() }.warnings.toSet()
                    if (after.size < initial.size && initial.containsAll(after)) {
                        solved = true
                        break
                    }
                    objects[id] = orig
                }
            }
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
                fun facingLargeProp(): Boolean {
                    if (kind != "facing" || to.prop.actorAsset != null || abs(diff) > 45f) return false
                    val gaze = V3(z = 1f).turn(from.prop.rotation.y + (heads[from.prop.actorAsset]?.second ?: 0f))
                    var tMin = 0f
                    var tMax = 20f
                    fun clipRay(o: Float, d: Float, lo: Float, hi: Float): Boolean {
                        if (abs(d) < 1e-5f) return o in lo..hi
                        val t0 = (lo - o) / d
                        val t1 = (hi - o) / d
                        tMin = maxOf(tMin, minOf(t0, t1))
                        tMax = minOf(tMax, maxOf(t0, t1))
                        return tMin <= tMax
                    }
                    return clipRay(from.focus.x, gaze.x, to.bounds.min.x, to.bounds.max.x) &&
                        clipRay(from.focus.z, gaze.z, to.bounds.min.z, to.bounds.max.z) && tMax > 0f
                }
                if (from.prop.actorAsset !in heads || (abs(diff) > 6f && !facingLargeProp())) {
                    warnings += "${pair}未满足指定朝向"
                }
            }
            when (kind) {
                "behind" -> {
                    val gaze = V3(z=1f).turn(to.prop.rotation.y + (heads[to.prop.actorAsset]?.second ?: 0f))
                    val d = from.bounds.center + to.focus * -1f
                    if (d.x*gaze.x + d.z*gaze.z >= -.05f)
                        warnings += "${from.prop.label}未在${to.prop.label}背后"
                }
                "under" -> if (!to.covers(from.bounds)) warnings += "${from.prop.label}未处于${to.prop.label}下方"
                "visible" -> if (!clearToTarget(from, to, a, b)) warnings += "${pair}之间的视线受阻"
                "hidden" -> if ((via?.let { !this[it].blocks(from.focus, to.focus) }
                        ?: clear(from.focus, to.focus, a, b)) && !unnoticed(from, to, via))
                    warnings += "${pair}之间缺少指定遮挡"
                "peek" -> if (!peeking(from, to, this[checkNotNull(via)])) warnings += "${pair}未同时满足露眼和掩身"
                "path" -> if (!path(from, to)) warnings += "${pair}之间的直线走位通道受阻"
            }
        }
    }
}

private class Composition(private val scene: BlockingScene, private val target: V3, private val room: V3? = null) {
    private val framed = scene.intents.filter { it.kind == "frame" }
        .flatMap { listOf(it.subject, it.target) }.distinct()
    private val hidden = scene.intents.filter { it.kind == "occlude" || it.kind == "hidden" && it.subject == -1 }
        .map { it.target }
    private val behindSubjects = scene.intents.filter { it.kind == "behind" }
        .map { it.subject }.distinct().filter { it !in hidden }
    private val occludeActors = scene.intents.filter { it.kind == "occlude" }.map { it.subject }.toSet()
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

    fun issues(setup: CameraSetup, includeSceneChecks: Boolean = true, head: V3? = null): List<String> {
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
        if (head != null && !contains(head + V3(y = .15f))) errors += "人物头部出画"
        if (includeSceneChecks) {
            if (scene.objects.values.any { it.nearCamera(eye) }) errors += proximity
            val mainId = subject?.prop?.id ?: -1
            val mainOccupants = scene.occupantsOf(mainId)
            val mainBlocked = scene.objects.any { (otherId, obj) ->
                otherId != mainId && otherId !in mainOccupants && obj.blocks(eye, target)
            }
            if (mainId !in hidden && (!contains(target) || mainBlocked)) errors += blocked
        }
        fun seen(id: Int): Boolean {
            val item = scene[id]
            val occupants = scene.occupantsOf(id)
            val probe = if (occupants.isNotEmpty()) {
                item.focus.copy(y = item.bounds.max.y - .08f)
            } else item.focus
            if (!contains(probe)) return false
            return scene.objects.none { (otherId, obj) ->
                otherId != id && otherId !in occupants && obj.blocks(eye, probe)
            }
        }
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

    fun compositionPenalty(setup: CameraSetup, performerId: Int? = null): Float {
        val camera = setup.camera
        val eye = camera.position
        val m = Mat4.rotateEulerDeg(camera.pitch, camera.yaw, camera.roll).m
        fun project(p: V3): Triple<Float, Float, Float>? {
            val d = p + eye * -1f
            fun local(i: Int) = d.x * m[i] + d.y * m[i + 1] + d.z * m[i + 2]
            val depth = -local(8)
            if (depth < CAMERA_NEAR) return null
            val half = depth * 18f / setup.focal
            val nx = local(0) / half
            val ny = local(4) / (half * 9f / 16f)
            return Triple(nx, ny, depth)
        }
        val targetProj = project(target) ?: return 60f
        val targetDepth = targetProj.third
        val protectedIds = buildSet {
            addAll(framed)
            performerId?.let(::add)
            addAll(hidden)
            addAll(occludeActors)
            subject?.prop?.id?.let(::add)
        }
        var total = 0f
        for ((id, item) in scene.objects) {
            if (id in protectedIds || item.prop.buildRole == BuildRole.SHELL) continue
            if (item.bounds.distance(Bounds3(target, target)) < .05f) continue
            val b = item.bounds
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var minDepth = Float.POSITIVE_INFINITY
            for (x in listOf(b.min.x, b.max.x)) for (y in listOf(b.min.y, b.max.y)) for (z in listOf(b.min.z, b.max.z)) {
                val proj = project(V3(x, y, z)) ?: continue
                if (proj.first < minX) minX = proj.first
                if (proj.first > maxX) maxX = proj.first
                if (proj.second < minY) minY = proj.second
                if (proj.second > maxY) maxY = proj.second
                if (proj.third < minDepth) minDepth = proj.third
            }
            if (!minDepth.isFinite() || minDepth >= targetDepth - .15f) continue
            val ox = (minOf(maxX, .35f) - maxOf(minX, -.35f)).coerceAtLeast(0f)
            val oy = (minOf(maxY, .35f) - maxOf(minY, -.45f)).coerceAtLeast(0f)
            if (ox > .30f && oy > .30f) total += 35f
        }
        val focusBounds = (framed.map { scene[it].bounds } + listOfNotNull(subject?.bounds))
            .reduceOrNull(Bounds3::union)
        if (focusBounds != null) {
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var clipped = false
            for (x in listOf(focusBounds.min.x, focusBounds.max.x))
                for (y in listOf(focusBounds.min.y, focusBounds.max.y))
                    for (z in listOf(focusBounds.min.z, focusBounds.max.z)) {
                        val proj = project(V3(x, y, z))
                        if (proj == null) {
                            clipped = true
                            continue
                        }
                        if (proj.first < minX) minX = proj.first
                        if (proj.first > maxX) maxX = proj.first
                        if (proj.second < minY) minY = proj.second
                        if (proj.second > maxY) maxY = proj.second
                    }
            if (clipped || maxX - minX > 1.92f || maxY - minY > 1.92f || maxOf(maxX - minX, maxY - minY) < .32f) {
                total += 20f
            }
        }
        for (id in behindSubjects) {
            val b = scene[id].bounds
            var inFrame = 0
            val samplePts = buildList {
                add(b.center)
                for (x in listOf(b.min.x, b.max.x))
                    for (y in listOf(b.min.y, b.max.y))
                        for (z in listOf(b.min.z, b.max.z))
                            add(V3(x, y, z))
            }
            for (pt in samplePts) {
                val proj = project(pt) ?: continue
                if (abs(proj.first) <= .96f && abs(proj.second) <= .94f) inFrame++
            }
            if (inFrame < 2) total += 45f
        }
        if (room != null) {
            val minX = -room.x * .5f
            val maxX = room.x * .5f
            val maxZ = studioDeck.center.z + room.z * .5f
            val edgeHeights = listOf(.4f, 1.4f, minOf(room.y - .3f, 2.4f))
            val exposesSideEdge = listOf(minX, maxX).any { ex ->
                edgeHeights.any { ey ->
                    val proj = project(V3(ex, ey, maxZ)) ?: return@any false
                    abs(proj.first) <= 1.03f && abs(proj.second) <= 1.05f
                }
            }
            val exposesFrontFloor = eye.z > maxZ + .05f && listOf(minX * .5f, 0f, maxX * .5f).any { fx ->
                val proj = project(V3(fx, .02f, maxZ)) ?: return@any false
                abs(proj.first) <= 1.03f && abs(proj.second) <= 1.05f
            }
            val exposesCutaway = exposesSideEdge || exposesFrontFloor
            if (exposesCutaway) total += 65f
            if (eye.z > maxZ) total += 40f
            if (eye.y > minOf(2.20f, room.y - .65f)) total += 25f
            if (camera.pitch < -15f) total += 25f
        }
        // Foreground clutter is a soft cost. It must not outweigh a blocked subject.
        return total.coerceAtMost(115f)
    }

    fun choose(initial: CameraSetup): CameraSetup {
        val first = initial.copy(camera = initial.camera.bounded())
        val problems = issues(first)
        val firstPenalty = penalty(problems) + compositionPenalty(first)
        if (problems.isEmpty() && firstPenalty < 35f) return first
        val start = first.camera.position
        // When moving around a nearby performer, keep their head in the shot.
        // Explicit framing and intentional concealment take priority.
        val performer = if (blocked in problems && framed.isEmpty() && subject?.prop?.actorAsset == null) {
            scene.objects.values.singleOrNull { item ->
                item.prop.actorAsset != null && item.prop.id !in hidden &&
                    item.bounds.distance(Bounds3(target, target)) < 1.2f &&
                    item.blocks(start, target)
            }
        } else null
        val baseCenter = if (performer != null) (target + performer.focus) * .5f
            else framed.fold(target) { p, id -> p + scene[id].focus } * (1f / (framed.size + 1))
        val behindAvg = if (behindSubjects.isEmpty()) baseCenter
            else behindSubjects.fold(V3()) { p, id -> p + scene[id].focus } * (1f / behindSubjects.size)
        val roomCenter = room?.let {
            V3(0f, baseCenter.y.coerceIn(1.05f, minOf(1.65f, it.y * .45f)), studioDeck.center.z)
        }
        val centers = buildList {
            add(baseCenter)
            if (behindSubjects.isNotEmpty()) add((baseCenter * 2f + behindAvg) * (1f / 3f))
            if (roomCenter != null) {
                add(roomCenter)
                add((baseCenter + roomCenter) * .5f)
            }
        }.distinct()
        val offset = (start + baseCenter * -1f).let { if (hypot(it.x, it.z) < .3f) V3(0f, .3f, 4f) else it }
        var best = first
        var bestCost = firstPenalty
        val focals = if (room != null) listOf(first.focal, 24, 35).distinct() else listOf(first.focal, 24).distinct()
        // A side view at the original camera distance can be outside a small room.
        val distances = if (room != null) listOf(1f, .80f, .62f, .46f, .35f, 1.20f)
            else if (blocked in problems) listOf(1f, .75f, .55f, .4f, 1.35f, 1.65f)
            else listOf(1f, .75f, 1.35f, 1.65f)
        val hasShell = scene.objects.values.any { it.prop.buildRole == BuildRole.SHELL }
        val deltas = if (room != null) listOf(V3(), V3(y = .35f), V3(y = -.35f), V3(y = -.65f))
            else listOf(V3(), V3(y = .85f), V3(y = -.55f), offset * .65f)
        for (center in centers) {
            for (angle in listOf(0f, -10f, 10f, -24f, 24f, -45f, 45f, -80f, 80f, 150f)) {
                // Reversing an indoor shot can expose the open camera side of a three-wall set.
                val reverse = if (angle == 150f && hasShell) 45f else 0f
                for (delta in deltas) {
                    for (distScale in distances) {
                        val baseVec = offset * distScale + delta
                        val position = Camera(center + baseVec.turn(angle)).bounded().position
                        val camera = Camera.aimed(position, center).copy(roll = first.camera.roll)
                        for (focal in focals) {
                            val change = position.distance(start) + abs(focal - first.focal) * .08f
                            if (change >= bestCost) continue
                            val candidate = CameraSetup(camera, focal)
                            val score = change + reverse + penalty(issues(candidate, head = performer?.focus)) +
                                compositionPenalty(candidate, performer?.prop?.id)
                            if (score < bestCost) {
                                best = candidate
                                bestCost = score
                            }
                        }
                    }
                }
            }
            if (room != null) {
                val maxZ = studioDeck.center.z + room.z * .5f
                val xSpan = (room.x * .40f).coerceAtLeast(.5f)
                val inRoomYs = listOf(1.45f, 1.75f).map { it.coerceAtMost(room.y - .75f) }.distinct()
                val inRoomZs = listOf(maxZ - .18f, maxZ - .65f, maxZ - 1.25f)
                    .filter { it > studioDeck.center.z - room.z * .35f }
                val inRoomXs = listOf(-xSpan, -xSpan * .5f, 0f, xSpan * .5f, xSpan).distinct()
                for (px in inRoomXs) {
                    for (py in inRoomYs) {
                        for (pz in inRoomZs) {
                            val position = Camera(V3(px, py, pz)).bounded().position
                            val camera = Camera.aimed(position, center).copy(roll = first.camera.roll)
                            for (focal in focals) {
                                val change = position.distance(start) + abs(focal - first.focal) * .08f
                                if (change >= bestCost) continue
                                val candidate = CameraSetup(camera, focal)
                                val score = change + penalty(issues(candidate, head = performer?.focus)) +
                                    compositionPenalty(candidate, performer?.prop?.id)
                                if (score < bestCost) {
                                    best = candidate
                                    bestCost = score
                                }
                            }
                        }
                    }
                }
            }
        }
        return best
    }

    private fun penalty(errors: List<String>) = errors.fold(0f) { sum, issue -> sum + when (issue) {
        proximity -> 300f
        blocked -> 200f
        else -> 120f
    } }
}

/** Validate the final, possibly edited, world transforms without altering the scene. */
internal fun inspectBlocking(
    props: List<Prop>, intents: List<BlockingIntent>, camera: CameraSetup, target: V3
): List<String> {
    val scene = BlockingScene(props, intents)
    scene.checkActors()
    return (scene.warnings + Composition(scene, target).issues(camera)).distinct()
}

/** Share spatial indices while keeping each diagnostic attached to its own relation. */
internal fun inspectRelations(
    props: List<Prop>, intents: List<BlockingIntent>, setup: CameraSetup, target: V3
): List<List<String>> {
    val context = BlockingScene(props, intents)
    return intents.map { intent ->
        val scene = BlockingScene(props, listOf(intent), context)
        scene.checkActors()
        (scene.warnings + Composition(scene, target).issues(setup, includeSceneChecks = false)).distinct()
    }
}

internal fun solveBlocking(
    props: List<Prop>, intents: List<BlockingIntent>, initial: CameraSetup, target: V3,
    movable: Set<Int> = emptySet(), room: V3? = null, wallTargets: Map<Int,V3> = emptyMap()
): BlockingResult {
    val scene = BlockingScene(props, intents)
    scene.arrange(room)
    scene.clearRoutes(movable,room)
    scene.adjustWallTargets(wallTargets,room)
    scene.unblockActors(room)
    scene.checkActors()
    val shots = Composition(scene, target, room)
    val camera = shots.choose(initial)
    val warnings = (scene.warnings + shots.issues(camera)).distinct()
    return BlockingResult(props.map { scene.objects[it.id]?.prop ?: it }, camera, warnings)
}
