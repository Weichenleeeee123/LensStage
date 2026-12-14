package com.lensstage.app.ai

import com.lensstage.app.domain.*
import org.json.JSONArray
import org.json.JSONObject

/** IDs in the plan are names. They stay meaningful when a project assigns new prop IDs. */
internal data class SetNode(
    val key: String, val name: String, val kind: String, val at: V3, val size: V3, val yaw: Float,
    val brief: String, val pose: Asset?, val copyOf: String?, val on: String?, val wall: String?,
    val role: BuildRole, val count: Int, val tint: V3,
    val near: String? = null, val side: String? = null, val gap: Float? = null,
    val under: String? = null, val openDeg: Float = 0f
)

internal data class DirectorGraph(
    val beat: String, val style: Style, val room: V3?, val nodes: List<SetNode>,
    val focus: Int, val relations: List<BlockingIntent>, val camera: CameraSetup,
    val lights: JSONArray, val risks: List<String>
)

internal const val DIRECTOR_PROMPT = """你是空间导演，听懂大白话，把故事变成能走进去、可独立调度的布景。只返回一个严格 JSON 对象。先分析谁在做什么、观众要看见什么、哪些通道或遮挡决定剧情，再给最小可行布景。遵守明确数量、位置、禁止事项。未提及的装饰从简；不凭空增加人物、建筑。无需用户会说摄影术语。
字段 beat 是一句给导演看的调度简报，risks 是最多三条待验证的疑问或冲突，style 为 RAIN/NEON/SUN 之一，仅决定氛围。默认空台（open），不要输出旧版 stage_shell、hero 或 props。
room 仅室内需要，写 [宽,层高,深] 米，最大 [12,6,10]。中心在 [0,0,-0.75]，自动生成左、右、后墙，前侧敞开供摄影。室外或单品用 null。严禁再造套房。世界坐标 +X 向右、+Y 向上、+Z 朝观众。范围 X ±6.6，Z -6.4 到 4.8。物件不能隔空悬浮，留演员站位。
nodes 是 1..22 个独立对象数组。每个节点格式 {"id":"短英文ID","name":"简短中文名","kind":"mesh","at":[x,底部y,z],"size":[宽,高,深],"yaw":0,"brief":"局部几何要求"}。at 是底面中心，yaw 绕 Y 轴的角度，零度正面朝 +Z。focus 填一个需突出的物件ID。演员必须独立建节点，绝不能画进物件网格。kind 仅可选：
actor 另给 pose 为 STANDOFF、GLANCE、REACH、SPRINT、STOOP、SEATED 或 KNEEL。SEATED 自带座椅，只另建空椅子。人不需要 size。尺寸比喻不引入额外物件或人物，actor 总是完整演员，不能用来表示一只手。必须写 risks 数组，列出具体的拍摄难点，确无疑问可填 []。
mesh 代表任何独特物件（每场最多5种）。brief 只写这个物体的轮廓、关键数量、比例、装配轴、锚点、接触、负空间及禁忌，传给独立建模师。不包括全场、其他独立物件或演员。一个复杂单品的机械部件作为同一 mesh 共同建模。相同物体另设独立节点，用 copyOf 填前一 mesh 的 ID，位置朝向分开，复用同样形状。绝大多数创意物体直接用 mesh。
block 矩形物体，column 圆柱，table 桌子，shelf 书架（可给 count 层数），panel 隔断，door 门，window 窗。基础体按 size 精确搭建。室内门窗必须另给 wall 为 back、left 或 right，程序按 at 投影到墙面并开洞，门窗不得重叠。门单独成节点，不能藏进墙里；需要留缝或半开时给 open_deg（例如 20）。靠墙摆放的桌柜/书架/吧台/床也可填 wall，自动贴齐墙面并朝向室内。物件可写 on 为另一支撑物 ID，自动贴合其顶面，at 的 X/Z 仍为世界坐标；写 near（目标ID）与 side（front/back/left/right）及可选 gap（米）可按真实包围盒贴靠摆位（如人和桌、并排道具）；演员站在凉棚/檐下时可写 under 填棚架ID。三面靠墙书架拆成三件，按房间尺寸分别沿墙排布；切勿把多件当一个缩小的组合模型。可选 tint 为 0..1 的 RGB。
relations 是可验证的关系数组，每条 {"kind":"visible","subject":"a","target":"b","via":"c"}，via 可选，引用节点 id。facing 表示 a 面向 b，visible 为 a 看见 b，hidden 为 a 看不见 b，peek 为 a 借 c 掩护偷看 b（必填 via，b 视线应朝别处），path 为 a 到 b 有通道，frame 为 a 和 b 同框，occlude 为镜头看去 a 遮住 b。visible/hidden 的 subject 也可填 camera。涉及对视、等门、躲藏或多人关系，务必给出关系和关键同框，先想好谁挡谁，不能让双方同时沿同一条视线单向穿墙。
camera_preset 写 {"position":[0,1.7,6.5],"target":[0,1.2,-1],"focal":24}，按实际场景选 24/35/50/85。单品全景应完整入镜。lights 默认省略，用户明确要求布光才给 1..3 个 {"asset":"AMBER","position":[-3,4,3],"target":[0,1,0],"intensity":18000}，asset 选 AMBER、CYAN、SOFT，Y 2.5..5.5，X ±6，Z -6.5..4.5。
按此结构输出 JSON，不要解释。例：{"beat":"旅人看向出口","style":"SUN","room":[8,3.5,7],"focus":"traveler","nodes":[{"id":"traveler","name":"旅人","kind":"actor","pose":"SEATED","at":[-1,0,1]},{"id":"exit","name":"出口","kind":"door","wall":"back","at":[1,0,-4],"size":[1.4,2.3,0.2]}],"relations":[{"kind":"facing","subject":"traveler","target":"exit"},{"kind":"visible","subject":"traveler","target":"exit"},{"kind":"frame","subject":"traveler","target":"exit"}],"camera_preset":{"position":[2,2,5],"target":[0,1.2,-1],"focal":24}}
只借鉴格式，不复制示例物件。输出前核对人数、禁止项、承托面、门窗、视线。只写叙事所需的关系，未要求走动不要写 path，未要求镜头遮挡不要写 occlude。peek 时把偷看者放在掩体背面的边缘，读者面向另一方向，不要再写反向 hidden。只做一个大物件时只需一个 mesh，所有相连附件在 brief 交代（例如吊舱、车轮），不再开副本。估计高度不超过 7.5m。座椅已随 SEATED 生成。地面已存在，无需重复建造。"""

private fun invalid(reason: String): Nothing = throw CustomMeshUnavailable(reason)
private fun JSONArray.triple(label: String): V3 {
    if (length() != 3) invalid("$label 需要三个坐标")
    fun n(i: Int) = (opt(i)?.toString()?.toFloatOrNull() ?: Float.NaN).also {
        if (!it.isFinite() || it !in -100f..100f) invalid("$label 的数值超出范围")
    }
    return V3(n(0), n(1), n(2))
}

private fun JSONObject.key(name: String) = optString(name).trim().takeUnless { it.isEmpty() || it == "null" }
private fun JSONObject.vec(key: String, fallback: V3): V3 =
    if (isNull(key)) fallback else optJSONArray(key)?.triple(key) ?: invalid("$key 需要坐标数组")

private val basicSizes = mapOf(
    "actor" to V3(.65f,1.7f,.6f), "block" to V3(1f,1f,1f), "column" to V3(.4f,2.6f,.4f),
    "panel" to V3(2f,2.5f,.15f), "door" to V3(1.15f,2.25f,.16f), "window" to V3(1.7f,1.35f,.14f),
    "table" to V3(1.45f,.76f,.85f), "shelf" to V3(2.6f,2.4f,.42f), "mesh" to V3(2f,2f,2f)
)

internal fun decodeDirectorGraph(plan: JSONObject, fallbackStyle: Style): DirectorGraph {
    val list = plan.getJSONArray("nodes")
    if (list.length() !in 1..22) invalid("片场需要 1 到 22 件物体，请拆分场次")
    val room = plan.optJSONArray("room")?.triple("房间")?.let {
        V3(it.x.coerceIn(3f,12f),it.y.coerceIn(2.5f,6f),it.z.coerceIn(3f,10f))
    }
    val keys = linkedMapOf<String,Int>()
    val nodes = mutableListOf<SetNode>()
    for (index in 0 until list.length()) {
        val obj = list.getJSONObject(index)
        val id = obj.key("id") ?: invalid("物件缺少编号")
        if (id == "camera" || id.length > 48 || id in keys) invalid("物件编号重复或不可用")
        val source = obj.key("copyOf")
        val original = source?.let { key -> nodes.find { it.key == key && it.copyOf == null } ?: invalid("找不到复用对象 $key") }
        val kind = original?.kind ?: obj.key("kind")?.lowercase() ?: "mesh"
        val defaultSize = basicSizes[kind] ?: invalid("未知物体类型 $kind")
        val name = (obj.key("name") ?: original?.name ?: id).take(36)
        // Compare requested dimensions before the stage clamps thin props to a visible size.
        val raw = if (source == null) obj.vec("size", defaultSize)
            else list.getJSONObject(keys.getValue(source)).vec("size", defaultSize)
        if (source != null && obj.has("size")) {
            val duplicate = obj.vec("size",raw)
            if (listOf(duplicate.x/raw.x,duplicate.y/raw.y,duplicate.z/raw.z).any { it !in .8f..1.2f })
                invalid("copyOf 只能引用同尺寸同造型物件，机械附件应写入主体 brief")
        }
        if (minOf(raw.x,raw.y,raw.z) <= 0f) invalid("$name 的尺寸须为正数")
        val size = V3(raw.x.coerceIn(.04f,13f),raw.y.coerceIn(.04f,7.8f),raw.z.coerceIn(.04f,11f))
        val pose = if (kind == "actor") {
            val poseName = obj.key("pose") ?: original?.pose?.name ?: "STANDOFF"
            Asset.entries.find { it.name.equals(poseName,true) && it.family == Family.ACTOR && it != Asset.BACK_TO_BACK }
                ?: invalid("无法识别 $name 的姿势")
        } else null
        val wall = obj.key("wall")?.lowercase()
        if (wall != null && wall !in setOf("left","right","back")) invalid("未知墙面 $wall")
        val near = obj.key("near")
        val side = obj.key("side")?.lowercase()
        if (side != null && side !in setOf("front", "back", "left", "right")) invalid("未知方位 $side")
        val gap = if (obj.has("gap") && !obj.isNull("gap")) {
            obj.optDouble("gap", .1).toFloat().takeIf(Float::isFinite)?.coerceIn(0f, 3f)
        } else null
        val under = obj.key("under")
        val openDeg = obj.optDouble("open_deg", 0.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 120f) else 0f }
        val pos = obj.vec("at", obj.vec("position", V3(0f,0f,-1f)))
        val yaw = obj.optDouble("yaw",0.0).toFloat().also { if (!it.isFinite()) invalid("无效旋转") }
        val tint = original?.tint ?: obj.vec("tint",V3(.57f,.54f,.49f))
        nodes += SetNode(id,name,kind,pos,size,SliderMath.normalizeYaw(yaw),
            (obj.key("brief") ?: name).take(1250),pose,source,obj.key("on"),wall,
            BuildRole.DRESSING,obj.optInt("count",5).coerceIn(1,12),tint,near,side,gap,under,openDeg)
        keys[id] = index
    }
    for (node in nodes) {
        if (node.near != null && (node.near !in keys || node.near == node.key)) {
            invalid("${node.name} 的 near 引用了无效对象 ${node.near}")
        }
        if (node.under != null && (node.under !in keys || node.under == node.key)) {
            invalid("${node.name} 的 under 引用了无效对象 ${node.under}")
        }
    }
    for (actor in nodes.filter { it.pose == Asset.SEATED }) {
        val duplicate = nodes.firstOrNull {
            val lower = it.name.lowercase()
            it.kind in setOf("mesh", "block") &&
                ("椅" in it.name || "凳" in it.name || "chair" in lower || "stool" in lower) &&
                kotlin.math.hypot(it.at.x - actor.at.x, it.at.z - actor.at.z) < .65f
        }
        if (duplicate != null) invalid("${actor.name} 已自带座椅，请移除重叠的 ${duplicate.key}，将其引用改为 ${actor.key}，保留独立空椅")
    }
    if (nodes.count { it.kind == "mesh" && it.copyOf == null } > 5) invalid("独立复杂模型超过五种，可将相同物件设为复用")
    val focus = plan.key("focus")?.let { keys[it] } ?: nodes.indexOfFirst { it.kind == "mesh" }.coerceAtLeast(0)
    val primary = if (nodes[focus].kind != "actor") focus else nodes.indexOfFirst { it.kind != "actor" }
    if (primary >= 0) nodes[primary] = nodes[primary].copy(role=BuildRole.HERO)
    val links = plan.optJSONArray("relations") ?: JSONArray()
    if (links.length() > 32) invalid("调度关系超过 32 条")
    fun ref(key: String) = keys[key] ?: invalid("关系引用了不存在的物件 $key")
    val relations = List(links.length()) { i ->
        val item = links.getJSONObject(i)
        val kind = item.getString("kind").lowercase()
        val a = item.getString("subject")
        val from = if (a == "camera" && kind in setOf("visible","hidden","path","frame")) -1 else ref(a)
        val to = ref(item.getString("target"))
        val via = item.key("via")?.let(::ref)
        if (kind !in setOf("facing","visible","hidden","peek","path","frame","occlude") ||
            (kind == "peek" && via == null) || (from == to && kind != "frame") ||
            via == from || via == to) invalid("无效调度关系 $kind")
        if (from == -1 && kind in setOf("path","frame")) BlockingIntent("visible",-1,to)
        else BlockingIntent(kind,from,to,via)
    }
    val style = Style.entries.find { it.name.equals(plan.key("style"),true) } ?: fallbackStyle
    val camera = plan.optJSONObject("camera_preset") ?: JSONObject()
    val eye = camera.vec("position",V3(0f,1.8f,7.5f))
    val target = camera.vec("target",nodes[focus].at + V3(y=nodes[focus].size.y*.5f))
    val focal = camera.optInt("focal",24).takeIf { it in cinemaFocals } ?: 24
    val risks = plan.optJSONArray("risks")
    val lights = plan.optJSONArray("lights") ?: JSONArray()
    for (i in 0 until lights.length()) {
        val light = lights.getJSONObject(i)
        when (light.optString("asset").uppercase()) {
            "SUN", "WARM" -> light.put("asset","AMBER")
            "COOL" -> light.put("asset","CYAN")
            "WHITE" -> light.put("asset","SOFT")
        }
    }
    return DirectorGraph(plan.key("beat")?.take(80) ?: nodes[focus].name,style,room,nodes,focus,relations,
        CameraSetup(Camera.aimed(eye,target).bounded(),focal),lights,
        List(minOf(3,risks?.length() ?: 0)) { risks!!.opt(it) }
            .filterIsInstance<String>().map { it.trim().take(90) }.filter { it.isNotBlank() }.distinct())
}
