package com.lensstage.app.ai

import android.content.Context
import com.lensstage.app.domain.*
import com.lensstage.app.render.ProceduralBlueprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class BlueprintResult(
    val props: List<Prop>, val source: String, val style: Style, val camera: CameraSetup? = null,
    val fallbackReason: String? = null,
    val warnings: List<String> = emptyList(),
    val draft: SceneBuildDraft? = null
)

internal enum class ScenePhase(val label: String) {
    PLAN("分析场景、人物和视线…"),
    HERO("正在逐件搭建布景…"),
    BUILD("正在确认机位与构图…")
}

internal class SceneBlueprintClient(private val transport: AiTransport = ArkTransport) {
    suspend fun build(
        ctx: Context,
        config: AiSettings,
        script: String,
        reference: ByteArray?,
        style: Style,
        onProgress: suspend (ScenePhase) -> Unit = {},
    ): BlueprintResult = build(ctx, config, script, reference, style, false, onProgress)

    suspend fun build(
        ctx: Context,
        config: AiSettings,
        script: String,
        reference: ByteArray?,
        style: Style,
        useCustomDirection: Boolean,
        onProgress: suspend (ScenePhase) -> Unit = {}
    ): BlueprintResult = build(config, script, reference, style, useCustomDirection, onProgress)

    internal suspend fun build(
        config: AiSettings,
        script: String,
        reference: ByteArray?,
        style: Style,
        onProgress: suspend (ScenePhase) -> Unit = {},
    ): BlueprintResult = build(config, script, reference, style, false, onProgress)

    private suspend fun build(
        config: AiSettings, script: String, reference: ByteArray?, style: Style,
        useCustomDirection: Boolean, onProgress: suspend (ScenePhase) -> Unit
    ) = buildProgressive(config, script, reference, style, useCustomDirection, onProgress) {}

    suspend fun buildProgressive(
        config: AiSettings,
        script: String,
        reference: ByteArray?,
        style: Style,
        useCustomDirection: Boolean,
        onProgress: suspend (ScenePhase) -> Unit,
        onPreview: suspend (DirectorPreview) -> Unit,
    ): BlueprintResult =
        withContext(Dispatchers.Default) {
            val llm = config.forLlm()
            val chosenStyle = if (useCustomDirection) style else styleFor(script, style)
            val supportsVision = llm.llmReady && !llm.base.contains("deepseek.com", ignoreCase = true)
            fun BlueprintResult.withReferenceNote() = if (reference != null && !supportsVision) {
                copy(source = "$source · 当前模型未读取参考图；图片已保留用于剧照定妆参考")
            } else this
            var reason = "无 Key"
            if (llm.llmReady) {
                if (script.isBlank() && reference != null && !supportsVision) {
                    throw CustomMeshUnavailable("当前模型无法读取参考图，请补充文字描述")
                }
                try {
                    onProgress(ScenePhase.PLAN)
                    val messages = JSONArray()
                    val raw = withTimeoutOrNull(20_000) {
                        val userText = script.ifBlank { "Reconstruct the reference composition." }
                        val userContent: Any = if (reference != null && supportsVision) {
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", userText))
                                .put(JSONObject().put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference))))
                        } else userText
                        messages.put(JSONObject().put("role", "system").put("content", DIRECTOR_PROMPT +
                                "\n本次光色方向为 ${chosenStyle.name}，不由光色推断主体种类。"))
                            .put(JSONObject().put("role", "user").put("content", userContent))
                        requestPlan(llm,messages)
                    }
                    if (raw != null) {
                        val plan = try { parsePlan(raw) } catch (e: org.json.JSONException) {
                            if (!raw.contains("\"nodes\"")) throw e
                            JSONObject().put("nodes",JSONArray())
                        }
                        val result = if (plan.has("nodes")) {
                            // A malformed layout gets one targeted retry, before any model
                            // jobs start. Never retry a cancellation, network or quota error.
                            val graph = try {
                                parseLayout(plan, chosenStyle, script)
                            } catch (e: CustomMeshUnavailable) {
                                messages.put(JSONObject().put("role","assistant").put("content",raw.take(12000)))
                                    .put(JSONObject().put("role","user").put("content",
                                        "规划检查未通过：${e.reason}。仅修正有关节点，保持原意，返回完整 JSON。"))
                                val corrected = withTimeoutOrNull(20_000) { requestPlan(llm,messages) }
                                    ?: throw CustomMeshUnavailable("重新规划超时")
                                val revised = parsePlan(corrected)
                                val fixed = parseLayout(revised, chosenStyle, script)
                                checkRetainedRequirements(plan, revised, fixed)
                                fixed
                            }
                            onProgress(ScenePhase.HERO)
                            assembleGraph(graph, config, onPreview, script)
                        } else if (plan.has("stage_shell") || plan.has("hero") || !plan.has("props")) {
                            if (plan.optJSONObject("hero") == null) throw CustomMeshUnavailable("缺少主体方案")
                            assemble(plan, chosenStyle, script, config, onProgress)
                        } else {
                            decodeFullSet(raw, chosenStyle, llm)
                        }
                        result.fallbackReason?.let { throw CustomMeshUnavailable(it) }
                        if (!plan.has("nodes") && result.props.none { it.model is Model.CodeMesh })
                            throw CustomMeshUnavailable("没有生成主体模型")
                        onProgress(ScenePhase.BUILD)
                        return@withContext result.withReferenceNote()
                    }
                    reason = "20 秒超时"
                } catch (e: CancellationException) { throw e }
                catch (e: CustomMeshUnavailable) { throw e }
                catch (e: org.json.JSONException) { throw CustomMeshUnavailable("规划数据无效") }
                catch (e: Exception) {
                    if (e.message == "HTTP 429" && config.canUseTrialLlm) {
                        val quota = "今日免费造景体验已用完，可在设置填 Key"
                        return@withContext BlueprintResult(emptyList(), quota, chosenStyle, fallbackReason = quota)
                    }
                    reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
                }
                throw CustomMeshUnavailable(reason)
            }
            // Keep the offline preview API for callers without credentials. It is never a generated replacement.
            onProgress(ScenePhase.BUILD)
            OfflineFilmSets.build(chosenStyle, "离线预设 · $reason").copy(fallbackReason = reason).withReferenceNote()
        }

    private suspend fun requestPlan(config: AiSettings, messages: JSONArray): String {
        val isDeepSeek = config.base.contains("deepseek.com", ignoreCase = true)
        val body = JSONObject().put("model", config.vision).put("messages", messages)
            .put("max_tokens", if (isDeepSeek) 4096 else 3000)
            .put("response_format", JSONObject().put("type", "json_object"))
        if (isDeepSeek) {
            body.put("temperature", .25)
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        return transport.post(config,"chat/completions",body).getJSONArray("choices")
            .getJSONObject(0).getJSONObject("message").getString("content")
    }

    private fun parseLayout(plan: JSONObject, style: Style, script: String = ""): DirectorGraph {
        val graph = try {
            decodeDirectorGraph(plan, style)
        } catch (e: org.json.JSONException) {
            throw CustomMeshUnavailable("缺少节点或关系字段，检查 id、subject、target")
        }
        val asksBehind = ("背后" in script || "身后" in script) &&
            "背后没有" !in script && "身后没有" !in script && "不在背后" !in script
        if (asksBehind && graph.nodes.any { it.pose != null } && graph.nodes.size >= 2 &&
            graph.relations.none { it.kind == "behind" }
        ) {
            throw CustomMeshUnavailable(
                "剧本明确要求「背后/身后」空间关系，请在 relations 中补充 {\"kind\":\"behind\",\"subject\":\"背后物件ID\",\"target\":\"演员ID\"}，并确保该物件位于演员面向的反侧",
            )
        }
        return graph
    }

    internal fun parsePlan(raw: String): JSONObject {
        val json = stripCodeFence(raw)
        try {
            return JSONObject(json)
        } catch (error: org.json.JSONException) {
            // One common truncation between adjacent fields is unambiguous. Only supply
            // the missing string terminator and comma, never synthesize scene values.
            val start = Regex("\"brief\"\\s*:\\s*\"").find(json)?.range?.last ?: throw error
            var end = start + 1
            while (end < json.length && json[end] != '"') end += if (json[end] == '\\') 2 else 1
            if (end >= json.length || !Regex("^\"position\"\\s*:\\s*\\[").containsMatchIn(json.substring(end))) {
                throw error
            }
            val repaired = JSONObject(json.substring(0, end) + "\"," + json.substring(end))
            val hero = repaired.optJSONObject("hero") ?: throw error
            if (hero.optString("brief").isBlank() || hero.optJSONArray("position")?.length() != 3) throw error
            return repaired
        }
    }

    internal suspend fun planPatch(
        config: AiSettings, script: String, style: Style, props: List<Prop>
    ): SceneIntent = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        require(llm.llmReady) { "此项微调需要在线模型" }
        val scene = directionContext(props).put("style", style.name).put("hero_id", sceneHero(props)?.id ?: JSONObject.NULL)
        val contents = JSONArray()
        val lights = JSONArray()
        fun vector(p: V3) = JSONArray().put(p.x.toDouble()).put(p.y.toDouble()).put(p.z.toDouble())
        for (prop in props) {
            val entry = JSONObject().put("id", prop.id).put("name", prop.label).put("position", vector(prop.position))
                .put("scale", prop.scale.toDouble()).put("yaw", prop.rotation.y.toDouble())
                .put("role", prop.buildRole.name).put("editable_mesh", prop.model is Model.CodeMesh)
            val asset = (prop.model as? Model.Stock)?.asset
            if (asset != null) entry.put("asset", asset.name)
            val lamp = prop.lamp
            if (lamp == null) {
                val bounds = propBounds(prop)
                contents.put(entry.put("world_size", vector(bounds.max + bounds.min * -1f)))
            } else {
                lights.put(entry.put("gel", lamp.gel.name).put("temperatureK", lamp.kelvin).put("intensity", lamp.intensity.toDouble()))
            }
        }
        scene.put("props", contents).put("lights", lights)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", PATCH_PROMPT))
            .put(JSONObject().put("role", "user").put("content",
                JSONObject().put("scene", scene).put("instruction", script).toString()))
        val isDeepSeek = llm.base.contains("deepseek.com", ignoreCase = true)
        val request = JSONObject().put("model", llm.vision).put("messages", messages).put("max_tokens", 1300)
            .put("response_format", JSONObject().put("type", "json_object"))
        if (isDeepSeek) {
            request.put("temperature", .25)
            request.put("thinking", JSONObject().put("type", "disabled"))
        }
        val result = withTimeoutOrNull(20_000L) {
            transport.post(llm, "chat/completions", request).getJSONArray("choices")
                .getJSONObject(0).getJSONObject("message").getString("content")
        } ?: error("在线微调超时")
        decodeScenePatch(result)
    }

    internal fun decodeScenePatch(raw: String): SceneIntent {
        val root = JSONObject(stripCodeFence(raw))
        val patch = root.optJSONObject("scene_patch") ?: root
        if (patch.optString("action").equals("rebuild", ignoreCase = true)) return SceneIntent.Rebuild
        require(patch.optString("action").equals("patch", ignoreCase = true)) { "在线模型未返回可用的微调方案" }

        fun entries(key: String, limit: Int): List<JSONObject> {
            if (!patch.has(key)) return emptyList()
            val array = requireNotNull(patch.optJSONArray(key)) { "微调清单无效，请重试" }
            require(array.length() <= limit) { "微调物件超过 $limit 件，请分次修改" }
            return (0 until array.length()).map { requireNotNull(array.optJSONObject(it)) { "微调物件无效" } }
        }
        val updates = entries("prop_updates", 32).map { item ->
            val id = item.optInt("id", -1)
            require(id >= 0) { "物件编号无效" }
            val delta = requireNotNull(runCatching {
                require(!item.has("delta_pos") || item.optJSONArray("delta_pos") != null)
                item.vector("delta_pos")
            }.getOrNull()) { "物件位移无效" }
            PropUpdate(id, V3(delta.x.coerceIn(-4f, 4f), delta.y.coerceIn(-4f, 4f), delta.z.coerceIn(-4f, 4f)),
                item.number("scale_mul", 1f, .5f..2f), item.number("delta_yaw", 0f, -180f..180f))
        }
        val removeList = patch.optJSONArray("remove_ids") ?: JSONArray()
        require((!patch.has("remove_ids") || patch.optJSONArray("remove_ids") != null) && removeList.length() <= 32) {
            "移除清单无效或超过 32 件"
        }
        val removals = (0 until removeList.length()).map { removeList.optInt(it, -1) }.toSet()
        require(removals.all { it >= 0 }) { "移除物件编号无效" }
        val additions = entries("add_props", 8).map { item ->
            val asset = requireNotNull(enumValue<Asset>(item.optString("asset"))) { "新增道具类型无效，请重试" }
            val position = requireNotNull(runCatching {
                require(item.optJSONArray("position") != null)
                item.vector("position")
            }.getOrNull()) { "新增道具位置无效，请重试" }
            stock(0, asset, position, item.number("yaw", 0f, -360f..360f))
        }
        val refinement = patch.optString("refine_hero").trim().takeUnless { it.isBlank() || it == "null" }?.take(420)
        val refineId = if (patch.has("refine_id") && !patch.isNull("refine_id")) {
            patch.optInt("refine_id", -1).also {
                require(it >= 0 && it !in removals && refinement != null) { "指定的改模对象无效" }
            }
        } else null
        val summary = patch.optString("summary").trim().take(44)
        return SceneIntent.Patch(ScenePatch(
            enumValue<Style>(patch.optString("style")), patch.number("light_scale", 1f, .1f..4f),
            enumValue<Gel>(patch.optString("light_gel")), updates, removals, additions, refinement,
            if (summary.isBlank()) "已微调片场" else "已微调片场 · $summary", refineId
        ))
    }

    private val PATCH_PROMPT = """你是 LensStage 微调导演。输入 JSON 包含当前场景、合法 ID 和用户指令。以当前物件为基础做最小改动。仅当用户明确要换整套布景时返回 {"action":"rebuild"}。
否则仅输出 {"action":"patch","style":"RAIN|NEON|SUN","light_scale":0.75,"light_gel":"WARM|COOL|WHITE","prop_updates":[{"id":1,"delta_pos":[0,0,-0.8],"scale_mul":1.15,"delta_yaw":15}],"remove_ids":[],"add_props":[{"asset":"GLANCE","position":[1.0,0,1.2],"yaw":-30}],"refine_hero":"可选：仅刻画当前主体的自然语言指令","summary":"一句话概括变更"}。
只填写需要修改的字段。world_size 是旋转缩放后的世界宽、高、深。X 向右，Y 向上，Z 正值向镜头。单位为米及度。演员可用 STANDOFF、GLANCE、REACH、SEATED、KNEEL，道具可用 STREETLAMP、TABLE、ARCH，灯可用 AMBER、CYAN、SOFT。
只在明确要求时增删物件。位移和整体缩放用 prop_updates。修改某一件可建模物体的造型、材质或部件时用 refine_id 指定该物件 ID，refine_hero 写修改要求，保留数量、比例、方位及接合关系。勿将某一件的修改应用到所有同款物件。"""

    private fun styleFor(script: String, style: Style) = when {
        listOf("霓虹", "赛博", "餐厅", "百叶").any(script::contains) -> Style.NEON
        listOf("暖阳", "信使", "山城", "落日", "咖啡").any(script::contains) -> Style.SUN
        listOf("雨夜", "古亭", "庭院", "侦探", "巷口").any(script::contains) -> Style.RAIN
        else -> style
    }

    internal suspend fun retryMissing(config: AiSettings, draft: SceneBuildDraft,
        preview: suspend (DirectorPreview) -> Unit = {}
    ): BlueprintResult = withContext(Dispatchers.Default) {
        assembleGraph(draft.graph, config, preview, draft.script, draft)
    }

    private suspend fun assembleGraph(
        graph: DirectorGraph, config: AiSettings, preview: suspend (DirectorPreview) -> Unit, script: String,
        previous: SceneBuildDraft? = null
    ): BlueprintResult {
        val cached = previous?.completed.orEmpty()
        val layout = DirectorLayout(graph, script)
        for (id in layout.custom) cached[layout.nodes[id].key]?.let { layout.install(id,it) }
        val models = CodeCadClient(transport)
        var items = layout.snapshots()
        val initialTarget = propBounds(items[graph.focus]).center
        val fixtures = decodeProps(graph.lights, initialTarget, requirePose = true)
        if (fixtures.size != graph.lights.length()) throw CustomMeshUnavailable("灯光信息缺失")
        val lights = stageLighting(
            fixtures, graph.style, initialTarget, room = graph.room,
            windows = items.filterIndexed { i, _ -> layout.nodes.getOrNull(i)?.kind == "window" }
        ).mapIndexed { i, p -> p.copy(id = items.size + i) }
        fun snapshot(label: String, growing: Set<Int>) =
            DirectorPreview(items + lights,graph.style,graph.camera,label,growing,graph.risks)
        preview(snapshot(graph.beat, items.mapTo(mutableSetOf()) { it.id }))
        val customIds = layout.custom.flatMap(layout::instances).toSet()
        var vertices = CodeCadEngine.MAX_VERTICES
        var triangles = CodeCadEngine.MAX_TRIANGLES
        fun charge(model: Model.CodeMesh, copies: Int) {
            vertices -= copies * model.parts.sumOf { it.positions.size / 3 }
            triangles -= copies * model.parts.sumOf { it.indices.size / 3 }
            if (vertices < 0 || triangles < 0) throw CustomMeshUnavailable("整场模型超出预算，请简化次要物件")
        }
        items.filterNot { it.id in customIds }.forEach { (it.model as? Model.CodeMesh)?.let { m -> charge(m,1) } }
        suspend fun generateMesh(id: Int, budget: MeshBudget): CodeCadResult {
            val n = layout.nodes[id]
            val requirements = MeshRequirements(graph, layout.instances(id), n.joints)
            val axisHint = when {
                n.size.x > n.size.z * 1.35f ->
                    "注意长轴沿 X（宽 ${n.size.x}m > 深 ${n.size.z}m）：若用 extrude([[x,y],...], 深度) 挤出侧面剪影，严禁加 rotate(0,90,0)；若含车轮须用 axis=\"z\" 并在 X 轴与车身重叠咬合。"
                n.size.z > n.size.x * 1.35f ->
                    "注意长轴沿 Z（深 ${n.size.z}m > 宽 ${n.size.x}m）：若用 extrude([[x,y],...], 深度) 挤出侧面剪影须外包 rotate(0,90,0) 使其沿 Z 延伸，车轮须用 axis=\"x\" 并与车身沿 Z 轴重叠咬合。"
                else -> ""
            }
            val wallHint = if (n.wall != null) {
                "此物体挂墙或靠墙摆放（墙面在局部 -Z，正面朝 +Z）：挂钩/扳手/工具/装饰件须从背板内部 z=0 伸出或在 Z 方向与背板重叠 >= 0.02m，严禁在板前 +Z 悬空脱离。"
            } else ""
            val context = listOf(
                """本次只生成一件独立物体「${n.name}」，不要造房间、地面、演员或相邻道具。装配相连的部件共享尺寸和支点。
局部原点在底面中心，正面朝 +Z，宽(X)=${n.size.x}m、高(Y)=${n.size.y}m、深(Z)=${n.size.z}m。外部位置与朝向已由片场处理。
若指令要求悬空或漂浮，仅对明确悬浮的构件用 floating。推荐机位 ${graph.camera.focal}mm。""",
                axisHint,
                wallHint,
                requirements.prompt(),
            ).filter { it.isNotBlank() }.joinToString("\n")
            // A single-object plan must not lose functional details during prompt summarization.
            val brief = if (graph.nodes.size == 1 && script.isNotBlank() && script.trim() != n.brief)
                "导演原话：${script.take(1800)}\n局部方案：${n.brief}\n保留原话要求的全部功能部件与传递路径。" else n.brief
            val diagnostic = previous?.failures?.get(n.key)
            val request = if (diagnostic == null) brief else
                "$brief\n上次校验未通过：$diagnostic\n请重新计算相关尺寸和挂点，改用更简单可靠的结构。"
            return models.generate(config, request, title = n.name, budget = budget, stageContext = context,
                requireGenerated = true, sceneProp = graph.nodes.size > 1 || graph.room != null,
                sceneSize = n.size.takeIf { n.joints.isEmpty() && graph.nodes.none { it.under == n.key } },
                validate = requirements::validate)
        }
        val completed = cached.toMutableMap()
        val failures = linkedMapOf<String,String>()
        val pending = layout.custom.filter { id ->
            val existing = cached[layout.nodes[id].key]
            if (existing != null) charge(existing, layout.instances(id).size)
            existing == null
        }
        if (pending.isNotEmpty()) {
            val copies = pending.sumOf { layout.instances(it).size }
            val budget = if (copies <= 1) {
                MeshBudget(vertices / copies, triangles / copies)
            } else {
                MeshBudget(minOf(vertices, maxOf(vertices / copies, 12_000)), minOf(triangles, maxOf(triangles / copies, 20_000)))
            }
            if (budget.vertices < 24 || budget.triangles < 12) throw CustomMeshUnavailable("整场建模预算不足")
            coroutineScope {
                val gate = Semaphore(3)
                val updates = Channel<Pair<Int, Result<Model.CodeMesh>>>(Channel.UNLIMITED)
                for (id in pending) {
                    async {
                        val res = gate.withPermit {
                            try {
                                Result.success(generateMesh(id, budget).model)
                            } catch (e: CustomMeshUnavailable) {
                                // Authentication, quota and service-wide failures still cancel the batch.
                                if (!e.localToModel) throw e
                                Result.failure(e)
                            }
                        }
                        updates.send(id to res)
                    }
                }
                var builtCount = 0
                repeat(pending.size) {
                    val (id, result) = updates.receive()
                    val n = layout.nodes[id]
                    val model = result.getOrNull()
                    if (model == null) {
                        failures[n.key] = (result.exceptionOrNull() as CustomMeshUnavailable).reason
                        return@repeat
                    }
                    builtCount++
                    val instances = layout.instances(id)
                    charge(model, instances.size)
                    completed[n.key] = model
                    layout.install(id, model)
                    items = layout.snapshots()
                    preview(snapshot("$builtCount/${pending.size} · ${n.name} 已搭好", instances.toSet()))
                }
            }
        }
        if (failures.isNotEmpty() && completed.size == cached.size &&
            (previous != null || graph.nodes.none { it.kind != "mesh" && it.pose == null }))
            throw CustomMeshUnavailable(failures.values.first())

        // Do not commit the temporary guide boxes as generated props.
        val draft = if (failures.isEmpty()) null else SceneBuildDraft(graph, script, completed.toMap(), failures.toMap())
        val active = if (draft == null) graph else graph.availableSubset(failures.keys)
        if (draft != null && active.nodes.none { it.pose == null })
            throw CustomMeshUnavailable(failures.values.first())
        val finalLayout = if (draft == null) layout else DirectorLayout(active, script).also { reduced ->
            for (id in reduced.custom) reduced.install(id, completed.getValue(reduced.nodes[id].key))
            items = reduced.snapshots()
        }
        val placed = finalLayout.arrangeActors(items)
        val target = propBounds(placed[active.focus]).center
        val solved = solveBlocking(placed,active.relations,active.camera,target,
            finalLayout.movableDressing(),active.room,finalLayout.movableWallTargets())
        val warnings = buildList {
            if (draft != null) {
                val kept = active.nodes.mapTo(mutableSetOf()) { it.key }
                for (n in graph.nodes) if (n.key !in kept) {
                    add("待补 · ${n.name} · ${failures[n.key] ?: "依赖的物件未完成"}")
                }
            }
            addAll(finalLayout.notices)
            addAll(solved.warnings)
        }.distinct()
        val maxDressedTotal = 36 - lights.size
        val minimalism = listOf("极简", "空荡", "不要多余", "只要这", "只放这").any(script::contains)
        val allowDressing = previous == null && config.forLlm().llmReady && !minimalism &&
            active.setDressing.isNotBlank() &&
            solved.props.size < maxDressedTotal && vertices >= 3000 && triangles >= 4500 &&
            (draft == null || (failures.size == 1 && active.nodes.count { it.pose == null } >= 2))
        val dressedBase = if (allowDressing) {
            val dressingNodes = requestDressingPlan(
                transport, config, active, script, solved.props, solvedCamera = solved.camera,
            )
            if (dressingNodes.isNotEmpty()) {
                val compiledDressing = compileDressingBatch(
                    transport, config, active, dressingNodes, vertices, triangles,
                )
                val nextBase = placeDressingSafely(
                    solved.props, active, solved.camera, target, dressingNodes, compiledDressing,
                    vertices, triangles, maxDressedTotal,
                )
                val waves = dressingWaves(nextBase.drop(solved.props.size))
                if (waves.isNotEmpty()) {
                    val staged = solved.props.toMutableList()
                    for ((waveIndex, wave) in waves.withIndex()) {
                        staged.addAll(wave)
                        val waveLights = lights.mapIndexed { i, light -> light.copy(id = staged.size + i) }
                        val summary = wave.take(2).joinToString("、") { it.label }
                        preview(DirectorPreview(
                            staged + waveLights, graph.style, solved.camera,
                            "正在陈设 (${waveIndex + 1}/${waves.size}) · $summary",
                            wave.mapTo(mutableSetOf()) { it.id }, graph.risks,
                        ))
                    }
                }
                nextBase
            } else solved.props
        } else solved.props
        val finished = if (minimalism) dressedBase else finalLayout.finishRoom(dressedBase, active, maxDressedTotal, script = script)
        val props = finished + lights.mapIndexed { i, light -> light.copy(id = finished.size + i) }
        val status = if (draft != null) "部分完成 · ${graph.nodes.size-active.nodes.size} 件待补"
            else warnings.firstOrNull()?.let { "请检查 · $it" } ?: "布景完成 · ${dressedBase.size} 件"
        preview(DirectorPreview(props,graph.style,solved.camera,status, emptySet(),graph.risks))
        return BlueprintResult(props,status,graph.style,solved.camera,warnings=warnings,draft=draft)
    }

    private suspend fun assemble(
        plan: JSONObject,
        chosenStyle: Style,
        script: String,
        config: AiSettings,
        onProgress: suspend (ScenePhase) -> Unit
    ): BlueprintResult {
        val style = enumValue<Style>(plan.optString("style")) ?: chosenStyle
        val spec = plan.optJSONObject("stage_shell")
        val open = spec?.optString("type").equals("open", ignoreCase = true) ||
            (spec == null && plan.has("hero"))
        val type = enumValue<StageShellType>(spec?.optString("type").orEmpty()) ?: defaultShell(script, style)
        val options = spec?.optJSONObject("options") ?: JSONObject()
        val defaultPalette = when (style) {
            Style.RAIN -> StagePalette.RAIN
            Style.NEON -> if (type == StageShellType.COURTYARD) StagePalette.JADE else StagePalette.CYBER
            Style.SUN -> StagePalette.WARM
        }
        val palette = enumValue<StagePalette>(spec?.optString("palette").orEmpty()) ?: defaultPalette
        val shell = if (open) null else StageShells.build(StageShellSpec(
            type, palette,
            corridorHeight = options.number("corridor_height", 2.2f, 1.8f..3.4f),
            lanterns = options.optBoolean("lanterns", true),
            bridge = options.optBoolean("bridge", true),
            streetWidth = options.number("street_width", 6.4f, 5.5f..8f),
            skybridge = options.optBoolean("skybridge", true),
            neon = options.optBoolean("neon", true),
            steps = options.optInt("steps", 10).coerceIn(5, 18),
            railLamps = options.optBoolean("rail_lamps", true),
            arches = options.optBoolean("arches", true),
            columns = options.optInt("columns", 8).coerceIn(4, 10)
        ))

        // An open stage leaves both space and the entire mesh budget to the director.
        val slot = shell?.heroSlot ?: HeroSlot(width = 12f, depth = 9f, height = 7f)
        val request = plan.optJSONObject("hero") ?: JSONObject()
        val title = request.optString("title").trim().take(32)
        val brief = request.optString("brief").trim().take(1600)
        val placement = HeroRequest(
            title.ifBlank { brief.ifBlank { script.trim() }.take(32).ifBlank { "自定义布景" } },
            brief.ifBlank { listOf(title, script.trim()).filter { it.isNotBlank() }.joinToString(" · ").take(1600)
                .ifBlank { throw CustomMeshUnavailable("主体描述为空") } },
            runCatching { request.vector("position", slot.center) }.getOrDefault(slot.center),
            request.number("yaw", 0f, -360f..360f),
            request.number("max_width", slot.width, .45f..slot.width),
            request.number("max_depth", slot.depth, .45f..slot.depth)
        )
        val plannedProps = plan.optJSONArray("props")
        val requested = decodeProps(plannedProps ?: JSONArray(), requirePose = true).filter {
            it.lamp == null && it.position.y in 0f..4f
        }
        if (plan.has("props") && (requested.size != plannedProps?.length() || requested.size > 12)) {
            throw CustomMeshUnavailable("道具信息无效或超过 12 件")
        }
        onProgress(ScenePhase.HERO)
        val budget = MeshBudget(
            CodeCadEngine.MAX_VERTICES - (shell?.report?.vertexCount ?: 0),
            CodeCadEngine.MAX_TRIANGLES - (shell?.report?.triangleCount ?: 0)
        )
        val hint = plan.optJSONObject("camera_preset") ?: JSONObject()
        val initial = V3(0f, 2.08f, 7.9f)
        val start = runCatching { hint.vector("position", initial) }.getOrDefault(initial)
        val focal = hint.optInt("focal", 24).takeIf { it in cinemaFocals } ?: 24
        val setting = if (open) "空台，按要求建造自定义布景，没有预制建筑。" else "只建主体。背景石材 RGB ${palette.stone}。"
        val envelope = if (open) {
            "预计占地宽 ${placement.maxWidth} 米、深 ${placement.maxDepth} 米，以导演原始尺寸为准。可用空间最大宽 ${slot.width} 米、深 ${slot.depth} 米、高 ${slot.height} 米。"
        } else {
            "旋转后上限：宽 ${minOf(slot.width, placement.maxWidth) - .06f} 米，深 ${minOf(slot.depth, placement.maxDepth) - .06f} 米，高 ${slot.height} 米。超出时整体等比缩小。"
        }
        val context = """${setting}舞台另行添加演员和灯光。正面默认朝 +Z，局部 XZ 居中。
外部放置约 ${placement.position}，外部旋转 ${placement.yaw}°，不要重复平移旋转。
$envelope
机位 $start，${focal}mm。主特征应朝镜头可见，注意主体明度区分。"""
        val sculpture = CodeCadClient(transport).generate(config, placement.brief, title = placement.title,
            budget = budget, stageContext = context, requireGenerated = true)
        // On an open stage the planner's footprint is an estimate, not a physical enclosure.
        // A mistaken depth estimate must not shrink a correctly modelled object on all axes.
        val hero = fitHero(sculpture.model, placement.position, placement.yaw,
            if (open) slot.width else placement.maxWidth, if (open) slot.depth else placement.maxDepth, slot)
        val architecture = listOfNotNull(shell?.prop, hero)
        if (!insideStageDeck(hero)) throw CustomMeshUnavailable("主体超出片场")
        val dressing = arrangeDressing(requested, architecture, fillDefaults = !open && plannedProps == null)
        val bounds = propBounds(hero)
        val heroTarget = bounds.center
        val plannedLights = plan.optJSONArray("lights")
        val fixtures = decodeProps(plannedLights ?: JSONArray(), heroTarget, requirePose = true)
        if (plan.has("lights") && fixtures.size != plannedLights?.length()) {
            throw CustomMeshUnavailable("灯光类型或位置无效")
        }
        val lights = stageLighting(fixtures, style, heroTarget)
        val props = (architecture + dressing + lights).mapIndexed { index, prop -> prop.copy(id = index) }
        val target = runCatching { hint.vector("target", heroTarget) }.getOrDefault(heroTarget).let {
            V3(it.x.coerceIn(bounds.min.x, bounds.max.x), it.y.coerceIn(bounds.min.y, bounds.max.y),
                it.z.coerceIn(bounds.min.z, bounds.max.z))
        }
        val camera = CameraSetup(ensureClearCameraSightline(Camera(start), target, props), focal)
        return BlueprintResult(props, "在线布景", style, camera)
    }

    private fun defaultShell(script: String, style: Style) = when {
        listOf("室内", "大厅", "酒馆", "interior").any(script::contains) -> StageShellType.INTERIOR
        listOf("广场", "剧场", "遗迹", "plaza").any(script::contains) -> StageShellType.PLAZA
        listOf("亭", "庭院", "courtyard").any(script::contains) -> StageShellType.COURTYARD
        style == Style.NEON -> StageShellType.STREET
        style == Style.SUN -> StageShellType.TERRACE
        else -> StageShellType.COURTYARD
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String): T? =
        enumValues<T>().firstOrNull { it.name.equals(value, ignoreCase = true) }

    private fun JSONObject.number(key: String, default: Float, range: ClosedFloatingPointRange<Float>): Float =
        optDouble(key, default.toDouble()).toFloat().takeIf(Float::isFinite)?.coerceIn(range) ?: default

    internal fun stripCodeFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        if (firstNewline < 0) return trimmed
        val opening = trimmed.substring(0, firstNewline).trim()
        if (!opening.equals("```", ignoreCase = true) && !opening.equals("```json", ignoreCase = true)) {
            return trimmed
        }
        val body = trimmed.substring(firstNewline + 1)
        val closing = body.lastIndexOf("```")
        return if (closing >= 0) body.substring(0, closing).trim() else body.trim()
    }

    // The original props-only format is still accepted for previously authored packs.
    internal fun decode(raw: String): List<Prop> {
        val array = JSONObject(stripCodeFence(raw)).getJSONArray("props")
        require(array.length() in 1..32)
        val props = decodeProps(array)
        require(props.isNotEmpty())
        return props.mapIndexed { i, prop -> prop.copy(id = i) }
    }

    internal suspend fun decodeFullSet(raw: String, style: Style, config: AiSettings? = null): BlueprintResult {
        val scene = JSONObject(stripCodeFence(raw))
        if (!scene.has("code_sets") && !scene.has("lights") && !scene.has("camera_preset")) {
            val props = decode(raw)
            val complete = props.size == scene.getJSONArray("props").length() && props.all(::insideStageDeck)
            return BlueprintResult(props, "在线布景", style, fallbackReason = if (complete) null else "物件无效或越界")
        }
        val sets = scene.optJSONArray("code_sets") ?: JSONArray()
        var degraded = 0
        var vertices = 0
        var triangles = 0
        val architecture = (0 until sets.length().coerceAtMost(2)).mapNotNull { index ->
            val region = sets.optJSONObject(index) ?: return@mapNotNull null
            val name = region.optString("name").trim().take(32).ifBlank { "建筑 ${index + 1}" }
            val position = runCatching { region.vector("position") }.getOrDefault(V3())
            val rotation = runCatching { region.vector("rotation") }.getOrDefault(V3())
            val anchor = position.copy(x = position.x.coerceIn(-6f, 6f), y = 0f, z = position.z.coerceIn(-6.5f, 4.5f))
            val scale = region.optDouble("scale", 1.0).toFloat().takeIf { it in .05f..3f } ?: 1f
            val code = region.optString("code")
            val model = try {
                CodeCadEngine.compileToModel(name, code).first
            } catch (error: CodeCadException) {
                if (config == null) null else try {
                    CodeCadClient(transport).repairSet(config, name, code.take(64_000), error)
                } catch (_: TimeoutCancellationException) {
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            val prop = model?.let { Prop(0, it, anchor, rotation, scale) }
            val count = model?.parts?.sumOf { it.positions.size / 3 } ?: 0
            val faces = model?.parts?.sumOf { it.indices.size / 3 } ?: 0
            if (prop != null && insideStageDeck(prop) &&
                vertices + count <= CodeCadEngine.MAX_VERTICES && triangles + faces <= CodeCadEngine.MAX_TRIANGLES
            ) {
                vertices += count
                triangles += faces
                prop
            } else {
                degraded++
                val custom = region.optJSONObject("fallback")?.let {
                    runCatching { ProceduralBlueprint.decode(it.toString()) }.getOrNull()
                }
                val fallback = custom?.let { Prop(0, it, anchor, rotation, scale) }
                if (fallback != null && insideStageDeck(fallback)) fallback else fallbackRegion(name, region, anchor, rotation.y)
            }
        }
        if (architecture.isEmpty()) return OfflineFilmSets.build(style, "离线预设 · 缺少建筑方案")
            .copy(fallbackReason = "缺少建筑方案")

        val props = decodeProps(scene.optJSONArray("props") ?: JSONArray()).filter {
            it.lamp == null && it.position.x in -6f..6f && it.position.z in -6.5f..4.5f &&
                it.position.y in 0f..4f && insideStageDeck(it)
        }
        val plannedLights = decodeProps(scene.optJSONArray("lights") ?: JSONArray()).filter {
            it.lamp != null && it.position.x in -6f..6f && it.position.z in -6.5f..4.5f && it.position.y in 2.5f..5.5f
        }.take(3)
        val lights = plannedLights + OfflineFilmSets.lighting(style).take((2 - plannedLights.size).coerceAtLeast(0))
        val camera = scene.optJSONObject("camera_preset")?.let { cameraJson ->
            runCatching {
                val position = cameraJson.vector("position")
                val focal = cameraJson.optInt("focal", 24).also { require(it in cinemaFocals) }
                val camera = if (cameraJson.has("target")) {
                    val target = cameraJson.vector("target")
                    ensureClearCameraSightline(Camera(position), target, architecture + props + lights)
                } else {
                    Camera(position, cameraJson.optDouble("yaw", 0.0).toFloat(), cameraJson.optDouble("pitch", 0.0).toFloat())
                }
                require(camera.pitch in -80f..80f && camera.yaw in -360f..360f && cameraJson.has("position"))
                CameraSetup(camera.bounded(), focal)
            }.getOrNull()
        }
        return BlueprintResult(
            (architecture + props + lights).mapIndexed { i, prop -> prop.copy(id = i) },
            if (degraded == 0) "在线布景" else "在线布景 · ${degraded} 区域已用复合蓝图补齐",
            style, camera, fallbackReason = when {
                degraded > 0 || architecture.size != sets.length() -> "建筑方案未完整生成"
                props.size != (scene.optJSONArray("props")?.length() ?: 0) -> "物件无效或越界"
                else -> null
            }
        )
    }

    private fun fallbackRegion(name: String, region: JSONObject, anchor: V3, yaw: Float): Prop {
        val dimensions = runCatching { region.vector("footprint") }.getOrDefault(V3())
        val width = dimensions.x.takeIf { it in 1.4f..8f } ?: 3f
        val height = dimensions.y.takeIf { it in 1.5f..5f } ?: 2.6f
        val depth = dimensions.z.takeIf { it in .8f..7f } ?: 2.2f
        val stone = V3(.56f, .52f, .45f)
        val trim = V3(.26f, .30f, .34f)
        val post = width * .15f
        val wall = depth * .12f
        val root = Primitive(Solid.GROUP, children = listOf(
            Primitive(Solid.BOX, V3(y = .08f), size = V3(width, .16f, depth), color = stone),
            Primitive(Solid.BOX, V3(y = height - .16f), size = V3(width, .32f, depth), color = trim),
            Primitive(Solid.BOX, V3(y = height * .5f, z = -depth * .39f), size = V3(width, height, wall), color = stone),
            Primitive(Solid.BOX, V3(-width * .4f, height * .5f, depth * .38f),
                size = V3(post, height, wall), color = stone),
            Primitive(Solid.BOX, V3(width * .4f, height * .5f, depth * .38f),
                size = V3(post, height, wall), color = stone)
        ))
        val model = Model.Blueprint(name, root)
        val rotated = Prop(0, model, V3(), V3(y = yaw))
        val bounds = propBounds(rotated)
        val half = studioDeck.size * .5f
        return rotated.copy(position = V3(
            anchor.x.coerceIn(-half.x - bounds.min.x, half.x - bounds.max.x), 0f,
            anchor.z.coerceIn(studioDeck.center.z - half.z - bounds.min.z, studioDeck.center.z + half.z - bounds.max.z)
        ))
    }

    private fun JSONObject.vector(key: String, default: V3 = V3()): V3 {
        val a = optJSONArray(key) ?: return default
        require(a.length() == 3)
        fun axis(k: Int) = a.getDouble(k).toFloat().also { require(it.isFinite() && kotlin.math.abs(it) <= 360f) }
        return V3(axis(0), axis(1), axis(2))
    }

    private fun decodeProps(array: JSONArray, lampTarget: V3? = null, requirePose: Boolean = false): List<Prop> = buildList {
        for (i in 0 until array.length().coerceAtMost(32)) {
            val prop = runCatching {
                val obj = array.getJSONObject(i)
                if (requirePose) {
                    require(obj.optJSONArray("position") != null)
                    require(!obj.has("rotation") || obj.optJSONArray("rotation") != null)
                    require(!obj.has("scale") || obj.getDouble("scale").isFinite())
                }
                val requested = obj.vector("position")
                // A small overrun by a planned light can be corrected before aiming. Never
                // silently pull a distant fixture onto the stage or move actors this way.
                val pos = if (lampTarget != null && requested.x in -6.5f..6.5f &&
                    requested.y in 2f..6f && requested.z in -7f..5f) {
                    V3(requested.x.coerceIn(-6f, 6f), requested.y.coerceIn(2.5f, 5.5f),
                        requested.z.coerceIn(-6.5f, 4.5f))
                } else requested
                val custom = obj.optJSONObject("blueprint")
                val base = if (custom != null) Prop(0, ProceduralBlueprint.decode(custom.toString()), pos)
                    else stock(0, Asset.valueOf(obj.getString("asset").uppercase()), pos)
                val scale = obj.optDouble("scale", 1.0).toFloat()
                require(scale in .05f..8f)
                base.copy(
                    rotation = when {
                        obj.has("rotation") -> obj.vector("rotation")
                        lampTarget != null && base.lamp != null -> {
                            val target = runCatching { obj.vector("target", lampTarget) }.getOrDefault(lampTarget)
                            val aim = Camera.aimed(pos, target.takeUnless { it == pos } ?: lampTarget)
                            V3(aim.pitch, aim.yaw)
                        }
                        else -> base.rotation
                    },
                    scale = scale,
                    lamp = base.lamp?.let { l ->
                        val power = obj.optDouble("intensity", l.intensity.toDouble()).toFloat()
                        require(power in 0f..30000f)
                        Lamp(Gel.valueOf(obj.optString("gel", l.gel.name).uppercase()), power)
                    }
                )
            }.getOrNull()
            if (prop != null) add(prop)
        }
    }
}
