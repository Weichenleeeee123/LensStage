package com.lensstage.app.ai

import com.lensstage.app.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import kotlin.math.min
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
    val pattern: String = "auto",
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

internal const val DRESSER_SYSTEM_PROMPT = """你是电影美术指导与片场置景师。第一阶段已完成主演站位、核心建筑/地貌、门窗、视线通道与真实摄影机机位；你的任务是在绝不挡住任何通道、视线与核心表演区的前提下，严格结合已给出的人眼视锥分区与支撑面坐标，为当前室内或户外片场自由补充 8 到 14 件贴合剧本与时代的立体陈设，让画面从“毛坯白模”成为丰富真实的立体片场。
只返回一个严格 JSON 对象：{"nodes":[...]}。

创作原则：
1. 无论室内房间还是室外山野/街巷/庭院/码头/废墟，都要围绕已有物体、承托台面和真实机位视锥设计有故事感的层次陈设，绝不套模板、绝不与已锁定物件抢中央表演区。
2. 用好提示词给出的景深三层分区：
   - 前景左右翼构图区：在提示词给出的前景左右侧翼坐标附近摆局部衬景或绿植/路桩/灯具（只做边缘衬托，切勿堵在机位中心视线线上）；
   - 中景桌面/邻接陈设：优先利用提示词列出的可承托台面（on 填已有台面 ID）或锚点旁（near+side+gap）放置器物、台灯、工具、杂物、座椅；
   - 背景墙面/户外周界远景：室内沿 left/right/back 三面墙补挂画/壁灯/边柜/书架（避开门窗洞口）；室外在台面周边与远景地平线补山石、树木、灌木、路灯、围栏或屋舍剪影。
3. 最多使用 8 种独立 "kind":"mesh"，同类多件（如树木、山石、椅凳、灯笼、画框、货箱、草丛）务必用 "copyOf" 复用，并将最撑起画面骨架的大中件排在数组前面；也可用 "table"/"shelf"/"column"/"panel"（禁止建造空白大 block）。
4. 绝对禁止创建 actor、door、window，绝对禁止新建包围全场的墙壁或超大地面板；严禁将薄雾、晨雾、水雾、烟雾、蒸汽、光束等无形大气效果建为实体模型（只建实体道具与植物）；严禁违背用户“极简/空荡/只要这些”的要求（满足该条件返回 {"nodes":[]}）。
5. 为各件分配协调且有明暗层次的 "tint"（[r,g,b]，0.08..0.92），让前景、中景台面、墙饰与远景层次分明。
6. 薄墙饰可用 panel，size 始终按局部宽、高、厚填写，左右墙也不交换宽厚。pattern 可选 landscape（有远山与日轮的挂画）、grid（分格收纳板）、graphic（带边框和抽象图形的标牌）、plain（素面）。大幅墙饰尽量放在镜头正对的空墙。复制品要另给位置，避免原地重复。

节点格式：
{"id":"短英文ID","name":"简短中文名","kind":"mesh|table|shelf|column|panel|block","at":[x,y,z],"size":[w,h,d],"yaw":0,"brief":"清晰的白模造型、2~3个特征构件与2组配色","copyOf":"可选复用ID","on":"可选已有台面ID","wall":"可选back|left|right","near":"可选已有目标ID","side":"可选front|back|left|right","gap":0.15,"tint":[0.5,0.4,0.3],"count":4}"""

internal fun isValidSupportSurface(prop: Prop, coverKeys: Set<String> = emptySet()): Boolean {
    if (prop.lamp != null || prop.actorAsset != null || prop.buildRole == BuildRole.SHELL) return false
    val key = prop.direction?.key
    if (key != null && key in coverKeys) return false
    val b = propBounds(prop)
    val w = b.max.x - b.min.x
    val d = b.max.z - b.min.z
    val h = b.max.y - b.min.y
    val lowerLabel = prop.label.lowercase()
    val roofLike = listOf(
        "棚", "篷", "亭", "屋", "房", "门", "楼", "车", "船", "树", "墙", "伞", "帐",
        "stall", "canopy", "pergola", "gazebo", "cabin", "house", "gate", "car", "boat", "kiosk", "booth", "awning", "tent",
    ).any(lowerLabel::contains)
    return b.max.y in .25f..1.50f && w >= .40f && d >= .30f && h >= .20f && !roofLike
}

private fun coverTargetKeys(graph: DirectorGraph): Set<String> = buildSet {
    graph.nodes.mapNotNullTo(this) { it.under }
    for (link in graph.relations) {
        if (link.kind == "under") graph.nodes.getOrNull(link.target)?.key?.let(::add)
    }
}

internal fun buildDressingPrompt(
    graph: DirectorGraph,
    script: String,
    layoutItems: List<Prop>,
    maxNodes: Int = 16,
    maxMeshes: Int = 8,
    solvedCamera: CameraSetup = graph.camera,
): String = buildString {
    fun fmt(v: Float) = String.format(Locale.US, "%.2f", v)
    fun vec(v: V3) = "(${fmt(v.x)},${fmt(v.y)},${fmt(v.z)})"

    appendLine("剧本指令：${script.trim().take(240)}")
    appendLine("导演简报：${graph.beat}")
    appendLine("重点美术方向：${graph.setDressing.ifBlank { graph.beat }}")
    appendLine("氛围风格：${graph.style.name}")
    val r = graph.room
    val boundsMinX = if (r != null) -r.x * .5f + .35f else -6.3f
    val boundsMaxX = if (r != null) r.x * .5f - .35f else 6.3f
    val boundsMinZ = if (r != null) studioDeck.center.z - r.z * .5f + .35f else -6.2f
    val boundsMaxZ = if (r != null) studioDeck.center.z + r.z * .5f - .35f else 4.6f
    if (r != null) {
        val minZ = studioDeck.center.z - r.z * .5f
        val maxZ = studioDeck.center.z + r.z * .5f
        appendLine("室内空间范围：X [${fmt(-r.x * .5f)}, ${fmt(r.x * .5f)}], Y [0.00, ${fmt(r.y)}], Z [${fmt(minZ)}, ${fmt(maxZ)}]（前侧 +Z 敞开供摄影机）")
    } else {
        appendLine("室外片场范围：X [-6.50, 6.50], Y [0.00, 7.20], Z [-6.40, 4.80]（无围墙，可在两侧、台面边缘与远景构图区自由造景）")
    }

    val cam = solvedCamera.camera
    val yawRad = Math.toRadians(cam.yaw.toDouble()).toFloat()
    val fwdX = -sin(yawRad)
    val fwdZ = -cos(yawRad)
    val rightX = cos(yawRad)
    val rightZ = -sin(yawRad)
    val fgDist = if (r != null) min(3.2f, r.z * .38f) else 3.4f
    val latOff = if (r != null) min(2.9f, r.x * .38f) else 3.2f
    val leftWingX = (cam.position.x + fwdX * fgDist - rightX * latOff).coerceIn(boundsMinX, boundsMaxX)
    val leftWingZ = (cam.position.z + fwdZ * fgDist - rightZ * latOff).coerceIn(boundsMinZ, boundsMaxZ)
    val rightWingX = (cam.position.x + fwdX * fgDist + rightX * latOff).coerceIn(boundsMinX, boundsMaxX)
    val rightWingZ = (cam.position.z + fwdZ * fgDist + rightZ * latOff).coerceIn(boundsMinZ, boundsMaxZ)

    appendLine("真实最终机位：pos=${vec(cam.position)} yaw=${fmt(cam.yaw)} pitch=${fmt(cam.pitch)} focal=${solvedCamera.focal}mm")
    appendLine("推荐前景左右翼参考坐标（严禁遮挡中心主视线）：左翼=(${fmt(leftWingX)},0.00,${fmt(leftWingZ)})，右翼=(${fmt(rightWingX)},0.00,${fmt(rightWingZ)})")

    val coverKeys = coverTargetKeys(graph)
    val supportRows = mutableListOf<String>()
    appendLine("已锁定物件（请勿碰撞、勿堵门窗与通道）：")
    for (prop in layoutItems) {
        if (prop.lamp != null || (prop.buildRole == BuildRole.SHELL && prop.direction == null)) continue
        val key = prop.direction?.key ?: "item_${prop.id}"
        val b = propBounds(prop)
        val kindTag = when {
            prop.actorAsset != null -> "actor"
            prop.buildRole == BuildRole.HERO -> "hero"
            else -> "prop"
        }
        appendLine("- id=$key ($kindTag) 「${prop.label}」 pos=${vec(prop.position)} min=${vec(b.min)} max=${vec(b.max)}")
        if (isValidSupportSurface(prop, coverKeys)) {
            supportRows += "- 台面 id=$key 「${prop.label}」 顶y=${fmt(b.max.y)} X[${fmt(b.min.x)}..${fmt(b.max.x)}] Z[${fmt(b.min.z)}..${fmt(b.max.z)}]"
        }
    }
    if (supportRows.isNotEmpty()) {
        appendLine("可摆放桌面物支撑台面（推荐用 on 填以下 ID 摆放小道具）：")
        supportRows.forEach(::appendLine)
    }
    if (coverKeys.isNotEmpty()) {
        appendLine("严禁对带顶棚/遮盖结构（${coverKeys.joinToString("、")}）或高于 1.5m 的物体、车辆、屋舍填 on，以免道具落到棚顶/车顶；无独立低矮台面时请直接放地面 y=0。")
    }
    val openings = graph.nodes.filter { it.wall != null && it.kind in setOf("door", "window") }
    if (openings.isNotEmpty()) {
        appendLine("墙面洞口（wall 陈设必须避让）：")
        for (o in openings) {
            appendLine("- ${o.key} (${o.kind}) wall=${o.wall} at=${vec(o.at)} size=${vec(o.size)}")
        }
    }
    if (graph.relations.isNotEmpty()) {
        appendLine("已锁定调度关系禁区（切勿挡住以下演员朝向、视线、行进路径或同框）：")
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
    maxNodes: Int = 16,
    maxMeshes: Int = 8,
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
        val lowerName = name.lowercase()
        val atmosphericTokens = listOf("薄雾", "晨雾", "水雾", "烟雾", "水汽", "蒸汽", "光束", "光晕", "云雾", "mist", "fog", "steam", "haze", "smoke")
        val physicalNouns = listOf("树", "灯", "笼", "锅", "壶", "杯", "屋", "楼", "柱", "船", "架", "桌", "椅", "凳", "墙", "门", "牌", "箱", "桶", "筐", "草", "花", "石", "车", "帘", "画", "垫", "伞", "树影")
        if (atmosphericTokens.any { it in lowerName } && physicalNouns.none { it in name }) continue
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
            ?: original?.wall?.takeIf { kind == "panel" && rawOn == null }
        if (original != null && wall != null && wall == original.wall && at == original.at) continue
        // Some plans supply a thin side-wall panel or shallow wall-hugged shelf/table using world dimensions.
        val localSize = if (kind in setOf("panel", "shelf", "table") && wall in setOf("left", "right") &&
            size.x <= .45f && size.z >= 2.2f * size.x) V3(size.z, size.y, size.x) else size
        val rawNear = obj.optKey("near")?.takeIf { it != key && (it in existingKeys || it in acceptedByKey) }
        val side = obj.optKey("side")?.lowercase()?.takeIf { it in setOf("front", "back", "left", "right") }
        val gap = if (obj.has("gap") && !obj.isNull("gap")) {
            obj.optDouble("gap", .12).toFloat().takeIf(Float::isFinite)?.coerceIn(0f, 3.0f)
        } else null
        val count = obj.optInt("count", 4).coerceIn(1, 12)

        if (kind == "mesh" && copyOf == null) uniqueMeshes++
        val node = DressingNode(
            key = key, name = name, kind = kind, at = at, size = localSize, yaw = yaw, brief = brief,
            copyOf = copyOf, on = rawOn, wall = wall, near = rawNear, side = side, gap = gap,
            tint = tint, count = count,
            pattern = original?.pattern ?: obj.optKey("pattern")?.lowercase() ?: "auto",
        )
        accepted += node
        acceptedByKey[key] = node
    }
    return accepted
}

private val sectionHeaderRegex = Regex("""^\s*(?:[*_`#]+\s*)?={2,}\s*([A-Za-z0-9_.\-]+)\s*={2,}(?:\s*[*_`#]+)?\s*$""")

internal fun parseBatchedDsl(raw: String, validIds: Set<String>): Map<String, String> {
    if (validIds.isEmpty()) return emptyMap()
    val sections = linkedMapOf<String, MutableList<String>>()
    var currentId: String? = null
    for (line in raw.replace("\r\n", "\n").lines()) {
        val m = sectionHeaderRegex.matchEntire(line)
        if (m != null) {
            val id = m.groupValues[1]
            currentId = if (id in validIds) id.also { sections.getOrPut(it) { mutableListOf() } } else null
            continue
        }
        currentId?.let { sections.getValue(it) += line }
    }
    val parsed = sections.mapValues { (_, lines) -> MeshRepair.source(lines.joinToString("\n")) }
        .filterValues { it.isNotBlank() }
    if (parsed.isEmpty() && validIds.size == 1) {
        val singleClean = MeshRepair.source(raw)
        if (singleClean.isNotBlank()) return mapOf(validIds.single() to singleClean)
    }
    return parsed
}

internal suspend fun requestDressingPlan(
    transport: AiTransport,
    config: AiSettings,
    graph: DirectorGraph,
    script: String,
    layoutItems: List<Prop>,
    maxNodes: Int = 16,
    maxMeshes: Int = 8,
    solvedCamera: CameraSetup = graph.camera,
): List<DressingNode> = withContext(Dispatchers.Default) {
    val llm = config.forLlm()
    if (!llm.llmReady) return@withContext emptyList()
    try {
        val userPrompt = buildDressingPrompt(graph, script, layoutItems, maxNodes, maxMeshes, solvedCamera)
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

internal suspend fun compileDressingBatch(
    transport: AiTransport,
    config: AiSettings,
    graph: DirectorGraph,
    nodes: List<DressingNode>,
    remainingVertices: Int,
    remainingTriangles: Int,
): Map<String, Model.CodeMesh> = withContext(Dispatchers.Default) {
    val unique = nodes.filter { it.kind == "mesh" && it.copyOf == null }
    if (unique.isEmpty()) return@withContext emptyMap()
    val llm = config.forLlm()
    if (!llm.llmReady) return@withContext emptyMap()

    val totalMeshInstances = nodes.count { it.kind == "mesh" }.coerceAtLeast(1)
    val perV = minOf(remainingVertices / totalMeshInstances, 3200)
    val perT = minOf(remainingTriangles / totalMeshInstances, 5200)
    if (perV < 120 || perT < 120) return@withContext emptyMap()
    val budget = MeshBudget(perV, perT)
    val isDeepSeek = llm.base.contains("deepseek.com", ignoreCase = true)

    fun formatSpec(n: DressingNode): String {
        val locHint = when {
            n.on != null -> "桌面摆件(放在 ${n.on} 上)"
            n.wall != null -> "靠墙/墙饰(${n.wall})"
            n.near != null -> "紧邻 ${n.near}"
            else -> "落地/空间陈设"
        }
        return String.format(
            Locale.US,
            "- id=%s 「%s」 | %s | 参考宽深高=%.2f x %.2f x %.2f m | 主色参考 RGB(%.2f,%.2f,%.2f) | 要求：%s",
            n.key, n.name, locHint, n.size.x, n.size.z, n.size.y, n.tint.x, n.tint.y, n.tint.z, n.brief,
        )
    }

    val batchSystem = """${CodeCadClient.DRESSING_PROP_PROMPT}
批量输出格式铁律：严格按下面格式逐段输出全部清单里的物件（每个 ID 一段，不要漏件）：
=== id_1 ===
(12 到 26 行精炼 DSL)
=== id_2 ===
(12 到 26 行精炼 DSL)"""

    suspend fun postChat(
        msgs: JSONArray,
        maxTokens: Int,
        temp: Double,
        freqPenalty: Double,
    ): Pair<String, String>? {
        val body = JSONObject()
            .put("model", llm.vision)
            .put("messages", msgs)
            .put("max_tokens", maxTokens)
        if (isDeepSeek) {
            body.put("temperature", temp)
            body.put("frequency_penalty", freqPenalty)
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val reply = withTimeoutOrNull(38_000L) { transport.post(llm, "chat/completions", body) } ?: return null
        val choice = reply.getJSONArray("choices").getJSONObject(0)
        return choice.getJSONObject("message").getString("content") to choice.optString("finish_reason")
    }

    suspend fun compileSingleRetry(node: DressingNode, errMsg: String): Model.CodeMesh? {
        val singleAsk = buildString {
            appendLine("片场风格：${graph.style.name}，场景背景：${graph.beat}")
            appendLine("请仅生成下面这一件陈设的完整可编译 DSL（预算 $perV 顶点 / $perT 三角面），严禁重复输出或 Markdown 代码块：")
            appendLine(formatSpec(node))
            if (errMsg.isNotBlank()) appendLine("注意避免前次问题：$errMsg")
            append("优先使用 stack(0.02)、rod、lathe、plant/tree 或简洁明快的盒体/柱体组合（总行数控制在 12 到 26 行内）。")
        }
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", CodeCadClient.DRESSING_PROP_PROMPT))
            .put(JSONObject().put("role", "user").put("content", singleAsk))
        val (raw, finishReason) = postChat(msgs, maxTokens = 2048, temp = .4, freqPenalty = .55) ?: return null
        if (finishReason == "length") return null
        val clean = MeshRepair.source(raw)
        if (clean.isBlank()) return null
        return runCatching { CodeCadEngine.compileGeneratedToModel(node.name, clean, budget).first }.getOrNull()
    }

    suspend fun compileChunk(chunk: List<DressingNode>): Map<String, Model.CodeMesh> {
        val localCompiled = linkedMapOf<String, Model.CodeMesh>()
        val validIds = chunk.mapTo(mutableSetOf()) { it.key }
        val itemSpecs = buildString {
            appendLine("片场风格：${graph.style.name}，场景背景：${graph.beat}")
            appendLine("每个陈设预算上限：$perV 顶点 / $perT 三角面。请为下面 ${chunk.size} 件陈设逐一生成风格统一、可独立编译的 DSL，每件之间**必须用独占一行的 === id === 分隔**：")
            for (n in chunk) appendLine(formatSpec(n))
            append("只输出各段 === id === 标题及对应 DSL 代码，严禁输出 Markdown 代码块或任何解释。")
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", batchSystem))
            .put(JSONObject().put("role", "user").put("content", itemSpecs))
        val batchMaxTokens = minOf(5120, 1280 * chunk.size + 640)
        val (firstRaw, firstFinish) = postChat(messages, batchMaxTokens, temp = .25, freqPenalty = .22)
            ?: return localCompiled
        val sections = parseBatchedDsl(firstRaw, validIds)
        val failed = mutableListOf<Triple<DressingNode, String, String>>()
        for (n in chunk) {
            val code = sections[n.key]
            if (code == null) {
                failed += Triple(n, "", "未在输出中找到 === ${n.key} === 分段")
                continue
            }
            try {
                localCompiled[n.key] = CodeCadEngine.compileGeneratedToModel(n.name, code, budget).first
            } catch (err: CodeCadException) {
                failed += Triple(n, code, err.message ?: "语法或装配校验未通过")
            }
        }
        if (failed.isEmpty()) return localCompiled

        val stillFailed = mutableListOf<Pair<DressingNode, String>>()
        if (firstFinish == "length") {
            for ((node, _, _) in failed) stillFailed += node to "前次批量输出被长度截断，请仅简洁完成本件完整代码"
        } else {
            val repairIds = failed.mapTo(mutableSetOf()) { it.first.key }
            val repairAsk = buildString {
                appendLine("以下 ${failed.size} 件陈设未通过校验，请仅重新输出这几件的完整修正 DSL（仍用 === id === 分隔）：")
                for ((node, code, errMsg) in failed) {
                    appendLine("- id=${node.key} 「${node.name}」报错：$errMsg")
                    if (code.isNotBlank()) appendLine("原代码：\n$code")
                }
                append("保留造型主体与着色层次，用 stack(0.02)（注意 stack 内部子件严禁写 translate(..., y, ...)）或 rod/坐标重叠 >= 0.02m 消除悬空，严禁输出 Markdown。")
            }
            messages.put(JSONObject().put("role", "assistant").put("content", firstRaw.take(8000)))
            messages.put(JSONObject().put("role", "user").put("content", repairAsk))
            val repairTokens = minOf(5120, 1280 * failed.size + 640)
            val repairResult = postChat(messages, repairTokens, temp = .28, freqPenalty = .28)
            val fixed = if (repairResult != null && repairResult.second != "length") {
                parseBatchedDsl(repairResult.first, repairIds)
            } else emptyMap()
            for ((node, _, errMsg) in failed) {
                val code = fixed[node.key]
                val repairedModel = code?.let {
                    runCatching { CodeCadEngine.compileGeneratedToModel(node.name, it, budget).first }.getOrNull()
                }
                if (repairedModel != null) localCompiled[node.key] = repairedModel
                else stillFailed += node to errMsg
            }
        }
        for ((node, errMsg) in stillFailed) {
            compileSingleRetry(node, errMsg)?.let { localCompiled[node.key] = it }
        }
        return localCompiled
    }

    val compiled = linkedMapOf<String, Model.CodeMesh>()
    try {
        val chunks = unique.chunked(3)
        val chunkMaps = coroutineScope {
            val gate = Semaphore(3)
            chunks.map { chunk ->
                async {
                    gate.withPermit {
                        runCatching { compileChunk(chunk) }.getOrElse { emptyMap() }
                    }
                }
            }.awaitAll()
        }
        for (chunkMap in chunkMaps) compiled.putAll(chunkMap)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Keep whatever already compiled cleanly; Pass 2 is strictly non-fatal.
    }
    compiled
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

internal fun dressingWaves(added: List<Prop>): List<List<Prop>> {
    if (added.isEmpty()) return emptyList()
    val ordered = added.sortedBy { prop ->
        val b = propBounds(prop)
        val span = maxOf(b.max.x - b.min.x, b.max.y - b.min.y, b.max.z - b.min.z)
        when {
            prop.position.y <= .05f && span >= .95f -> 0
            prop.position.y <= .05f || span >= .45f -> 1
            else -> 2
        }
    }
    val waveSize = ((ordered.size + 3) / 4).coerceIn(2, 4)
    return ordered.chunked(waveSize)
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

    // Precompute all protected camera/actor rays so Pass 2 dressing cannot intrude even if baseIssues != empty.
    data class ProtectedRay(val from: V3, val to: V3, val targetKey: String?)
    val protectedRays = buildList {
        val nodeProps = active.nodes.indices.associateWith { idx -> keyMap[active.nodes[idx].key] }
        for (link in active.relations) {
            if (link.kind !in setOf("visible", "facing", "peek", "path")) continue
            val toProp = nodeProps[link.target] ?: continue
            val targetKey = active.nodes.getOrNull(link.target)?.key
            val fromEye = if (link.subject == -1) solvedCamera.camera.position else nodeProps[link.subject]?.let(::sightFocusPoint)
            val toEye = sightFocusPoint(toProp)
            if (fromEye != null && hypot(toEye.x - fromEye.x, toEye.z - fromEye.z) > .05f) {
                add(ProtectedRay(fromEye, toEye, targetKey))
            }
            if (link.kind == "path" && link.subject >= 0) {
                val fromBase = nodeProps[link.subject]?.let { propBounds(it) }
                val toBase = propBounds(toProp)
                if (fromBase != null) {
                    val pA = fromBase.center.copy(y = fromBase.min.y + .72f)
                    val pB = toBase.center.copy(y = toBase.min.y + .72f)
                    if (hypot(pB.x - pA.x, pB.z - pA.z) > .05f) {
                        add(ProtectedRay(pA, pB, targetKey))
                    }
                }
            }
        }
        if (hypot(focusTarget.x - solvedCamera.camera.position.x, focusTarget.z - solvedCamera.camera.position.z) > .05f) {
            add(ProtectedRay(solvedCamera.camera.position, focusTarget, active.nodes.getOrNull(active.focus)?.key))
        }
    }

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
    val supportSightCache = mutableMapOf<Int, SightProp>()
    fun supportSight(prop: Prop) = supportSightCache.getOrPut(prop.id) { SightProp(prop) }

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

    val coverKeys = coverTargetKeys(active)
    for (n in topologicallyOrdered(nodes)) {
        if (result.size >= maxTotalProps) break
        val support = if (n.on != null) keyMap[n.on] ?: continue else null
        if (support != null && !isValidSupportSurface(support, coverKeys)) continue
        val anchor = if (n.near != null) keyMap[n.near] else null
        val isCeilingFixture = "吊灯" in n.name || "吸顶" in n.name || "chandel" in n.key.lowercase()
        val inferredWall = if (room != null && support == null && n.wall == null && !isCeilingFixture) {
            val dBack = abs(n.at.z - (centerZ - room.z * .5f))
            val dLeft = abs(n.at.x - (-room.x * .5f))
            val dRight = abs(n.at.x - (room.x * .5f))
            val (nearestSide, minDist) = listOf("back" to dBack, "left" to dLeft, "right" to dRight).minBy { it.second }
            val wantsWall = n.at.y > .35f || n.kind == "panel" ||
                listOf("挂墙", "壁灯", "挂画", "挂钟", "钥匙", "墙", "钟", "标牌", "海报", "工具", "架", "框").any(n.name::contains)
            if (minDist <= .65f && wantsWall) nearestSide else null
        } else null
        val wall = if (room != null && support == null) n.wall ?: inferredWall else null
        if (room != null && wall == null && support == null && !isCeilingFixture &&
            (n.at.y > .45f || listOf("挂墙", "壁灯", "挂画").any(n.name::contains))
        ) continue
        if (room == null && support == null && supportSlabFor(n) == null && n.at.y > .45f) continue

        val effectiveSize = if (n.wall == null && wall in setOf("left", "right") &&
            n.kind in setOf("panel", "shelf", "table") && n.size.x <= .45f && n.size.z >= 2.2f * n.size.x
        ) V3(n.size.z, n.size.y, n.size.x) else n.size
        val effectiveNode = if (wall != n.wall || effectiveSize != n.size) n.copy(wall = wall, size = effectiveSize) else n

        val model: Model.CodeMesh = if (effectiveNode.kind == "mesh") {
            val src = effectiveNode.copyOf ?: effectiveNode.key
            val compiled = compiledMeshes[src] ?: continue
            if (effectiveNode.copyOf == null) compiled
            else Model.CodeMesh(effectiveNode.name, compiled.code, compiled.parts, compiled.emissionBounds)
        } else {
            val basic = runCatching { basicSetModel(effectiveNode.asSetNode()) }.getOrNull() ?: continue
            if (effectiveNode.kind == "panel" && wall != null && room != null) {
                val relief = effectiveNode.wallRelief(basic)
                if (relief.parts.sumOf { it.positions.size / 3 } <= vertsLeft &&
                    relief.parts.sumOf { it.indices.size / 3 } <= trisLeft) relief else basic
            } else basic
        }

        val verts = model.parts.sumOf { it.positions.size / 3 }
        val tris = model.parts.sumOf { it.indices.size / 3 }
        if (verts > vertsLeft || tris > trisLeft) continue

        val yaw = when (wall) {
            "left" -> 90f
            "right" -> -90f
            "back" -> 0f
            else -> effectiveNode.yaw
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
            support != null -> supportSight(support).topSurfaceY(n.at.x, n.at.z)
            room != null && (wall != null || isCeilingFixture) && n.at.y > .15f -> n.at.y.coerceIn(.15f, room.y - .2f)
            else -> floorYAt(n.at.x, n.at.z)
        }
        val maxH = ((room?.y ?: 7.5f) - baseY - .05f).coerceAtLeast(.12f)
        val planH = if (n.kind == "mesh") minOf(maxH, n.size.y * 1.45f) else maxH
        val planXZ = if (n.kind == "mesh") maxOf(n.size.x, n.size.z) * 1.45f else maxOf(maxW, maxD)
        val scale = minOf(
            1f,
            minOf(maxW, planXZ) / span.x.coerceAtLeast(.001f),
            minOf(maxD, planXZ) / span.z.coerceAtLeast(.001f),
            planH / span.y.coerceAtLeast(.001f),
        )
        val scaledSpan = span * scale

        fun propAtCenter(center: V3) = raw.copy(
            scale = scale,
            position = center + V3(rawBounds.center.x, rawBounds.min.y, rawBounds.center.z) * -scale,
        )

        val candidates: List<Prop> = when {
            support != null -> {
                val sb = propBounds(support)
                val sSight = supportSight(support)
                val halfW = scaledSpan.x * .5f
                val halfD = scaledSpan.z * .5f
                fun clampedCenter(cx: Float, cz: Float): V3 {
                    val x = if (sb.max.x - sb.min.x >= scaledSpan.x + .04f) {
                        cx.coerceIn(sb.min.x + halfW + .02f, sb.max.x - halfW - .02f)
                    } else cx.coerceIn(sb.min.x, sb.max.x)
                    val z = if (sb.max.z - sb.min.z >= scaledSpan.z + .04f) {
                        cz.coerceIn(sb.min.z + halfD + .02f, sb.max.z - halfD - .02f)
                    } else cz.coerceIn(sb.min.z, sb.max.z)
                    return V3(x, sSight.topSurfaceY(x, z, halfW, halfD), z)
                }
                listOf(
                    V3(n.at.x, 0f, n.at.z),
                    V3(n.at.x + .14f, 0f, n.at.z),
                    V3(n.at.x - .14f, 0f, n.at.z),
                    V3(n.at.x, 0f, n.at.z + .14f),
                    V3(n.at.x, 0f, n.at.z - .14f),
                ).map { propAtCenter(clampedCenter(it.x, it.z)) }
                    .filter { propBounds(it).min.y <= 1.55f }
                    .distinctBy { it.position }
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
                        val cy = floorYAt(cx, cz)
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
                if (support != null && support.id == obsId) {
                    candParts.any { cp ->
                        obsBoxes.any { op -> op.max.y > cb.min.y + .035f && cp.overlaps(op, -.005f) }
                    }
                } else {
                    candParts.any { cp -> obsBoxes.any { op -> cp.overlaps(op, .03f) } }
                }
            }
            if (collides) return@firstOrNull false
            if (scaledSpan.y > .04f && protectedRays.isNotEmpty()) {
                val candSight = SightProp(candProp)
                val blocksRay = protectedRays.any { ray ->
                    val onTargetSupport = support != null && n.on == ray.targetKey
                    !onTargetSupport && candSight.blocks(ray.from, ray.to)
                }
                if (blocksRay) return@firstOrNull false
            }
            if (active.relations.isNotEmpty()) {
                val afterIssues = inspectRelations(result + candProp, active.relations, solvedCamera, focusTarget)
                if (afterIssues.indices.any { idx -> afterIssues[idx].any { msg -> msg !in baseIssues[idx] } }) {
                    return@firstOrNull false
                }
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
