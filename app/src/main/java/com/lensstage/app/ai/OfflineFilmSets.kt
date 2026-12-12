package com.lensstage.app.ai

import com.lensstage.app.domain.*

internal object OfflineFilmSets {
    fun title(style: Style) = when (style) {
        Style.RAIN -> "雨夜东方古亭庭院"
        Style.NEON -> "赛博霓虹纵深长街"
        Style.SUN -> "落日山城阶梯咖啡巷"
    }

    fun build(style: Style, reason: String = "离线片场"): BlueprintResult {
        val (architecture, action, camera) = when (style) {
            Style.RAIN -> Scene(
                listOf(
                    mesh("八角双檐灯笼亭", CodeCadClient.PAVILION, V3(0f, 0f, -2.8f), 1.20f),
                    mesh("折桥与窗棂回廊", COURTYARD)
                ),
                listOf(
                    stock(0, Asset.STANDOFF, V3(-1.45f, 0f, .30f), -38f),
                    stock(0, Asset.GLANCE, V3(1.65f, 0f, -.50f), 150f),
                    stock(0, Asset.KNEEL, V3(-2.40f, 0f, -3.70f), 30f)
                ),
                Camera.aimed(V3(-.9f, 2.35f, 7.95f), V3(0f, 1.35f, -1.6f))
            )
            Style.NEON -> Scene(
                listOf(mesh("双侧霓虹街楼", STREET), mesh("跨街光轨天桥", SKYBRIDGE, V3(0f, 0f, -2.70f))),
                listOf(
                    stock(0, Asset.REACH, V3(-1.65f, .05f, .85f), 42f),
                    stock(0, Asset.GLANCE, V3(1.62f, .05f, -.52f), 152f),
                    stock(0, Asset.STANDOFF, V3(.45f, .05f, -4.75f), 35f),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, .05f, 3.30f), 0f),
                    stock(0, Asset.STREETLAMP, V3(2.7f, .05f, .55f), 180f),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, .05f, -4.5f), 0f)
                ),
                Camera.aimed(V3(.6f, 1.8f, 7.75f), V3(0f, 1.65f, -3.6f))
            )
            Style.SUN -> Scene(
                listOf(mesh("山城叠石台阶与护栏", HILL), mesh("拱门咖啡馆", CAFE, V3(2.9f, 0f, -2.3f))),
                listOf(
                    stock(0, Asset.REACH, V3(-.20f, .72f, 1.69f), 165f),
                    stock(0, Asset.STANDOFF, V3(-.42f, 1.68f, -.96f), -25f),
                    stock(0, Asset.SEATED, V3(3.85f, 0f, 1.15f), -90f),
                    stock(0, Asset.TABLE, V3(3.05f, 0f, 1.15f), 90f)
                ),
                Camera.aimed(V3(-1.9f, 2.4f, 7.6f), V3(.65f, 1.65f, -2.35f))
            )
        }
        val heroIndex = if (style == Style.RAIN) 0 else 1
        val arranged = architecture.mapIndexed { index, prop ->
            prop.copy(buildRole = if (index == heroIndex) BuildRole.HERO else BuildRole.SHELL)
        }
        return BlueprintResult(
            (arranged + action + lighting(style)).mapIndexed { i, prop -> prop.copy(id = i) },
            "$reason · ${title(style)}", style, CameraSetup(camera)
        )
    }

    fun lighting(style: Style): List<Prop> {
        fun light(asset: Asset, position: V3, target: V3, lumens: Float): Prop {
            val aim = Camera.aimed(position, target)
            val prop = stock(0, asset, position, aim.yaw)
            return prop.copy(rotation = V3(aim.pitch, aim.yaw), lamp = checkNotNull(prop.lamp).copy(intensity = lumens))
        }
        return when (style) {
            Style.RAIN -> listOf(
                light(Asset.AMBER, V3(-3f, 4.5f, 3.8f), V3(0f, 1.4f, -.9f), 24200f),
                light(Asset.CYAN, V3(5.85f, 5.5f, -2.5f), V3(0f, 1.8f, -1.5f), 22500f),
                light(Asset.SOFT, V3(.2f, 4.6f, 4.4f), V3(0f, 2.1f, -3.1f), 16400f)
            )
            Style.NEON -> listOf(
                light(Asset.CYAN, V3(-3.3f, 4.9f, 3.5f), V3(.2f, 1f, -1.2f), 25500f),
                light(Asset.AMBER, V3(4.1f, 5.2f, -3.85f), V3(-.2f, 1.1f, -.5f), 24000f),
                light(Asset.SOFT, V3(.6f, 3.7f, -6f), V3(0f, 1.1f, -1.7f), 17500f)
            )
            Style.SUN -> listOf(
                light(Asset.AMBER, V3(-5.6f, 5.4f, -4.7f), V3(.1f, 1.0f, .15f), 28500f),
                light(Asset.SOFT, V3(4.2f, 4.3f, 2.4f), V3(.5f, 1.55f, -2.5f), 22200f),
                light(Asset.CYAN, V3(-2.0f, 4.3f, 4.2f), V3(-.4f, 1.2f, .4f), 10800f)
            )
        }
    }

    private data class Scene(val architecture: List<Prop>, val action: List<Prop>, val camera: Camera)

    private fun mesh(title: String, code: String, position: V3 = V3(), scale: Float = 1f) =
        Prop(0, CodeCadEngine.compileToModel(title, code).first, position, scale = scale)

    private const val COURTYARD = """
let h = 2.36; let bays = 6; let bay = 1.50; let span = bays*bay
// 折面瓦顶、出挑檐口和落地廊柱
mirror("x") {
  translate(4.75,0,-.32) {
    material(.60,.62,.56)
    translate(.42,h/2,-.31) { box(.48,h,span+.62) }
    translate(-.06,.11,0) { box(1.53,.22,span+.07) }
    material(.13,.22,.25)
    translate(0,h,0) {
      extrude([[-1.24,0],[1.24,0],[1.24,.085],[.66,.21],[0,.56],[-.66,.21],[-1.24,.085]],span+.46)
      translate(0,.56,0) { box(.15,.16,span+.61) }
    }
    translate(-1.15,h-.052,0) { box(.13,.12,span+.40) }
    translate(-.91,.067,0) { box(.23,.134,span+.03) }
    material(.40,.18,.10)
    translate(-.62,h-.10,0) { box(.19,.22,span+.20) }
    for (i in 0..bays) {
      translate(-.62,0,(i-bays/2)*bay) {
        translate(0,h/2,0) { cylinder(.087,.075,h-.32,10) }
        translate(-.085,h-.20,0) { box(.68,.11,.16) }
        translate(0,h-.29,0) { box(.31,.10,.33) }
        material(.60,.62,.56)
        translate(0,.30,0) { cylinder(.16,.125,.20,8) }
      }
    }
    for (i in 0..<bays) {
      translate(.12,0,(i+.5-bays/2)*bay) {
        material(.13,.22,.25)
        translate(.035,h*.54,0) { box(.078,h*.49,1.18) }
        material(.40,.18,.10)
        for (j in -2..2) {
          translate(-.03,h*.54,j*.255) { box(.095,h*.48,.052) }
        }
        for (j in -1..1) {
          translate(-.057,h*(.54+j*.22),0) { box(.127,.07,1.19) }
        }
        translate(-.11,h*.30,0) { box(.35,.094,1.27) }
        if (i%2 == 1) {
          translate(-.70,h-.15,0) { material(.98,.32,.11); lantern(.165,.42,.13) }
          translate(-.70,h-.77,0) { cylinder(.031,.017,.15,8) }
        }
      }
    }
  }
}
// 后院门楼与两侧花窗
translate(0,0,-5.67) {
  material(.60,.62,.56)
  translate(0,h/2,0) { box(10.82,h,.54) }
  material(.13,.22,.25)
  translate(0,h,0) { rotate(0,90,0) {
    extrude([[-.74,0],[.74,0],[.74,.09],[0,.51],[-.74,.09]],11.08)
    translate(0,.51,0) { box(.14,.15,11.24) }
  } }
  translate(0,.12,.31) { box(9.2,.24,.26) }
  translate(0,h*.46,.29) { box(1.80,h*.92,.15) }
  mirror("x") {
    for (i in 0..1) {
      translate(1.85+i*1.51,h*.54,.31) {
        material(.13,.22,.25); box(1.21,h*.51,.12)
        material(.40,.18,.10)
        for (j in -2..2) { translate(j*.25,0,.08) { box(.055,h*.52,.085) } }
        for (j in -1..1) { translate(0,j*h*.24,.105) { box(1.28,.08,.15) } }
      }
    }
    material(.40,.18,.10)
    translate(.92,h/2,.44) { cylinder(.12,.10,h,10) }
  }
  material(.40,.18,.10)
  translate(0,h-.14,.45) { box(2.54,.22,.35) }
}
// 折桥分缝压顶，桥下露出片场的湿地面
for (i in 0..9) {
  let z = 3.65-i*.47
  let x = .51*sin(i*.43)-.21
  let rise = .135+.14*sin(PI*i/9)
  material(.13,.22,.25)
  translate(x,(rise-.05)/2,z) { box(.95,rise-.05,.47) }
  material(.60,.62,.56)
  translate(x,rise-.036,z) { box(1.06,.072,.458) }
}
// 两岸低栏、六角石灯
mirror("x") {
  material(.60,.62,.56)
  translate(2.91,.085,2.03) { box(.54,.17,3.42) }
  for (i in 0..2) {
    translate(2.91,.30,.47+i*1.16) { box(.18,.32,.18) }
  }
  translate(2.91,.46,1.80) { box(.19,.108,2.99) }
  translate(2.77,0,3.56) {
    lathe([[.48,0],[.48,.13],[.38,.18],[.36,.24],[.20,.29],[.15,.51],[.32,.58],[.32,.65]],8)
    material(.98,.32,.11,.68)
    translate(0,.80,0) { cylinder(.19,.19,.30,6) }
    material(.13,.22,.25)
    radial(6,.225) { translate(0,.80,0) { box(.046,.34,.046) } }
    translate(0,.95,0) {
      lathe([[.42,0],[.42,.06],[.25,.10],[.10,.21],[.067,.24],[.081,.30],[.009,.38]],6)
    }
  }
}
"""

    private const val STREET = """
let w = 6.4; let span = 10.60; let side = w/2+1.15
// 玻璃店面、悬挑雨棚、出挑灯箱
for (i in 0..1) {
  let s = i*2-1
  translate(s*side,0,-.65) { rotate(0,-s*90,0) {
    material(.34,.44,.51)
    translate(0,.10,.40) { box(span,.20,1.66) }
    translate(0,2.19,-.88) { box(span,4.38,1.76) }
    translate(0,4.37,-.48) { box(span+.12,.18,2.72) }
    material(.12,.18,.23)
    translate(0,.14,1.19) { box(span+.03,.15,.15) }
    translate(0,2.29,.39) { box(span+.06,.18,.98) }
    translate(0,2.74,.11) { box(span,.13,.40) }
    for (j in -2..2) {
      translate(j*2.05,0,0) {
        material(.15,.20,.31)
        translate(0,1.20,.04) { box(1.86,1.99,.10) }
        translate(0,3.48,.045) { box(1.80,1.15,.12) }
        material(.34,.44,.51)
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
        material(.12,.18,.23)
        translate(0,2.54,.18) { box(1.94,.35,.39) }
        if (j%2 == 0) {
          material(.15+i*.78,.74-i*.51,.98,.94)
          translate(0,2.59,.39) { box(1.67,.075,.048) }
          translate(-s*.26,2.47,.39) { box(1.15,.043,.048) }
        }
      }
    }
    for (k in 0..2) {
      translate(s*(3.62-k*4.03-i*.47),3.46,.64) {
        material(.12,.18,.23)
        translate(0,0,.21) { box(.22,1.48,.82) }
        for (j in -1..1) {
          if (j != 0) { translate(0,j*.47,-.43) { box(.12,.09,.50) } }
          material(.15+i*.78,.74-i*.51,.98,.94)
          translate(s*.115,j*.40,.23) { rotate(s*22,0,0) { box(.044,.13,.48) } }
        }
        material(.15+i*.78,.74-i*.51,.98,.94)
        translate(0,0,.63) { box(.09,1.36,.045) }
      }
    }
    // 错层屋顶、背街设备井和横带窗
    for (j in -1..1) {
      let floors = 1+(j+1+i)%3
      translate(j*3.34,4.45,-1.27) {
        material(.34,.44,.51)
        translate(0,floors*.51,0) { box(3.12,floors*1.02,1.58) }
        for (k in 0..<floors) {
          material(.15,.20,.31)
          translate(0,.5+k*1.02,.79) { box(2.78,.55,.09) }
          material(.34,.44,.51)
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
      material(.12,.18,.23)
      cylinder(.077,.063,.60,8)
      material(.63,.53,.43)
      translate(0,.18,0) { cylinder(.071,.071,.08,8) }
    }
  }
}
"""

    private const val SKYBRIDGE = """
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
material(.16,.87,.98,.96)
translate(0,h+.19,.68) { box(8.54,.068,.078) }
material(.91,.21,.69,.93)
translate(0,h+.19,-.68) { box(8.54,.068,.078) }
"""

    private const val HILL = """
let w = 2.65; let h = 2.40; let d = 6.4; let steps = 10; let front = 3.2
material(.61,.47,.37)
rotate(0,180,0) { stairs(w,h,d,steps) }
translate(0,h/2,-4.62) { box(3.14,h,2.84) }
for (i in 0..<steps) {
  let top = h*(i+1)/steps
  let z = front-(i+.5)*d/steps
  material(.83,.67,.48)
  translate(0,top-.026,z+.28) { box(w,.052,.123) }
  mirror("x") {
    material(.60,.45,.33)
    translate(1.45,top/2,z) { box(.25,top,d/steps) }
    translate(1.45,top+.047,z) { box(.295,.094,d/steps) }
    material(.42,.28,.22)
    translate(1.45,top+.398,z) { box(.068,.65,.068) }
    translate(1.45,top+.137,z) { box(.132,.11,.132) }
  }
}
mirror("x") {
  material(.42,.28,.22)
  tube([[1.45,.96,2.88],[1.45,3.12,-2.88],[1.45,3.12,-5.8]],.055,10)
  tube([[1.45,.63,2.88],[1.45,2.79,-2.88],[1.45,2.79,-5.8]],.026,8)
  for (i in 0..2) { translate(1.45,2.76,-3.8-i) { box(.085,.72,.085) } }
  translate(1.62,0,3.58) {
    lathe([[.21,0],[.21,.10],[.15,.16],[.11,.31],[.068,.37],[.055,1.08],[.17,1.15],[.17,1.21]],8)
    material(.99,.53,.21,.93)
    translate(0,1.355,0) { cylinder(.12,.145,.29,6) }
    material(.42,.28,.22)
    radial(6,.16) { translate(0,1.359,0) { box(.026,.31,.026) } }
    translate(0,1.50,0) { lathe([[.22,0],[.22,.05],[.055,.124],[.026,.20]],6) }
  }
}
// 左岸石宅：门廊、错层瓦屋、百叶窗与挑台
translate(-3.61,0,0) {
  material(.61,.47,.37)
  translate(0,.44,-2.38) { box(3.37,.88,5.95) }
  translate(.56,0,1.53) { rotate(0,180,0) { stairs(1.29,.88,1.87,5) } }
  translate(0,1.93,-2.64) { box(3.08,2.10,3.43) }
  translate(-.36,3.77,-3.34) { box(2.06,1.58,1.93) }
  material(.83,.67,.48)
  translate(0,.85,-2.34) { box(3.43,.10,5.97) }
  translate(0,2.96,-2.64) { box(3.41,.15,3.76) }
  translate(-.36,4.56,-3.34) { box(2.31,.14,2.16) }
  material(.54,.26,.20)
  translate(-.36,4.61,-3.34) { gable_roof(2.11,.44,2.08) }
  translate(-.36,5.04,-3.34) { box(.11,.105,2.49) }
  translate(0,2.99,-1.56) { rotate(13,0,0) { box(3.56,.13,1.80) } }
  translate(0,2.80,-.68) { box(3.63,.15,.16) }
  material(.42,.28,.22)
  translate(.56,1.83,-.90) { box(1.02,1.87,.14) }
  translate(.56,2.14,-.772) { box(1.23,.088,.14) }
  translate(.56,1.82,-.80) { box(.065,1.87,.092) }
  mirror("x") {
    translate(1.37,1.82,-.71) { cylinder(.084,.072,1.88,8) }
    translate(1.37,2.66,-.71) { box(.30,.194,.25) }
  }
  for (i in 0..2) {
    translate(-.84+i*.49,2.07+min(i,1)*1.69,-.875-min(i,1)*1.46) {
      material(.42,.28,.22)
      box(.46,.85,.135)
      for (j in -2..2) { translate(0,j*.13,.09) { rotate(22,0,0) { box(.42,.066,.105) } } }
      material(.83,.67,.48)
      translate(0,-.45,.04) { box(.49,.078,.26) }
    }
  }
  for (i in 0..2) {
    material(.42,.28,.22)
    translate(1.54,2.01,-1.59-i*1.02) { box(.13,1.03,.65) }
    translate(1.63,1.48,-1.59-i*1.02) { box(.27,.12,.77) }
  }
  material(.83,.67,.48)
  translate(-.89,1.09,.44) { box(1.44,.39,.34) }
  translate(-.89,1.32,.44) { box(1.52,.104,.41) }
  for (i in 0..2) {
    translate(-1.48+i*.49,0,1.08+i*.18) {
      material(.54,.26,.20)
      lathe([[.15,0],[.17,.05],[.23,.42],[.25,.44],[.25,.51],[.22,.52]],10)
      material(.42,.28,.22)
      radial(5,.061) { translate(0,.50,0) { rotate(0,0,-31) { extrude([[-.062,0],[.062,0],[0,.36+i*.053]],.06) } } }
    }
  }
}
// 台阶尽头的石栏
material(.61,.47,.37)
translate(0,2.66,-5.87) { box(3.10,.52,.24) }
translate(0,2.97,-5.87) { box(3.22,.126,.32) }
"""

    private const val CAFE = """
let facade = 2.67; let h = 2.81; let depth = 3.48
// 深拱下的内退双门与门楣
translate(.21,0,0) {
  material(.68,.47,.31)
  arch(facade,h,.49,.37)
  translate(0,1.36,-2.11) { box(facade,2.72,depth-.77) }
  mirror("x") {
    translate(1.17,1.14,-.51) { box(.32,2.28,.71) }
    translate(1.17,1.47,0) { box(.43,.14,.64) }
    translate(1.17,.25,0) { box(.45,.50,.64) }
    material(.46,.24,.18)
    translate(.87,1.19,-.625) { box(.13,2.27,.22) }
    translate(.38,1.18,-.70) { box(.675,2.18,.11) }
    translate(.38,1.75,-.56) { box(.72,.074,.16) }
    translate(.38,.73,-.56) { box(.72,.074,.16) }
    material(.86,.65,.43)
    translate(.10,1.11,-.56) { box(.047,.35,.14) }
  }
  material(.46,.24,.18)
  translate(0,1.21,-.60) { box(.078,2.39,.22) }
  translate(0,2.22,-.61) { box(1.86,.106,.29) }
  material(.86,.65,.43)
  translate(0,.077,-1.30) { box(2.79,.154,4.58) }
  translate(0,2.75,-1.58) { box(2.86,.18,3.81) }
  // 门前圆弧镶边和扇形拱心石
  translate(0,0,.248) { arch(2.36,2.655,.073,.135) }
  translate(0,2.63,.29) { extrude([[-.078,-.21],[.078,-.21],[.14,.18],[-.14,.18]],.146) }
  material(.54,.26,.20)
  translate(0,2.84,-1.58) { gable_roof(2.82,.72,3.80) }
  translate(0,3.56,-1.58) { box(.15,.11,4.19) }
  for (i in -4..4) {
    let x = i*.345
    translate(x,2.84+.72*(1-abs(x)/1.56),-1.58) { rotate(90,0,0) { cylinder(.043,.043,4.15,8) } }
  }
  material(.46,.24,.18)
  translate(0,2.84,.47) { box(3.23,.17,.14) }
  mirror("x") {
    translate(1.12,2.51,.33) { box(.069,.069,.56) }
    translate(1.12,2.54,.53) { material(1,.58,.24); lantern(.136,.32,.12) }
  }
  // 露台咖啡座外缘，留出演员与桌位
  material(.68,.47,.31)
  translate(1.75,.24,2.12) { box(.28,.48,5.02) }
  translate(1.75,.51,2.12) { box(.39,.104,5.11) }
  for (i in 0..3) {
    translate(1.75,.75,.03+i*1.48) { box(.19,.50,.19) }
  }
  translate(1.75,1.016,2.25) { box(.215,.094,4.66) }
}
"""
}
