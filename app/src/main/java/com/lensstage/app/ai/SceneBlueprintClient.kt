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
    val props: List<Prop>, val source: String, val style: Style, val camera: CameraSetup? = null,
    val fallbackReason: String? = null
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
                if (script.isBlank() && reference != null && !supportsVision) {
                    throw CustomMeshUnavailable("当前模型无法读取参考图，请补充文字描述")
                }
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
                            .put(JSONObject().put("role", "system").put("content", instructions +
                                "\n本次光色方向为 ${chosenStyle.name}，不由光色推断主体种类。"))
                            .put(JSONObject().put("role", "user").put("content", userContent))
                        val body = JSONObject().put("model", llm.vision).put("messages", messages)
                            .put("max_tokens", 1600).put("response_format", JSONObject().put("type", "json_object"))
                        val reply = transport.post(llm, "chat/completions", body)
                        reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                    }
                    if (raw != null) {
                        val plan = parsePlan(raw)
                        val result = if (plan.has("stage_shell") || plan.has("hero") || !plan.has("props")) {
                            if (plan.optJSONObject("hero") == null) throw CustomMeshUnavailable("缺少主体方案")
                            assemble(plan, chosenStyle, script, config, onProgress)
                        } else {
                            decodeFullSet(raw, chosenStyle, llm)
                        }
                        result.fallbackReason?.let { throw CustomMeshUnavailable(it) }
                        if (result.props.none { it.model is Model.CodeMesh }) throw CustomMeshUnavailable("没有生成主体模型")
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
        val scene = JSONObject().put("style", style.name).put("hero_id", sceneHero(props)?.id ?: JSONObject.NULL)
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

    private val instructions = """你是 LensStage 电影导演。只输出一个 JSON 对象，字段如下：
style 是 RAIN、NEON、SUN 之一，仅决定光色氛围。stage_shell 为 { "type":..., "palette":..., "options":{} }，只负责侧面与后景。默认 open（空台），适合独立道具、自然环境、自定义空间和无建筑背景。仅当导演确实需要对应建筑时才选择 courtyard、street、terrace、interior、plaza，palette 选 rain/warm/jade/cyber。庭院选项 corridor_height、lanterns、bridge，街巷 street_width（5.5..8）、skybridge、neon，露台 steps、rail_lamps，室内 arches，广场 columns（4..10）。不合场景的装饰开关明确给 false。
hero 必填 {"title":"主体名","brief":"完整造型说明","position":[0,0,-1.8],"yaw":0,"max_width":4.2,"max_depth":4.2}。主体可为任何物体或组合，忠于指令与参考图，不套用场景类别的惯常建筑。下游建模师只看 brief 和空间约束，请在 brief 重述主体、数量、禁忌，指定真实宽高深、主次体块比例、标志轮廓、负空间、接合、朝向、明暗材质与景别下最重要的细节。勿将环境和演员焊在主体上。
open 模式下可把导演指定的整组布景作为 hero 建造，无需套用建筑，最大宽 12 米、深 9 米、高 7 米。按实际占地指定 max_width 与 max_depth。圆形底座的宽、深均等于直径。导演明确指定的尺寸优先，未指定的方向为模型留足余量。
props 必填数组，仅列叙事需要的演员道具，遵守空镜和人数要求，无则 []。条目格式 {"asset":"素材名","position":[x,y,z],"rotation":[0,yaw,0],"scale":1}，素材限 STANDOFF、GLANCE、REACH、SEATED、KNEEL、STOOP、SPRINT、BACK_TO_BACK、STREETLAMP、TABLE。人物避开主体占地和视线，前中后景错开。
lights 为至多三盏主、辅、轮廓灯的数组，条目 {"asset":"SOFT","position":[-3,4,3],"gel":"WHITE","intensity":12000}。asset 选 AMBER、CYAN、SOFT，gel 选 WARM、COOL、WHITE。灯高 2.5..5.5，亮度 1..30000，默认瞄准主体中心，可加 target:[x,y,z] 指向具体部位。
camera_preset 为 {"position":[0,2,7],"target":[0,1.4,-1.8],"focal":35}，按要求改变角度与景别，target 落在主体关键部位，focal 选 24/35/50/85。全景留轮廓边距，特写突出一个视觉焦点。单位米、度，X 向右，Y 向上，镜头通常从 +Z 看向 -Z。物件 X ∈ [-6,6]，Z ∈ [-6.5,4.5]。"""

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
