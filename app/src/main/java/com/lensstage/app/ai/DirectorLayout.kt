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
            V3(minOf(it.x,span-.25f),minOf(it.y,r.y-.15f),it.z)
        }
        val thickness = if (opening) 0f else size.z/2 + .10f
        val y = if (node.kind == "door") 0f else node.at.y.coerceIn(0f,r.y-size.y-.1f)
        val half = (span-size.x)/2-.10f
        val along = (if (wall == "back") node.at.x else node.at.z-centerZ).coerceIn(-half,half)
        val at = when (wall) {
            "left" -> V3(-r.x/2+thickness,y,centerZ+along)
            "right" -> V3(r.x/2-thickness,y,centerZ+along)
            else -> V3(along,y,centerZ-r.z/2+thickness)
        }
        return node.copy(wall=wall, at=at, size=size, yaw=when(wall) { "left" -> 90f; "right" -> -90f; else -> 0f })
    }

    private fun makeWalls(): List<Prop> {
        val r = room ?: return emptyList()
        return listOf("back","left","right").mapIndexed { i, side ->
            val span = if (i == 0) r.x else r.z
            val holes = nodes.filter { it.wall == side && it.kind in setOf("door","window") }.map {
                val x = when (i) { 0 -> it.at.x; 1 -> centerZ-it.at.z; else -> it.at.z-centerZ }
                "[$x,${it.at.y},${it.size.x},${it.size.y}]"
            }
            val code = if (holes.isEmpty()) "wall($span,${r.y},.14)" else
                "panel($span,${r.y},.14,[${holes.joinToString(",")}])"
            val model = try {
                CodeCadEngine.compileToModel(listOf("后墙","左墙","右墙")[i], "material(.65,.62,.55); $code").first
            } catch (e: CodeCadException) {
                throw CustomMeshUnavailable("门窗无法嵌入墙面，检查开口是否重叠 · ${e.message?.take(90)}")
            }
            val at = when(i) {
                0 -> V3(0f,0f,centerZ-r.z/2)
                1 -> V3(-r.x/2,0f,centerZ)
                else -> V3(r.x/2,0f,centerZ)
            }
            Prop(nodes.size+i,model,at,V3(y=when(i) { 0 -> 0f; 1 -> 90f; else -> -90f }),buildRole=BuildRole.SHELL)
        }
    }

    // Only static meshes are cached. An incoming detailed mesh replaces its own guide.
    private val built = mutableMapOf<Int,Model.CodeMesh>()
    private val waiting = mutableMapOf<Int,Model.CodeMesh>()
    private val sourceIds = nodes.mapIndexed { id,n -> n.copyOf?.let(byKey::getValue) ?: id }
    val custom = nodes.indices.filter { nodes[it].kind == "mesh" && nodes[it].copyOf == null }
    fun instances(id: Int) = sourceIds.indices.filter { sourceIds[it] == id }
    fun install(id: Int, model: Model.CodeMesh) { built[id] = model }

    fun snapshots(): List<Prop> {
        val laidOut = mutableMapOf<Int,Prop>()
        val active = mutableSetOf<Int>()
        fun place(id: Int): Prop {
            laidOut[id]?.let { return it }
            val n = nodes[id]
            if (!active.add(id)) throw CustomMeshUnavailable("物件相互支撑形成循环")
            val support = n.on?.let { key ->
                place(byKey[key] ?: throw CustomMeshUnavailable("${n.name} 找不到承托物"))
            }
            val links = graph.relations.mapNotNull { link ->
                val kind = when {
                    link.subject == id -> link.kind
                    link.subject == -1 && link.target == id -> "camera_${link.kind}"
                    else -> return@mapNotNull null
                }
                DirectionLink(kind,nodes[link.target].key,link.via?.let { nodes[it].key })
            }
            val tag = DirectionTag(n.key,graph.beat,links)
            val baseY = support?.let { propBounds(it).max.y } ?: n.at.y.coerceAtLeast(0f)
            val at = n.at.copy(y=baseY)
            val prop = if (n.pose != null) {
                stock(id,n.pose,at,n.yaw).copy(actorName=n.name,direction=tag)
            } else {
                val src = sourceIds[id]
                val model = if (n.kind == "mesh") {
                    built[src] ?: waiting.getOrPut(src) { basicSetModel(nodes[src].copy(kind="block")) }
                } else built.getOrPut(src) { basicSetModel(nodes[src]) }
                val named = if (n.copyOf == null) model else Model.CodeMesh(n.name,model.code,model.parts,model.emissionBounds)
                val raw = Prop(id,named,V3(),V3(y=n.yaw),buildRole=n.role,direction=tag)
                val bounds = propBounds(raw)
                val span = bounds.max + bounds.min * -1f
                val maxW = (room?.x ?: 13.8f) - .18f
                val maxD = (room?.z ?: 11.8f) - .18f
                val maxH = (room?.y ?: 7.99f) - baseY
                if (maxH < .04f) throw CustomMeshUnavailable("${n.name} 超出可用层高")
                val scale = minOf(1f,maxW/span.x.coerceAtLeast(.001f),maxD/span.z.coerceAtLeast(.001f),
                    maxH/span.y.coerceAtLeast(.001f))
                val opening = n.kind == "door" || n.kind == "window"
                val dx = ((maxW-span.x*scale)/2).coerceAtLeast(0f)
                val dz = ((maxD-span.z*scale)/2).coerceAtLeast(0f)
                val center = if (opening) at else V3(at.x.coerceIn(-dx,dx),at.y,
                    centerZ+(at.z-centerZ).coerceIn(-dz,dz))
                if (scale < .94f && (n.kind != "mesh" || src in built)) notices += "${n.name} 已按片场等比缩小"
                raw.copy(scale=scale,position=center+V3(bounds.center.x,bounds.min.y,bounds.center.z)*-scale)
            }
            if (!insideStageDeck(prop)) throw CustomMeshUnavailable("${n.name} 超出片场")
            if (support != null) {
                val b = propBounds(support)
                if (at.x !in b.min.x..b.max.x || at.z !in b.min.z..b.max.z)
                    throw CustomMeshUnavailable("${n.name} 不在${support.label}上方")
            }
            active.remove(id)
            laidOut[id] = prop
            return prop
        }
        return nodes.indices.map(::place) + walls
    }

    fun arrangeActors(items: List<Prop>): List<Prop> {
        val actors = items.filter { it.actorAsset != null }
        val architecture = items.filter { it.actorAsset == null && it.lamp == null }
        val placed = arrangeDressing(actors,architecture,fillDefaults=false).associateBy { it.id }
        return items.map { placed[it.id] ?: it }
    }
}
