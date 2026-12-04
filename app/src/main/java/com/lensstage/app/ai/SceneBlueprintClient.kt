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

internal class SceneBlueprintClient(private val transport: AiTransport = ArkTransport) {
    suspend fun build(ctx: Context,config: AiSettings,script: String,reference: ByteArray?,style: Style): BlueprintResult =
        withContext(Dispatchers.Default) {
            val llm = config.forLlm()
            val chosenStyle = styleFor(script, style)
            var reason = "无 Key"
            if (llm.key.isNotBlank()) {
                try {
                    val raw = withTimeoutOrNull(28_000) {
                        val userText = script.ifBlank { "Reconstruct the reference composition." }
                        val supportsVision = !llm.base.contains("deepseek.com", ignoreCase = true)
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
                            .put("max_tokens", 4096).put("response_format", JSONObject().put("type", "json_object"))
                        val reply = transport.post(llm, "chat/completions", body)
                        reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                    }
                    if (raw != null) return@withContext decodeFullSet(raw, chosenStyle, llm)
                    reason = "28 秒超时"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用" }
            }
            OfflineFilmSets.build(chosenStyle, "离线预设 · $reason")
        }

    private fun styleFor(script: String, style: Style) = when {
        listOf("霓虹", "赛博", "餐厅", "百叶").any(script::contains) -> Style.NEON
        listOf("暖阳", "信使", "山城", "落日", "咖啡").any(script::contains) -> Style.SUN
        listOf("雨夜", "古亭", "庭院", "侦探", "巷口").any(script::contains) -> Style.RAIN
        else -> style
    }

    private val instructions = """你是电影片场美术指导。只输出一个 JSON 对象，按 14m × 12m 地板设计完整片场。米为单位，Y 向上，镜头通常从 +Z 看向 -Z。
格式：{"code_sets":[{"name":"建筑群","code":"完整 DSL 脚本","position":[0,0,-2],"rotation":[0,0,0],"scale":1,"footprint":[5,3,3],"fallback":{"name":"备用立面","root":{"type":"archway","size":[4,3,0.5]}}}],"props":[{"asset":"STANDOFF","position":[-1,0,1],"rotation":[0,30,0],"scale":1}],"lights":[{"asset":"AMBER","position":[-3,4,3],"rotation":[-25,-35,0],"gel":"WARM","intensity":22000}],"camera_preset":{"position":[0,2,8],"target":[0,1.5,-2],"focal":24}}
严格 JSON：小数带前导 0，DSL 字符串转义换行及双引号。code_sets 1–2 件，每件可包括整片建筑群。各建筑分区不要互相穿插。footprint 为可选的 [宽,高,深]，供脚本失败时同区域降级。fallback 可用 group、box、cylinder、stairs、railing、archway、neon_sign、lantern_post。
props 要同时有前景叙事道具和演员调度，优先使用 STANDOFF、GLANCE、REACH、SEATED、KNEEL、STREETLAMP、TABLE，也支持用 blueprint:{name,root} 指定复合道具。
道具和建筑的锚点 X ∈ [-6,6]、Z ∈ [-6.5,4.5]，考虑各自尺寸、演员脚点和视线，预留入口及相机视线。
lights 必须有 2–3 盏，y ∈ [2.5,5.5]，旋转依序为俯仰、偏航、横滚（度），灯指向局部 -Z。做主光、轮廓光和环境填光，可用 WARM、COOL、WHITE，亮度 0–30000 lm。
camera_preset 可省略，focal 必须是 24、50 或 85。用前景框住中景主体，侧翼/后景是可辨识街道或庭院，避免旧场景假设。
下面的 DSL 说明适用于每个 code 字段，整个回复仍须遵循上述 JSON 格式。
${CodeCadClient.SYSTEM_PROMPT}"""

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
            if (prop != null && insideDeck(prop) &&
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
                if (fallback != null && insideDeck(fallback)) fallback else fallbackRegion(name, region, anchor, rotation.y)
            }
        }
        if (architecture.isEmpty()) return OfflineFilmSets.build(style, "离线预设 · 缺少建筑方案")

        val props = decodeProps(scene.optJSONArray("props") ?: JSONArray()).filter {
            it.lamp == null && it.position.x in -6f..6f && it.position.z in -6.5f..4.5f &&
                it.position.y in 0f..4f && insideDeck(it)
        }
        val plannedLights = decodeProps(scene.optJSONArray("lights") ?: JSONArray()).filter {
            it.lamp != null && it.position.x in -6f..6f && it.position.z in -6.5f..4.5f && it.position.y in 2.5f..5.5f
        }.take(3)
        val lights = plannedLights + OfflineFilmSets.lighting(style).take((2 - plannedLights.size).coerceAtLeast(0))
        val camera = scene.optJSONObject("camera_preset")?.let { cameraJson ->
            runCatching {
                val position = cameraJson.vector("position")
                val focal = cameraJson.optInt("focal", 24).also { require(it in listOf(24, 50, 85)) }
                val camera = if (cameraJson.has("target")) Camera.aimed(position, cameraJson.vector("target")) else {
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

    private fun insideDeck(prop: Prop): Boolean {
        val b = propBounds(prop)
        val half = studioDeck.size * .5f
        return b.min.x >= -half.x && b.max.x <= half.x &&
            b.min.z >= studioDeck.center.z - half.z && b.max.z <= studioDeck.center.z + half.z &&
            b.min.y >= -.05f && b.max.y <= 8f
    }

    private fun JSONObject.vector(key: String): V3 {
        val a = optJSONArray(key) ?: return V3()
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
