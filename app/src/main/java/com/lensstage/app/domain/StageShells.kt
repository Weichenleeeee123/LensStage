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
        val colored = code.colored(palette)
        val (model, report) = CodeCadEngine.compileToModel(spec.type.title, colored.trimIndent())
        return StageShell(Prop(0, model, V3(), buildRole = BuildRole.SHELL), slot, report)
    }

    // The offline scenes keep the shell and the independently editable hero in separate props.
    fun rainGallery() = courtyard(StageShellSpec(StageShellType.COURTYARD, StagePalette.RAIN,
        corridorHeight = 2.36f), longBridge = true).colored(StagePalette.RAIN).trimIndent()

    fun neonShopfronts() = shopfronts(StageShellSpec(StageShellType.STREET, StagePalette.CYBER, skybridge = false))
        .colored(StagePalette.CYBER).trimIndent()

    fun neonBridge() = bridge(StageShellSpec(StageShellType.STREET, StagePalette.CYBER))
        .colored(StagePalette.CYBER).trimIndent()

    private fun String.colored(palette: StagePalette) = replace("%STONE%", palette.stone)
        .replace("%ROOF%", palette.roof).replace("%TRIM%", palette.trim).replace("%GLOW%", palette.glow)

    private fun courtyard(spec: StageShellSpec, longBridge: Boolean = false) = """
        let h = ${spec.corridorHeight.coerceIn(1.8f, 3.4f)}; let bays = 6; let bay = 1.50; let span = bays*bay
        // 折面瓦顶、出挑檐口和落地廊柱
        mirror("x") {
          translate(4.75,0,-.32) {
            material(%STONE%)
            translate(.42,h/2,-.31) { box(.48,h,span+.62) }
            translate(-.06,.11,0) { box(1.53,.22,span+.07) }
            material(%ROOF%)
            translate(0,h,0) {
              extrude([[-1.24,0],[1.24,0],[1.24,.085],[.66,.21],[0,.56],[-.66,.21],[-1.24,.085]],span+.46)
              translate(0,.56,0) { box(.15,.16,span+.61) }
            }
            translate(-1.15,h-.052,0) { box(.13,.12,span+.40) }
            translate(-.91,.067,0) { box(.23,.134,span+.03) }
            material(%TRIM%)
            translate(-.62,h-.10,0) { box(.19,.22,span+.20) }
            for (i in 0..bays) {
              translate(-.62,0,(i-bays/2)*bay) {
                translate(0,h/2,0) { cylinder(.087,.075,h-.32,10) }
                translate(-.085,h-.20,0) { box(.68,.11,.16) }
                translate(0,h-.29,0) { box(.31,.10,.33) }
                material(%STONE%)
                translate(0,.30,0) { cylinder(.16,.125,.20,8) }
              }
            }
            for (i in 0..<bays) {
              translate(.12,0,(i+.5-bays/2)*bay) {
                material(%ROOF%)
                translate(.035,h*.54,0) { box(.078,h*.49,1.18) }
                material(%TRIM%)
                for (j in -2..2) {
                  translate(-.03,h*.54,j*.255) { box(.095,h*.48,.052) }
                }
                for (j in -1..1) {
                  translate(-.057,h*(.54+j*.22),0) { box(.127,.07,1.19) }
                }
                translate(-.11,h*.30,0) { box(.35,.094,1.27) }
                if (${spec.lanterns} && i%2 == 1) {
                  translate(-.70,h-.15,0) { material(%GLOW%); lantern(.165,.42,.13) }
                  translate(-.70,h-.77,0) { cylinder(.031,.017,.15,8) }
                }
              }
            }
          }
        }
        // 后院门楼与两侧花窗
        translate(0,0,-5.67) {
          material(%STONE%)
          translate(0,h/2,0) { box(10.82,h,.54) }
          material(%ROOF%)
          translate(0,h,0) { rotate(0,90,0) {
            extrude([[-.74,0],[.74,0],[.74,.09],[0,.51],[-.74,.09]],11.08)
            translate(0,.51,0) { box(.14,.15,11.24) }
          } }
          translate(0,.12,.31) { box(9.2,.24,.26) }
          translate(0,h*.46,.29) { box(1.80,h*.92,.15) }
          mirror("x") {
            for (i in 0..1) {
              translate(1.85+i*1.51,h*.54,.31) {
                material(%ROOF%); box(1.21,h*.51,.12)
                material(%TRIM%)
                for (j in -2..2) { translate(j*.25,0,.08) { box(.055,h*.52,.085) } }
                for (j in -1..1) { translate(0,j*h*.24,.105) { box(1.28,.08,.15) } }
              }
            }
            material(%TRIM%)
            translate(.92,h/2,.44) { cylinder(.12,.10,h,10) }
          }
          material(%TRIM%)
          translate(0,h-.14,.45) { box(2.54,.22,.35) }
        }
        // 折桥分缝压顶，桥下露出片场的湿地面
        if (${spec.bridge}) {
          for (i in 0..9) {
            let z = ${if (longBridge) "3.65-i*.47" else "4.84-i*.47"}
            let x = .51*sin(i*.43)-.21
            let rise = .135+.14*sin(PI*i/9)
            material(%ROOF%)
            translate(x,(rise-.05)/2,z) { box(.95,rise-.05,.47) }
            material(%STONE%)
            translate(x,rise-.036,z) { box(1.06,.072,.458) }
          }
        }
        // 两岸低栏、六角石灯
        mirror("x") {
          material(%STONE%)
          translate(2.91,.085,2.03) { box(.54,.17,3.42) }
          for (i in 0..2) {
            translate(2.91,.30,.47+i*1.16) { box(.18,.32,.18) }
          }
          translate(2.91,.46,1.80) { box(.19,.108,2.99) }
          translate(2.77,0,3.56) {
            lathe([[.48,0],[.48,.13],[.38,.18],[.36,.24],[.20,.29],[.15,.51],[.32,.58],[.32,.65]],8)
            if (${spec.lanterns}) {
              material(%GLOW%,.68); translate(0,.80,0) { cylinder(.19,.19,.30,6) }
            }
            material(%ROOF%)
            radial(6,.225) { translate(0,.80,0) { box(.046,.34,.046) } }
            translate(0,.95,0) {
              lathe([[.42,0],[.42,.06],[.25,.10],[.10,.21],[.067,.24],[.081,.30],[.009,.38]],6)
            }
          }
        }
    """

    private fun street(spec: StageShellSpec) = shopfronts(spec) + """
        material(%STONE%)
        translate(0,0,-6.13) { wall(w+1.27,2.86,.32,windowCols = 5,door = true) }
        material(%ROOF%)
        translate(0,2.92,-6.13) { box(w+1.44,.16,.64) }
        mirror("x") {
          translate(w*.47,1.45,-5.94) { box(.21,2.9,.36) }
          translate(w*.30,1.45,-6.31) { box(w*.40,2.87,.12) }
        }
        if (${spec.skybridge}) {
          translate(0,0,-4.91) { scale((w+.84)/7.24,1,1) {
            ${bridge(spec)}
          } }
        }
    """

    private fun shopfronts(spec: StageShellSpec): String {
        val (r, g, b) = spec.palette.glow.split(",")
        return """
        let w = ${spec.streetWidth.coerceIn(5.5f, 8f)}; let span = 10.60; let side = w/2+1.15
        // 玻璃店面、悬挑雨棚、出挑灯箱
        for (i in 0..1) {
          let s = i*2-1
          translate(s*side,0,-.65) { rotate(0,-s*90,0) {
            material(%STONE%)
            translate(0,.10,.40) { box(span,.20,1.66) }
            translate(0,2.19,-.88) { box(span,4.38,1.76) }
            translate(0,4.37,-.48) { box(span+.12,.18,2.72) }
            material(%ROOF%)
            translate(0,.14,1.19) { box(span+.03,.15,.15) }
            translate(0,2.29,.39) { box(span+.06,.18,.98) }
            translate(0,2.74,.11) { box(span,.13,.40) }
            for (j in -2..2) {
              translate(j*2.05,0,0) {
                material(%TRIM%)
                translate(0,1.20,.04) { box(1.86,1.99,.10) }
                translate(0,3.48,.045) { box(1.80,1.15,.12) }
                material(%STONE%)
                for (k in -1..1) { translate(k*.59,3.48,.126) { box(.064,1.19,.10) } }
                translate(0,3.91,.151) { box(1.87,.054,.086) }
                translate(0,2.89,.125) { box(1.91,.095,.36) }
                translate(0,1.84,.15) { box(1.89,.085,.17) }
                mirror("x") {
                  translate(.51,1.18,.13) { box(.074,2.04,.15) }
                  translate(.91,1.20,.15) { box(.13,2.06,.32) }
                  translate(.38,1.1,.216) { box(.036,.38,.06) }
                }
                translate(0,1.03,.12) { box(.041,1.64,.12) }
                material(%ROOF%)
                translate(0,2.54,.18) { box(1.94,.35,.39) }
                if (${spec.neon} && j%2 == 0) {
                  material($r+i*(.93-$r),$g+i*(.23-$g),$b+i*(.98-$b),.94)
                  translate(0,2.59,.39) { box(1.67,.075,.048) }
                  translate(-s*.26,2.47,.39) { box(1.15,.043,.048) }
                }
              }
            }
            if (${spec.neon}) {
              for (k in 0..2) {
                translate(s*(3.62-k*${if (spec.skybridge) "3.23" else "4.03"}-i*.47),3.46,.64) {
                  material(%ROOF%)
                  translate(0,0,.21) { box(.22,1.48,.82) }
                  for (j in -1..1) {
                    material(%ROOF%)
                    if (j != 0) { translate(0,j*.47,-.43) { box(.12,.09,.50) } }
                    material($r+i*(.93-$r),$g+i*(.23-$g),$b+i*(.98-$b),.94)
                    translate(s*.115,j*.40,.23) { rotate(s*22,0,0) { box(.044,.13,.48) } }
                  }
                  material($r+i*(.93-$r),$g+i*(.23-$g),$b+i*(.98-$b),.94)
                  translate(0,0,.63) { box(.09,1.36,.045) }
                }
              }
            }
            // 错层屋顶、背街设备井和横带窗
            for (j in -1..1) {
              let floors = 1+(j+1+i)%3
              translate(j*3.34,4.45,-1.04) {
                material(%STONE%)
                translate(0,floors*.51,0) { box(3.12,floors*1.02,1.58) }
                for (k in 0..<floors) {
                  material(%TRIM%)
                  translate(0,.5+k*1.02,.79) { box(2.78,.55,.09) }
                  material(%STONE%)
                  translate(0,.84+k*1.02,.82) { box(3.19,.085,.29) }
                  for (m in -1..1) { translate(m*.68,.5+k*1.02,.84) { box(.08,.60,.11) } }
                }
              }
            }
            mirror("x") {
              translate(5.19,2.22,.23) { box(.26,4.26,.65) }
              for (k in 0..5) { translate(5.19,.44+k*.31,.55) { box(.30,.064,.12) } }
            }
          } }
        }
        material(.18,.21,.29)
        translate(0,.025,-.80) { box(w,.05,11.7) }
        material(.63,.53,.43)
        for (j in 0..7) { translate(0,.055,3.22-j*1.16) { box(.075,.01,.48) } }
        for (k in -3..3) { translate(k*.72,.055,4.23) { box(.39,.01,.66) } }
        mirror("x") {
          translate(w/2-.22,.055,-.8) { box(.064,.01,11.65) }
          for (i in 0..4) {
            translate(w/2-.22,.35,4.78-i*2.28) {
              material(%ROOF%)
              cylinder(.077,.063,.60,8)
              material(.63,.53,.43)
              translate(0,.18,0) { cylinder(.071,.071,.08,8) }
            }
          }
        }
        """
    }

    private fun bridge(spec: StageShellSpec) = """
        let pier = 3.62; let h = 2.8
        // 双面钢桁架与桥底横梁
        material(.34,.29,.45)
        translate(0,h+.09,0) { box(8.66,.22,1.24) }
        mirror("x") {
          translate(pier,0,0) {
            pillar(.19,h)
            translate(0,h-.12,0) { box(.91,.25,1.10) }
            translate(-.47,h-.33,0) { rotate(0,0,-35) { box(1.07,.16,.39) } }
          }
        }
        material(.49,.54,.64)
        for (j in -5..5) {
          translate(j*.72,h-.065,0) { box(.125,.12,1.39) }
        }
        mirror("z") {
          translate(0,h+.93,.57) { box(8.59,.12,.15) }
          translate(0,h+.19,.57) { box(8.57,.13,.18) }
          for (j in -5..5) {
            translate(j*.72,h+.56,.57) {
              rotate(0,0,45*(1-2*(abs(j)%2))) { box(.084,.99,.094) }
            }
          }
          mirror("x") { translate(3.97,h+.56,.57) { box(.15,.77,.12) } }
        }
        if (${spec.neon}) {
          material(%GLOW%,.96)
          translate(0,h+.19,.68) { box(8.54,.068,.078) }
          material(.91,.21,.69,.93)
          translate(0,h+.19,-.68) { box(8.54,.068,.078) }
        }
    """

    private fun terrace(spec: StageShellSpec) = """
        let n = ${spec.steps.coerceIn(5, 18)}
        let h = 2.28; let d = 8.5; let side = 4.48; let front = 4.55
        mirror("x") {
          material(%STONE%)
          translate(side,0,front-d/2) { rotate(0,180,0) { stairs(2.78,h,d,n) } }
          translate(side,h/2,-5.10) { box(2.82,h,2.30) }
          material(%TRIM%)
          for (i in 0..<n) {
            let top = h*(i+1)/n
            let z = front-(i+.5)*d/n
            translate(side-1.28,top+.33,z) { box(.105,.68,.105) }
            translate(side-1.28,top+.062,z) { box(.18,.14,.18) }
            translate(side,top-.044,z+d/(2*n)) { box(2.80,.078,.075) }
            if (${spec.railLamps} && i%5 == 1) {
              translate(side+1.03,top, z) {
                material(%TRIM%)
                lathe([[.16,0],[.16,.09],[.074,.18],[.046,.94],[.16,1.04]],8)
                translate(0,1.18,0) { material(%GLOW%,.93); cylinder(.117,.14,.28,6) }
                translate(0,1.32,0) { lathe([[.194,0],[.194,.06],[.014,.17]],6) }
              }
            }
          }
          material(%TRIM%)
          tube([[side-1.28,h/n+.66,front-d/(2*n)],[side-1.28,h+.66,front-d+d/(2*n)]],.058,10)
          tube([[side-1.28,h/n+.35,front-d/(2*n)],[side-1.28,h+.35,front-d+d/(2*n)]],.032,8)
          material(%STONE%)
          translate(side,h-.025,-5.22) { arch(2.3,2.35,.36,.35) }
          material(%ROOF%)
          translate(side,h+2.33,-5.31) { gable_roof(2.52,.60,1.48) }
          translate(side,h+2.92,-5.31) { box(.14,.126,1.96) }
          translate(side,h+2.27,-5.31) { box(2.87,.14,1.83) }
          translate(side,h+1.15,-5.99) { box(2.38,2.30,.36) }
          material(%TRIM%)
          translate(side,h+1.14,-5.76) { box(.094,2.29,.16) }
          translate(side,h+1.13,-5.15) { mirror("x") { translate(.976,0,0) { box(.47,.12,.46) } } }
          // 阶梯外侧的三重街坊，窗台逐级抬高
          for (j in 0..2) {
            let y = 2.39+j*.95
            translate(6.34,0,2.81-j*2.56) {
              material(%STONE%); translate(0,y/2,0) { box(.90,y,2.48) }
              material(%ROOF%); translate(0,y,0) { box(1.12,.169,2.52) }
              translate(0,y+.074,0) { gable_roof(.98,.34,2.33,.09) }
              for (k in -1..1) {
                translate(-.46,y-.91,k*.74) {
                  material(%TRIM%); box(.126,1.15,.52)
                  material(%STONE%); translate(-.06,-.58,0) { box(.25,.09,.66) }
                  for (m in -1..1) { translate(-.08,m*.29,0) { box(.075,.05,.53) } }
                }
              }
            }
          }
        }
        material(%STONE%)
        translate(0,0,-5.14) { rotate(0,180,0) { stairs(5.3,.63,1.6,4) } }
        translate(0,0,-6.09) { wall(6.12,2.04,.35,windowCols = 4,door = true) }
        material(%ROOF%); translate(0,2.07,-6.09) { box(6.34,.15,.74) }
        translate(0,1.02,-6.33) { box(6.09,2.04,.17) }
        material(%TRIM%)
        for (j in -2..2) { translate(j*1.224,1.39,-6.01) { box(.067,1.49,.24) } }
    """

    private fun interior(spec: StageShellSpec) = """
        let x = 5.32; let h = 3.86; let span = 10.7
        mirror("x") {
          translate(x,0,-.6) { rotate(0,-90,0) {
            material(%STONE%)
            wall(span,h,.4,windowCols = 6)
            material(%ROOF%); translate(0,h/2,-.28) { box(span,h,.19) }
            material(%TRIM%); translate(0,.105,.51) { box(span,.21,1.12) }
            translate(0,3.68,.30) { box(span+.15,.16,.59) }
            translate(0,1.28,.29) { box(span,.10,.27) }
            for (i in -3..3) {
              translate(i*1.76,0,.31) {
                material(%STONE%); translate(0,1.88,0) { box(.21,3.47,.41) }
                material(%TRIM%); translate(0,.40,0) { box(.39,.46,.57) }
                translate(0,3.48,0) { box(.46,.23,.56) }
              }
            }
            for (i in 0..5) {
              translate((i-2.5)*span/6,2.12,.06) {
                box(.072,1.62,.17)
                translate(0,.35,0) { box(1.17,.062,.18) }
              }
            }
            if (${spec.arches}) {
              for (i in -1..1) {
                translate(i*3.52,.20,.52) { arch(3.48,3.18,.25,.18) }
              }
            }
            material(%GLOW%,.89); translate(0,3.56,.235) { box(span-.28,.048,.083) }
          } }
        }
        material(%STONE%); translate(0,0,-5.96) { wall(10.91,h,.39,windowCols = 6,door = ${spec.arches}) }
        material(%ROOF%); translate(0,h/2,-6.25) { box(10.89,h,.24) }
        material(%TRIM%); translate(0,3.47,-5.71) { box(10.46,.26,.34) }
        mirror("x") {
          translate(1.26,1.67,-5.71) { box(.29,3.34,.50) }
          translate(1.26,.24,-5.67) { box(.55,.48,.64) }
          translate(1.26,3.21,-5.69) { box(.57,.32,.57) }
        }
        if (${spec.arches}) {
          material(%TRIM%); translate(0,0,-5.72) { arch(2.4,3,.2,.24) }
        }
        for (i in 0..3) {
          let z = 4.26-i*3.25
          material(%TRIM%); translate(0,h+.06,z) { box(10.99,.27,.26) }
          material(%ROOF%); translate(0,h+.56,z) { box(10.99,.18,.20) }
          for (j in -8..8) {
            translate(j*.62,h+.31,z) { rotate(0,0,53*(-1+2*(abs(j)%2))) { box(.094,.79,.16) } }
          }
          material(%GLOW%,.86); translate(0,h-.082,z) { box(9.84,.043,.08) }
        }
        material(%TRIM%); translate(0,.028,3.22) { box(3.75,.056,3.52) }
        mirror("x") {
          material(%STONE%); translate(1.73,.063,3.22) { box(.069,.021,3.49) }
          translate(4.08,h+.61,-.64) { box(.19,.13,10.18) }
        }
    """

    private fun plaza(spec: StageShellSpec) = """
        let n = ${spec.columns.coerceIn(4, 10)}
        material(%STONE%)
        for (i in 0..<n) {
          let a = i*PI/(n-1)
          translate(4.51*cos(a),0,-1.65-4.36*sin(a)) { rotate(0,180*i/(n-1),0) {
            stack {
              box(.94,.16,.94)
              material(%TRIM%); cylinder(.46,.38,.19,12)
              material(%STONE%); pillar(.23,2.67)
              material(%TRIM%); box(.71,.21,.68)
              material(%STONE%); box(.80,.13,.76)
            }
            material(%TRIM%)
            translate(0,.71,0) { cylinder(.26,.26,.068,12) }
            translate(0,2.62,0) { cylinder(.23,.23,.054,12) }
          } }
        }
        // 相邻柱共托一段檐梁，弦长随柱数变化
        let halfAngle = PI/(2*(n-1))
        let chord = 8.87*sin(halfAngle)
        for (i in 0..<n-1) {
          let angle = (2*i+1)*halfAngle
          translate(4.51*cos(halfAngle)*cos(angle),0,-1.65-4.36*cos(halfAngle)*sin(angle)) {
            rotate(0,90+180*(i+.5)/(n-1),0) {
              material(%TRIM%); translate(0,3.31,0) { box(chord+.10,.24,.56) }
              material(%STONE%); translate(0,3.47,0) { box(chord+.23,.12,.78) }
              material(%ROOF%); translate(0,3.57,0) { box(chord+.32,.099,.91) }
              for (k in -2..2) { translate(chord*k/6,3.29,0) { box(.095,.18,.67) } }
            }
          }
        }
        material(%STONE%); translate(0,0,-5.05) { arch(2.47,2.99,.39,.36) }
        translate(0,2.99,-5.05) { box(2.63,.15,.53) }
        material(%TRIM%); mirror("x") { translate(1.05,1.70,-5.05) { box(.51,.12,.52) } }
        translate(0,0,-4.84) { arch(2.16,2.83,.11,.13) }
        material(%STONE%)
        mirror("x") {
          translate(4.54,0,.18) { rotate(0,90,0) {
            arch(2.39,2.84,.40,.32)
            translate(0,2.84,0) { box(2.64,.19,.55) }
            translate(0,2.965,0) { box(2.82,.089,.66) }
            translate(0,0,-.2) { arch(2.18,2.73,.11,.12) }
          } }
          translate(2.48,0,-1.8) { rotate(0,-90,0) { stairs(1.20,.20,.93,3) } }
          translate(4.54,.18,2.08) { box(1.11,.36,1.17) }
          translate(4.54,.355,2.08) {
            material(%TRIM%); lathe([[.37,0],[.37,.09],[.23,.14],[.19,.25],[.34,.33],[.53,.59],[.53,.67],[.48,.70],[.40,.59],[.08,.42]],12)
          }
        }
        translate(0,.10,-1.8) { cylinder(2.21,2.17,.20,40) }
        material(%TRIM%)
        translate(0,.038,-1.8) { cylinder(2.25,2.25,.076,40) }
    """
}
