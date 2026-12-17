package com.lensstage.app.ai

import com.lensstage.app.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal data class DressingNode(
    val key: String,
    val name: String,
    val kind: String,
    val at: V3,
    val size: V3,
    val yaw: Float,
    val brief: String,
    val copyOf: String? = null,
    val on: String? = null,
    val wall: String? = null,
    val near: String? = null,
    val side: String? = null,
    val gap: Float? = null,
    val tint: V3 = V3(.57f, .54f, .49f),
    val count: Int = 5,
)

private val dressingAllowedKinds = setOf("mesh", "block", "column", "table", "shelf", "panel")

private val dressingDefaultSizes = mapOf(
    "mesh" to V3(.9f, 1.0f, .9f),
    "block" to V3(.8f, .5f, .8f),
    "column" to V3(.32f, 2.2f, .32f),
    "table" to V3(1.1f, .74f, .75f),
    "shelf" to V3(1.6f, 1.9f, .38f),
    "panel" to V3(1.4f, 1.8f, .10f),
)

internal const val DRESSER_SYSTEM_PROMPT = """你是电影美术指导与片场置景师。第一阶段已完成主演站位、核心结构、门窗、视线通道与推荐机位；你的任务是在不破坏任何通道、视线与核心表演区的前提下，为当前室内或户外片场自由补充 6 到 12 件贴合地点与时代的生活/工作/自然陈设，让画面从“空毛坯”变成真实可拍的立体片场。
只返回一个严格 JSON 对象：{"nodes":[...]}。

创作原则：
1. 无论室内房间还是室外山野/街巷/庭院/码头/废墟，都要根据剧本地点构思真正有辨识度的层次物件，不要套用千篇一律的模板。
2. 构建前中后三层景深：
   - 前景侧缘：在镜头左右边缘留出有层次的局部轮廓（避免挡住中心主体与视线走廊）；
   - 中景生活/动作痕迹：借助现有桌面/台面（on 填已有物件 ID）或家具旁（near+side+gap）放器物、灯具、工具、座椅等；
   - 背景墙面与周界锚点：室内贴三面墙补挂画/壁灯/边柜/书架（避开门窗），室外在周边空地补树木、岩块、路灯、石阶、招牌、围栏或远景轮廓。
3. 最多使用 7 种独立 "kind":"mesh"，同类多件（如树木、岩块、椅子、灯笼、画框、货箱）务必用 "copyOf" 复用，并将最撑起画面结构的大中件排在数组前面；也可用 "table"/"shelf"/"column"/"panel"（不建造多余空白大 block）。
4. 绝对禁止创建 actor、door、window，绝对禁止新建包围全场的房间墙壁或超大地面板；严禁违背用户明确提出的“不要某物/极简/只要这几件”要求（若用户要求空旷极简，返回 {"nodes":[]}）。
5. 为各件分配协调且有明暗对比的 "tint"（[r,g,b]，0.08..0.92），让桌面物、墙饰、建筑与自然陈设层次分明。

节点格式：
{"id":"短英文ID","name":"简短中文名","kind":"mesh|table|shelf|column|panel|block","at":[x,y,z],"size":[w,h,d],"yaw":0,"brief":"清晰的白模造型、部件比例与2组配色要求","copyOf":"可选复用ID","on":"可选已有支撑物ID","wall":"可选back|left|right","near":"可选已有目标ID","side":"可选front|back|left|right","gap":0.15,"tint":[0.5,0.4,0.3],"count":4}"""

internal fun buildDressingPrompt(
    graph: DirectorGraph,
    script: String,
    layoutItems: List<Prop>,
    maxNodes: Int = 12,
    maxMeshes: Int = 7,
): String = buildString {
    fun fmt(v: Float) = String.format(Locale.US, "%.2f", v)
    fun vec(v: V3) = "(${fmt(v.x)},${fmt(v.y)},${fmt(v.z)})"

    appendLine("剧本指令：${script.trim().take(240)}")
    appendLine("导演简报：${graph.beat}")
    if (graph.setDressing.isNotBlank()) appendLine("重点美术方向：${graph.setDressing}")
    appendLine("氛围风格：${graph.style.name}")
    val r = graph.room
    if (r != null) {
        val minZ = studioDeck.center.z - r.z * .5f
        val maxZ = studioDeck.center.z + r.z * .5f
        appendLine("室内空间范围：X [${fmt(-r.x * .5f)}, ${fmt(r.x * .5f)}], Y [0.00, ${fmt(r.y)}], Z [${fmt(minZ)}, ${fmt(maxZ)}]（前侧 +Z 敞开供摄影机）")
    } else {
        appendLine("室外片场范围：X [-6.50, 6.50], Y [0.00, 7.20], Z [-6.40, 4.80]（无围墙，可在中远景、两侧和背景构图区自由造景）")
    }
    val cam = graph.camera.camera
    appendLine("主摄影机：pos=${vec(cam.position)} yaw=${fmt(cam.yaw)} pitch=${fmt(cam.pitch)} focal=${graph.camera.focal}mm")
    appendLine("已锁定物件（请勿重叠、勿堵门窗与通道）：")
    for (prop in layoutItems) {
        if (prop.lamp != null || prop.buildRole == BuildRole.SHELL && prop.direction == null) continue
        val key = prop.direction?.key ?: "item_${prop.id}"
        val b = propBounds(prop)
        val kindTag = when {
            prop.actorAsset != null -> "actor"
            prop.buildRole == BuildRole.HERO -> "hero"
            else -> "prop"
        }
        appendLine("- id=$key ($kindTag) 「${prop.label}」 pos=${vec(prop.position)} min=${vec(b.min)} max=${vec(b.max)}")
    }
    val openings = graph.nodes.filter { it.wall != null && it.kind in setOf("door", "window") }
    if (openings.isNotEmpty()) {
        appendLine("墙面洞口（wall 陈设必须避让）：")
        for (o in openings) {
            appendLine("- ${o.key} (${o.kind}) wall=${o.wall} at=${vec(o.at)} size=${vec(o.size)}")
        }
    }
    if (graph.relations.isNotEmpty()) {
        appendLine("已锁定调度关系（切勿遮挡以下演员朝向、视线、行进路径或同框）：")
        for (link in graph.relations) {
            val sName = if (link.subject < 0) "camera" else graph.nodes.getOrNull(link.subject)?.key ?: "${link.subject}"
            val tName = graph.nodes.getOrNull(link.target)?.key ?: "${link.target}"
            val viaPart = link.via?.let { " via ${graph.nodes.getOrNull(it)?.key ?: it}" }.orEmpty()
            appendLine("- ${link.kind}: $sName -> $tName$viaPart")
        }
    }
    append("硬约束：最多 $maxNodes 个节点，其中独立 kind=\"mesh\" 不超过 $maxMeshes 种（同款集群用 copyOf），禁止输出 actor/door/window。")
}

internal fun decodeDressingPlan(
    raw: String,
    existingKeys: Set<String>,
    maxNodes: Int = 12,
    maxMeshes: Int = 7,
): List<DressingNode> {
    val clean = MeshRepair.source(raw)
    val root = try {
        JSONObject(clean)
    } catch (_: org.json.JSONException) {
        return emptyList()
    }
    val array = root.optJSONArray("nodes") ?: return emptyList()
    val accepted = mutableListOf<DressingNode>()
    val acceptedByKey = linkedMapOf<String, DressingNode>()
    var uniqueMeshes = 0

    fun JSONObject.optKey(field: String): String? =
        optString(field).trim().takeUnless { it.isEmpty() || it == "null" }

    fun JSONObject.optVec(field: String, fallback: V3, lo: Float, hi: Float): V3 {
        val arr = optJSONArray(field) ?: return fallback
        if (arr.length() != 3) return fallback
        val xs = FloatArray(3)
        for (k in 0..2) {
            val v = arr.opt(k)?.toString()?.toFloatOrNull() ?: return fallback
            if (!v.isFinite()) return fallback
            xs[k] = v.coerceIn(lo, hi)
        }
        return V3(xs[0], xs[1], xs[2])
    }

    for (i in 0 until array.length()) {
        if (accepted.size >= maxNodes) break
        val obj = array.optJSONObject(i) ?: continue
        val key = obj.optKey("id")?.take(48) ?: continue
        if (key == "camera" || key in existingKeys || key in acceptedByKey) continue
        val copyOf = obj.optKey("copyOf")
        val original = if (copyOf != null) acceptedByKey[copyOf]?.takeIf { it.copyOf == null } else null
        if (copyOf != null && original == null) continue

        val kind = original?.kind ?: (obj.optKey("kind")?.lowercase() ?: "mesh")
        if (kind !in dressingAllowedKinds) continue
        if (kind == "mesh" && copyOf == null) {
            if (uniqueMeshes >= maxMeshes) continue
        }

        val name = (obj.optKey("name") ?: original?.name ?: key).take(36)
        val defaultSize = dressingDefaultSizes.getValue(kind)
        val rawSize = original?.size ?: obj.optVec("size", defaultSize, .04f, 6.0f)
        val size = V3(rawSize.x.coerceIn(.04f, 6.0f), rawSize.y.coerceIn(.04f, 6.0f), rawSize.z.coerceIn(.04f, 6.0f))
        val rawAt = obj.optVec("at", V3(0f, 0f, -1f), -7.0f, 7.0f)
        val at = V3(rawAt.x.coerceIn(-6.6f, 6.6f), rawAt.y.coerceIn(0f, 6.5f), rawAt.z.coerceIn(-6.4f, 4.8f))
        val rawYaw = obj.optDouble("yaw", 0.0).toFloat()
        val yaw = if (rawYaw.isFinite()) SliderMath.normalizeYaw(rawYaw) else 0f
        val tint = original?.tint ?: obj.optVec("tint", V3(.57f, .54f, .49f), .08f, .95f)
        val brief = (obj.optKey("brief") ?: original?.brief ?: name).take(600)

        val rawOn = obj.optKey("on")?.takeIf { it != key && (it in existingKeys || it in acceptedByKey) }
        val wall = obj.optKey("wall")?.lowercase()?.takeIf { it in setOf("back", "left", "right") }
        val rawNear = obj.optKey("near")?.takeIf { it != key && (it in existingKeys || it in acceptedByKey) }
        val side = obj.optKey("side")?.lowercase()?.takeIf { it in setOf("front", "back", "left", "right") }
        val gap = if (obj.has("gap") && !obj.isNull("gap")) {
            obj.optDouble("gap", .12).toFloat().takeIf(Float::isFinite)?.coerceIn(0f, 3.0f)
        } else null
        val count = obj.optInt("count", 4).coerceIn(1, 12)

        if (kind == "mesh" && copyOf == null) uniqueMeshes++
        val node = DressingNode(
            key = key, name = name, kind = kind, at = at, size = size, yaw = yaw, brief = brief,
            copyOf = copyOf, on = rawOn, wall = wall, near = rawNear, side = side, gap = gap,
            tint = tint, count = count,
        )
        accepted += node
        acceptedByKey[key] = node
    }
    return accepted
}

internal suspend fun requestDressingPlan(
    transport: AiTransport,
    config: AiSettings,
    graph: DirectorGraph,
    script: String,
    layoutItems: List<Prop>,
    maxNodes: Int = 12,
    maxMeshes: Int = 7,
): List<DressingNode> = withContext(Dispatchers.Default) {
    val llm = config.forLlm()
    if (!llm.llmReady) return@withContext emptyList()
    try {
        val userPrompt = buildDressingPrompt(graph, script, layoutItems, maxNodes, maxMeshes)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", DRESSER_SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", userPrompt))
        val isDeepSeek = llm.base.contains("deepseek.com", ignoreCase = true)
        val body = JSONObject()
            .put("model", llm.vision)
            .put("messages", messages)
            .put("max_tokens", 3000)
            .put("response_format", JSONObject().put("type", "json_object"))
        if (isDeepSeek) {
            body.put("temperature", .35)
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val reply = withTimeoutOrNull(18_000L) { transport.post(llm, "chat/completions", body) }
            ?: return@withContext emptyList()
        val content = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val existingKeys = graph.nodes.mapTo(mutableSetOf()) { it.key }
        decodeDressingPlan(content, existingKeys, maxNodes, maxMeshes)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}

internal suspend fun compileDressingModels(
    models: CodeCadClient,
    config: AiSettings,
    graph: DirectorGraph,
    nodes: List<DressingNode>,
    remainingVertices: Int,
    remainingTriangles: Int,
): Map<String, Model.CodeMesh> {
    val unique = nodes.filter { it.kind == "mesh" && it.copyOf == null }
    if (unique.isEmpty()) return emptyMap()
    val totalMeshInstances = nodes.count { it.kind == "mesh" }.coerceAtLeast(1)
    val perV = minOf(remainingVertices / totalMeshInstances, 3200)
    val perT = minOf(remainingTriangles / totalMeshInstances, 5200)
    if (perV < 120 || perT < 120) return emptyMap()
    val budget = MeshBudget(perV, perT)
    val gate = Semaphore(7)
    return coroutineScope {
        val jobs = unique.map { n ->
            async {
                gate.withPermit {
                    val stageContext = String.format(
                        Locale.US,
                        "环境陈设单件「%s」，风格 %s。局部原点在底面中心 y=0，正面 +Z，参考宽、高、深约 %.2f、%.2f、%.2f 米。推荐颜色参考 RGB(%.2f,%.2f,%.2f)。",
                        n.name, graph.style.name, n.size.x, n.size.y, n.size.z, n.tint.x, n.tint.y, n.tint.z,
                    )
                    try {
                        models.generate(
                            config, n.brief, title = n.name, budget = budget,
                            stageContext = stageContext, requireGenerated = true, dressing = true,
                        ).model
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }
        buildMap {
            for ((i, node) in unique.withIndex()) {
                jobs[i].await()?.let { put(node.key, it) }
            }
        }
    }
}

private fun DressingNode.asSetNode() = SetNode(
    key = key, name = name, kind = kind, at = at, size = size, yaw = yaw,
    brief = brief, pose = null, copyOf = copyOf, on = on, wall = wall,
    role = BuildRole.DRESSING, count = count, tint = tint,
    near = near, side = side, gap = gap,
)

private fun topologicallyOrdered(nodes: List<DressingNode>): List<DressingNode> {
    val byKey = nodes.associateBy { it.key }
    val visited = mutableSetOf<String>()
    val active = mutableSetOf<String>()
    val ordered = mutableListOf<DressingNode>()
    fun visit(node: DressingNode) {
        if (node.key in visited || !active.add(node.key)) return
        node.on?.let { byKey[it]?.let(::visit) }
        node.near?.let { byKey[it]?.let(::visit) }
        active.remove(node.key)
        visited += node.key
        ordered += node
    }
    nodes.forEach(::visit)
    return ordered
}

internal fun placeDressingSafely(
    baseProps: List<Prop>,
    active: DirectorGraph,
    solvedCamera: CameraSetup,
    focusTarget: V3,
    nodes: List<DressingNode>,
    compiledMeshes: Map<String, Model.CodeMesh>,
    remainingVertices: Int,
    remainingTriangles: Int,
    maxTotalProps: Int,
): List<Prop> {
    if (nodes.isEmpty() || baseProps.size >= maxTotalProps) return baseProps
    val result = baseProps.toMutableList()
    var vertsLeft = remainingVertices
    var trisLeft = remainingTriangles
    var nextId = (baseProps.maxOfOrNull { it.id } ?: -1) + 1
    val keyMap = baseProps.mapNotNull { p -> p.direction?.key?.let { it to p } }.toMap().toMutableMap()
    val baseIssues = inspectRelations(baseProps, active.relations, solvedCamera, focusTarget)
    val room = active.room
    val centerZ = studioDeck.center.z

    fun isRoomShellWall(p: Prop) = p.buildRole == BuildRole.SHELL && p.direction == null &&
        (p.model as? Model.CodeMesh)?.title in setOf("后墙", "左墙", "右墙")

    fun isFloorLayer(p: Prop): Boolean {
        val b = propBounds(p)
        val w = b.max.x - b.min.x
        val d = b.max.z - b.min.z
        val h = b.max.y - b.min.y
        return p.lamp == null && p.actorAsset == null &&
            b.min.y <= .04f && h in .005f.. .55f && b.max.y in -.02f.. .55f &&
            minOf(w, d) >= maxOf(if (h <= .22f) 1f else 4f, h * 8f)
    }

    val floorLayers = baseProps.filter(::isFloorLayer).map { it to propBounds(it) }.sortedByDescending { it.second.max.y }
    val actorBounds = baseProps.filter { it.actorAsset != null }.map(::propBounds)
    val openingKeys = active.nodes.filter { it.wall != null && it.kind in setOf("door", "window") }.mapTo(mutableSetOf()) { it.key }
    val openingBounds = baseProps.filter { it.direction?.key in openingKeys }.map(::propBounds)
    val solidObstacles = baseProps.filter { p ->
        p.lamp == null && !isFloorLayer(p) && !isRoomShellWall(p) && p.direction?.key !in openingKeys
    }.map { it.id to propCollisionBounds(it) }.toMutableList()

    fun floorLayerAt(x: Float, z: Float) =
        floorLayers.firstOrNull { (_, b) -> x in b.min.x..b.max.x && z in b.min.z..b.max.z }

    fun floorYAt(x: Float, z: Float): Float = floorLayerAt(x, z)?.second?.max?.y ?: 0f

    fun supportSlabFor(n: DressingNode): Bounds3? {
        if (room != null || n.on != null) return null
        return floorLayerAt(n.at.x, n.at.z)?.second
            ?: floorLayers.firstOrNull { (_, fb) -> n.at.y in .04f..(fb.max.y + .20f) }?.second
    }

    fun sideVector(anchorYaw: Float, side: String?, anchorCenter: V3, targetAt: V3): Pair<Float, Float> {
        val rad = Math.toRadians(anchorYaw.toDouble()).toFloat()
        val s = sin(rad)
        val c = cos(rad)
        return when (side) {
            "front" -> s to c
            "back" -> -s to -c
            "right" -> c to -s
            "left" -> -c to s
            else -> {
                val dx = targetAt.x - anchorCenter.x
                val dz = targetAt.z - anchorCenter.z
                val len = hypot(dx, dz)
                if (len > .05f) (dx / len) to (dz / len) else s to c
            }
        }
    }

    for (n in topologicallyOrdered(nodes)) {
        if (result.size >= maxTotalProps) break
        val model: Model.CodeMesh = if (n.kind == "mesh") {
            val src = n.copyOf ?: n.key
            val compiled = compiledMeshes[src] ?: continue
            if (n.copyOf == null) compiled
            else Model.CodeMesh(n.name, compiled.code, compiled.parts, compiled.emissionBounds)
        } else {
            runCatching { basicSetModel(n.asSetNode()) }.getOrNull() ?: continue
        }

        val verts = model.parts.sumOf { it.positions.size / 3 }
        val tris = model.parts.sumOf { it.indices.size / 3 }
        if (verts > vertsLeft || tris > trisLeft) continue

        val support = if (n.on != null) keyMap[n.on] ?: continue else null
        val anchor = if (n.near != null) keyMap[n.near] else null
        val wall = if (room != null && support == null) n.wall else null

        val yaw = when (wall) {
            "left" -> 90f
            "right" -> -90f
            "back" -> 0f
            else -> n.yaw
        }
        val raw = Prop(
            id = nextId, model = model, position = V3(), rotation = V3(y = yaw),
            buildRole = BuildRole.DRESSING, direction = DirectionTag(n.key, active.beat, emptyList()),
        )
        val rawBounds = propBounds(raw)
        val span = rawBounds.max + rawBounds.min * -1f
        val maxW = (room?.x ?: 13.4f) - .24f
        val maxD = (room?.z ?: 11.4f) - .24f
        val baseY = when {
            support != null -> propBounds(support).max.y
            n.at.y > .15f -> n.at.y.coerceIn(.15f, (room?.y ?: 7.0f) - .2f)
            else -> floorYAt(n.at.x, n.at.z)
        }
        val maxH = ((room?.y ?: 7.5f) - baseY - .05f).coerceAtLeast(.12f)
        val scale = minOf(
            1f,
            maxW / span.x.coerceAtLeast(.001f),
            maxD / span.z.coerceAtLeast(.001f),
            maxH / span.y.coerceAtLeast(.001f),
        )
        val scaledSpan = span * scale

        fun propAtCenter(center: V3) = raw.copy(
            scale = scale,
            position = center + V3(rawBounds.center.x, rawBounds.min.y, rawBounds.center.z) * -scale,
        )

        val candidates: List<Prop> = when {
            support != null -> {
                val sb = propBounds(support)
                val halfW = scaledSpan.x * .5f
                val halfD = scaledSpan.z * .5f
                fun clampedCenter(cx: Float, cz: Float): V3 {
                    val x = if (sb.max.x - sb.min.x >= scaledSpan.x + .04f) {
                        cx.coerceIn(sb.min.x + halfW + .02f, sb.max.x - halfW - .02f)
                    } else cx.coerceIn(sb.min.x, sb.max.x)
                    val z = if (sb.max.z - sb.min.z >= scaledSpan.z + .04f) {
                        cz.coerceIn(sb.min.z + halfD + .02f, sb.max.z - halfD - .02f)
                    } else cz.coerceIn(sb.min.z, sb.max.z)
                    return V3(x, sb.max.y, z)
                }
                listOf(
                    V3(n.at.x, sb.max.y, n.at.z),
                    V3(n.at.x + .14f, sb.max.y, n.at.z),
                    V3(n.at.x - .14f, sb.max.y, n.at.z),
                    V3(n.at.x, sb.max.y, n.at.z + .14f),
                    V3(n.at.x, sb.max.y, n.at.z - .14f),
                ).map { propAtCenter(clampedCenter(it.x, it.z)) }.distinctBy { it.position }
            }
            wall != null && room != null -> {
                val isBack = wall == "back"
                val inset = (if (isBack) scaledSpan.z else scaledSpan.x) * .5f + .09f
                val spanAvail = if (isBack) room.x - scaledSpan.x else room.z - scaledSpan.z
                val alongLim = (spanAvail * .5f - .12f).coerceAtLeast(0f)
                val baseAlong = if (isBack) n.at.x else n.at.z - centerZ
                val yWall = n.at.y.coerceIn(0f, (room.y - scaledSpan.y - .15f).coerceAtLeast(0f))
                val deltas = listOf(0f, -.45f, .45f, -.90f, .90f, -1.35f, 1.35f)
                deltas.map { delta ->
                    val along = (baseAlong + delta).coerceIn(-alongLim, alongLim)
                    val c = when (wall) {
                        "left" -> V3(-room.x * .5f + inset, yWall, centerZ + along)
                        "right" -> V3(room.x * .5f - inset, yWall, centerZ + along)
                        else -> V3(along, yWall, centerZ - room.z * .5f + inset)
                    }
                    propAtCenter(c)
                }.distinctBy { it.position }
            }
            else -> {
                val slab = supportSlabFor(n)
                fun clampToSlab(cx: Float, cy: Float, cz: Float): V3 {
                    if (slab == null) return V3(cx, cy, cz)
                    val hw = scaledSpan.x * .5f + .08f
                    val hd = scaledSpan.z * .5f + .08f
                    val x = if (slab.max.x - slab.min.x >= hw * 2f) cx.coerceIn(slab.min.x + hw, slab.max.x - hw) else slab.center.x
                    val z = if (slab.max.z - slab.min.z >= hd * 2f) cz.coerceIn(slab.min.z + hd, slab.max.z - hd) else slab.center.z
                    return V3(x, slab.max.y, z)
                }
                val initialCenter = if (anchor != null) {
                    val tb = propBounds(anchor)
                    val (dirX, dirZ) = sideVector(anchor.rotation.y, n.side, tb.center, n.at)
                    val anchorHalf = abs(dirX) * (tb.max.x - tb.min.x) * .5f + abs(dirZ) * (tb.max.z - tb.min.z) * .5f
                    val selfHalf = abs(dirX) * scaledSpan.x * .5f + abs(dirZ) * scaledSpan.z * .5f
                    val gap = n.gap ?: .15f
                    val cx = tb.center.x + dirX * (anchorHalf + selfHalf + gap)
                    val cz = tb.center.z + dirZ * (anchorHalf + selfHalf + gap)
                    clampToSlab(cx, floorYAt(cx, cz), cz)
                } else {
                    clampToSlab(n.at.x, baseY, n.at.z)
                }
                val dirs = listOf(
                    1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f,
                    .7071f to .7071f, .7071f to -.7071f, -.7071f to .7071f, -.7071f to -.7071f,
                )
                buildList {
                    add(propAtCenter(initialCenter))
                    for (dist in listOf(.38f, .76f, 1.14f)) for ((ux, uz) in dirs) {
                        val cx = initialCenter.x + ux * dist
                        val cz = initialCenter.z + uz * dist
                        val cy = if (n.at.y > .15f) baseY else floorYAt(cx, cz)
                        add(propAtCenter(clampToSlab(cx, cy, cz)))
                    }
                }.distinctBy { it.position }
            }
        }

        val acceptedProp = candidates.firstOrNull { candProp ->
            if (!insideStageDeck(candProp)) return@firstOrNull false
            val cb = propBounds(candProp)
            if (room != null) {
                if (cb.min.x < -room.x * .5f + .08f || cb.max.x > room.x * .5f - .08f ||
                    cb.min.z < centerZ - room.z * .5f + .08f || cb.max.z > centerZ + room.z * .5f - .08f ||
                    cb.max.y > room.y - .01f
                ) return@firstOrNull false
            }
            if (openingBounds.any { ob -> cb.overlaps(ob, .08f) }) return@firstOrNull false
            val camPos = solvedCamera.camera.position
            val camDist = sqrt(
                (cb.center.x - camPos.x).let { it * it } +
                    (cb.center.y - camPos.y).let { it * it } +
                    (cb.center.z - camPos.z).let { it * it },
            )
            if (camDist < .90f) return@firstOrNull false
            if (actorBounds.any { ab ->
                    cb.min.y < ab.max.y + .15f && cb.max.y > ab.min.y + .05f &&
                        scaledSpan.y > .03f && cb.overlaps(ab, .24f)
                }
            ) return@firstOrNull false
            val candParts = propCollisionBounds(candProp)
            val collides = solidObstacles.any { (obsId, obsBoxes) ->
                val exemptSupport = support != null && support.id == obsId && cb.min.y >= propBounds(support).max.y - .02f
                !exemptSupport && candParts.any { cp -> obsBoxes.any { op -> cp.overlaps(op, .03f) } }
            }
            if (collides) return@firstOrNull false
            if (active.relations.isNotEmpty()) {
                val afterIssues = inspectRelations(result + candProp, active.relations, solvedCamera, focusTarget)
                if (afterIssues.indices.any { afterIssues[it].size > baseIssues[it].size }) return@firstOrNull false
            }
            true
        } ?: continue

        result += acceptedProp
        keyMap[n.key] = acceptedProp
        if (scaledSpan.y > .03f) solidObstacles += acceptedProp.id to propCollisionBounds(acceptedProp)
        vertsLeft -= verts
        trisLeft -= tris
        nextId++
    }
    return result
}
