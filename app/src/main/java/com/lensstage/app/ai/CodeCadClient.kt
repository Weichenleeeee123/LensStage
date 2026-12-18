package com.lensstage.app.ai

import android.content.Context
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.CompileReport
import com.lensstage.app.domain.MeshBudget
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.propBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray
import org.json.JSONObject

data class CodeCadResult(val model: Model.CodeMesh, val report: CompileReport, val source: String,
    val fallbackReason: String? = null) {
    internal fun unchangedNotice() = "已保留原模型 · ${fallbackReason ?: "模型未改变"}，请重试"
}
data class CodePreset(val title: String, val shortLabel: String, val prompt: String, val code: String)

internal class CustomMeshUnavailable(val reason: String, val localToModel: Boolean = false) :
    IllegalStateException("已保留片场 · $reason，请重试或选用灵感片场")

internal class CodeCadClient(private val transport: AiTransport = ArkTransport) {
    suspend fun generate(
        ctx: Context,
        config: AiSettings,
        prompt: String,
        reference: ByteArray? = null
    ): CodeCadResult = generate(config, prompt, reference)

    internal suspend fun generate(
        config: AiSettings,
        prompt: String,
        reference: ByteArray? = null,
        title: String? = null,
        fallback: CodePreset? = null,
        budget: MeshBudget = MeshBudget(),
        stageContext: String = "",
        requireGenerated: Boolean = false,
        sceneProp: Boolean = false,
        dressing: Boolean = false,
        sceneSize: V3? = null,
        validate: (Model.CodeMesh, CompileReport) -> Unit = { _, _ -> }
    ): CodeCadResult = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        val cleanPrompt = prompt.trim().ifBlank { "造一座精致 3D 电影布景道具" }
        val derivedTitle = title ?: deriveTitle(cleanPrompt)
        var reason = "无 Key"
        var localFailure = false
        if (llm.llmReady) {
            try {
                val supportsVision = !llm.base.contains("deepseek.com", ignoreCase = true)
                val userContent: Any = if (reference != null && supportsVision) {
                    JSONArray()
                        .put(JSONObject().put("type", "text").put("text", cleanPrompt))
                        .put(JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference))))
                } else cleanPrompt
                val conversation = messages(userContent, budget, stageContext, sceneProp, dressing)
                return@withContext compileWithRepair(
                    llm, derivedTitle, conversation, "在线代码建模", "在线自修复成模",
                    repairs = if (dressing) 1 else 2,
                    budget = budget,
                    maxTokensOverride = if (dressing) 2560 else if (sceneProp) 3600 else null,
                    timeoutMs = if (dressing) 25_000L else 40_000L,
                    sceneSize = if (sceneProp) sceneSize else null,
                    validate = validate
                )
            } catch (e: TimeoutCancellationException) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                localFailure = true
                reason = "40 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                localFailure = e is CodeCadException || e is org.json.JSONException
                reason = failureReason(e, config)
            }
        }
        if (requireGenerated) throw CustomMeshUnavailable(reason, localFailure)
        val preset = fallback ?: matchPreset(cleanPrompt)
        val (model, report) = CodeCadEngine.compileToModel(preset.title, preset.code, budget)
        CodeCadResult(model, report, "离线示范代码 · $reason", fallbackReason = reason)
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
        if (llm.llmReady) {
            try {
                val request = """当前模型名：$title
当前源码：
```
$currentCode
```
只修改导演指定的部位，复用现有尺寸参数和挂点。除明确要求外保留外轮廓、落地点、朝向、比例与材质分区，尺寸改变时同步调整接合件。输出修改后的完整可执行脚本。
导演指令：$cleanInst"""
                return@withContext compileWithRepair(llm, title, messages(request), "在线对话改模", "在线自修复改模")
            } catch (e: TimeoutCancellationException) {
                reason = "40 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = failureReason(e, config)
            }
        }
        val (model, report) = CodeCadEngine.compileToModel(title, currentCode)
        CodeCadResult(model, report, "已保留原模型 · $reason", fallbackReason = reason)
    }

    private fun failureReason(error: Exception, config: AiSettings): String {
        if (error is CodeCadException) return error.message?.take(120) ?: "模型编译失败"
        if (error is org.json.JSONException) return "建模响应格式无效"
        val status = error.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: return "建模服务不可用"
        return if (status == "HTTP 429" && config.canUseTrialLlm) "今日免费造景体验已用完，可在设置填 Key" else status
    }

    private fun messages(
        userContent: Any,
        budget: MeshBudget = MeshBudget(),
        stageContext: String = "",
        sceneProp: Boolean = false,
        dressing: Boolean = false,
    ): JSONArray {
        val system = when {
            dressing -> DRESSING_PROP_PROMPT
            sceneProp -> SCENE_PROP_PROMPT
            else -> SYSTEM_PROMPT
        }
        return JSONArray()
            .put(JSONObject().put("role", "system").put("content",
                "$system\n硬上限 ${budget.vertices} 顶点、${budget.triangles} 三角面，循环展开后仍须留余量。\n$stageContext"))
            .put(JSONObject().put("role", "user").put("content", userContent))
    }

    internal suspend fun repairSet(config: AiSettings, title: String, code: String, error: CodeCadException): Model.CodeMesh {
        val conversation = messages("修复整景建筑 $title，保留建筑的尺寸、布局、风格与挂点。")
        appendRepair(conversation, code, error)
        return compileWithRepair(config, title, conversation, "在线建筑自修复", "在线建筑自修复", repairs = 1).model
    }

    private fun appendRepair(messages: JSONArray, code: String, error: CodeCadException) {
        val detail = error.message.orEmpty()
        val guidance = when {
            "代码块" in detail -> "所有 translate/rotate/mirror/material 都必须用 { ... } 外层包住几何体，严禁写成 box(...) translate(...)，请整篇修正所有同类行。"
            "实际 start=" in detail -> "两端表达式求值后重合。修改锚点，连接到不同的支撑点；不要仅改半径或分段数。"
            "=>" in code && "无法识别" in detail -> "DSL 不支持定义函数或箭头函数。直接在调用处用 let 展开计算。"
            "悬空" in detail -> buildString {
                append("存在悬空碎片！对照报错中的主体包围盒与悬空件中心坐标，直接将悬空件的 translate y 下移使其与主体重叠 >= 0.02m，或用 stack(0.02) { ... } / rod(主体内部点, 悬空件内部点, 半径) 将部件连成整体（间距须 <= 0.04m）。注意 box/rounded_box/cylinder/frustum 以中心为原点，底面在 baseY 须放 y=baseY+h/2。")
                if ("rotate(0,90,0)" in code && "extrude(" in code) {
                    append(" 特别检查：代码中同时存在 rotate(0,90,0) 与 extrude(...)，请核对挤出主体与车轮/附件的长轴是否一致（若长轴沿 X 请去掉 rotate(0,90,0) 并改 wheel axis=\"z\"），勿让主体旋转 90° 导致附件全线脱离！")
                }
                if ("along(" in code) {
                    append(" 注意：along(n,p1,p2) 已按插值点放置子件，块内严禁再叠加 translate 高度；若沿长度布列间隔木板，须在下方用居中于中点的通长纵梁 box(w,h,全长) 承托全部板材（切勿把端点坐标当 box 中心）。")
                }
                if ("translate(" in code && "rod(" in code) {
                    append(" 特别检查：rod([x1,y1,z1],[x2,y2,z2],r) 的两端点已是局部三维坐标，严禁外包重复的 translate(...) 导致双重平移悬空，请把 rod(...) 直接放在顶层或仅放相对坐标。")
                }
                if ("水平脱节" in detail) {
                    append(" 若悬空件是侧挂招牌/小饰件且不在立柱或主梁的 XZ 位置，直接移贴至立柱坐标或用横向 beam/rod 连回两侧立柱；无法连接时可直接删去多余小饰件。")
                }
                append(" 挂墙板/洞洞板上的挂钩与工具须从背板内部 z=0 伸出或在 Z/X 方向与背板重叠 >= 0.02m，避免紧贴板前仍差几毫米悬空。")
            }
            "连接" in detail || "净空" in detail -> "按指出的装配约束修正真实几何，保留所有 part 和 join，不得删掉约束。"
            "截断" in detail || "EOF" in detail -> "已有代码陷入重复细碎循环导致截断！请彻底从头重写极简紧凑版本：严格控制在 40 行、12 个主要构件块以内；用 mirror/along/for 合并对称件，写完核心大轮廓与关键特征（如车身/车轮/船体/横座）后立刻结束，严禁逐行加 0.04m 小方块或递减重复层。不要接着残缺语句续写。"
            "loft" in detail -> "尖端、薄面、褶皱、非平行截面请直接换成共享边的 facet(a,b,c) 三角面拼接或 dome()/extrude()，勿再使用重合点或扭曲截面。如确实需要实心放样，沿 Z 轴时第一圈所有 z=0，第二圈所有 z=1，每圈按一致绕序排列。"
            "mirror" in detail -> "注意 mirror(\"x\"|\"z\") 始终以当前局部原点 0 为对称轴；若子物体在 cx != 0，须先 translate(cx,0,0) { mirror(\"x\") { ... } }。"
            "超出" in detail || "上限" in detail -> "保持数量和主轮廓，优先减少圆周分段和重复装饰。"
            else -> "按语法逐项核对参数数量及变换的嵌套顺序。"
        }
        // Retain the original brief and only the latest failed source, never a chain of stale versions.
        while (messages.length() > 2) messages.remove(messages.length() - 1)
        val truncatedLoop = "截断" in detail || "EOF" in detail
        val multiLineIssue = "代码块" in detail || "检测到 " in detail
        val format = if (error.line > 0 && !truncatedLoop && !multiLineIssue) {
            """优先返回 JSON {"find":"唯一匹配的原文片段","replace":"替换后的完整片段"}，不含行号。多处独立错误可返回完整 DSL。"""
        } else "仅输出完整可执行建模代码。"
        val assistantSnippet = if (truncatedLoop) {
            "// （上一版代码过长且陷入重复循环，已整篇丢弃）"
        } else code.take(64000)
        messages.put(JSONObject().put("role", "assistant").put("content", assistantSnippet))
        messages.put(JSONObject().put("role", "user").put(
            "content", "建模检查未通过：${detail.take(600)}\n${MeshRepair.location(code,error.line)}\n$guidance 保留主体特征与比例，勿用 floating 逃避检查。$format"
        ))
    }

    internal suspend fun repairWithVisualFeedback(
        config: AiSettings,
        title: String,
        code: String,
        review: ScoredMeshReview,
        budget: MeshBudget = MeshBudget()
    ): CodeCadResult? = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        if (!llm.llmReady || review.suggestion.isBlank()) return@withContext null
        val conversation = messages(
            """当前模型名：$title
导演复核反馈：
- 发现问题：${review.finding}
- 定向修复指令：${review.suggestion}

当前可编译源码：
```
$code
```
仅按上述定向修复指令修改问题部位，保留已成立的主题、比例、材质与落地支撑关系，禁止引入悬空件（间距 <= 0.04m）或额外无关物件。输出修改后的完整可执行 DSL。""",
            budget
        )
        try {
            compileWithRepair(
                llm, title, conversation, "在线视觉自修复", "在线视觉自修复",
                repairs = 1, budget = budget, validate = preserveJoints(code)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun preserveJoints(code: String): (Model.CodeMesh, CompileReport) -> Unit {
        val required = if ("join" in code) CodeCadEngine.compile(code).joints else emptySet()
        return { _, report ->
            if (!report.joints.containsAll(required)) throw CodeCadException("视觉修改丢失关键连接 ${required - report.joints}")
        }
    }

    private suspend fun compileWithRepair(
        config: AiSettings,
        title: String,
        messages: JSONArray,
        source: String,
        repairedSource: String,
        repairs: Int = 2,
        budget: MeshBudget = MeshBudget(),
        maxTokensOverride: Int? = null,
        timeoutMs: Long = 40_000L,
        sceneSize: V3? = null,
        validate: (Model.CodeMesh, CompileReport) -> Unit = { _, _ -> }
    ): CodeCadResult {
        val isDeepSeek = config.base.contains("deepseek.com", ignoreCase = true)
        val requiredJoints = mutableSetOf<Set<String>>()
        var previous = messages.optJSONObject(2)?.optString("content")
        val failed = mutableSetOf<String>()
        val truncatedResponses = mutableListOf<String>()
        var lastTruncated = false
        for (attempt in 0..repairs) {
            val choice = withTimeout(timeoutMs) {
                val body = JSONObject().put("model", config.vision).put("messages", messages)
                    .put("max_tokens", maxTokensOverride ?: if (isDeepSeek) 6144 else 4096)
                if (isDeepSeek) {
                    body.put("temperature", if (lastTruncated) .4 else .25)
                    if (lastTruncated) {
                        body.put("frequency_penalty", .55)
                        body.put("presence_penalty", .6)
                    } else if (sceneSize != null) {
                        body.put("frequency_penalty", .25)
                        body.put("presence_penalty", .2)
                    }
                    body.put("thinking", JSONObject().put("type", "disabled"))
                }
                val reply = transport.post(config, "chat/completions", body)
                reply.getJSONArray("choices").getJSONObject(0)
            }
            val response = stripCodeFence(choice.getJSONObject("message").getString("content"))
            var code = previous ?: response
            try {
                if (choice.optString("finish_reason") == "length") throw CodeCadException("模型输出被截断")
                code = previous?.let { MeshRepair.apply(it, response) } ?: response
                val (model, report) = CodeCadEngine.compileGeneratedToModel(title, code, budget)
                requiredJoints.addAll(report.joints)
                if (!report.joints.containsAll(requiredJoints))
                    throw CodeCadException("修复丢失连接 ${requiredJoints - report.joints}，请恢复原有组名和 join")
                validate(model, report)
                return CodeCadResult(model, report, if (attempt == 0) source else repairedSource)
            } catch (error: CodeCadException) {
                requiredJoints.addAll(error.requiredJoints)
                val truncated = choice.optString("finish_reason") == "length"
                if (truncated) truncatedResponses += response
                if (sceneSize != null && requiredJoints.isEmpty() &&
                    (truncated || "悬空" in error.message.orEmpty())) {
                    val candidate = SceneGeometryRecovery.candidate(if (truncated) response else code,sceneSize,truncated)
                    if (candidate != null) try {
                        val (model,report) = CodeCadEngine.compileGeneratedToModel(title,candidate,budget)
                        validate(model,report)
                        return CodeCadResult(model,report,"本地装配修复")
                    } catch (_: CodeCadException) {
                        // Keep the original diagnostic for the regular repair pass.
                    }
                }
                if (truncated && sceneSize != null && requiredJoints.isEmpty() && attempt >= 1) {
                    val raws = listOf(response) +
                        if (attempt == repairs || response in failed) truncatedResponses.dropLast(1) else emptyList()
                    for (raw in raws) {
                        for (candidate in SceneGeometryRecovery.salvageTruncatedHero(raw, sceneSize)) {
                            try {
                                val (model, report) = CodeCadEngine.compileGeneratedToModel(title, candidate, budget)
                                val b = propBounds(Prop(0, model, V3()))
                                val coversFootprint = maxOf(b.max.x - b.min.x, b.max.z - b.min.z) >=
                                    maxOf(sceneSize.x, sceneSize.z) * .55f
                                val coversHeight = (b.max.y - b.min.y) >= sceneSize.y * .45f
                                if (!coversFootprint || !coversHeight) continue
                                validate(model, report)
                                return CodeCadResult(model, report, "截断主干恢复")
                            } catch (_: CodeCadException) {
                                // Try shorter prefix or next truncated candidate.
                            }
                        }
                    }
                }
                if (attempt == repairs || !failed.add(response)) throw error
                lastTruncated = truncated
                previous = if (truncated) null else code
                appendRepair(messages, code, error)
            }
        }
        error("建模请求未执行")
    }

    internal fun stripCodeFence(raw: String): String = MeshRepair.source(raw)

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
        internal const val SCENE_PROP_PROMPT = """为片场搭建高辨识度白模道具。只输出可执行 DSL，无 Markdown。尺寸、支撑面、开口与可站立净空优先。用 8 到 18 个主要构件（全篇控制在 55 行以内）刻画清晰剪影与真实建筑/器物层次（重复件用 mirror/along/for，写完大轮廓与关键特征件即止，严禁堆叠 <0.05m 细碎装饰片或逐行递减重复块）：包含踢脚/底座、立面凹凸分格、台面出檐/倒角、把手/灯罩/窗槽/栏杆等特征细节，用 3 到 4 组明度对比清晰的 material(r,g,b)。多层柜台/展台等实心叠层结构直接用 stack(0.02) { ... } 或显式 translate(x, baseY+h/2, z) 分开各层高度，严禁把多个未平移的 box 全叠在 y=0 互相吞没；独立立柱底部贴地须 translate(x,h/2,z){cylinder(r,h)}。不要给道具额外加地面、人物或背景。
结构与造型铁律（高辨识度、零悬空且更精炼）：
- stack(0.02) { ... }：按书写顺序从下往上自动咬合 2cm 堆叠多层实心结构（底脚/底座写最前，顶面/台面写最后）；注意块内子件严禁写 Y 高度偏移 translate(x,y,z)。椅凳/桌架严禁用 stack：先建 4 条腿 translate(±x, legH/2, ±z){cylinder(r,legH)}，再在腿顶放座面 translate(0, legH+seatT/2, 0){rounded_box(w,seatT,d,0.015)}，严禁把座面写进 stack 落在地面而腿朝上伸出；
- mirror("x") { mirror("z") { ... } } 一次即可生成全部 4 个对称车轮，严禁对 +z 和 -z 重复写两遍产生 8 个重叠车轮；
- grounded { ... }：将整组一起平移使最低点落到 y=0，不改变块内相对高度；块内 box/cylinder 仍须按中心 y=baseY+h/2 放置（如高 0.86 的柱放 y=0.43，勿放 y=0），否则整组上抬导致上方横梁悬空；
- 车辆造型：必须区分底盘、下车身与收窄约 18% 的上部驾驶舱，加深色前后风挡与侧窗凹面、前后保险杠、车灯，四个 wheel 嵌于轮拱，严禁整块扁平挤出方砖；
- 绿植/树木：盆栽直接单行调用 plant(potR,potH,plantH,leaves=10)（已自带完整陶盆与盆土，严禁再套花盆或放进 stack 叠双层花盆），户外树木优先用 tree(trunkR,trunkH,crownR,crownH,branches=5)（底缘均在 y=0），严禁用 3~5 个光滑大球堆成仙人掌或气球；
- extrude([[x,y],...], 深度)：二维轮廓沿 Z 挤出整块剪影（车体侧面剪影、尖头船身、拱门、扶手沙发），**严禁逐行叠 30 个薄方片**；同一模型内的船身/车身与座板/车轮须沿同一长轴对齐（默认船/车沿 Z 时，侧剪影 extrude 统一包 rotate(0,90,0)，横断面 extrude 则不旋转，严禁同一模型混用旋转与未旋转两套 extrude 形成十字交叉）；
- along(count, [x1,y1,z1], [x2,y2,z2]) { ... } 与 beam(p1, p2, w, d)：3 行批量布列栈道木板、栏杆立柱、棚架梁柱；注意 along 已将子件移到路径点，块内严禁再叠加 Y 高度偏移 translate(0,y,0)；沿长度布列间隔木板时须在下方加居中于中点 z=0 的通长纵梁 box(w,h,全长) 承托全部板材（切勿把端点当 box 中心）或让板深 >= 步距；
- 植物枝叶、灯头、车镜、扶手等附属件须用 rod(主体内部点, 末端点, r) 或与主体坐标重叠 >= 0.02m 咬合；挂墙板/洞洞板上的挂钩与工具须从背板内部 z=0 伸出或在 Z 轴与背板重叠 >= 0.02m；严禁用球体或圆片模拟烟雾、蒸汽、水花、光晕或飘浮微粒（如“冒热气/蒸汽”只建模蒸笼、锅盖与器物实体）。
语法铁律（错一条即失败）：所有 translate/rotate/mirror/material 必须用 { ... } 外层包住几何体，严禁写成 box(...) translate(...)；box(w,h,d)、rounded_box(w,h,d,r=0.02)、cylinder(r,h,24)、frustum(rb,rt,h,segs=20)、sphere(r,12)、disc(r,厚度,axis="x"|"y"|"z")、ring(R,r,axis="x"|"y"|"z") 均以中心为原点，底面位于 baseY 须外包 translate(x, baseY + h/2, z) { ... }；相邻件间距 <= 0.04m（建议重叠 >= 0.02m）。
完整原语：wedge(w,h,d)、dome(r,h,segs=16,thickness=0.015)、gable_roof(w,h,d,overhang)、plant(potR,potH,plantH,leaves=10) 与 tree(trunkR,trunkH,crownR,crownH,branches=5) 底缘在局部 y=0；wheel(r,width,rim=0.22,spokes=8,axis="x"|"z") 落地中心放 y=r；lathe([[r,y],...],segs=16,open=true,thickness=0.008) 做杯瓶伞盆；arc_tube([x,y,z],r,startDeg,endDeg,tubeR,axis="z") 做弯管；rod(p1,p2,r) 与 taper_rod(p1,p2,rb,rt) 的两端点已是局部三维坐标（直接放顶层，严禁外包重复 translate(x,y,z) 导致双重平移悬空）；arch(span,h,d,thick)、lantern(r,h)。可用 let h=1.0; for(i in 0..<4){...}; mirror("x"){...} / mirror("z"){...}（默认以 0 为对称面把 +x 镜像到 -x；严禁写 mirror("x",1.72){translate(1.72,...)} 导致原地重叠漏掉另一侧柱子）。不要定义函数，仅明确需要连接时使用 part/join。
范式一（stack 自动咬合）：
stack(0.02){ material(0.45,0.34,0.24){ box(0.86,0.12,0.86) }; material(0.62,0.48,0.34){ rounded_box(0.78,0.80,0.78,0.02) }; material(0.84,0.78,0.70){ rounded_box(0.90,0.06,0.90,0.015) } }
范式二（深 Z > 宽 X 时的 extrude 整车 + wheel；若目标宽 X > 深 Z，则去掉 rotate(0,90,0) 并改 wheel axis="z"，保证车轮与车身沿同一长轴咬合）：
material(0.18,0.18,0.20){ mirror("x"){ mirror("z"){ translate(0.78,0.32,1.25){ wheel(0.32,0.22,axis="x",segs=20) } } } }
material(0.72,0.74,0.76){ rotate(0,90,0){ extrude([[-1.9,0.22],[-1.8,0.68],[-0.8,0.74],[-0.2,1.25],[0.9,1.25],[1.5,0.74],[1.9,0.62],[1.9,0.22]],1.56) } }
范式三（四腿凳/椅：4条腿在下 y=0..0.42，座面/凳面必在顶部 y=0.43，严禁把座面放底面 y<0.15）：
material(0.45,0.32,0.22){ mirror("x"){ mirror("z"){ translate(0.12,0.21,0.12){ cylinder(0.018,0.42,14) } } }; translate(0,0.43,0){ cylinder(0.17,0.035,20) } }"""

        internal const val DRESSING_PROP_PROMPT = """为片场环境陈设搭建轻量高辨识度白模。只输出可执行 DSL，无 Markdown。控制为 18 到 42 行，用 2 组左右明度对比清晰的 material(r,g,b) 与简洁轮廓一眼认出物体；不要额外加地面、墙体或人物，不需要 part/join。
语法铁律：translate/rotate/mirror/material 必须用 { ... } 外层包住几何体，严禁后置！严禁把 material(...) 赋给 let 变量！多层立式造型优先用 stack(0.02) { ... } 按从下往上顺序堆叠（底脚写最前、顶盖写最后；块内子件严禁写 Y 偏移 translate(x,y,z)）或 grounded { ... }（块内仍以中心为原点放 y=baseY+h/2）；椅凳/桌架严禁用 stack（先放 4 条腿再在腿顶放座面）；rod(p1,p2,r) 端点已是局部坐标，严禁外包重复 translate 造成双重偏移；独立摆件中 box/rounded_box/cylinder/frustum 以中心为原点，底面在 baseY 须外包 translate(x, baseY + h/2, z) { ... }；盆栽直接单行调用 plant(potR,potH,plantH,leaves=10)（已自带陶盆，严禁外再套花盆或放进 stack），户外树木用 tree(trunkR,trunkH,crownR,crownH,branches=5)，严禁用多个球体堆出绿植或仙人掌；植物枝叶、灯罩、画框内衬须用 rod(底座内部点, 末端点, 半径) 或坐标重叠 >= 0.02m 咬合；严禁用球体/圆片模拟烟雾、蒸汽、水花、光晕或飘浮微粒（如“冒热气”只建蒸笼与锅盖实体）。
范式一（带花盆与弧叶绿植）：plant(0.18, 0.28, 0.82, 10)
范式二（stack 多层摆件）：stack(0.02){ material(0.42,0.32,0.22){ rounded_box(0.50,0.64,0.42,0.015) }; material(0.84,0.78,0.70){ rounded_box(0.56,0.06,0.48,0.012) } }
范式三（四腿圆/方凳：腿在 y=0..0.42、座面在顶 y=0.43）：material(0.45,0.32,0.22){ mirror("x"){ mirror("z"){ translate(0.12,0.21,0.12){ cylinder(0.018,0.42,14) } } }; translate(0,0.43,0){ cylinder(0.17,0.035,20) } }
可用原语：box(w,h,d)、rounded_box(w,h,d,r)、cylinder(r,h,18)、frustum(rb,rt,h,segs=16)、sphere(r,12)、disc(r,h,axis="z"|"y")、ring(R,r,axis="z"|"y")、wheel(r,w,axis="z"|"x")、dome(r,h,segs=14,thickness=0.012)、lathe([[r,y],...],14,open=true,thickness=0.008)、extrude([[x,y],...],d)、wedge(w,h,d)、arc_tube([x,y,z],r,a,b,tubeR,axis="z")、rod(p1,p2,r)、taper_rod(p1,p2,rb,rt)、along(n,p1,p2){...}、lantern(r,h)、gable_roof(w,h,d,overhang)、plant(potR,potH,plantH,leaves=10)、tree(trunkR,trunkH,crownR,crownH,branches=5)（wedge/dome/gable_roof/plant/tree 底缘均在 y=0）。"""

        internal const val SYSTEM_PROMPT = """你是 LensStage 电影道具参数化建模师。只输出可执行 DSL，不要解释、注释外废话或 Markdown 说明。单位为米，+Y 向上，+X 向右，+Z 朝向镜头；局部原点固定在底面中心 y=0。

## 空间装配铁律（写代码前必须逐项心算对齐）
只使用 DSL 内置命令，不定义函数，不使用箭头函数或 HTML。数组长度用 .length。连接杆的两个端点求值后须不同。修复回合若明确要求 JSON 局部替换，按修复指令输出。
复杂物体先理清功能传递路径。用 part("名称") { ... } 分组关键构件，末尾用 join("名称甲","名称乙") 逐对声明直接接触。part 不嵌套，内部可用任意变换、循环和材质。只接触底座不代表构件彼此接触。跨接件两端都要有 join。沿同一轴的构件共用轴线坐标，接头让表面相交约 0.005 米。不要把分离物件、空腔或仅视觉相邻的物体声明为接触。有指定连接表时须逐字沿用组名并列出全部 join。简单物体可不用分组。
1. **共享基准坐标变量**：先用 `let` 声明关键高程、跨距与轴心（如 `let seatY = 0.45; let wheelR = 0.34; let topY = 0.76`），所有相邻部件引用同一组变量并咬合 `0.005..0.02` 米。禁止任意独立零件浮空（编译器会严格拦截间距 > 0.04m 的悬空件）。
2. **禁止穿模刺穿**：腿/立柱用 `rod([x,0,z], [xTop, topY-0.01, zTop], r)`，终点必须停在台面/座板**内部或下沿**，严禁穿出座面上表面！
3. **显式轴向不猜欧拉角**：
   - `wheel(r, width, rim=0.22, spokes=8, axis="x", segs=28)`：中心在原点，总外半径正好是 `r`（落地中心请放 `y=r`）。`axis="z"` 轮轴沿 Z（轮立在 XY 平面，适合侧面拍车体沿 X 方向）；`axis="x"` 轮轴沿 X（轮立在 YZ 平面，适合车沿 Z 方向前进）。自带轮胎+金属圈+轮毂+辐条！
   - `disc(r, thickness, axis="z", segs=24)` & `ring(majorR, minorR, axis="z", segs=28)`：`axis="z"` 正圆朝向 `+Z` 镜头（时钟表盘/正面仪表/飞轮侧放可选 `"x"` 或 `"z"`），`axis="y"` 水平躺平（底座/托盘）。表盘朝 +Z 时，12个刻度与时针分针均位于竖直 XY 平面（[x, y, 0]），切勿错写到水平 XZ 平面；
   - `rod(start, end, r, segs=16, overlap=0)` & `taper_rod(start, end, rb, rt, segs=16, overlap=0)`：直接连接两个 `[x,y,z]` 端点生成圆柱或圆锥杆，做斜撑椅腿、车架、前叉、肋骨伞骨、传送皮带、手推车柄，零角度心算错误！
   - `frustum(rb,rt,h,segs=24)`：圆台/变径柱，以几何中心为原点（上下各 h/2），置于 y = baseY + h/2 处才可与 baseY 贴合。
   - `dome(r, h, segs=24, thickness=0)`：外缘在局部 y=0，顶点在 y=h。伞面、灯罩用 thickness>0 的中空壳。若底缘高度为 rimY，中心支柱必须接到 rimY+h-thickness/2。空心处即便包围盒重叠也没有支撑。
   - `lathe(profile, segs=24, open=false, thickness=0)`：2D `[r,y]` 绕 Y 轴旋转体。杯、碗、瓶、花盆、灯罩等中空器皿务必传 `open=true, thickness=0.008`（保留真实中空内壁，不封死顶盖）。
   - `rounded_box(w, h, d, r=0.02)`：带倒角高光缘的方体（中心在原点），优先替代尖锐 `box` 做桌面、座垫、箱体、机壳。
   - `wedge(w, h, d)`：直角楔形块（底在 `y=0`，背高 `h` 在 `z=-d/2`，斜坡降到 `z=+d/2`）。
   - `arc_tube(center, r, startDeg, endDeg, tubeR, axis="z", segs=16)`：沿指定法轴圆弧扫掠管材（茶杯 D 型侧耳、C 形缝纫机臂、弯把、拱形靠背）。
4. **先定局部原点再做对称**。每个重复单元用 translate(cx,cy,cz) 包住整体，内部只写相对坐标。已用绝对坐标时，显式指定对称面，例如 mirror("x",cx) { translate(cx+dx,0,0) { box(.1,.1,.1) } } 生成 cx±dx。Z 同理。明确绕原点镜像用 mirror("x",0)。
5. **明度与材质分组**：即使做白模/灰模，也要按物理材料分组 `material(r,g,b)`（如木质暖棕 `0.58,0.40,0.24`、深铁灰 `0.18,0.20,0.23`、银钢 `0.74,0.77,0.80`、深黑橡胶 `0.14,0.15,0.17`、陶瓷米白 `0.88,0.85,0.80`），自发光 `material(r,g,b,emissive)` 仅用于真实灯泡/表盘光源。不要添加导演未要求的人物、房间墙体或多余底座！

## 工艺示例（仅作结构范式，勿照抄参数）
```
// 范例1：木凳（圆角座面 + 渐缩斜腿精准落于座底内，绝不刺穿顶面）+ 桌面中空咖啡杯
let seatY = 0.46; let seatT = 0.045; let legTop = seatY - seatT * 0.45
material(0.58, 0.39, 0.24)
translate(0, seatY, 0) { rounded_box(0.42, seatT, 0.40, 0.014) }
material(0.42, 0.28, 0.17)
mirror("x") { mirror("z") {
  taper_rod([0.16, 0, 0.15], [0.13, legTop, 0.12], 0.018, 0.022, 12, 0.005)
} }
// 弧形靠背立柱与弯横档
rod([-0.14, seatY, -0.14], [-0.14, seatY + 0.36, -0.17], 0.016, 12)
rod([0.14, seatY, -0.14], [0.14, seatY + 0.36, -0.17], 0.016, 12)
translate(0, seatY + 0.32, -0.17) { rounded_box(0.36, 0.11, 0.028, 0.01) }
// 桌面中空陶瓷杯 + 侧耳把手（open=true 无实心盖）
translate(0, seatY + seatT/2 - 0.002, 0.04) {
  material(0.90, 0.87, 0.82)
  lathe([[0, 0], [0.042, 0], [0.048, 0.10]], 20, open=true, thickness=0.007)
  arc_tube([0.044, 0.052, 0], 0.028, -75, 75, 0.007, axis="z", segs=10)
}
```
```
// 范例2：带轮架与向上拱起穹顶伞盖的多轴向组合
let r = 0.30; let yAx = r
material(0.16, 0.17, 0.19)
translate(0, yAx, 0) { wheel(r, 0.10, rim=0.22, spokes=8, axis="z") }
material(0.32, 0.35, 0.38)
let forkY = 0.72; let rimY = 1.05; let rise = 0.22; let shell = 0.015
mirror("z") { rod([0, yAx, 0.05], [0.05, forkY, 0.06], 0.018) }
rod([0.05, forkY, -0.06], [0.05, forkY, 0.06], 0.021)
taper_rod([0.05, forkY, 0], [0.05, rimY + rise - shell/2, 0], 0.022, 0.016)
translate(0.05, rimY, 0) {
  material(0.75, 0.25, 0.20)
  dome(0.65, rise, 16, thickness=shell)
}
```

## 完整其余语法（完全兼容）
- 控制与变量：`let x = ...`，点坐标 `let pt = [x, y, z]` 可直接用 `pt.x / pt.y / pt.z` 或 `pt[0]` 读取，`for (i in 0..<n) { ... }` / `for (i in 0..n) { ... }`，`if (...) { ... } else { ... }`，数组与只读索引 `arr[i]`，`append(arr, item)`，`sin/cos/tan/abs/sqrt/min/max/clamp/rad/deg/PI`（sin/cos 用弧度，rotate 用角度）。控制在 140 行内，避免魔法数字，用变量复用坐标！
- 基础原语：`box(w,h,d)`，`cylinder(r,h,segs=24)`，`frustum(rb,rt,h,segs=24)`（圆台/变径柱，也可用四参 `cylinder(rb,rt,h,segs)`），`cone(r,h,segs)`，`sphere(r,segs)`，`torus(R,r,segs)`，`extrude([[x,y],...], depth)`（XY 平面挤出 Z），`tube([[x,y,z],...], r, segs)`，`beam(start, end, w, d, overlap=0)`，`loft([ring1, ring2, ...])`（支持尖端收口截面与斜截面），`facet(a, b, c, thickness=0.006)`，`pillar/arch/stairs/wall/panel/roof/gable_roof/lantern`。
- 变换与装配：`translate(x,y,z)`，`rotate(rx,ry,rz)`，`scale(s)`，`mirror("x"|"z")`，`radial(count,radius)`，`along(count,start,end)`，`stack(overlap=0.02)`，`grounded`，`floating`（禁止用 floating 逃避悬空检查），`at(point, pivot, rotation)`，`hang(point, drop)`，`path(count, points, closed=false, follow=false)`，`offset(pt, dx, dy, dz)`。
- 所有几何实体都是叶子节点（不能带 `{ ... }` 块），`material(...)` 可独立前置或作代码块。"""

        internal val PAVILION = """// 八角台基、朱柱与双层攒尖飞檐
let n = 8; let radius = 1.25; let base = 0.26; let column = 1.62; let beam = 0.14; let join = 0.02
stack(overlap = join) {
  material(0.55,0.60,0.61)
  cylinder(radius * 1.18,radius * 1.12,base,n)
  material(0.58,0.13,0.10)
  radial(n,radius * 0.76) { pillar(radius * 0.073,column) }
  material(0.29,0.15,0.09)
  cylinder(radius * 1.03,radius,beam,n)
  material(0.12,0.24,0.28)
  roof(n,radius,0.42,flare = 0.42)
}
let eave = base + column + beam - 3 * join
// 上层鼓座从下檐面内伸出，托住第二重屋顶
translate(0,eave + 0.36,0) {
  stack(overlap = join) {
    material(0.53,0.18,0.12)
    cylinder(0.52,0.46,0.26,n)
    material(0.10,0.21,0.26)
    roof(n,0.68,0.64,flare = 0.38,overhang = 0.10)
    material(0.82,0.63,0.25)
    lathe([[0.06,0],[0.10,0.10],[0.055,0.17],[0.003,0.24]],20)
  }
}
material(0.55,0.60,0.61)
translate(0,base-.039,0) { cylinder(1.49,1.49,.08,n) }
translate(0,.045,0) { cylinder(1.52,1.52,.09,n) }
material(0.29,0.15,0.09)
radial(n,radius*.76) {
  translate(.075,eave-.17,0) { box(.47,.09,.20) }
  translate(0,eave-.25,0) { box(.22,.085,.37) }
}
// 檐口沿每一面曲线收边，灯笼错开柱头
rotate(0,22.5,0) {
  radial(n,1.34) {
    material(0.12,0.24,0.28)
    tube([[0,eave+.176,-.555],[0,eave+.044,-.277],[0,eave,0],[0,eave+.044,.277],[0,eave+.176,.555]],.038,8)
    translate(-.21,eave,0) {
      material(0.98,0.19,0.08); lantern(0.12,0.30,cordLen = 0.15)
      material(0.82,0.63,0.25)
      translate(0,-.505,0) { cylinder(.026,.011,.116,8) }
    }
  }
}
"""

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
                code = PAVILION
            ),
            CodePreset(
                title = "复古咖啡机车",
                shortLabel = "复古机车",
                prompt = "建造一台带前后轮胎辐条、流线油箱、弯把、双排气管与自发光圆大灯的复古咖啡机车",
                code = """// 复古咖啡机车：前后轮胎 + 辐条阵列 + 流线油箱座垫 + 弯把 + 镜像双排气 + 发光大灯
// 轮轴贯穿两侧车架
for (w in 0..1) {
  let wx = -0.74 + w * 1.48
  translate(wx, 0.36, 0) {
    material(0.10, 0.11, 0.13)
    wheel(0.36, 0.15, rim=0.38, spokes=12, axis="z", segs=32)
    material(0.54, 0.56, 0.60)
    disc(0.042, 0.26, axis="z")
    mirror("z") { translate(0,0,0.067) { disc(0.115,0.012,axis="z") } }
  }
}
// 双侧摇臂、后减震、座轨、前叉和灯架共用端点
material(0.19, 0.21, 0.24)
mirror("z") {
  rod([-0.74,0.36,0.105],[-0.15,0.39,0.105],0.031)
  rod([-0.74,0.36,0.105],[-0.48,0.64,0.105],0.023)
  rod([-0.48,0.64,0.105],[-0.15,0.39,0.105],0.026)
  rod([-0.68,0.65,0.105],[0.42,0.68,0.105],0.029)
  rod([0.22,0.36,0.105],[0.43,0.93,0.105],0.032)
  rod([0.74,0.36,0.105],[0.43,0.99,0.105],0.029)
  rod([0.51,0.82,0.105],[0.67,0.82,0.065],0.018)
}
rod([0.43,0.99,0],[0.48,0.99,0],0.032)
rod([0.43,0.99,-0.11],[0.43,0.99,0.11],0.03)
rod([-0.64,0.66,0],[-0.78,0.76,0],0.026)
// 曲轴箱、散热片和油箱下方的主梁
translate(0.06,0.69,0) { rounded_box(0.62,0.10,0.22,0.026) }
translate(0,0.39,0) { rounded_box(0.50,0.24,0.30,0.056) }
material(0.46,0.48,0.50)
translate(-0.08,0.40,0) { disc(0.114,0.33,axis="z") }
translate(0.10,0.56,0) { rounded_box(0.25,0.19,0.22,0.025) }
for (i in 0..<5) {
  translate(0.10,0.50+i*0.032,0) { rounded_box(0.30,0.014,0.27,0.004) }
}
// 流线油箱与皮座
material(0.78, 0.24, 0.18)
translate(0.18, 0.78, 0) {
  extrude([[ -0.34, -0.04 ], [ -0.22, 0.14 ], [ 0.12, 0.18 ], [ 0.32, 0.07 ], [ 0.30, -0.08 ], [ -0.30, -0.08 ]], 0.34)
}
material(0.42, 0.24, 0.14)
translate(-0.37, 0.68, 0) {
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
