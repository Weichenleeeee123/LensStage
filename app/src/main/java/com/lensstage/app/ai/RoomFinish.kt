package com.lensstage.app.ai

import com.lensstage.app.domain.*
import kotlin.math.*

/** Architectural relief stays within the existing trim depth. Everything remains editable DSL. */
internal enum class Finish(val band: String, val reveal: String, val trim: String, val floor: List<String>) {
    WOOD(".26,.135,.08", ".38,.21,.12", ".56,.35,.17",
        listOf(".44,.275,.145",".51,.33,.21",".38,.235,.13",".47,.29,.185")),
    STONE(".31,.42,.41", ".4,.50,.48", ".66,.54,.32",
        listOf(".54,.54,.50",".61,.6,.54",".57,.56,.52")),
    INDUSTRIAL(".125,.21,.24", ".23,.31,.31", ".85,.46,.10",
        listOf(".30,.34,.36",".34,.37,.38",".29,.32,.33"))
}

internal fun resolveRoomFinish(graph: DirectorGraph, script: String = ""): Finish? {
    if (graph.room == null || graph.finish.equals("none", true)) return null
    Finish.entries.firstOrNull { it.name.equals(graph.finish, true) }?.let { return it }
    val text = "$script ${graph.beat} ${graph.setDressing}".lowercase()
    return when {
        listOf("修车", "车库", "机修", "维修", "汽修", "工厂", "车间", "仓库", "机房", "实验室", "地下室", "配电", "钢铁", "工业",
            "garage", "workshop", "warehouse", "factory", "lab", "basement", "repair").any(text::contains) -> Finish.INDUSTRIAL
        listOf("展厅", "美术馆", "博物馆", "画廊", "车站", "候车", "石窟", "古建", "庙", "寺", "宫", "廊", "地铁", "医院", "诊所",
            "gallery", "museum", "station", "temple", "clinic").any(text::contains) -> Finish.STONE
        listOf("旅店", "客栈", "旅馆", "酒店", "咖啡", "茶馆", "茶室", "书房", "书店", "客厅", "卧室", "酒馆", "酒吧", "餐厅", "饭馆", "木屋", "民宿", "阁楼", "办公室",
            "hotel", "inn", "cafe", "study", "tavern", "bar", "cabin", "library").any(text::contains) -> Finish.WOOD
        graph.style == Style.SUN -> Finish.WOOD
        else -> Finish.STONE
    }
}

private fun Float.decimal() = toString().toBigDecimal().toPlainString()

/** Details are inset between the frame and its front face, within the planning envelope. */
internal fun DressingNode.wallRelief(basic: Model.CodeMesh): Model.CodeMesh {
    if (pattern == "plain" || size.x < .32f || size.y < .25f || size.z > .32f) return basic
    val treatment = if (pattern != "auto") pattern else when {
        size.x > 1.6f && size.y > .85f -> "grid"
        size.y > .65f -> "landscape"
        else -> "graphic"
    }
    val detail = when (treatment) {
        "grid" -> """
            material(.15,.095,.065)
            for(i in 0..<6) { for(j in 0..<3) {
              translate((i-2.5)*.135,(j-1)*.237,.325) { box(.119,.198,.12) }
            } }
            material(.84,.58,.23)
            for(i in 0..<6) { for(j in 0..<3) {
              translate((i-2.5)*.135,(j-1)*.237+.045,.393) { box(.055,.032,.04) }
            } }
        """
        "landscape" -> """
            material(.68,.73,.66)
            translate(0,0,.30) { box(.84,.76,.08) }
            material(.90,.39,.15)
            translate(.22,.17,.35) { disc(.096,.03,axis="z",segs=16) }
            material(.19,.37,.39)
            translate(0,0,.37) { extrude([[-.42,-.37],[-.42,-.08],[-.18,.24],[.11,-.12],[.34,.08],[.42,0],[.42,-.37]],.04) }
            material(.10,.20,.25)
            translate(0,0,.40) { extrude([[-.42,-.37],[-.42,-.20],[.02,.08],[.42,-.24],[.42,-.37]],.04) }
        """
        else -> """
            material(.095,.17,.19)
            translate(0,0,.30){box(.84,.76,.09)}
            material(.92,.61,.22)
            translate(-.23,0,.365){box(.22,.49,.065)}
            material(.87,.84,.70)
            translate(.13,.13,.365){box(.39,.07,.065)}
            translate(.08,-.01,.365){box(.29,.04,.065)}
            translate(.11,-.12,.365){box(.35,.04,.065)}
        """
    }
    val code = basic.code + "\ntranslate(0,h/2,0){ scale(w,h,d){\n$detail\n} }"
    return try { CodeCadEngine.compileToModel(name,code).first } catch (_: CodeCadException) { basic }
}

private fun StringBuilder.slab(color: String, x: Float, y: Float, z: Float, w: Float, h: Float, d: Float) {
    if (minOf(w,h,d) <= .0001f) return
    appendLine("material($color) translate(${x.decimal()},${y.decimal()},${z.decimal()}) " +
        "{ box(${w.decimal()},${h.decimal()},${d.decimal()}) }")
}

private fun Finish.relief(span: Float, height: Float, openings: List<Pair<Float,Float>>) = buildString {
    val top = min(height * .31f, if (this@relief == Finish.STONE) .82f else 1.05f)
    fun bay(lo: Float, hi: Float) {
        val width = hi - lo
        if (width < .16f) return
        val x = (lo+hi)/2
        slab(band,x,top/2,.074f,width,top,.012f)
        slab(trim,x,top,.081f,width,.038f,.018f)
        val count = (width / 1.18f).roundToInt().coerceIn(1,10)
        val pitch = width/count
        if (pitch < .32f) return
        for (i in 0 until count) {
            val mid = lo + (i+.5f)*pitch
            if (this@relief == Finish.INDUSTRIAL) {
                slab(reveal,mid,top*.55f,.083f,.035f,top-.16f,.009f)
            } else {
                slab(reveal,mid,top*.55f,.082f,pitch-.075f,top-.22f,.008f)
                if (this@relief == Finish.WOOD)
                    slab(band,mid,top*.55f,.087f,pitch-.15f,top-.31f,.005f)
            }
        }
    }
    var cursor = -span/2
    for ((left,right) in openings.sortedBy { it.first }) {
        bay(cursor,left)
        cursor = max(cursor,right)
    }
    bay(cursor,span/2)
}

private fun Finish.paving(w: Float, d: Float, compact: Boolean) = buildString {
    // A backing below the seams keeps the floor continuous in both the camera and overhead views.
    slab(".12,.11,.095",0f,.003f,0f,w,.006f,d)
    val wood = this@paving == Finish.WOOD
    val rows = (d / (if (wood) .28f else 1.1f)).roundToInt().coerceIn(3,if (compact) 8 else 24)
    val cols = (w / (if (wood) 2.5f else 1.15f)).roundToInt().coerceIn(2,if (compact) 3 else 9)
    val depth = d/rows
    for (i in 0 until rows) {
        val stagger = if (wood) (i%3)*.32f else 0f
        for (j in 0..cols) {
            val l = max(0f,j-stagger)*w/cols
            val r = min(cols.toFloat(),j+1-stagger)*w/cols
            val color = floor[(i*7+j*5+i*j)%floor.size]
            slab(color,(l+r-w)*.5f,.008f,(i+.5f)*depth-d/2,r-l-.009f,.006f,depth-.009f)
        }
    }
}

internal fun DirectorLayout.finishRoom(props: List<Prop>, graph: DirectorGraph, maxProps: Int,
    vertexLimit: Int = CodeCadEngine.MAX_VERTICES, triangleLimit: Int = CodeCadEngine.MAX_TRIANGLES,
    script: String = ""): List<Prop> {
    val room = graph.room ?: return props
    if (graph.setDressing.isBlank() || graph.finish.equals("none", true)) return props
    val finish = resolveRoomFinish(graph, script) ?: return props
    val result = props.toMutableList()
    val models = props.mapNotNull { it.model as? Model.CodeMesh }
    fun Model.CodeMesh.vertices() = parts.sumOf { it.positions.size/3 }
    fun Model.CodeMesh.triangles() = parts.sumOf { it.indices.size/3 }
    var freeV = vertexLimit - models.sumOf { it.vertices() }
    var freeT = triangleLimit - models.sumOf { it.triangles() }
    fun compile(title: String, code: String, prior: Model.CodeMesh? = null): Model.CodeMesh? {
        val v = freeV + (prior?.vertices() ?: 0)
        val t = freeT + (prior?.triangles() ?: 0)
        if (freeV < 24 || freeT < 12) return null
        return try {
            CodeCadEngine.compileToModel(title,code,MeshBudget(v,t)).first.also {
                freeV = v-it.vertices()
                freeT = t-it.triangles()
            }
        } catch (_: CodeCadException) { null }
    }
    for ((index,side) in listOf("back","left","right").withIndex()) {
        val idx = nodes.size + index
        val wall = props.getOrNull(idx)?.takeIf { it.buildRole == BuildRole.SHELL } ?: continue
        val original = wall.model as? Model.CodeMesh ?: continue
        val openings = nodes.filter { it.wall == side && it.kind in setOf("door","window") }.map {
            val x = when (index) { 0 -> it.at.x; 1 -> studioDeck.center.z-it.at.z; else -> it.at.z-studioDeck.center.z }
            x-it.size.x/2-.02f to x+it.size.x/2+.02f
        }
        val detail = finish.relief(if (index == 0) room.x else room.z,room.y,openings)
        val enhanced = compile(original.title,original.code+"\n"+detail,original) ?: continue
        result[idx] = wall.copy(model=enhanced)
    }
    if (result.size < maxProps && freeV >= 240) {
        val existing = props.filter { it.actorAsset == null && it.lamp == null }.map(::propBounds)
            .filter { it.max.y in .0f.. .22f && it.min.y < .01f &&
                it.max.x-it.min.x > room.x*.9f && it.max.z-it.min.z > room.z*.9f }
            .maxOfOrNull { it.max.y } ?: 0f
        val floor = compile("地面铺装",finish.paving(room.x-.16f,room.z-.16f,freeV < 3300 || freeT < 1650))
        if (floor != null) result += Prop(result.maxOf { it.id }+1, floor,
            V3(0f,existing-.008f,studioDeck.center.z),buildRole=BuildRole.SHELL)
    }
    return result
}
