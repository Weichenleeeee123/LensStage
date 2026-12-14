package com.lensstage.app.ai

import com.lensstage.app.domain.*

/** Coordinates are in metres. The room is centred on the deck and has an open camera side. */
internal class DirectorLayout(private val graph: DirectorGraph) {
    private val byKey = graph.nodes.mapIndexed { id, node -> node.key to id }.toMap()
    private val centerZ = studioDeck.center.z
    private val room = graph.room
    val notices = mutableSetOf<String>()
    val nodes = graph.nodes.map { adjusted(it) }
    private val walls = makeWalls()

    private fun adjusted(node: SetNode): SetNode {
        val r = room ?: return node
        val wall = node.wall ?: if (node.kind == "window" || node.kind == "door") "back" else return node
        val opening = node.kind in setOf("window", "door")
        val span = if (wall == "back") r.x else r.z
        val size = node.size.let {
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
        val (plaster, trim) = when (graph.style) {
            Style.SUN -> "0.78,0.72,0.62" to "0.34,0.23,0.15"
            Style.RAIN -> "0.52,0.55,0.58" to "0.24,0.25,0.28"
            Style.NEON -> "0.28,0.30,0.34" to "0.14,0.15,0.18"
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
                    val t = scaledSpan.z * .5f + .09f
                    val alongLimit = (((if (n.wall == "back") room.x else room.z) - scaledSpan.x) * .5f - .10f).coerceAtLeast(0f)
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
                    center = V3(clampedX, baseY, clampedZ)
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
        separateSupportSiblings(resolved, dependents)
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

    private fun separateSupportSiblings(props: MutableList<Prop>, dependents: Map<Int, List<Int>>) {
        for ((parentId, children) in dependents) {
            if (children.size < 2) continue
            val sb = propBounds(props[parentId])
            for (idx in 1 until children.size) {
                val cid = children[idx]
                if (nodes[cid].pose != null) continue
                var cb = propBounds(props[cid])
                for (prevIdx in 0 until idx) {
                    val pb = propBounds(props[children[prevIdx]])
                    val ox = minOf(cb.max.x, pb.max.x) - maxOf(cb.min.x, pb.min.x)
                    val oz = minOf(cb.max.z, pb.max.z) - maxOf(cb.min.z, pb.min.z)
                    if (ox > 0f && oz > 0f) {
                        val moveX = ox <= oz
                        val delta = if (moveX) {
                            val dir = if (cb.center.x >= pb.center.x) 1f else -1f
                            val step = V3(x = dir * (ox + .03f))
                            val shifted = cb.translated(step)
                            if (shifted.min.x >= sb.min.x && shifted.max.x <= sb.max.x) step else V3(x = -dir * (ox + .03f))
                        } else {
                            val dir = if (cb.center.z >= pb.center.z) 1f else -1f
                            val step = V3(z = dir * (oz + .03f))
                            val shifted = cb.translated(step)
                            if (shifted.min.z >= sb.min.z && shifted.max.z <= sb.max.z) step else V3(z = -dir * (oz + .03f))
                        }
                        val next = props[cid].copy(position = props[cid].position + delta)
                        val nb = propBounds(next)
                        if (nb.min.x >= sb.min.x - .01f && nb.max.x <= sb.max.x + .01f &&
                            nb.min.z >= sb.min.z - .01f && nb.max.z <= sb.max.z + .01f) {
                            props[cid] = next
                            cb = nb
                        }
                    }
                }
            }
        }
    }

    private fun resolvePropCollisions(props: MutableList<Prop>, dependents: Map<Int, List<Int>>) {
        val half = studioDeck.size * .5f
        val maxW = (room?.x ?: studioDeck.size.x) - .18f
        val maxD = (room?.z ?: studioDeck.size.z) - .18f
        val minRoomX = -maxW * .5f
        val maxRoomX = maxW * .5f
        val minRoomZ = centerZ - maxD * .5f
        val maxRoomZ = centerZ + maxD * .5f

        fun related(a: Int, b: Int): Boolean =
            nodes[a].on == nodes[b].key || nodes[b].on == nodes[a].key ||
                nodes[a].under == nodes[b].key || nodes[b].under == nodes[a].key

        fun fixedScore(id: Int): Int {
            val n = nodes[id]
            return (if (props[id].buildRole == BuildRole.HERO) 4 else 0) +
                (if (n.wall != null) 3 else 0) +
                (if (id in dependents) 2 else 0)
        }

        repeat(6) {
            var movedAny = false
            for (i in nodes.indices) {
                if (nodes[i].pose != null || nodes[i].kind in setOf("door", "window")) continue
                for (j in i + 1 until nodes.size) {
                    if (nodes[j].pose != null || nodes[j].kind in setOf("door", "window") || related(i, j)) continue
                    val bi = propBounds(props[i])
                    val bj = propBounds(props[j])
                    val ox = minOf(bi.max.x, bj.max.x) - maxOf(bi.min.x, bj.min.x)
                    val oy = minOf(bi.max.y, bj.max.y) - maxOf(bi.min.y, bj.min.y)
                    val oz = minOf(bi.max.z, bj.max.z) - maxOf(bi.min.z, bj.min.z)
                    if (ox <= .02f || oy <= .02f || oz <= .02f) continue

                    val si = fixedScore(i)
                    val sj = fixedScore(j)
                    val areaI = (bi.max.x - bi.min.x) * (bi.max.z - bi.min.z)
                    val areaJ = (bj.max.x - bj.min.x) * (bj.max.z - bj.min.z)
                    val targetIdx = if (si < sj || (si == sj && areaI < areaJ)) i else j
                    if (targetIdx in dependents) continue
                    val anchorIdx = if (targetIdx == i) j else i
                    val tb = if (targetIdx == i) bi else bj
                    val ab = if (targetIdx == i) bj else bi
                    val shift = if (ox <= oz) {
                        val dir = if (tb.center.x >= ab.center.x) 1f else -1f
                        V3(x = dir * (ox + .04f))
                    } else {
                        val dir = if (tb.center.z >= ab.center.z) 1f else -1f
                        V3(z = dir * (oz + .04f))
                    }
                    val nextBounds = tb.translated(shift)
                    if (nextBounds.min.x >= maxOf(-half.x, minRoomX) &&
                        nextBounds.max.x <= minOf(half.x, maxRoomX) &&
                        nextBounds.min.z >= maxOf(centerZ - half.z, minRoomZ) &&
                        nextBounds.max.z <= minOf(centerZ + half.z, maxRoomZ)
                    ) {
                        val candidate = props[targetIdx].copy(position = props[targetIdx].position + shift)
                        if (insideStageDeck(candidate)) {
                            props[targetIdx] = candidate
                            movedAny = true
                        }
                    }
                }
            }
            if (!movedAny) return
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
            actors, architecture, fillDefaults = false,
            preferredAnchors = preferredAnchors, underTargets = underTargets
        ).associateBy { it.id }
        return items.map { placed[it.id] ?: it }
    }
}
