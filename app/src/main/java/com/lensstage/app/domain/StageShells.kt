package com.lensstage.app.domain

internal enum class StageShellType(val title: String) {
    COURTYARD("庭院回廊"), STREET("纵深街巷"), TERRACE("山城露台"),
    INTERIOR("室内大厅"), PLAZA("柱廊广场")
}

internal enum class StagePalette(val stone: String, val roof: String, val trim: String, val glow: String) {
    RAIN(".47,.55,.54", ".12,.22,.26", ".39,.18,.12", "1,.32,.12"),
    CYBER(".34,.42,.54", ".16,.22,.35", ".35,.23,.43", ".17,.86,.98"),
    WARM(".68,.49,.34", ".44,.24,.19", ".50,.29,.18", "1,.57,.22"),
    JADE(".59,.66,.53", ".18,.34,.28", ".32,.23,.15", ".51,.94,.64")
}

internal data class StageShellSpec(
    val type: StageShellType,
    val palette: StagePalette,
    val corridorHeight: Float = 2.2f,
    val lanterns: Boolean = true,
    val bridge: Boolean = true,
    val streetWidth: Float = 6.4f,
    val skybridge: Boolean = true,
    val neon: Boolean = true,
    val steps: Int = 10,
    val railLamps: Boolean = true,
    val arches: Boolean = true,
    val columns: Int = 8
)

internal data class HeroSlot(
    val center: V3 = V3(0f, 0f, -1.8f),
    val width: Float = 4.2f,
    val depth: Float = 4.2f,
    val height: Float = 4.15f
) {
    val bounds get() = Bounds3(
        center + V3(-width / 2f, 0f, -depth / 2f),
        center + V3(width / 2f, height, depth / 2f)
    )
}

internal data class StageShell(val prop: Prop, val heroSlot: HeroSlot, val report: CompileReport)

internal object StageShells {
    fun build(spec: StageShellSpec): StageShell {
        val palette = spec.palette
        val (code, slot) = when (spec.type) {
            StageShellType.COURTYARD -> courtyard(spec) to HeroSlot()
            StageShellType.STREET -> street(spec) to HeroSlot(center = V3(0f, .068f, -1.8f))
            StageShellType.TERRACE -> terrace(spec) to HeroSlot()
            StageShellType.INTERIOR -> interior(spec) to HeroSlot(height = 3.72f)
            StageShellType.PLAZA -> plaza(spec) to HeroSlot(center = V3(0f, .20f, -1.8f), width = 2.95f, depth = 2.95f)
        }
        val colored = code.replace("%STONE%", palette.stone).replace("%ROOF%", palette.roof)
            .replace("%TRIM%", palette.trim).replace("%GLOW%", palette.glow)
        val (model, report) = CodeCadEngine.compileToModel(spec.type.title, colored.trimIndent())
        return StageShell(Prop(0, model, V3(), buildRole = BuildRole.SHELL), slot, report)
    }

    private fun courtyard(spec: StageShellSpec) = """
        let h = ${spec.corridorHeight.coerceIn(1.8f, 3.4f)}
        let side = 4.65; let span = 10.1; let bays = 7
        mirror("x") {
          translate(side,0,-.6) { rotate(0,90,0) {
            stack {
              material(%STONE%); wall(span,h,.32,windowCols = bays)
              material(%ROOF%); gable_roof(span,.43,1.17)
            }
            material(%TRIM%)
            let bay = span / bays
            for (i in 0..<bays) {
              for (j in -2..2) {
                translate(-span/2+(i+.5)*bay+j*.16,h*.55,0) { box(.041,h*.42,.12) }
              }
              translate(-span/2+(i+.5)*bay,h*.55,0) { box(bay*.67,.055,.12) }
            }
          } }
          if (${spec.lanterns}) {
            for (i in 0..3) {
              translate(side-.34,h+.04,3.6-i*2.45) { material(%GLOW%); lantern(.15,.36,.16) }
            }
          }
          material(%STONE%); translate(2.83,.18,4.05) { cylinder(.51,.44,.36,8) }
          material(.25,.43,.28); translate(2.83,.43,4.05) { sphere(.38,16) }
        }
        translate(0,0,-5.74) {
          stack {
            material(%STONE%); wall(9.65,h+.18,.35,windowCols = 6,door = true)
            material(%ROOF%); gable_roof(9.65,.46,.94)
          }
        }
        if (${spec.bridge}) {
          material(.08,.22,.26); translate(0,.025,2.67) { box(4.56,.05,4.3) }
          for (i in 0..8) {
            let z = .68+i*.46
            let x = .57*sin(i*.53)
            let rise = .1+.11*sin(PI*i/8)
            material(%STONE%); translate(x,rise/2,z) { box(1.08,rise,.52) }
          }
        }
    """

    private fun street(spec: StageShellSpec) = """
        let w = ${spec.streetWidth.coerceIn(5.5f, 8f)}
        let side = w/2+.62; let span = 10.35; let h = 1.87
        for (i in 0..1) {
          let s = 2*i-1
          translate(s*side,0,-.66) { rotate(0,-s*90,0) {
            stack {
              material(%STONE%); wall(span,h,.38,windowCols = 6,door = true)
              material(%TRIM%); box(span,.17,1.48)
              material(%STONE%); wall(span,h,.38,windowCols = 8)
              material(%ROOF%); box(span+.22,.2,1.6)
            }
            material(%STONE%); translate(0,.08,.22) { box(span,.16,1.32) }
            material(%ROOF%)
            mirror("x") { translate(span*.477,1.96,-.51) { box(.25,3.92,1.84) } }
            if (${spec.neon}) {
              for (j in -1..1) {
                material(%TRIM%); translate(j*3.18,2.11,.29) { box(1.83,.35,.25) }
                material(%GLOW%,.94); translate(j*3.18,2.16,.43) { box(1.68,.066,.07) }
                material(.94,.19,.58,.92); translate(j*3.18,2.06,.43) { box(1.21,.056,.07) }
              }
            }
          } }
        }
        material(%ROOF%); translate(0,.03,-.71) { box(w,.06,11.64) }
        material(.72,.65,.49)
        for (i in 0..4) { translate(0,.064,4.72-i*.91) { box(.07,.008,.45) } }
        material(%STONE%); translate(0,0,-6.13) { wall(w+1.27,2.86,.32,windowCols = 5,door = true) }
        if (${spec.skybridge}) {
          translate(0,0,-4.91) {
            stack {
              material(%STONE%); mirror("x") { translate(w/2+.19,0,0) { pillar(.19,2.72) } }
              material(%TRIM%); box(w+1.07,.27,.83)
              material(%STONE%); translate(0,0,.33) { wall(w+1.01,.55,.12,windowCols = 10) }
            }
            if (${spec.neon}) {
              material(%GLOW%,.94); translate(0,2.85,.45) { box(w+1.03,.065,.09) }
            }
          }
        }
    """

    private fun terrace(spec: StageShellSpec) = """
        let n = ${spec.steps.coerceIn(5, 18)}
        let h = 2.28; let d = 8.5; let side = 4.48; let front = 4.55
        mirror("x") {
          material(%STONE%)
          translate(side,0,front-d/2) { rotate(0,180,0) { stairs(2.78,h,d,n) } }
          translate(side,h/2,-4.85) { box(2.82,h,1.84) }
          material(%TRIM%)
          for (i in 0..<n) {
            let top = h*(i+1)/n
            let z = front-(i+.5)*d/n
            translate(side-1.28,top+.33,z) { box(.105,.68,.105) }
            if (${spec.railLamps} && i%5 == 1) {
              translate(side+1.03,top, z) {
                stack {
                  material(%TRIM%); pillar(.084,1.05)
                  material(%GLOW%,.93); sphere(.136,16)
                }
              }
            }
          }
          material(%TRIM%)
          tube([[side-1.28,h/n+.66,front-d/(2*n)],[side-1.28,h+.66,front-d+d/(2*n)]],.058,10)
          material(%STONE%)
          translate(side,h-.025,-5.22) { arch(2.3,2.35,.36,.35) }
          material(%ROOF%)
          translate(side,h+2.29,-5.31) { gable_roof(2.52,.60,1.48) }
          material(%STONE%)
          translate(5.82,0,-1.83) { rotate(0,90,0) { wall(5.85,2.46,.32,windowCols = 4) } }
        }
        material(%STONE%)
        translate(0,0,-5.14) { rotate(0,180,0) { stairs(5.3,.63,1.6,4) } }
        translate(0,0,-6.09) { wall(6.12,2.04,.35,windowCols = 4,door = true) }
    """

    private fun interior(spec: StageShellSpec) = """
        let x = 5.32; let h = 3.86; let span = 10.7
        mirror("x") {
          translate(x,0,-.6) { rotate(0,90,0) {
            material(%STONE%)
            wall(span,h,.4,windowCols = 5,door = ${spec.arches})
            material(%TRIM%); translate(0,.105,.51) { box(span,.21,1.12) }
            if (${spec.arches}) {
              for (i in -1..1) {
                translate(i*3.5,0,.22) { arch(2.12,2.94,.19,.19) }
              }
            }
            material(%GLOW%,.89); translate(0,3.56,.235) { box(span-.28,.048,.083) }
          } }
        }
        material(%STONE%); translate(0,0,-5.96) { wall(10.91,h,.39,windowCols = 5,door = ${spec.arches}) }
        if (${spec.arches}) {
          material(%TRIM%); translate(0,0,-5.72) { arch(2.4,3,.2,.24) }
        }
        for (i in 0..3) {
          let z = 2.9-i*2.79
          material(%TRIM%); translate(0,h+.06,z) { box(10.99,.27,.26) }
          material(%ROOF%); translate(0,h+.56,z) { box(10.99,.18,.20) }
          for (j in -4..4) {
            translate(j*1.2,h+.31,z) { rotate(0,0,53*(-1+2*(abs(j)%2))) { box(.094,.79,.16) } }
          }
          material(%GLOW%,.86); translate(0,h-.082,z) { box(9.84,.043,.08) }
        }
        material(%TRIM%); translate(0,.028,3.22) { box(3.75,.056,3.52) }
    """

    private fun plaza(spec: StageShellSpec) = """
        let n = ${spec.columns.coerceIn(4, 10)}
        material(%STONE%)
        for (i in 0..<n) {
          let a = i*PI/(n-1)
          translate(4.51*cos(a),0,-1.65-4.36*sin(a)) {
            stack { pillar(.23,2.78); material(%TRIM%); box(.71,.23,.62) }
          }
        }
        material(%STONE%); translate(0,0,-5.77) { arch(2.47,2.99,.39,.36) }
        mirror("x") {
          translate(4.54,0,.18) { rotate(0,90,0) { arch(2.39,2.84,.40,.32) } }
          translate(2.48,0,-1.8) { rotate(0,-90,0) { stairs(1.20,.20,.93,3) } }
        }
        translate(0,.10,-1.8) { cylinder(2.21,2.17,.20,40) }
        material(%TRIM%)
        translate(0,.038,-1.8) { cylinder(2.25,2.25,.076,40) }
    """
}
