package com.lensstage.app.ai

import com.lensstage.app.domain.*
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** IDs in the plan are names. They stay meaningful when a project assigns new prop IDs. */
internal data class SetNode(
    val key: String, val name: String, val kind: String, val at: V3, val size: V3, val yaw: Float,
    val brief: String, val pose: Asset?, val copyOf: String?, val on: String?, val wall: String?,
    val role: BuildRole, val count: Int, val tint: V3,
    val near: String? = null, val side: String? = null, val gap: Float? = null,
    val under: String? = null, val openDeg: Float = 0f,
    val joints: Set<Set<String>> = emptySet()
)

internal data class DirectorGraph(
    val beat: String, val style: Style, val room: V3?, val nodes: List<SetNode>,
    val focus: Int, val relations: List<BlockingIntent>, val camera: CameraSetup,
    val lights: JSONArray, val risks: List<String>,
    val setDressing: String = "",
    val finish: String = "auto",
)

internal const val DIRECTOR_PROMPT = """你是空间导演兼美术指导，听懂大白话，把故事变成能走进去、层次丰富的立体片场。只返回一个严格 JSON 对象。先锁定谁在做什么、观众要看见什么、哪些通道或遮挡决定剧情，再大胆给出完整且符合地点的核心结构与环境陈设。遵守明确数量、位置、禁止事项，不凭空增加剧情人物。
先写 requirements 数组。逐项提取用户明确要出现的角色、独立物品、地点标志和背景结构，每项 {"text":"原文短语","ids":["节点ID"],"count":1}。数量按独立实例算；动作/视线/取景短语（如“互相看着”“从旁边拍”）与 room 自带围墙不要单独写成 requirements 项，也不要引用未出现在 nodes 中的 room_shell 虚拟 ID；绝不为镜头/取景/构图要求捏造“取景框/画框/透明板”实体节点；若某条关联多个角色，count 须等于其引用的演员人数。不要把禁止项、比喻或尚未出现的人列入。单体的内部零件不另建节点。重试时保留所有需求原文及数量。
整场先排戏再放道具。先确定人物和表演区、入口、视线目标、摄影方向，留出人的活动范围和前景负空间。按剧本明确的关系填写 relations，走动时用 path 留出约 0.8 米宽的路线。要看向某物时同时给 facing 和 visible。指定遮挡须给 hidden 或 occlude，不能让自动调整破坏它。重要人物和关键道具用 frame 关联，避免所有东西都挤进镜头。摄影机须看见主体，避开墙背和前景障碍。
禁止拿光板方盒糊弄特征物件：柜台/吧台、床榻、展台、栏杆、工具挂墙、凉棚顶架、车辆、招牌、沙发家具等有辨识外形的物体必须用 mesh 建模，绝不用 block 或空白 panel 凑数；block 仅用于石阶、平台、地台、路基等实心块体。一个物件的相连部件在同一个 mesh 内交代。每个 brief 用一两句话写清比例、2 到 4 个辨识轮廓特征及必须留空的地方，忽略微小装饰。仅在单品明确要求装配或连接影响表演时使用 joints 数组声明必须直接接触的组名对，如 [["轴","转子"],["转子","叶片"]]。
室内另给顶层 finish，按年代和用途选 wood（木地板和深色护墙板，适用于旅店/咖啡馆/书房）、stone（石砖和低墙裙，适用于美术馆/展厅/车站）、industrial（水泥地面和金属腰线，适用于修车铺/车库/车间/仓库）。程序铺设地面和墙饰，不要再造整面地板。单品或要求极简、空台、无装饰时用 none，set_dressing 留空。
有人在遮盖物下方时，演员节点必须写 under，遮盖物需要留出可站立空间。有演员在下方（under）的凉棚、屋檐或雨棚，须把立柱与棚顶合建在同一个 mesh 内（总高 >= 2.3m、底部留空可站人），严禁把棚顶和立柱拆成独立节点。near/side 按参考物局部方向填写。明确“某物在某人背后”时必须写 {"kind":"behind","subject":"物件ID","target":"演员ID"}，按人物面向判断前后，不能按摄影机或房间的前后来代替；若道具明确要求在演员背后且需要入镜，将该道具加入 frame 关系，优先置于 back 后墙或镜头可同时拍到演员与背景道具的侧墙。室内只有 left/right/back 三面墙，+Z 前侧完全敞开：挂墙物件（如工具墙/挂画/壁灯/货架）必须填 "wall":"left"|"right"|"back"，严禁在 +Z 侧半空悬浮（例如室内修车铺工具墙在师傅背后而师傅面向中央车辆时，工具墙应挂在 left 或 right 实墙，师傅背对该侧墙面向车辆）。河边/码头外景中，需要看河或看船的演员应与目标船只处于栈道同侧或站在栈道岸边端前方，避免栈道栏杆横穿演员与船/河的视线。
字段 beat 是一句给导演看的调度简报，risks 是最多三条待验证的疑问或冲突，style 为 RAIN/NEON/SUN 之一，仅决定氛围。默认空台（open），不要输出旧版 stage_shell、hero 或 props。
字段 set_dressing 用简短一句中文概括适合本场室内或户外的 5 到 8 组氛围陈设（区分前景侧缘、中景桌面/地面、背景墙面或远景层次，不含人物与房间外壳），由美术组后续安全摆入空区；仅当用户做单品、几何练习或明确要求极简空台时留空串 ""。
room 仅室内需要，写 [宽,层高,深] 米，最大 [12,6,10]。中心在 [0,0,-0.75]，自动生成左、右、后墙、护墙板与地板，前侧（+Z）敞开无墙供摄影（严禁把挂墙件摆在 +Z 侧）。room 非空时严禁再建任何“房间外壳/厅堂/cafe_room/shop”等 kind="mesh" 节点，也不得写入 requirements！室外或单品用 null。世界坐标 +X 向右、+Y 向上、+Z 朝观众。范围 X ±6.6，Z -6.4 到 4.8。物件不能隔空悬浮，留演员站位。
nodes 是 1..22 个独立对象数组。每个节点格式 {"id":"短英文ID","name":"简短中文名","kind":"mesh","at":[x,底部y,z],"size":[宽,高,深],"yaw":0,"brief":"局部几何要求"}。at 是底面中心，yaw 绕 Y 轴的角度，零度正面朝 +Z。focus 填一个需突出的物件ID。演员必须独立建节点，绝不能画进物件网格。kind 仅可选：
actor 另给 pose 为 STANDOFF、GLANCE、REACH、SPRINT、STOOP、SEATED 或 KNEEL。SEATED 自带座椅，只另建空椅子。人不需要 size。尺寸比喻不引入额外物件或人物，actor 总是完整演员，不能用来表示一只手。必须写 risks 数组，列出具体的拍摄难点，确无疑问可填 []。
mesh 代表核心主体与大件特征家具（Pass 1 严格控制在 2 到 5 种、硬上限 7 种！切勿把盆栽、水杯、台灯、画框、菜单牌、吊灯、零星箱桶等小件氛围陈设写成 Pass 1 的 mesh，它们一律留给 set_dressing 由 Pass 2 统一铺设；能用 table/shelf/column/panel/block 的简单几何也不要占用 mesh 名额）。brief 只写局部几何。位置、朝向与邻接由 nodes 调度，不能写进几何代码。相同立柱、椅子、灯笼或同类物件必须用 column 或通过 copyOf 填前一 mesh 的 ID 复用，切勿为同款建多个独立 mesh。
block 矩形台基/石阶，column 圆柱，table 桌子，shelf 书架（可给 count 层数），panel 隔断，door 门，window 窗。基础体按 size 精确搭建。室内门窗必须另给 wall 为 back、left 或 right，程序按 at 投影到墙面并开洞，门窗不得重叠。门需要看出门扇和厚度时请给 open_deg（例如 25 到 55，形成微开或敞开门扇与把手）。靠墙摆放的桌柜/书架/吧台/床也可填 wall，自动贴齐墙面并朝向室内。填 wall 后 size 仍按局部坐标 [沿墙宽, 高, 离墙厚] 填写。物件可写 on 为另一支撑物 ID，自动贴合其顶面，at 的 X/Z 仍为世界坐标；写 near（目标ID）与 side（front/back/left/right）及可选 gap（米）可按真实包围盒贴靠摆位（如人和桌、并排道具）；演员站在凉棚/檐下时可写 under 填棚架ID。三面靠墙书架拆成三件，按房间尺寸分别沿墙排布。请为各主次物件分配协调的 tint（0..1 的 RGB），避免全场景单一灰白。
relations 是可验证的关系数组，每条 {"kind":"visible","subject":"a","target":"b","via":"c"}，via 可选，引用节点 id。facing 表示 a 面向 b，visible 为 a 看见 b，hidden 为 a 看不见 b，peek 为 a 借 c 掩护偷看 b（必填 via，b 视线应朝别处），path 为 a 到 b 有通道，frame 为 a 和 b 同框，occlude 为镜头看去 a 遮住 b。visible/hidden 的 subject 也可填 camera。涉及对视、等门、躲藏或多人关系，务必给出关系和关键同框，先想好谁挡谁，不能让双方同时沿同一条视线单向穿墙。
camera_preset 写 {"position":[0,1.7,6.5],"target":[0,1.2,-1],"focal":24}，按实际场景选 24/35/50/85。单品全景应完整入镜。lights 默认省略，用户明确要求布光才给 1..3 个 {"asset":"AMBER","position":[-3,4,3],"target":[0,1,0],"intensity":18000}，asset 选 AMBER、CYAN、SOFT，Y 2.5..5.5，X ±6，Z -6.5..4.5。
按此结构输出 JSON，不要解释。例：{"requirements":[{"text":"旅人","ids":["traveler"],"count":1},{"text":"出口","ids":["exit"],"count":1}],"beat":"旅人看向出口","style":"SUN","room":[8,3.5,7],"finish":"wood","focus":"traveler","set_dressing":"咖啡馆边柜与瓶罐、墙面挂画与壁灯、窗边绿植与角落衣帽架","nodes":[{"id":"traveler","name":"旅人","kind":"actor","pose":"SEATED","at":[-1,0,1]},{"id":"exit","name":"出口","kind":"door","wall":"back","open_deg":30,"at":[1,0,-4],"size":[1.4,2.3,0.2]}],"relations":[{"kind":"facing","subject":"traveler","target":"exit"},{"kind":"visible","subject":"traveler","target":"exit"},{"kind":"frame","subject":"traveler","target":"exit"}],"camera_preset":{"position":[2,2,5],"target":[0,1.2,-1],"focal":24}}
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

private fun JSONObject.jointPairs(): Set<Set<String>> {
    if (!has("joints")) return emptySet()
    val pairs = optJSONArray("joints") ?: invalid("joints 须为数组")
    if (pairs.length() > 24) invalid("关键连接最多24对")
    return List(pairs.length()) { i ->
        val pair = pairs.optJSONArray(i) ?: invalid("连接应为两个部件名组成的数组")
        val names = List(2) { (pair.opt(it) as? String)?.trim().orEmpty() }.toSet()
        if (pair.length() != 2 || names.size != 2 || names.any { it.length !in 1..48 }) invalid("连接须有两个不同的部件名")
        names
    }.toSet()
}

internal fun checkCoverage(
    requirements: JSONArray,
    keys: Set<String>,
    actors: Set<String> = emptySet(),
    hasRoom: Boolean = false,
) {
    if (requirements.length() > 32) invalid("需求条目过多，请合并同类项")
    val virtualRoomIds = setOf(
        "room", "room_shell", "stage_shell", "hall_shell",
        "shop", "shop_room", "garage", "garage_room",
        "cafe", "cafe_room", "lobby", "gallery", "hall", "interior",
    )
    for (i in 0 until requirements.length()) {
        val item = requirements.optJSONObject(i) ?: invalid("需求须包含 text 和 ids")
        val text = item.key("text")?.take(64) ?: invalid("缺少需求描述")
        val ids = item.optJSONArray("ids") ?: invalid("「$text」没有对应节点")
        val count = item.optInt("count", ids.length())
        val refs = List(ids.length()) { ids.optString(it) }
        if (hasRoom && count == 1 && refs.singleOrNull() in virtualRoomIds) continue
        // A single action or composite framing clause may reference multiple participating scene IDs.
        val groupAction = refs.size > count && (count == 1 || refs.count { it in actors } == count)
        if (count !in 1..22 || refs.size > 22 || (!groupAction && count != refs.size) ||
            refs.distinct().size != refs.size || !keys.containsAll(refs))
            invalid("「$text」应有 $count 个独立节点，检查遗漏、重复或无效引用：$refs")
    }
}

/** A planner retry may fix IDs but cannot satisfy a missing requirement by dropping it. */
internal fun checkRetainedRequirements(original: JSONObject, revised: JSONObject, graph: DirectorGraph) {
    val previous = original.optJSONArray("requirements") ?: return
    val next = revised.optJSONArray("requirements") ?: JSONArray()
    val keys = graph.nodes.mapTo(mutableSetOf()) { it.key }
    for (i in 0 until previous.length()) {
        val item = previous.optJSONObject(i) ?: continue
        val label = item.key("text") ?: continue
        val count = item.optInt("count", item.optJSONArray("ids")?.length() ?: 1)
        val replaced = (0 until next.length()).any { j ->
            val candidate = next.getJSONObject(j)
            candidate.key("text") == label && candidate.getJSONArray("ids").length() == count
        }
        if (!replaced) checkCoverage(JSONArray().put(item), keys,
            graph.nodes.filter { it.pose != null }.map { it.key }.toSet(), graph.room != null)
    }
}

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
            BuildRole.DRESSING,obj.optInt("count",5).coerceIn(1,12),tint,near,side,gap,under,openDeg,
            original?.joints ?: obj.jointPairs())
        keys[id] = index
    }
    val layoutIssues = mutableListOf<String>()
    if (plan.has("requirements")) {
        try {
            checkCoverage(
                plan.getJSONArray("requirements"), keys.keys,
                nodes.filter { it.pose != null }.map { it.key }.toSet(), room != null,
            )
        } catch (e: CustomMeshUnavailable) {
            layoutIssues += e.reason
        }
    }
    for (idx in nodes.indices) {
        val node = nodes[idx]
        if (node.joints.isNotEmpty() && node.kind != "mesh") invalid("内部连接只适用于 mesh")
        if (room != null && node.pose == null && node.on == null && node.wall == null) {
            val wallNamed = listOf("挂墙", "工具墙", "壁灯", "挂画").any(node.name::contains)
            var snapped = false
            if (node.at.y <= .05f && wallNamed) {
                val halfW = room.x * .5f
                val backZ = -(room.z * .5f + .75f)
                val nearest = listOf(
                    "back" to kotlin.math.abs(node.at.z - backZ),
                    "left" to kotlin.math.abs(node.at.x - (-halfW)),
                    "right" to kotlin.math.abs(node.at.x - halfW),
                ).minByOrNull { it.second }
                if (nearest != null && nearest.second <= .55f) {
                    nodes[idx] = node.copy(wall = nearest.first)
                    snapped = true
                }
            }
            if (!snapped && (node.at.y in .25f..1.75f || wallNamed)) {
                layoutIssues += "${node.name} 必须贴靠实墙或落在地面/支撑物上：室内前侧(+Z)完全敞开无墙，挂墙物件须填 wall 为 \"left\"、\"right\" 或 \"back\"（落地物件请将 y 设为 0）"
            }
        }
        if (node.on != null && (node.on !in keys || node.on == node.key)) invalid("${node.name} 缺少承托物")
        if (node.near != null && (node.near !in keys || node.near == node.key)) {
            invalid("${node.name} 的 near 引用了无效对象 ${node.near}")
        }
        if (node.under != null && (node.under !in keys || node.under == node.key)) {
            invalid("${node.name} 的 under 引用了无效对象 ${node.under}")
        }
        if (node.under != null && (node.pose == null || nodes[keys.getValue(node.under)].pose != null))
            invalid("under 须由演员指向上方的遮盖物")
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
    if (nodes.count { it.kind == "mesh" && it.copyOf == null } > 7) {
        invalid("独立复杂模型超过七种：Pass 1 仅保留 2-6 种核心主体 mesh，切勿建房间外壳 mesh（如 cafe_room/shop，已由 room 自动生成），小件装饰（花草/杯碟/灯具/挂画/菜单牌）请移除并改写进 set_dressing，同类物件用 copyOf 或改用 table/shelf/panel，确保独立 mesh <= 7")
    }
    val focus = plan.key("focus")?.let { keys[it] } ?: nodes.indexOfFirst { it.kind == "mesh" }.coerceAtLeast(0)
    val primary = if (nodes[focus].kind != "actor") focus else nodes.indexOfFirst { it.kind != "actor" }
    if (primary >= 0) nodes[primary] = nodes[primary].copy(role=BuildRole.HERO)
    val links = plan.optJSONArray("relations") ?: JSONArray()
    if (links.length() > 32) invalid("调度关系超过 32 条")
    fun ref(key: String) = keys[key] ?: invalid("关系引用了不存在的物件 $key")
    val relations = buildList {
        for (i in 0 until links.length()) {
            val item = links.getJSONObject(i)
            val kind = item.getString("kind").lowercase()
            val a = item.getString("subject")
            val from = if (a == "camera" && kind in setOf("visible","hidden","path","frame")) -1 else ref(a)
            val to = ref(item.getString("target"))
            val via = item.key("via")?.let(::ref)
            if (kind == "near") {
                if (from < 0 || from == to) invalid("无效调度关系 near")
                if (nodes[from].near == null) {
                    val relSide = item.key("side")?.lowercase()?.also {
                        if (it !in setOf("front", "back", "left", "right")) invalid("未知方位 $it")
                    }
                    val relGap = if (item.has("gap") && !item.isNull("gap")) {
                        item.optDouble("gap", .1).toFloat().takeIf(Float::isFinite)?.coerceIn(0f, 3f)
                    } else null
                    nodes[from] = nodes[from].copy(
                        near = nodes[to].key,
                        side = nodes[from].side ?: relSide,
                        gap = nodes[from].gap ?: relGap,
                    )
                }
                continue
            }
            if (kind !in setOf("facing","visible","hidden","peek","path","frame","occlude","behind","under") ||
                (kind == "behind" && nodes[to].pose == null) ||
                (kind == "under" && (from < 0 || nodes[from].pose == null || nodes[to].pose != null)) ||
                (kind == "peek" && via == null) || (from == to && kind != "frame") ||
                via == from || via == to) invalid("无效调度关系 $kind")
            if (kind == "under" && nodes[from].under == null) {
                nodes[from] = nodes[from].copy(under = nodes[to].key)
            }
            add(
                if (from == -1 && kind in setOf("path","frame")) BlockingIntent("visible",-1,to)
                else BlockingIntent(kind,from,to,via)
            )
        }
    }
    for (node in nodes) {
        val coverKey = node.under ?: continue
        val cover = nodes[keys.getValue(coverKey)]
        if (cover.kind == "mesh" && cover.size.y < 1.8f) {
            invalid("${cover.name} 作为人物上方遮盖物须包含立柱且总高 >= 2.2m，请合并立柱与棚顶为同一个 mesh")
        }
    }
    val style = Style.entries.find { it.name.equals(plan.key("style"),true) } ?: fallbackStyle
    // If two interchangeable facing marks were assigned in reverse, swap the marks
    // (not the actor IDs). Do not move a constrained actor or change a third person's blocking.
    for (link in relations.filter { it.kind == "behind" }) {
        val a = link.target
        val b = relations.singleOrNull { it.kind == "facing" && it.subject == a }?.target ?: continue
        if (nodes[a].pose != nodes[b].pose || nodes[link.subject].pose != null ||
            relations.none { it.kind == "facing" && it.subject == b && it.target == a }) continue
        val pair = setOf(a,b)
        if (pair.any { id -> nodes[id].let { it.near != null || it.on != null || it.under != null } } ||
            nodes.any { it.near in pair.map { id -> nodes[id].key } } ||
            relations.any { it != link && it.kind != "frame" &&
                !(it.subject == -1 && it.kind in setOf("visible", "frame")) &&
                (it.subject in pair || it.target in pair) && !(it.subject in pair && it.target in pair) }) continue
        val first = nodes[a].at
        val second = nodes[b].at
        if (kotlin.math.abs(first.y - second.y) > .01f) continue
        val d = second + first * -1f
        val beyond = nodes[link.subject].at + second * -1f
        if (d.x*beyond.x + d.z*beyond.z > 0f) {
            nodes[a] = nodes[a].copy(at = second)
            nodes[b] = nodes[b].copy(at = first)
        }
    }
    for (link in relations.filter { it.kind == "behind" }) {
        val actorNode = nodes[link.target]
        if (actorNode.pose in setOf(Asset.SEATED, Asset.GLANCE)) continue
        val facingTarget = relations.firstOrNull { it.kind == "facing" && it.subject == link.target }?.target ?: continue
        val actorPos = actorNode.at
        val targetPos = nodes[facingTarget].at
        val subjPos = nodes[link.subject].at
        val gazeX = targetPos.x - actorPos.x
        val gazeZ = targetPos.z - actorPos.z
        val subX = subjPos.x - actorPos.x
        val subZ = subjPos.z - actorPos.z
        val gazeLen = kotlin.math.hypot(gazeX, gazeZ)
        val subLen = kotlin.math.hypot(subX, subZ)
        if (gazeLen > .15f && subLen > .15f) {
            val cos = (gazeX * subX + gazeZ * subZ) / (gazeLen * subLen)
            if (cos > .1f) {
                val subjNode = nodes[link.subject]
                val targetNode = nodes[facingTarget]
                val suggestedWall = when {
                    room == null -> "演员面向的反侧方位"
                    gazeX > .3f -> "wall=\"left\"（左墙 x≈${"%.1f".format(Locale.ROOT, -room.x * .5f + .15f)}）"
                    gazeX < -.3f -> "wall=\"right\"（右墙 x≈${"%.1f".format(Locale.ROOT, room.x * .5f - .15f)}）"
                    else -> "wall=\"left\" 或 wall=\"right\""
                }
                val midX = "%.1f".format(Locale.ROOT, (targetPos.x + subjPos.x) * .5f)
                val midZ = "%.1f".format(Locale.ROOT, (targetPos.z + subjPos.z) * .5f)
                layoutIssues +=
                    "${subjNode.name}(${"%.1f".format(Locale.ROOT, subjPos.x)},${"%.1f".format(Locale.ROOT, subjPos.z)})" +
                        "应位于${actorNode.name}(${"%.1f".format(Locale.ROOT, actorPos.x)},${"%.1f".format(Locale.ROOT, actorPos.z)})背后，" +
                        "但面向${targetNode.name}(${"%.1f".format(Locale.ROOT, targetPos.x)},${"%.1f".format(Locale.ROOT, targetPos.z)})时两者在同侧；" +
                        "必须实质修改坐标（切勿原样返回）：方案一，将${subjNode.name}改挂到${suggestedWall}；" +
                        "方案二，将${actorNode.name}移到${subjNode.name}与${targetNode.name}之间（如[${midX},0,${midZ}]）"
            }
        }
    }
    for (link in relations.filter { it.kind == "visible" && it.subject >= 0 }) {
        val a = nodes[link.subject]
        if (a.pose == null || a.near != null) continue
        val b = nodes[link.target]
        if (b.near != null) continue
        if (b.pose == null && b.size.y <= .40f && minOf(b.size.x, b.size.z) >= 3f) continue
        val intentionallyBlocked = relations.any {
            it.kind in setOf("hidden", "occlude", "peek") &&
                ((it.subject == link.subject && it.target == link.target) ||
                    (it.subject == link.target && it.target == link.subject))
        }
        if (intentionallyBlocked || kotlin.math.hypot(b.at.x - a.at.x, b.at.z - a.at.z) < .8f) continue
        val aEyeY = a.at.y + when (a.pose) {
            Asset.SEATED -> 1.12f
            Asset.KNEEL -> 1.05f
            Asset.STOOP -> 1.15f
            else -> 1.55f
        }
        val bTargetY = b.at.y + if (b.pose != null) 1.45f else b.size.y * .75f
        for (cIdx in nodes.indices) {
            if (cIdx == link.subject || cIdx == link.target) continue
            val c = nodes[cIdx]
            if (c.pose != null || c.near != null || c.size.y < .40f || c.kind in setOf("door", "window")) continue
            if (room != null && c.size.x >= room.x * .90f && c.size.z >= room.z * .90f && c.size.y >= room.y * .85f) continue
            if (c.key == a.on || c.key == b.on || c.key == a.under || c.key == b.under ||
                a.key == c.on || b.key == c.on) continue
            val cYaw = when (c.wall) { "left" -> 90f; "right" -> -90f; "back" -> 0f; else -> c.yaw }
            val cLocal = if (c.wall in setOf("left", "right") && c.size.x <= .45f &&
                c.size.z >= 1f && c.size.z > c.size.x * 2.5f
            ) V3(c.size.z, c.size.y, c.size.x) else c.size
            if (maxOf(cLocal.x, cLocal.z) < 1.5f) continue
            val rad = Math.toRadians((-cYaw).toDouble())
            val cosY = kotlin.math.cos(rad).toFloat()
            val sinY = kotlin.math.sin(rad).toFloat()
            fun toLocalXZ(p: V3): Pair<Float, Float> {
                val dx = p.x - c.at.x
                val dz = p.z - c.at.z
                return (dx * cosY + dz * sinY) to (dz * cosY - dx * sinY)
            }
            val (ax, az) = toLocalXZ(a.at)
            val (bx, bz) = toLocalXZ(b.at)
            val hx = cLocal.x * .5f
            val hz = cLocal.z * .5f
            var tEnter = 0f
            var tExit = 1f
            fun clipAxis(p0: Float, p1: Float, half: Float): Boolean {
                val d = p1 - p0
                if (kotlin.math.abs(d) < 1e-5f) return p0 in -half..half
                val t0 = (-half - p0) / d
                val t1 = (half - p0) / d
                tEnter = maxOf(tEnter, minOf(t0, t1))
                tExit = minOf(tExit, maxOf(t0, t1))
                return tEnter <= tExit
            }
            if (!clipAxis(ax, bx, hx) || !clipAxis(az, bz, hz)) continue
            if (tExit <= .08f || tEnter >= .92f || minOf(tExit, .95f) - maxOf(tEnter, .05f) <= .02f) continue
            val behindActor = (c.at.x - a.at.x) * (b.at.x - a.at.x) + (c.at.z - a.at.z) * (b.at.z - a.at.z) < 0f
            if (tEnter <= .001f && tExit <= .35f && behindActor) continue
            val tMid = (maxOf(tEnter, 0f) + minOf(tExit, 1f)) * .5f
            val rayY = aEyeY + (bTargetY - aEyeY) * tMid
            val rawTopY = c.at.y + c.size.y
            val nameBrief = (c.name + " " + c.brief).lowercase()
            val effectiveTopY = if (c.kind == "mesh" &&
                listOf("栈道", "码头", "栏杆", "护栏", "扶手", "围栏", "桥", "dock", "pier", "railing")
                    .any(nameBrief::contains)
            ) maxOf(rawTopY, c.at.y + 1.05f) else rawTopY
            if (c.at.y < rayY + .15f && effectiveTopY >= rayY - .15f) {
                layoutIssues +=
                    "${c.name}(${c.key}) 横亘在 ${a.name}(${a.key}) 与 ${b.name}(${b.key}) 的视线之间，会遮挡 visible 视线；" +
                        "请优先将 ${b.name} 移至 ${a.name} 所在一侧（保持 ${a.name} 原有站位），或将 ${c.name} 移离两者连线"
                break
            }
        }
    }
    if (layoutIssues.isNotEmpty()) invalid(layoutIssues.distinct().joinToString("；\n"))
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
    // When the plan specifies a suspended slab and places a performer directly
    // below it, preserve that geometry through placement even without an under ID.
    for ((i, actor) in nodes.withIndex()) {
        if (actor.pose == null || actor.under != null || actor.near != null || actor.on != null) continue
        val roof = nodes.singleOrNull { n ->
            n.kind == "block" && n.wall == null && n.on == null && n.at.y >= actor.at.y + 1.9f &&
                n.size.y < .6f && minOf(n.size.x,n.size.z) >= 1f &&
                kotlin.math.abs(n.at.x - actor.at.x) + .25f < n.size.x / 2 &&
                kotlin.math.abs(n.at.z - actor.at.z) + .25f < n.size.z / 2 &&
                n.yaw == 0f
        }
        if (roof != null) nodes[i] = actor.copy(under = roof.key)
    }
    val overhead = nodes.mapIndexedNotNull { id, node ->
        node.under?.let { BlockingIntent("under", id, keys.getValue(it)) }
    }
    if (relations.size + overhead.size > 32) invalid("空间关系超过32条")
    val resolvedBeat = plan.key("beat")?.take(80) ?: nodes[focus].name
    val explicitDressing = plan.key("set_dressing")?.take(360)
    val resolvedDressing = when {
        plan.has("set_dressing") -> explicitDressing.orEmpty()
        plan.has("requirements") && nodes.size >= 2 && (room != null || nodes.any { it.pose != null }) -> resolvedBeat
        else -> ""
    }
    return DirectorGraph(resolvedBeat,style,room,nodes,focus,(relations + overhead).distinct(),
        CameraSetup(Camera.aimed(eye,target).bounded(),focal),lights,
        List(minOf(3,risks?.length() ?: 0)) { risks!!.opt(it) }
            .filterIsInstance<String>().map { it.trim().take(90) }.filter { it.isNotBlank() }.distinct(),
        resolvedDressing, plan.key("finish")?.lowercase() ?: "auto")
}
