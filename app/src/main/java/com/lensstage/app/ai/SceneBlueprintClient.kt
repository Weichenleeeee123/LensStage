package com.lensstage.app.ai

import android.content.Context
import com.lensstage.app.domain.*
import com.lensstage.app.render.ProceduralBlueprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class BlueprintResult(val props: List<Prop>,val source: String)

internal class SceneBlueprintClient(private val transport: AiTransport = ArkTransport) {
    suspend fun build(ctx: Context,config: AiSettings,script: String,reference: ByteArray?,style: Style): BlueprintResult =
        withContext(Dispatchers.Default) {
            val llm = config.forLlm()
            var reason = "无 Key"
            if (llm.key.isNotBlank()) {
                try {
                    val online = withTimeoutOrNull(12_000) {
                        val userText = script.ifBlank { "Reconstruct the reference composition." }
                        val supportsVision = !llm.base.contains("deepseek.com", ignoreCase = true)
                        val userContent: Any = if (reference != null && supportsVision) {
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", userText))
                                .put(
                                    JSONObject().put("type", "image_url")
                                        .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference)))
                                )
                        } else {
                            userText
                        }
                        val instructions = """Return only a JSON object {"props":[...]} in metres, +Y up, camera at (0,1.43,4.2) facing -Z. 2–12 editable props, each {asset,position:[x,y,z],rotation:[pitch,yaw,roll],scale:1}. Prefer combining built-in stock IDs ${Asset.entries.joinToString { it.name.lowercase() }} (actors/set/lights), including 1–3 lights with gel WARM/COOL/WHITE and intensity in lumens, together with custom architectural props {blueprint:{name,root:{...}},position:[x,y,z],rotation:[0,yaw,0]}. Root/node types can be standard primitives (group, box, cylinder, sphere, cone) OR parametric architectural macros: stairs (steps:2..12, size:[w,h,d]), railing (posts:2..16, size:[w,h,d]), neon_sign (size:[w,h,d], color:[r,g,b], emissive:0..1), archway (size:[w,h,d], thickness), booth (size:[w,h,d], color:[r,g,b]), lantern_post (size:[w,h,d], color:[r,g,b], emissive:0..1). Any primitive/macro accepts optional subtle color:[r,g,b] (0..1) and emissive (0..1). Keep all props grounded near y=0 (lights around y=2..2.6) and within 2.4 m of set centre in X/Z."""
                        val messages = JSONArray().put(JSONObject().put("role","system").put("content",instructions))
                            .put(JSONObject().put("role","user").put("content",userContent))
                        val body = JSONObject().put("model",llm.vision).put("messages",messages)
                            .put("response_format",JSONObject().put("type","json_object"))
                        if (llm.base.startsWith("https://ark.cn-beijing.volces.com/"))
                            body.put("thinking",JSONObject().put("type","disabled"))
                        val reply = transport.post(llm,"chat/completions",body)
                        val raw = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                        BlueprintResult(decode(raw),"在线布景")
                    }
                    if (online!=null) return@withContext online
                    reason = "12 秒超时"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用" }
            }
            val chosen = when {
                listOf("霓虹","餐厅","百叶").any(script::contains) -> Style.NEON
                listOf("暖阳","信使","山城").any(script::contains) -> Style.SUN
                listOf("雨夜","侦探","巷口").any(script::contains) -> Style.RAIN
                else -> style
            }
            val json = ctx.assets.open("blueprints/"+chosen.folder+".json").bufferedReader().use { it.readText() }
            BlueprintResult(decode(json),"离线预设 · "+reason)
        }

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

    internal fun decode(raw: String): List<Prop> {
        val array = JSONObject(stripCodeFence(raw)).getJSONArray("props")
        require(array.length() in 1..32)
        val decoded = buildList {
            for (i in 0 until array.length()) {
                val prop = runCatching {
                    val obj = array.getJSONObject(i)
                    fun vector(key: String): V3 {
                        val a = obj.optJSONArray(key) ?: return V3()
                        require(a.length() == 3)
                        fun axis(k: Int) = a.getDouble(k).toFloat().also { require(it.isFinite() && kotlin.math.abs(it) <= 360f) }
                        return V3(axis(0), axis(1), axis(2))
                    }
                    val pos = vector("position")
                    val custom = obj.optJSONObject("blueprint")
                    val base = if (custom != null) Prop(0, ProceduralBlueprint.decode(custom.toString()), pos)
                        else stock(0, Asset.valueOf(obj.getString("asset").uppercase()), pos)
                    val scale = obj.optDouble("scale", 1.0).toFloat()
                    require(scale in .05f..8f)
                    base.copy(
                        rotation = if (obj.has("rotation")) vector("rotation") else base.rotation,
                        scale = scale,
                        lamp = base.lamp?.let { l ->
                            val power = obj.optDouble("intensity", l.intensity.toDouble()).toFloat()
                            require(power in 0f..30000f)
                            Lamp(Gel.valueOf(obj.optString("gel", l.gel.name).uppercase()), power)
                        }
                    )
                }.getOrNull()
                if (prop != null) add(prop.copy(id = size))
            }
        }
        require(decoded.isNotEmpty())
        return decoded
    }
}
