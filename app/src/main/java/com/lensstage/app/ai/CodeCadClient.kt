package com.lensstage.app.ai

import android.content.Context
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.CompileReport
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.MeshBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

internal class CustomMeshUnavailable(val reason: String) :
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
        requireGenerated: Boolean = false
    ): CodeCadResult = withContext(Dispatchers.Default) {
        val llm = config.forLlm()
        val cleanPrompt = prompt.trim().ifBlank { "造一座精致 3D 电影布景道具" }
        val derivedTitle = title ?: deriveTitle(cleanPrompt)
        var reason = "无 Key"
        if (llm.llmReady) {
            try {
                val supportsVision = !llm.base.contains("deepseek.com", ignoreCase = true)
                val userContent: Any = if (reference != null && supportsVision) {
                    JSONArray()
                        .put(JSONObject().put("type", "text").put("text", cleanPrompt))
                        .put(JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", dataUri("image/jpeg", reference))))
                } else cleanPrompt
                val conversation = messages(userContent, budget, stageContext)
                return@withContext compileWithRepair(
                    llm, derivedTitle, conversation, "在线代码建模", "在线自修复成模", budget = budget
                )
            } catch (e: TimeoutCancellationException) {
                reason = "40 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = failureReason(e, config)
            }
        }
        if (requireGenerated) throw CustomMeshUnavailable(reason)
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

    private fun messages(userContent: Any, budget: MeshBudget = MeshBudget(), stageContext: String = "") = JSONArray()
        .put(JSONObject().put("role", "system").put("content",
            SYSTEM_PROMPT + "\n硬上限 ${budget.vertices} 顶点、${budget.triangles} 三角面，循环展开后仍须留余量。\n" + stageContext))
        .put(JSONObject().put("role", "user").put("content", userContent))

    internal suspend fun repairSet(config: AiSettings, title: String, code: String, error: CodeCadException): Model.CodeMesh {
        val conversation = messages("修复整景建筑 $title，保留建筑的尺寸、布局、风格与挂点。")
        appendRepair(conversation, code, error)
        return compileWithRepair(config, title, conversation, "在线建筑自修复", "在线建筑自修复", repairs = 1).model
    }

    private fun appendRepair(messages: JSONArray, code: String, error: CodeCadException) {
        val detail = error.message.orEmpty()
        val guidance = when {
            "截断" in detail || "EOF" in detail -> "已有代码过长。请从头写紧凑版本，保留关键轮廓和装配约束，控制在 90 行内；用 mirror/along/for 替代重复件，避免逐行列点。不要接着残缺语句续写。"
            "loft" in detail -> "尖端、薄面、褶皱、非平行截面请直接换成共享边的 facet(a,b,c) 三角面拼接，勿再使用重合点或扭曲截面。如确实需要实心放样，沿 Z 轴时第一圈所有 z=0，第二圈所有 z=1，每圈按一致绕序排列。"
            "悬空" in detail -> "对照出错部件的 X/Z 和支撑面范围，检查阵列两端是否落在底座内。居中阵列用 along 或 (i-(n-1)/2)*间距。检查底部 Y 能否碰到支撑面。"
            "超出" in detail || "上限" in detail -> "保持数量和主轮廓，优先减少圆周分段和重复装饰。"
            else -> "按语法逐项核对参数数量及变换的嵌套顺序。"
        }
        messages.put(JSONObject().put("role", "assistant").put("content", code))
        messages.put(JSONObject().put("role", "user").put(
            "content", "建模代码编译失败：${detail.take(600)}。$guidance 保留主体特征与比例，勿以悬浮规避检查。仅输出完整可执行建模代码。"
        ))
    }

    private suspend fun compileWithRepair(
        config: AiSettings,
        title: String,
        messages: JSONArray,
        source: String,
        repairedSource: String,
        repairs: Int = 2,
        budget: MeshBudget = MeshBudget()
    ): CodeCadResult {
        for (attempt in 0..repairs) {
            val choice = withTimeout(40_000L) {
                val body = JSONObject().put("model", config.vision).put("messages", messages).put("max_tokens", 4096)
                if (config.base.startsWith("https://api.deepseek.com")) body.put("temperature", .25)
                val reply = transport.post(config, "chat/completions", body)
                reply.getJSONArray("choices").getJSONObject(0)
            }
            val code = stripCodeFence(choice.getJSONObject("message").getString("content"))
            try {
                if (choice.optString("finish_reason") == "length") throw CodeCadException("模型输出被截断")
                val (model, report) = CodeCadEngine.compileGeneratedToModel(title, code, budget)
                return CodeCadResult(model, report, if (attempt == 0) source else repairedSource)
            } catch (error: CodeCadException) {
                if (attempt == repairs) throw error
                appendRepair(messages, code, error)
            }
        }
        error("建模请求未执行")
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
        internal const val SYSTEM_PROMPT = """你是 LensStage 参数化建模师。只输出可执行 DSL，不要解释。单位为米，Y 向上。
以下为独立语法片段，仅示范语法，造型和题材由导演决定。宁可精炼构件，优先保证目标物体的数量、轮廓和接触关系。
let r = 0.15
let h = 1.5
material(0.7,0.6,0.5)
translate(0,h/2,0) { cylinder(r,r,h,16) }
translate(0,h+0.04,0) { box(0.4,0.1,0.4) }
for (i in 0..<4) {
  let a = i*PI/2
  translate(r*cos(a),h,r*sin(a)) { sphere(0.04,12) }
}
上面是完整语法示范。所有几何实体都是叶子节点。使用前置独立 material 命令；变换块内直接写实体。避免定义函数、三元表达式、裸大括号和对象方法。sin/cos 使用弧度。每个 for 中显式给坐标，循环本身不会逐层抬升。避免无关的装饰。
先用 let 定义尺寸、跨距、层高、挂点等布局参数，再用变量和表达式布局，禁止手算并散布魔法数字。控制在 90 行内，连续曲面用 lathe 或 loft，不要堆砌薄片。点列用 let pts=[] 再在循环内 pts=append(pts,[x,y,z])。
从导演要求或参考图提取决定身份的轮廓、非对称特征与镂空。远景先保证剪影和主次比例，中景用前后错层、开口和厚度，近景再加可信接缝与有限重复件。不要自行添加建筑、底座、配景或无关装饰。
白模仍要有主面、暗部结构、亮部焦点的明度分组，靠几何起伏和材质共同区分。发光只用于真实光源。避免共面重叠、薄如纸的承重件及脱离主体的细节。
竖向叠层用 stack { ... } 自底向上装配。每条直接子语句是一层，同层多件用 for/radial 或 translate(0,0,0) { ... } 分组。非叠层结构按共享轴心或挂点定位，接合面略微咬入。
stack(overlap = 0.02) 自动让下一层底部咬入上一层顶部。grounded { ... } 将一组部件共同落地。floating { ... } 仅用于有意悬浮的装饰。
建筑原语底部 y=0：pillar(radius,height)，arch(width,height,depth,thickness)（height >= width / 2），stairs(width,height,depth,steps)，wall(width,height,depth,windowCols=0,door=false)，roof(sides,radius,height,flare=0.25,overhang=0.2)，gable_roof(width,height,depth,overhang=0.15)。
需要自定开孔时用 panel(width,height,depth,openings)；板底 y=0，x、z 居中。openings 是 1..16 个互不接触的 [中心x,底y,宽,高] 贯穿孔，左右与顶部留边，门底可为 0。例 panel(5,3,.2,[[-1,0,1,2],[1,1,1.5,.9]])。
box 和 cylinder 以几何中心为原点。lantern(radius,height,cordLen=0.15) 原点在顶部挂点，向下延伸。
实体不能带后缀代码块。变换写在外层，如 translate(0,h/2,0) { cylinder(r,r,h,16) }。圆柱只用 (半径,高度) 或 (下半径,上半径,高度,段数) 四参，禁止三参。圆柱轴为 Y。
torus 默认在水平 XZ 平面，法线朝 Y。竖直正面环用 rotate(90,0,0)，竖直侧环用 rotate(0,0,90)，仅绕 Y 转仍是水平环。extrude 将 XY 轮廓沿 Z 挤出，水平底板需外套 rotate(90,0,0)。
变换：translate(x,y,z)，rotate(rx,ry,rz)（度），scale(s) 或 scale(sx,sy,sz)，mirror("x" 或 "z")，radial(count,radius) 内可用 idx。
点用 [x,y,z]。along(count,start,end) { ... } 沿两点间直线等距复制整组，含两端，不旋转，count 为 2..64 整数，idx 从 0 开始。beam(start,end,width,depth,overlap=0) 用矩形截面实梁连接两点，宽沿水平方向，厚垂直于梁轴和宽度，两端各延伸 overlap，总长 ≤ 24。阵列和连接共用端点变量，圆截面用 tube。
装配时复用锚点，如 let hub=[0,2,0]，let pin=offset(hub,1,0,0)。at(pin) { ... } 将整组原点移到 pin；at(pin,pivot=[0,.5,0],rotation=[0,0,30]) 让子组绕自身 pivot 旋转后将该点对齐 pin，支持嵌套。hang(pin,.3) { box(.4,.2,.3) } 从 pin 加长 .3 的竖直吊索，自动对齐子组顶部，保持竖直，不继承父组旋转。
对竖直轮架：明确轮心 hub、半径 R。轮圈用 at(hub,rotation=[90,0,0]) { torus(R,.065,36) }，轮轴也绕 X 转 90 度。支撑杆 beam 从地面连到同一个 hub。令 a=2*PI*i/n，定义 pin=offset(hub,R*cos(a),R*sin(a),0)，同一 pin 既是轮辐终点也是挂点，吊件用 hang(pin,落差) { ... }。轮心高度必须大于半径+落差+吊件高度。不要再用 stack 排列这些共轴构件。
path(count,points,closed=false,follow=false) { ... } 在三维折线上按弧长等距装配，可用 idx；points 与 tube 共用，2..256 点。开放含两端，闭合不重复首位；count 为 2..64 整数，闭合至少 3。follow=true 时局部 +Z 顺切线，否则维持朝向。
异形实体用 loft([截面1,截面2,...]) 放样封口。2..32 圈平行截面单向推进，每圈 3..64 个三维点，顶点数、起点和绕序对应，不重复首点。沿 Z 推进时同一圈所有 z 必须相等，下一圈 z 严格增大，禁止共用顶点。沿 Y 同理。如 loft([[[-1,0,0],[1,0,0],[0,1,0]],[[-.6,0,2],[.6,0,2],[0,.7,2]]])。
折纸、布面、翼面和尖角优先用 facet(a,b,c,thickness=0.006)，三个不共线的三维点构成有厚度的三角片。两片沿共用边折叠如 facet(a,b,c); facet(c,b,d)。放射状蒙皮用 for 逐片连接中心与相邻边缘点。此类形体不要用 loft。
材质：material(r,g,b) 或 material(r,g,b,emissive)，范围 0..1。旧造型：box(w,h,d)，cylinder(r,h) 或 cylinder(rb,rt,h,segs)，cone(r,h,segs)，sphere(r,segs)，torus(R,r,segs)，extrude([[x,y],...],depth)，lathe([[r,y],...],segs)，tube([[x,y,z],...],r,segs)。
支持 for (i in 0..<n) { ... }、if/else、只读数组索引 heights[i]（从 0 开始）和 sin/cos/abs/sqrt/min/max/rad/PI。居中排列优先 along(n,[-span/2,0,0],[span/2,0,0])，其中 span 是首尾中心间距，须从底座宽度扣除单件宽度和两端留边。脚本编译后检查是否有悬空碎片。
只使用上述语法。示意挂接计算：中心位于 y=0、高 h 的部件上沿为 h/2，厚 t 的上接件中心应在 h/2+t/2-咬合量。
"""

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
