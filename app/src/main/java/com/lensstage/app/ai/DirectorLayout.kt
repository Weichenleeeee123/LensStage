package com.lensstage.app.ai

import com.lensstage.app.domain.*

/** Coordinates are in metres. The room is centred on the deck and has an open camera side. */
internal class DirectorLayout(private val graph: DirectorGraph, private val script: String = "") {
    private val byKey = graph.nodes.mapIndexed { id, node -> node.key to id }.toMap()
    private val centerZ = studioDeck.center.z
    private val room = graph.room
    val notices = mutableSetOf<String>()
    val nodes = graph.nodes.map { adjusted(it) }
    private val walls = makeWalls()

    private fun adjusted(node: SetNode): SetNode {
        if (node.kind == "block" && node.at.y < 0f && node.at.y + node.size.y <= .02f &&
            minOf(node.size.x,node.size.z) >= 1f && node.on == null && node.wall == null) {
            // The deck clips geometry below zero. Preserve its surface, not the buried volume.
            return node.copy(at = node.at.copy(y = 0f), size = node.size.copy(y = .015f), role = BuildRole.SHELL)
        }
        val r = room ?: return node
        // A room envelope duplicated as a solid would fill the entire acting area.
        // Keep the node ID as a thin floor, with the real walls supplied by makeWalls().
        if (node.kind in setOf("block", "mesh") && node.wall == null && node.on == null &&
            node.at.y <= .01f && kotlin.math.abs(node.at.x) < .2f &&
            kotlin.math.abs(node.at.z - centerZ) < .2f &&
            node.size.x >= r.x * .90f && node.size.z >= r.z * .90f && node.size.y >= r.y * .85f &&
            graph.nodes.any { it.pose != null }) {
            return node.copy(kind = "block", size = V3(r.x - .2f, .015f, r.z - .2f), yaw = 0f, role = BuildRole.SHELL)
        }
        val wall = node.wall ?: if (node.kind == "window" || node.kind == "door") "back" else return node
        val opening = node.kind in setOf("window", "door")
        val span = if (wall == "back") r.x else r.z
        val orientedSize = if (wall in setOf("left", "right") && !opening &&
            node.size.x <= .45f && node.size.z >= 1f && node.size.z > node.size.x * 2.5f
        ) V3(node.size.z, node.size.y, node.size.x) else node.size
        val size = orientedSize.let {
            V3(minOf(it.x, span - .25f), minOf(it.y, r.y - .15f), it.z)
        }
        val thickness = if (opening) 0f else size.z / 2 + .09f
        val y = if (node.kind == "door") 0f else node.at.y.coerceIn(0f, r.y - size.y - .1f)
        val half = ((span - size.x) / 2 - .10f).coerceAtLeast(0f)
        val along = (if (wall == "back") node.at.x else node.at.z - centerZ).coerceIn(-half, half)
        val at = when (wall) {
            "left" -> V3(-r.x / 2 + thickness, y, centerZ + along)
            "right" -> V3(r.x / 2 - thickness, y, centerZ + along)
            else -> V3(along, y, centerZ - r.z / 2 + thickness)
        }
        return node.copy(wall = wall, at = at, size = size, yaw = when (wall) { "left" -> 90f; "right" -> -90f; else -> 0f })
    }

    private fun makeWalls(): List<Prop> {
        val r = room ?: return emptyList()
        fun dec(v: Float) = v.toString().toBigDecimal().toPlainString()
        val finish = resolveRoomFinish(graph, script)
        val (plaster, trim) = when (finish) {
            Finish.INDUSTRIAL -> when (graph.style) {
                Style.SUN -> "0.58,0.60,0.62" to "0.22,0.25,0.28"
                else -> "0.36,0.39,0.42" to "0.16,0.18,0.21"
            }
            Finish.STONE -> when (graph.style) {
                Style.SUN -> "0.72,0.72,0.68" to "0.36,0.38,0.37"
                Style.RAIN -> "0.52,0.55,0.58" to "0.24,0.25,0.28"
                Style.NEON -> "0.28,0.30,0.34" to "0.14,0.15,0.18"
            }
            else -> when (graph.style) {
                Style.SUN -> "0.78,0.72,0.62" to "0.34,0.23,0.15"
                Style.RAIN -> "0.52,0.55,0.58" to "0.24,0.25,0.28"
                Style.NEON -> "0.28,0.30,0.34" to "0.14,0.15,0.18"
            }
        }
        return listOf("back", "left", "right").mapIndexed { i, side ->
            val span = if (i == 0) r.x else r.z
            val sideNodes = nodes.filter { it.wall == side && it.kind in setOf("door", "window") }
            val holes = sideNodes.map {
                val x = when (i) { 0 -> it.at.x; 1 -> centerZ - it.at.z; else -> it.at.z - centerZ }
                x to it
            }
            val holeSpecs = holes.map { (x, n) -> "[${dec(x)},${dec(n.at.y)},${dec(n.size.x)},${dec(n.size.y)}]" }
            val bodyCode = if (holeSpecs.isEmpty()) "wall(${dec(span)},${dec(r.y)},.14)" else
                "panel(${dec(span)},${dec(r.y)},.14,[${holeSpecs.joinToString(",")}])"

            // Add crown molding and floor baseboard strips (split cleanly around floor-level doors).
            val floorHoles = holes
                .filter { (_, n) -> n.at.y < .14f }
                .map { (x, n) -> (x - n.size.x * .5f - .02f) to (x + n.size.x * .5f + .02f) }
                .sortedBy { it.first }
            val trimSnippets = mutableListOf<String>()
            trimSnippets += "translate(0,${dec(r.y - .05f)},.082) { box(${dec(span)},.10,.024) }"
            var cursor = -span * .5f
            for ((hStart, hEnd) in floorHoles) {
                val segEnd = hStart.coerceAtMost(span * .5f)
                if (segEnd - cursor > .04f) {
                    val w = segEnd - cursor
                    trimSnippets += "translate(${dec((cursor + segEnd) * .5f)},.055,.082) { box(${dec(w)},.11,.024) }"
                }
                cursor = maxOf(cursor, hEnd)
            }
            if (span * .5f - cursor > .04f) {
                val w = span * .5f - cursor
                trimSnippets += "translate(${dec((cursor + span * .5f) * .5f)},.055,.082) { box(${dec(w)},.11,.024) }"
            }
            val pilasterH = (r.y - .11f - .10f).coerceAtLeast(.1f)
            val pilasterY = .11f + pilasterH * .5f
            if (holes.none { (x, n) -> x - n.size.x * .5f < -span * .5f + .12f }) {
                trimSnippets += "translate(${dec(-span * .5f + .04f)},${dec(pilasterY)},.082) { box(.08,${dec(pilasterH)},.024) }"
            }
            if (holes.none { (x, n) -> x + n.size.x * .5f > span * .5f - .12f }) {
                trimSnippets += "translate(${dec(span * .5f - .04f)},${dec(pilasterY)},.082) { box(.08,${dec(pilasterH)},.024) }"
            }
            val script = "material($plaster); $bodyCode\nmaterial($trim)\n${trimSnippets.joinToString("\n")}"
            val model = try {
                CodeCadEngine.compileToModel(listOf("后墙", "左墙", "右墙")[i], script).first
            } catch (e: CodeCadException) {
                throw CustomMeshUnavailable("门窗无法嵌入墙面，检查开口是否重叠 · ${e.message?.take(90)}")
            }
            val at = when (i) {
                0 -> V3(0f, 0f, centerZ - r.z / 2)
                1 -> V3(-r.x / 2, 0f, centerZ)
                else -> V3(r.x / 2, 0f, centerZ)
            }
            Prop(nodes.size + i, model, at, V3(y = when (i) { 0 -> 0f; 1 -> 90f; else -> -90f }), buildRole = BuildRole.SHELL)
        }
    }

    // Only static meshes are cached. An incoming detailed mesh replaces its own guide.
    private val built = mutableMapOf<Int, Model.CodeMesh>()
    private val waiting = mutableMapOf<Int, Model.CodeMesh>()
    private val sourceIds = nodes.mapIndexed { id, n -> n.copyOf?.let(byKey::getValue) ?: id }
    val custom = nodes.indices.filter { nodes[it].kind == "mesh" && nodes[it].copyOf == null }
    fun instances(id: Int) = sourceIds.indices.filter { sourceIds[it] == id }
    fun install(id: Int, model: Model.CodeMesh) { built[id] = model }

    fun snapshots(): List<Prop> {
        notices.clear()
        val laidOut = mutableMapOf<Int, Prop>()
        val active = mutableSetOf<Int>()
        val dependents = nodes.indices.filter { nodes[it].on != null }.groupBy { byKey.getValue(nodes[it].on!!) }

        fun place(id: Int): Prop {
            laidOut[id]?.let { return it }
            val n = nodes[id]
            if (!active.add(id)) throw CustomMeshUnavailable("物件相互支撑形成循环")
            val support = n.on?.let { key ->
                place(byKey[key] ?: throw CustomMeshUnavailable("${n.name} 找不到承托物"))
            }
            val anchor = n.near?.let { key ->
                place(byKey[key] ?: throw CustomMeshUnavailable("${n.name} 找不到参考物"))
            }
            val links = graph.relations.mapNotNull { link ->
                val kind = when {
                    link.subject == id -> link.kind
                    link.subject == -1 && link.target == id -> "camera_${link.kind}"
                    else -> return@mapNotNull null
                }
                DirectionLink(kind, nodes[link.target].key, link.via?.let { nodes[it].key })
            }
            val tag = DirectionTag(n.key, graph.beat, links)
            val baseY = support?.let { propBounds(it).max.y } ?: n.at.y.coerceAtLeast(0f)
            var prop: Prop

            if (n.pose != null) {
                var targetAt = n.at.copy(y = baseY)
                var yaw = n.yaw
                if (anchor != null) {
                    val tb = propBounds(anchor)
                    val (dirX, dirZ) = sideDirection(anchor.rotation.y, n.side, tb.center, targetAt)
                    if (n.yaw == 0f) {
                        yaw = SliderMath.normalizeYaw(Math.toDegrees(kotlin.math.atan2(-dirX.toDouble(), -dirZ.toDouble())).toFloat())
                    }
                    val probe = propBounds(stock(id, n.pose, V3(), yaw))
                    val anchorHalf = kotlin.math.abs(dirX) * (tb.max.x - tb.min.x) * .5f +
                        kotlin.math.abs(dirZ) * (tb.max.z - tb.min.z) * .5f
                    val selfHalf = kotlin.math.abs(dirX) * (probe.max.x - probe.min.x) * .5f +
                        kotlin.math.abs(dirZ) * (probe.max.z - probe.min.z) * .5f
                    val gap = n.gap ?: .08f
                    val cx = tb.center.x + dirX * (anchorHalf + selfHalf + gap)
                    val cz = tb.center.z + dirZ * (anchorHalf + selfHalf + gap)
                    targetAt = V3(cx - probe.center.x, baseY, cz - probe.center.z)
                }
                prop = stock(id, n.pose, targetAt, yaw).copy(actorName = n.name, direction = tag)
            } else {
                val src = sourceIds[id]
                val model = if (n.kind == "mesh") {
                    built[src] ?: waiting.getOrPut(src) { basicSetModel(nodes[src].copy(kind = "block")) }
                } else built.getOrPut(src) { basicSetModel(nodes[src]) }
                val named = if (n.copyOf == null) model else Model.CodeMesh(n.name, model.code, model.parts, model.emissionBounds)
                val raw = Prop(id, named, V3(), V3(y = n.yaw), buildRole = n.role, direction = tag)
                val bounds = propBounds(raw)
                val span = bounds.max + bounds.min * -1f
                val maxW = (room?.x ?: 13.8f) - .18f
                val maxD = (room?.z ?: 11.8f) - .18f
                val maxH = (room?.y ?: 7.99f) - baseY
                if (maxH < .04f) throw CustomMeshUnavailable("${n.name} 超出可用层高")
                val scale = minOf(1f, maxW / span.x.coerceAtLeast(.001f), maxD / span.z.coerceAtLeast(.001f),
                    maxH / span.y.coerceAtLeast(.001f))
                val opening = n.kind == "door" || n.kind == "window"
                val scaledSpan = span * scale
                var center = n.at.copy(y = baseY)
                if (n.wall != null && room != null && !opening) {
                    // The bounds already include wall yaw. Side walls run along world Z.
                    val back = n.wall == "back"
                    val t = (if (back) scaledSpan.z else scaledSpan.x) * .5f + .09f
                    val remaining = if (back) room.x - scaledSpan.x else room.z - scaledSpan.z
                    val alongLimit = (remaining * .5f - .10f).coerceAtLeast(0f)
                    val along = (if (n.wall == "back") n.at.x else n.at.z - centerZ).coerceIn(-alongLimit, alongLimit)
                    center = when (n.wall) {
                        "left" -> V3(-room.x / 2 + t, baseY, centerZ + along)
                        "right" -> V3(room.x / 2 - t, baseY, centerZ + along)
                        else -> V3(along, baseY, centerZ - room.z / 2 + t)
                    }
                } else if (anchor != null) {
                    val tb = propBounds(anchor)
                    val (dirX, dirZ) = sideDirection(anchor.rotation.y, n.side, tb.center, center)
                    val anchorHalf = kotlin.math.abs(dirX) * (tb.max.x - tb.min.x) * .5f +
                        kotlin.math.abs(dirZ) * (tb.max.z - tb.min.z) * .5f
                    val selfHalf = kotlin.math.abs(dirX) * scaledSpan.x * .5f +
                        kotlin.math.abs(dirZ) * scaledSpan.z * .5f
                    val gap = n.gap ?: .12f
                    center = V3(
                        tb.center.x + dirX * (anchorHalf + selfHalf + gap),
                        baseY,
                        tb.center.z + dirZ * (anchorHalf + selfHalf + gap)
                    )
                }
                val dx = ((maxW - scaledSpan.x) / 2).coerceAtLeast(0f)
                val dz = ((maxD - scaledSpan.z) / 2).coerceAtLeast(0f)
                center = if (opening) center else V3(
                    center.x.coerceIn(-dx, dx), center.y,
                    centerZ + (center.z - centerZ).coerceIn(-dz, dz)
                )
                if (support != null) {
                    val b = propBounds(support)
                    val xzDist = Bounds3(V3(b.min.x, 0f, b.min.z), V3(b.max.x, 0f, b.max.z))
                        .distance(Bounds3(V3(center.x, 0f, center.z), V3(center.x, 0f, center.z)))
                    if (xzDist > 1.5f) throw CustomMeshUnavailable("${n.name} 不在${support.label}上方")
                    val halfW = scaledSpan.x * .5f
                    val halfD = scaledSpan.z * .5f
                    val clampedX = if (b.max.x - b.min.x >= scaledSpan.x + .04f) {
                        center.x.coerceIn(b.min.x + halfW + .02f, b.max.x - halfW - .02f)
                    } else center.x.coerceIn(b.min.x, b.max.x)
                    val clampedZ = if (b.max.z - b.min.z >= scaledSpan.z + .04f) {
                        center.z.coerceIn(b.min.z + halfD + .02f, b.max.z - halfD - .02f)
                    } else center.z.coerceIn(b.min.z, b.max.z)
                    val topY = if (support.model is Model.CodeMesh) {
                        SightProp(support).topSurfaceY(clampedX, clampedZ, halfW, halfD)
                    } else baseY
                    center = V3(clampedX, topY, clampedZ)
                }
                if (scale < .94f && (n.kind != "mesh" || src in built)) notices += "${n.name} 已按片场等比缩小"
                prop = raw.copy(scale = scale, position = center + V3(bounds.center.x, bounds.min.y, bounds.center.z) * -scale)
            }
            if (!insideStageDeck(prop)) throw CustomMeshUnavailable("${n.name} 超出片场")
            active.remove(id)
            laidOut[id] = prop
            return prop
        }

        val resolved = nodes.indices.map(::place).toMutableList()
        resolvePropCollisions(resolved, dependents)
        return resolved + walls
    }

    private fun sideDirection(anchorYaw: Float, side: String?, anchorCenter: V3, fallbackAt: V3): Pair<Float, Float> {
        val rad = Math.toRadians(anchorYaw.toDouble()).toFloat()
        val s = kotlin.math.sin(rad)
        val c = kotlin.math.cos(rad)
        return when (side) {
            "front" -> s to c
            "back" -> -s to -c
            "right" -> c to -s
            "left" -> -c to s
            else -> {
                val dx = fallbackAt.x - anchorCenter.x
                val dz = fallbackAt.z - anchorCenter.z
                val len = kotlin.math.hypot(dx, dz)
                if (len > .05f) (dx / len) to (dz / len) else s to c
            }
        }
    }

    private fun resolvePropCollisions(props: MutableList<Prop>, dependents: Map<Int, List<Int>>) {
        // Only translations change in this pass. Avoid scanning all mesh vertices per pair.
        val bounds = props.map(::propBounds).toMutableList()
        val halfX = (room?.x ?: studioDeck.size.x) * .5f - .09f
        val halfZ = (room?.z ?: studioDeck.size.z) * .5f - .09f
        val solids = nodes.indices.filter { nodes[it].pose == null && nodes[it].kind !in setOf("door", "window") }
        val parent = nodes.map { it.on?.let(byKey::getValue) }.toMutableList()
        val children = dependents.mapValues { it.value.toMutableList() }.toMutableMap()
        fun group(id: Int): List<Int> = listOf(id) + children[id].orEmpty().flatMap(::group)

        // A broad ground layer can support a prop without an explicit "on" edge.
        // Require a surface under its centre, not just an overlap with a hollow outline.
        val layers = solids.filter { id ->
            val b = bounds[id]
            parent[id] == null && b.min.y <= .001f && b.max.y in .005f.. .22f &&
                minOf(b.max.x - b.min.x, b.max.z - b.min.z) >= maxOf(1f, b.max.y * 8)
        }.associateWith { SightProp(props[it]) }
        for (id in solids) {
            val b = bounds[id]
            if (id in layers || parent[id] != null || nodes[id].wall != null || nodes[id].under != null) continue
            val floor = layers.keys.filter { k ->
                val top = bounds[k]
                top.max.y > b.min.y + .001f && areaOf(top) > areaOf(b) &&
                    layers.getValue(k).blocks(b.center.copy(y = -.01f), b.center.copy(y = top.max.y + .01f))
            }.maxByOrNull { bounds[it].max.y } ?: continue
            val lift = V3(y = bounds[floor].max.y - b.min.y)
            val members = group(id)
            if (members.any { bounds[it].max.y + lift.y > (room?.y ?: 8f) }) continue
            for (m in members) {
                props[m] = props[m].copy(position = props[m].position + lift)
                bounds[m] = bounds[m].translated(lift)
            }
            parent[id] = floor
            children.getOrPut(floor) { mutableListOf() }.add(id)
        }
        fun unrelated(a: Int, b: Int) = nodes[a].role != BuildRole.SHELL && nodes[b].role != BuildRole.SHELL &&
            parent[a] != b && parent[b] != a &&
            nodes[a].under != nodes[b].key && nodes[b].under != nodes[a].key

        val groups = solids.associateWith(::group)
        fun priority(i: Int) = (if (props[i].buildRole == BuildRole.HERO) 4 else 0) +
            (if (nodes[i].wall != null) 3 else 0) + (if (i in children) 2 else 0)

        fun canMove(id: Int, shift: V3): Boolean {
            val members = groups.getValue(id)
            for (m in members) {
                val next = bounds[m].translated(shift)
                if (next.min.x < -halfX || next.max.x > halfX ||
                    next.min.z < centerZ - halfZ || next.max.z > centerZ + halfZ) return false
                val support = parent[m]
                if (support != null && support !in members) {
                    val top = bounds[support]
                    if (nodes[m].on != null) {
                        if (next.min.x < top.min.x || next.max.x > top.max.x ||
                            next.min.z < top.min.z || next.max.z > top.max.z) return false
                    } else if (next.center.x !in top.min.x..top.max.x || next.center.z !in top.min.z..top.max.z) {
                        return false
                    }
                }
                if (solids.any { k -> k !in members && unrelated(m, k) && next.overlaps(bounds[k], -.005f) }) return false
            }
            return true
        }

        fun separate(id: Int, obstacle: Int): Boolean {
            if (id in layers) return false
            val b = bounds[id]
            val a = bounds[obstacle]
            // Edge-to-edge offsets also clear a small object entirely enclosed by a large one.
            val candidates = listOf(
                V3(x = a.max.x - b.min.x + .03f), V3(x = a.min.x - b.max.x - .03f),
                V3(z = a.max.z - b.min.z + .03f), V3(z = a.min.z - b.max.z - .03f)
            ).sortedBy { kotlin.math.abs(it.x) + kotlin.math.abs(it.z) }
            for (shift in candidates) {
                when (nodes[id].wall) {
                    "left", "right" -> if (shift.x != 0f) continue
                    "back" -> if (shift.z != 0f) continue
                }
                if (!canMove(id, shift)) continue
                for (m in groups.getValue(id)) {
                    props[m] = props[m].copy(position = props[m].position + shift)
                    bounds[m] = bounds[m].translated(shift)
                }
                return true
            }
            return false
        }

        fun clashes(i: Int, j: Int) = unrelated(i, j) && bounds[i].overlaps(bounds[j], -.005f)
        for (i in solids) for (j in solids) {
            if (j <= i || !clashes(i, j)) continue
            val moveFirst = priority(i) < priority(j) ||
                (priority(i) == priority(j) && areaOf(bounds[i]) < areaOf(bounds[j]))
            val target = if (moveFirst) i else j
            val other = if (moveFirst) j else i
            if (!separate(target, other)) separate(other, target)
        }
        for (i in solids) for (j in solids) {
            if (j > i && clashes(i, j)) notices += "${nodes[i].name}与${nodes[j].name}可能重叠，请检查摆位"
        }
    }

    private fun areaOf(b: Bounds3) = (b.max.x - b.min.x) * (b.max.z - b.min.z)

    fun movableWallTargets(): Map<Int,V3> = buildMap {
        if (room == null) return@buildMap
        for ((id, n) in nodes.withIndex()) {
            if (id == graph.focus || n.role != BuildRole.DRESSING || n.wall == null || n.pose != null ||
                n.kind in setOf("door","window") || n.near != null || n.on != null ||
                nodes.any { it.on == n.key || it.near == n.key || it.under == n.key }) continue
            put(id, if (n.wall == "back") V3(x=1f) else V3(z=1f))
        }
    }

    /** Only free-standing dressing can yield to an explicit route or sightline. */
    fun movableDressing(): Set<Int> {
        val fixed = graph.relations.filterNot { it.kind == "frame" }
            .flatMap { listOfNotNull(it.subject, it.target, it.via) }.toSet() + graph.focus
        val anchors = nodes.flatMap { listOfNotNull(it.on, it.near, it.under) }.toSet()
        return nodes.indices.filterTo(mutableSetOf()) { id ->
            val n = nodes[id]
            id !in fixed && n.key !in anchors && n.role == BuildRole.DRESSING && n.pose == null &&
                n.wall == null && n.on == null && n.near == null && n.at.y <= .01f &&
                n.kind !in setOf("door","window","panel") && n.size.y > .22f
        }
    }

    fun arrangeActors(items: List<Prop>): List<Prop> {
        val actors = items.filter { it.actorAsset != null }
        val architecture = items.filter { it.actorAsset == null && it.lamp == null }
        val preferredAnchors = buildMap {
            for (n in nodes) {
                val id = byKey[n.key] ?: continue
                if (n.pose != null && n.near != null) {
                    val anchorId = byKey[n.near] ?: continue
                    val targetProp = items.getOrNull(anchorId) ?: continue
                    put(id, propBounds(targetProp).center)
                }
            }
        }
        val underTargets = buildMap {
            for (n in nodes) {
                val id = byKey[n.key] ?: continue
                if (n.pose != null && n.under != null) {
                    val targetId = byKey[n.under] ?: continue
                    put(id, targetId)
                }
            }
        }
        val placed = arrangeDressing(
            actors.sortedByDescending { it.id in underTargets }, architecture, fillDefaults = false,
            preferredAnchors = preferredAnchors, underTargets = underTargets, room = room
        ).associateBy { it.id }
        return items.map { placed[it.id] ?: it }
    }
}
