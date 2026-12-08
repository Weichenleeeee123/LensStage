package com.lensstage.app.ai

import android.content.Context
import com.lensstage.app.domain.*
import com.lensstage.app.render.ProceduralBlueprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class BlueprintResult(
    val props: List<Prop>, val source: String, val style: Style, val camera: CameraSetup? = null
)

internal enum class ScenePhase(val label: String) {
    PLAN("1/2 规划片场骨架与走位…"),
    HERO("2/2 代码雕琢主体建筑…"),
    BUILD("正在搭建片场…")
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
        config: AiSettings,
        script: String,
        reference: ByteArray?,
        style: Style,
        useCustomDirection: Boolean,
        onProgress: suspend (ScenePhase) -> Unit,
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
                try {
                    onProgress(ScenePhase.PLAN)
                    val raw = withTimeoutOrNull(20_000) {
                        val userText = script.ifBlank { "Reconstruct the reference composition." }
                        val userContent: Any = if (reference != null && supportsVision) {
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", userText))
                                .put(JSONObject().put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference))))
                        } else userText
                        val messages = JSONArray()
                            .put(JSONObject().put("role", "system").put("content", instructions))
                            .put(JSONObject().put("role", "user").put("content", userContent))
                        val body = JSONObject().put("model", llm.vision).put("messages", messages)
                            .put("max_tokens", 1600).put("response_format", JSONObject().put("type", "json_object"))
                        val reply = transport.post(llm, "chat/completions", body)
                        reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                    }
                    if (raw != null) {
                        val plan = JSONObject(stripCodeFence(raw))
                        val result = if (plan.has("stage_shell") || plan.has("hero") || !plan.has("props")) {
                            assemble(plan, chosenStyle, script, config, onProgress)
                        } else {
                            decodeFullSet(raw, chosenStyle, llm)
                        }
                        onProgress(ScenePhase.BUILD)
                        return@withContext result.withReferenceNote()
                    }
                    reason = "20 秒超时"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) }
                        ?.let { if (it == "HTTP 429" && config.canUseTrialLlm) "今日免费造景体验已用完，可在设置填 Key" else it }
                        ?: "服务不可用"
                }
            }
            onProgress(ScenePhase.BUILD)
            val fallback = if (llm.key.isBlank()) OfflineFilmSets.build(chosenStyle, "离线预设 · $reason")
                else assemble(JSONObject(), chosenStyle, script, AiSettings(), {}, "离线预设 · $reason")
            fallback.withReferenceNote()
        }

    internal suspend fun planPatch(
        config: AiSettings, script: String, style: Style, props: List<Prop>
    ): SceneIntent = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        require(llm.llmReady) { "此项微调需要在线模型" }
        val scene = JSONObject().put("style", style.name).put("hero_id", sceneHero(props)?.id ?: JSONObject.NULL)
        val contents = JSONArray()
        val lights = JSONArray()
        fun vector(p: V3) = JSONArray().put(p.x.toDouble()).put(p.y.toDouble()).put(p.z.toDouble())
        for (prop in props) {
            val entry = JSONObject().put("id", prop.id).put("name", prop.label).put("position", vector(prop.position))
                .put("scale", prop.scale.toDouble()).put("yaw", prop.rotation.y.toDouble())
                .put("role", prop.buildRole.name)
            val asset = (prop.model as? Model.Stock)?.asset
            if (asset != null) entry.put("asset", asset.name)
            val lamp = prop.lamp
            if (lamp == null) contents.put(entry) else {
                lights.put(entry.put("gel", lamp.gel.name).put("temperatureK", lamp.kelvin).put("intensity", lamp.intensity.toDouble()))
            }
        }
        scene.put("props", contents).put("lights", lights)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", PATCH_PROMPT))
            .put(JSONObject().put("role", "user").put("content",
                JSONObject().put("scene", scene).put("instruction", script).toString()))
        val request = JSONObject().put("model", llm.vision).put("messages", messages).put("max_tokens", 1300)
            .put("response_format", JSONObject().put("type", "json_object"))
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
            val array = patch.optJSONArray(key) ?: return emptyList()
            return (0 until minOf(array.length(), limit)).mapNotNull { array.optJSONObject(it) }
        }
        val updates = entries("prop_updates", 32).mapNotNull { item ->
            val id = item.optInt("id", -1)
            if (id < 0) return@mapNotNull null
            val delta = runCatching { item.vector("delta_pos") }.getOrDefault(V3())
            PropUpdate(id, V3(delta.x.coerceIn(-4f, 4f), delta.y.coerceIn(-4f, 4f), delta.z.coerceIn(-4f, 4f)),
                item.number("scale_mul", 1f, .5f..2f), item.number("delta_yaw", 0f, -180f..180f))
        }
        val removeList = patch.optJSONArray("remove_ids") ?: JSONArray()
        val removals = (0 until minOf(removeList.length(), 32)).map { removeList.optInt(it, -1) }.filter { it >= 0 }.toSet()
        val additions = entries("add_props", 8).mapNotNull { item ->
            val asset = enumValue<Asset>(item.optString("asset")) ?: return@mapNotNull null
            val position = runCatching { item.vector("position") }.getOrNull() ?: return@mapNotNull null
            stock(0, asset, position, item.number("yaw", 0f, -360f..360f))
        }
        val refinement = patch.optString("refine_hero").trim().takeUnless { it.isBlank() || it == "null" }?.take(420)
        val summary = patch.optString("summary").trim().take(44)
        return SceneIntent.Patch(ScenePatch(
            enumValue<Style>(patch.optString("style")), patch.number("light_scale", 1f, .1f..4f),
            enumValue<Gel>(patch.optString("light_gel")), updates, removals, additions, refinement,
            if (summary.isBlank()) "已微调片场" else "已微调片场 · $summary"
        ))
    }

    private val PATCH_PROMPT = """你是 LensStage 微调导演。输入 JSON 包含当前场景、合法 ID 和用户指令。以当前物件为基础做最小改动。仅当用户明确要换整套布景时返回 {"action":"rebuild"}。
否则仅输出 {"action":"patch","style":"RAIN|NEON|SUN","light_scale":0.75,"light_gel":"WARM|COOL|WHITE","prop_updates":[{"id":1,"delta_pos":[0,0,-0.8],"scale_mul":1.15,"delta_yaw":15}],"remove_ids":[],"add_props":[{"asset":"GLANCE","position":[1.0,0,1.2],"yaw":-30}],"refine_hero":"可选：仅刻画当前主体的自然语言指令","summary":"一句话概括变更"}。
只填写需要修改的字段，保留其他物件与既有布景。X 向右，Y 向上，Z 正值向镜头。单位为米及度。演员可用 STANDOFF、GLANCE、REACH、SEATED、KNEEL，道具可用 STREETLAMP、TABLE、ARCH，灯可用 AMBER、CYAN、SOFT。建筑细节变化归入 refine_hero。"""

    private fun styleFor(script: String, style: Style) = when {
        listOf("霓虹", "赛博", "餐厅", "百叶").any(script::contains) -> Style.NEON
        listOf("暖阳", "信使", "山城", "落日", "咖啡").any(script::contains) -> Style.SUN
        listOf("雨夜", "古亭", "庭院", "侦探", "巷口").any(script::contains) -> Style.RAIN
        else -> style
    }

    private val instructions = """你是 LensStage 电影导演。只输出精简 JSON，确定空间骨架、一个中央主体、演员走位、灯位和初始机位。主体只写自然语言 brief。
示例：
{"style":"RAIN","stage_shell":{"type":"courtyard","palette":"rain","options":{"corridor_height":2.2,"lanterns":true,"bridge":true}},"hero":{"title":"双层飞檐古亭","brief":"八角台基、双层飞檐、朱红立柱与红灯笼，宽约 3.2m","position":[0,0,-1.8],"yaw":0,"max_width":4.2,"max_depth":4.2},"props":[{"asset":"STANDOFF","position":[-1.4,0,1.4],"rotation":[0,28,0],"scale":1},{"asset":"GLANCE","position":[1.5,0,1.4]},{"asset":"STREETLAMP","position":[-3,0,3]}],"lights":[{"asset":"AMBER","position":[-3.4,4.2,3.2],"rotation":[-28,-32,0],"gel":"WARM","intensity":22000},{"asset":"CYAN","position":[3.6,3.8,-1.8],"rotation":[-24,130,0],"gel":"COOL","intensity":16000}],"camera_preset":{"position":[0,2,6.9],"target":[0,1.4,-1.8],"focal":24}}
stage_shell.type 是 courtyard、street、terrace、interior、plaza 之一。courtyard 可用 rain/warm/jade，options 有 corridor_height、lanterns、bridge。street 可用 cyber/rain/warm，options 有 street_width（5.5..8）、skybridge、neon。terrace 有 steps、rail_lamps。interior 有 arches。plaza 有 columns（4..10）。style 是 RAIN、NEON、SUN 之一。骨架自动提供左右空间和后景。
X ∈ [-6,6]，Z ∈ [-6.5,4.5]，镜头从 +Z 指向 -Z。主体放在 [0,0,-1.8] 附近，留出前向视线。props 只用已有素材，比如 STANDOFF、GLANCE、REACH、SEATED、KNEEL、STREETLAMP、TABLE。lights 用 AMBER、CYAN、SOFT，y ∈ [2.5,5.5]，旋转单位为度，依次为俯仰、偏航、横滚。focal 为 24/35/50/85。"""

    private suspend fun assemble(
        plan: JSONObject,
        chosenStyle: Style,
        script: String,
        config: AiSettings,
        onProgress: suspend (ScenePhase) -> Unit,
        source: String = "在线布景"
    ): BlueprintResult {
        val style = enumValue<Style>(plan.optString("style")) ?: chosenStyle
        val spec = plan.optJSONObject("stage_shell")
        val type = enumValue<StageShellType>(spec?.optString("type").orEmpty()) ?: defaultShell(script, style)
        val options = spec?.optJSONObject("options") ?: JSONObject()
        val defaultPalette = when (style) {
            Style.RAIN -> StagePalette.RAIN
            Style.NEON -> if (type == StageShellType.COURTYARD) StagePalette.JADE else StagePalette.CYBER
            Style.SUN -> StagePalette.WARM
        }
        val palette = enumValue<StagePalette>(spec?.optString("palette").orEmpty()) ?: defaultPalette
        val shell = StageShells.build(StageShellSpec(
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

        val fallback = heroPreset(type)
        val request = plan.optJSONObject("hero") ?: JSONObject()
        val placement = HeroRequest(
            request.optString("title").trim().take(32).ifBlank { fallback.title },
            request.optString("brief").trim().take(1600).ifBlank { fallback.prompt },
            runCatching { request.vector("position", shell.heroSlot.center) }.getOrDefault(shell.heroSlot.center),
            request.number("yaw", 0f, -360f..360f),
            request.number("max_width", 4.2f, .45f..4.2f),
            request.number("max_depth", 4.2f, .45f..4.2f)
        )
        onProgress(ScenePhase.HERO)
        val budget = MeshBudget(
            CodeCadEngine.MAX_VERTICES - shell.report.vertexCount,
            CodeCadEngine.MAX_TRIANGLES - shell.report.triangleCount
        )
        val sculpture = CodeCadClient(transport).generate(config, placement.brief, title = placement.title, fallback = fallback, budget = budget)
        val hero = fitHero(sculpture.model, placement.position, placement.yaw, placement.maxWidth, placement.maxDepth, shell.heroSlot)
        val architecture = listOf(shell.prop, hero)
        val dressing = arrangeDressing(decodeProps(plan.optJSONArray("props") ?: JSONArray()).filter {
            it.model is Model.Stock && it.lamp == null && it.position.y in 0f..4f
        }, architecture)
        val bounds = propBounds(hero)
        val heroTarget = bounds.center
        val lights = stageLighting(decodeProps(plan.optJSONArray("lights") ?: JSONArray()), style, heroTarget)
        val props = (architecture + dressing + lights).mapIndexed { index, prop -> prop.copy(id = index) }
        val hint = plan.optJSONObject("camera_preset") ?: JSONObject()
        val target = runCatching { hint.vector("target", heroTarget) }.getOrDefault(heroTarget).let {
            V3(it.x.coerceIn(bounds.min.x, bounds.max.x), it.y.coerceIn(bounds.min.y, bounds.max.y),
                it.z.coerceIn(bounds.min.z, bounds.max.z))
        }
        val initial = V3(0f, 2.08f, 7.9f)
        val start = runCatching { hint.vector("position", initial) }.getOrDefault(initial)
        val focal = hint.optInt("focal", 24).takeIf { it in cinemaFocals } ?: 24
        val camera = CameraSetup(ensureClearCameraSightline(Camera(start), target, props), focal)
        val label = if (source == "在线布景" && sculpture.source.startsWith("离线示范代码")) "$source · 主体使用离线模型" else source
        return BlueprintResult(props, label, style, camera)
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
            return BlueprintResult(decode(raw), "在线布景", style)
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
            style, camera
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

    private fun decodeProps(array: JSONArray): List<Prop> = buildList {
        for (i in 0 until array.length().coerceAtMost(32)) {
            val prop = runCatching {
                val obj = array.getJSONObject(i)
                val pos = obj.vector("position")
                val custom = obj.optJSONObject("blueprint")
                val base = if (custom != null) Prop(0, ProceduralBlueprint.decode(custom.toString()), pos)
                    else stock(0, Asset.valueOf(obj.getString("asset").uppercase()), pos)
                val scale = obj.optDouble("scale", 1.0).toFloat()
                require(scale in .05f..8f)
                base.copy(
                    rotation = if (obj.has("rotation")) obj.vector("rotation") else base.rotation,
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
