package com.lensstage.app.ai

import android.content.Context
import android.util.Log
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CompileReport
import com.lensstage.app.domain.Model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class CodeCadResult(val model: Model.CodeMesh, val report: CompileReport, val source: String)
data class CodePreset(val title: String, val shortLabel: String, val prompt: String, val code: String)

internal class CodeCadClient(private val transport: AiTransport = ArkTransport) {
    suspend fun generate(
        ctx: Context,
        config: AiSettings,
        prompt: String,
        reference: ByteArray? = null
    ): CodeCadResult = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        val cleanPrompt = prompt.trim().ifBlank { "造一座精致 3D 电影布景道具" }
        val derivedTitle = deriveTitle(cleanPrompt)
        var reason = "无 Key"
        if (llm.key.isNotBlank()) {
            try {
                val res = withTimeoutOrNull(24_000L) {
                    val supportsVision = !llm.base.contains("deepseek.com", ignoreCase = true)
                    val userContent: Any = if (reference != null && supportsVision) {
                        JSONArray()
                            .put(JSONObject().put("type", "text").put("text", cleanPrompt))
                            .put(
                                JSONObject().put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference)))
                            )
                    } else {
                        cleanPrompt
                    }
                    val firstRaw = callLlm(llm, SYSTEM_PROMPT, userContent)
                    val firstCode = stripCodeFence(firstRaw)
                    try {
                        val (model, report) = CodeCadEngine.compileToModel(derivedTitle, firstCode)
                        return@withTimeoutOrNull CodeCadResult(model, report, "在线代码建模")
                    } catch (compileErr: Exception) {
                        Log.w("LensStageCodeCad", "Compile failed on 1st attempt, requesting self-repair: ${compileErr.message}")
                        val repairMessages = JSONArray()
                            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                            .put(JSONObject().put("role", "user").put("content", userContent))
                            .put(JSONObject().put("role", "assistant").put("content", firstCode))
                            .put(
                                JSONObject().put("role", "user").put(
                                    "content",
                                    "你的建模代码编译失败：${compileErr.message}。请修复并仅输出完整可执行建模代码。"
                                )
                            )
                        val repairedCode = stripCodeFence(callLlmMessages(llm, repairMessages))
                        val (model, report) = CodeCadEngine.compileToModel(derivedTitle, repairedCode)
                        return@withTimeoutOrNull CodeCadResult(model, report, "在线自修复成模")
                    }
                }
                if (res != null) return@withContext res
                reason = "24 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LensStageCodeCad", "CodeCad generate fallback", e)
                reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
            }
        }
        val preset = matchPreset(cleanPrompt)
        val (model, report) = CodeCadEngine.compileToModel(preset.title, preset.code)
        CodeCadResult(model, report, "离线示范代码 · $reason")
    }

    suspend fun refine(
        config: AiSettings,
        title: String,
        currentCode: String,
        instruction: String
    ): CodeCadResult = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        val cleanInst = instruction.trim().ifBlank { "整体稍微加高并增强对比细节" }
        var reason = "无 Key"
        if (llm.key.isNotBlank()) {
            try {
                val res = withTimeoutOrNull(24_000L) {
                    val reqText = """当前模型名：$title
当前源码：
```
$currentCode
```
请按导演指令增量修改上面代码并输出修改后的完整可执行脚本（不要解释）：$cleanInst"""
                    val messages = JSONArray()
                        .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                        .put(JSONObject().put("role", "user").put("content", reqText))
                    val firstCode = stripCodeFence(callLlmMessages(llm, messages))
                    try {
                        val (model, report) = CodeCadEngine.compileToModel(title, firstCode)
                        return@withTimeoutOrNull CodeCadResult(model, report, "在线对话改模")
                    } catch (compileErr: Exception) {
                        val repair = JSONArray()
                            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                            .put(JSONObject().put("role", "user").put("content", reqText))
                            .put(JSONObject().put("role", "assistant").put("content", firstCode))
                            .put(
                                JSONObject().put("role", "user").put(
                                    "content",
                                    "修改后代码编译失败：${compileErr.message}。请修复并仅输出完整可执行建模代码。"
                                )
                            )
                        val repairedCode = stripCodeFence(callLlmMessages(llm, repair))
                        val (model, report) = CodeCadEngine.compileToModel(title, repairedCode)
                        return@withTimeoutOrNull CodeCadResult(model, report, "在线自修复改模")
                    }
                }
                if (res != null) return@withContext res
                reason = "24 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LensStageCodeCad", "CodeCad refine fallback", e)
                reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
            }
        }
        val (model, report) = CodeCadEngine.compileToModel(title, currentCode)
        CodeCadResult(model, report, "改模需有效 Key（当前：$reason，已保留原模型）")
    }

    private suspend fun callLlm(config: AiSettings, systemPrompt: String, userContent: Any): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", userContent))
        return callLlmMessages(config, messages)
    }

    private suspend fun callLlmMessages(config: AiSettings, messages: JSONArray): String {
        val body = JSONObject()
            .put("model", config.vision)
            .put("messages", messages)
            .put("max_tokens", 2048)
        if (config.base.startsWith("https://ark.cn-beijing.volces.com/")) {
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val reply = transport.post(config, "chat/completions", body)
        return reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    internal fun stripCodeFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val nl = trimmed.indexOf('\n')
        if (nl < 0) return trimmed
        val rest = trimmed.substring(nl + 1)
        val end = rest.lastIndexOf("```")
        return if (end >= 0) rest.substring(0, end).trim() else rest.trim()
    }

    private fun deriveTitle(prompt: String): String {
        val compact = prompt.replace(Regex("[\\s，。！？,.!?]+"), "")
        return compact.take(8).ifBlank { "定制造物" }
    }

    private fun matchPreset(prompt: String): CodePreset = when {
        listOf("亭", "灯笼", "飞檐", "古", "庙").any(prompt::contains) -> PRESETS[1]
        listOf("车", "摩托", "机车", "轮").any(prompt::contains) -> PRESETS[2]
        listOf("鸟居", "霓虹", "赛博", "门", "灯管").any(prompt::contains) -> PRESETS[3]
        else -> PRESETS[0]
    }

    companion object {
        internal const val SYSTEM_PROMPT = """你是 LensStage 3D 参数化建模代码生成器，直接输出可在沙盒编译的建模脚本（仅输出代码，不要解释或多余文字）。
坐标系：米(m)，+Y 向上，模型自动底面落地 y=0。尺寸通常在 0.8~2.6m 范围。
可用语法：
- 变量/数学：let x = 1.2; sin, cos, tan, abs, sqrt, min, max, floor, ceil, pow, clamp, rad, deg, PI, append(arr, val)
- 控制流：for (i in 0..15) { ... } / for (i in 0..<n) { ... }, if (cond) { ... } else { ... }
- 变换块：translate(x,y,z){...}, rotate(rx,ry,rz){...}(角度), scale(sx,sy,sz){...}, mirror("x"|"z"){...}, radial(count,radius){...}(可用索引 idx)
- 材质：material(r,g,b) 或 material(r,g,b,emissive)（0..1；自发光用 emissive 0.85~0.98）
- 造型：
  box(w, h, d)
  cylinder(r, h) / cylinder(rBot, rTop, h, segs)
  sphere(r, segs) / cone(r, h, segs) / torus(majorR, minorR, segs)
  extrude([[x,y], ...], depth)
  lathe([[r,y], ...], segs)
  tube([[x,y,z], ...], radius, segs)
示例（带底座的复古灯柱）：
material(0.26,0.28,0.30)
translate(0,0.9,0){ cylinder(0.05,1.8) }
translate(0,1.9,0){ material(1.0,0.78,0.40,0.9); lathe([[0.01,-0.16],[0.16,-0.08],[0.18,0.08],[0.01,0.16]],20) }"""

        val PRESETS = listOf(
            CodePreset(
                title = "螺旋旋转楼梯",
                shortLabel = "螺旋楼梯",
                prompt = "建造一座带中央立柱、22 级扇形木踏步与螺旋扶手的旋转楼梯",
                code = """// 螺旋旋转楼梯：22 级扇形踏步 + 螺旋 tube 扶手 + 垂直栏杆
material(0.24, 0.27, 0.30)
translate(0, 0.05, 0) { cylinder(0.95, 1.02, 0.10, 28) }
translate(0, 1.48, 0) { cylinder(0.16, 0.14, 2.86, 20) }
let railPts = []
for (i in 0..21) {
  let a = i * 16
  let y = 0.14 + i * 0.125
  rotate(0, a, 0) {
    material(0.76, 0.68, 0.56)
    translate(0.54, y, 0) {
      extrude([[ -0.40, -0.032 ], [ 0.44, -0.032 ], [ 0.44, 0.032 ], [ -0.40, 0.032 ]], 0.30)
    }
    material(0.32, 0.36, 0.40)
    translate(0.92, y + 0.40, 0) { cylinder(0.016, 0.78) }
  }
  let radA = rad(a)
  let px = 0.92 * cos(radA)
  let pz = -0.92 * sin(radA)
  railPts = append(railPts, [px, y + 0.79, pz])
}
material(0.86, 0.78, 0.62)
tube(railPts, 0.036, 16)
"""
            ),
            CodePreset(
                title = "飞檐灯笼古亭",
                shortLabel = "飞檐古亭",
                prompt = "建造一座双层翘角飞檐、八角台基、朱红立柱与 6 盏发光红灯笼的东方古亭",
                code = """// 飞檐灯笼古亭：八角台基 + 6 朱红立柱 + 双层翘角飞檐 + 宝顶 + 发光红灯笼
material(0.70, 0.68, 0.65)
translate(0, 0.07, 0) { cylinder(1.38, 1.32, 0.14, 8) }
translate(0, 0.19, 0) { cylinder(1.22, 1.16, 0.10, 8) }
// 朱红六柱与下层裙栏
radial(6, 0.92) {
  material(0.78, 0.22, 0.18)
  translate(0, 1.04, 0) { cylinder(0.07, 1.62) }
  translate(0, 0.42, 0) { rotate(0, 90, 0) { box(0.95, 0.36, 0.05) } }
}
// 下层翘角飞檐
radial(6, 0.0) {
  material(0.24, 0.26, 0.30)
  translate(0.78, 1.88, 0) {
    extrude([[ -0.68, -0.05 ], [ 0.42, -0.02 ], [ 0.72, 0.18 ], [ 0.56, 0.24 ], [ 0.28, 0.09 ], [ -0.68, 0.08 ]], 0.96)
  }
}
// 上层小亭身与二层翘角飞檐 + 宝顶
material(0.76, 0.24, 0.18)
translate(0, 2.08, 0) { cylinder(0.56, 0.50, 0.32, 6) }
radial(6, 0.0) {
  material(0.22, 0.24, 0.28)
  translate(0.46, 2.26, 0) {
    extrude([[ -0.42, -0.04 ], [ 0.28, -0.01 ], [ 0.52, 0.16 ], [ 0.38, 0.21 ], [ 0.18, 0.08 ], [ -0.42, 0.07 ]], 0.58)
  }
}
material(0.84, 0.68, 0.32)
translate(0, 2.38, 0) {
  lathe([[0.01, 0.0], [0.56, 0.0], [0.24, 0.26], [0.09, 0.42], [0.13, 0.50], [0.02, 0.64]], 18)
}
// 檐下 6 盏自发光红灯笼
radial(6, 1.08) {
  material(0.18, 0.18, 0.20)
  translate(0, 1.78, 0) { cylinder(0.01, 0.14) }
  material(0.98, 0.32, 0.16, 0.92)
  translate(0, 1.62, 0) {
    lathe([[0.04, -0.10], [0.12, -0.06], [0.13, 0.04], [0.05, 0.10]], 16)
  }
}
"""
            ),
            CodePreset(
                title = "复古咖啡机车",
                shortLabel = "复古机车",
                prompt = "建造一台带前后轮胎辐条、流线油箱、弯把、双排气管与自发光圆大灯的复古咖啡机车",
                code = """// 复古咖啡机车：前后轮胎 + 辐条阵列 + 流线油箱座垫 + 弯把 + 镜像双排气 + 发光大灯
// 前后轮毂（立放于 XY 平面）
for (w in 0..1) {
  let wx = -0.74 + w * 1.48
  translate(wx, 0.36, 0) {
    rotate(90, 0, 0) {
      material(0.16, 0.17, 0.19)
      torus(0.28, 0.075, 24)
      material(0.76, 0.78, 0.80)
      torus(0.21, 0.022, 20)
      cylinder(0.06, 0.12)
      radial(10, 0.11) { box(0.21, 0.016, 0.016) }
    }
  }
}
// 车架、引擎体与前叉
material(0.24, 0.26, 0.28)
translate(0.0, 0.46, 0) { box(0.76, 0.30, 0.28) }
translate(0.56, 0.68, 0) { rotate(0, 0, 26) { mirror("z") { translate(0, 0, 0.09) { cylinder(0.028, 0.74) } } } }
// 流线油箱与皮座
material(0.78, 0.24, 0.18)
translate(0.18, 0.78, 0) {
  extrude([[ -0.34, -0.04 ], [ -0.22, 0.14 ], [ 0.12, 0.18 ], [ 0.32, 0.07 ], [ 0.30, -0.08 ], [ -0.30, -0.08 ]], 0.34)
}
material(0.42, 0.24, 0.14)
translate(-0.42, 0.72, 0) {
  extrude([[ -0.32, -0.04 ], [ -0.28, 0.10 ], [ -0.06, 0.06 ], [ 0.28, 0.02 ], [ 0.28, -0.05 ]], 0.28)
}
// 咖啡弯把与镜像双排气管
material(0.80, 0.82, 0.84)
tube([[0.42, 0.96, -0.28], [0.48, 0.99, -0.14], [0.48, 0.99, 0.14], [0.42, 0.96, 0.28]], 0.022, 12)
mirror("z") {
  material(0.76, 0.78, 0.82)
  tube([[0.22, 0.42, 0.15], [0.10, 0.24, 0.18], [-0.46, 0.22, 0.20], [-0.88, 0.29, 0.21]], 0.032, 14)
}
// 自发光复古圆大灯 + 尾灯
translate(0.68, 0.82, 0) {
  rotate(0, 0, -90) {
    material(0.24, 0.25, 0.27)
    cylinder(0.095, 0.11, 0.10, 18)
    material(1.0, 0.92, 0.72, 0.96)
    translate(0, 0.05, 0) { sphere(0.09, 14) }
  }
}
translate(-0.78, 0.76, 0) { material(0.96, 0.18, 0.16, 0.90); sphere(0.045, 12) }
"""
            ),
            CodePreset(
                title = "赛博霓虹鸟居",
                shortLabel = "霓虹鸟居",
                prompt = "建造一座带花岗岩柱基、翘角顶梁、以及青蓝与洋红发光霓虹灯管的赛博鸟居",
                code = """// 赛博霓虹鸟居：石柱基 + 朱红双柱贯梁 + 上翘曲面顶梁 + 双色发光霓虹管
mirror("x") {
  material(0.24, 0.26, 0.29)
  translate(0.78, 0.14, 0) { cylinder(0.20, 0.18, 0.28, 16) }
  material(0.76, 0.22, 0.18)
  translate(0.78, 1.16, 0) { cylinder(0.11, 0.10, 1.88, 18) }
}
// 贯梁
material(0.76, 0.22, 0.18)
translate(0, 1.66, 0) { box(2.18, 0.12, 0.14) }
// 上翘曲面笠木顶梁
material(0.20, 0.22, 0.25)
translate(0, 2.08, 0) {
  extrude([[ -1.42, 0.16 ], [ -0.96, 0.03 ], [ 0.0, 0.0 ], [ 0.96, 0.03 ], [ 1.42, 0.16 ], [ 1.48, 0.28 ], [ 0.92, 0.15 ], [ 0.0, 0.12 ], [ -0.92, 0.15 ], [ -1.48, 0.28 ]], 0.24)
}
// 青蓝发光曲面霓虹顶管 + 洋红中框灯环
material(0.18, 0.90, 0.98, 0.94)
tube([[-1.34, 2.04, 0.14], [-0.82, 1.97, 0.14], [0.0, 1.95, 0.14], [0.82, 1.97, 0.14], [1.34, 2.04, 0.14]], 0.026, 14)
material(0.98, 0.24, 0.66, 0.92)
tube([[-0.64, 0.34, 0.11], [-0.64, 1.56, 0.11], [0.64, 1.56, 0.11], [0.64, 0.34, 0.11]], 0.022, 12)
"""
            )
        )
    }
}
