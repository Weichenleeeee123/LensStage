package com.lensstage.app.ai

import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.BuildRole

/** Local, floor-anchored geometry. Placement, wall alignment and duplication belong to the graph. */
internal fun basicSetModel(node: SetNode): Model.CodeMesh {
    val (width, height, depth) = node.size
    require(listOf(width, height, depth).all { it.isFinite() && it > 0f }) { "布景尺寸无效" }
    // The DSL accepts decimals but not scientific notation.
    fun decimal(n: Float) = n.toString().toBigDecimal().toPlainString()
    fun channel(n: Float) = decimal(if (n.isFinite()) n.coerceIn(0f, 1f) else .5f)
    val (red, green, blue) = node.tint
    val params = """
        let w = ${decimal(width.coerceAtLeast(.04f))}
        let h = ${decimal(if (node.role == BuildRole.SHELL && node.kind == "block") height else height.coerceAtLeast(.04f))}
        let d = ${decimal(depth.coerceAtLeast(.04f))}
        let r = ${channel(red)}; let g = ${channel(green)}; let b = ${channel(blue)}
        material(r,g,b)
    """.trimIndent()
    val geometry = when (node.kind) {
        "block" -> "box(w,h,d)"
        "column" -> """
            scale(w,1,d) {
              let cap = min(h*.09,min(w,d)*.16)
              stack(overlap=0) {
                material(r*.68,g*.68,b*.68)
                cylinder(.5,.5,cap,24)
                cylinder(.49,.41,cap*.45,24)
                material(r,g,b)
                cylinder(.41,.39,h-2.9*cap,24)
                cylinder(.39,.49,cap*.45,24)
                material(r*.68,g*.68,b*.68)
                cylinder(.5,.5,cap,24)
              }
            }
        """
        "table" -> """
            let top = min(.075,h*.085)
            let leg = min(.09,min(w,d)*.105)
            let topR = min(.012,min(top,min(w,d))*.28)
            let legR = min(.008,leg*.22)
            let spanX = w-2*leg; let spanZ = d-2*leg
            translate(0,h-top/2,0) { rounded_box(w,top,d,topR) }
            material(r*.65,g*.65,b*.65)
            mirror("x") {
              mirror("z") { translate(spanX/2,(h-top)/2,spanZ/2) { rounded_box(leg,h-top,leg,legR) } }
              translate(spanX/2,h-top*1.7,0) { box(leg*.55,top*1.4,spanZ-leg) }
            }
            mirror("z") { translate(0,h-top*1.7,spanZ/2) { box(spanX-leg,top*1.4,leg*.55) } }
        """
        "shelf" -> """
            let n = ${node.count.coerceIn(1, 12)}
            let side = min(.055,w*.08)
            let sideR = min(.008,min(side,min(h,d))*.22)
            let board = min(.045,h*.22/(n+1))
            let back = min(.025,d*.08)
            let lip = min(.035,d*.1)
            mirror("x") { translate((w-side)/2,h/2,0) { rounded_box(side,h,d,sideR) } }
            material(r*.42,g*.42,b*.42)
            translate(0,h/2,(back-d)/2) { box(w-2*side,h,back) }
            for (i in 0..n) {
              translate(0,board/2+i*(h-board)/n,0) {
                material(r*.8,g*.8,b*.8)
                translate(0,0,(back-lip)/2) { box(w-2*side,board,d-back-lip) }
                material(r,g,b)
                translate(0,0,(d-lip)/2) { box(w-2*side,board,lip) }
              }
            }
        """
        "panel", "door", "window" -> {
            // Both reveals are stepped. Keep the doorway flush with the floor and the central ray clear.
            val sill = node.kind != "door"
            val openDeg = if (node.kind == "door") node.openDeg.coerceIn(0f, 120f) else 0f
            val infill = when {
                node.kind == "panel" -> "translate(0,h/2,0) { box(w-2*trim,h-2*trim,d*.54) }"
                node.kind == "window" -> """
                    translate(0,h*.77,0) { box(w-2*trim,trim*.48,d*.48) }
                    if (w >= .9 && h >= .9) {
                      let mulW = min((w-2*trim)*.04, .032)
                      mirror("x") { translate(w*.28, low+(post)*.5, 0) { box(mulW, post, d*.36) } }
                    }
                """.trimIndent()
                node.kind == "door" && openDeg > .5f -> """
                    let leafW = max(.1, w - 2*trim - .01)
                    let leafH = max(.1, h - trim - .005)
                    let leafD = min(.042, d*.42)
                    translate(-leafW/2, 0, leafD*.25) {
                      rotate(0, -${decimal(openDeg)}, 0) {
                        material(r*.52, g*.36, b*.22)
                        translate(leafW/2, leafH/2, 0) { box(leafW, leafH, leafD) }
                        material(.78, .68, .38)
                        translate(leafW*.86, leafH*.48, leafD*.65) { box(.065, .022, .024) }
                      }
                    }
                """.trimIndent()
                else -> ""
            }
            """
                let trim = min(.095,min(w,h)*.075)
                let low = ${if (sill) "trim" else "0"}
                let post = h-trim-low
                translate(0,h-trim/2,0) { box(w,trim,d) }
                ${if (sill) "translate(0,trim/2,0) { box(w,trim,d) }" else ""}
                mirror("x") { translate((w-trim)/2,low+post/2,0) { box(trim,post,d) } }
                material(r*.57,g*.57,b*.57)
                let bead = trim*.28
                mirror("x") { translate((w-bead)/2-trim,low+post/2,0) { box(bead,post,d*.68) } }
                translate(0,h-trim-bead/2,0) { box(w-2*(trim+bead),bead,d*.68) }
                $infill
            """
        }
        else -> error("不支持的基础物件 ${node.kind}")
    }
    return CodeCadEngine.compileToModel(node.name, params + "\n" + geometry.trimIndent()).first
}
