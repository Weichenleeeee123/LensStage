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
                    stock(0, Asset.REACH, V3(-1.65f, 0f, .85f), 42f),
                    stock(0, Asset.GLANCE, V3(1.62f, 0f, -.52f), 152f),
                    stock(0, Asset.STANDOFF, V3(.45f, 0f, -4.75f), 35f),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, 0f, 3.30f), 0f),
                    stock(0, Asset.STREETLAMP, V3(2.7f, 0f, .55f), 180f),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, 0f, -4.5f), 0f)
                ),
                Camera.aimed(V3(.6f, 1.8f, 7.75f), V3(0f, 1.65f, -3.6f))
            )
            Style.SUN -> Scene(
                listOf(mesh("山城叠石台阶与护栏", HILL), mesh("拱门咖啡馆", CAFE, V3(2.9f, 0f, -2.3f))),
                listOf(
                    stock(0, Asset.REACH, V3(-.20f, .72f, 1.35f), 165f),
                    stock(0, Asset.STANDOFF, V3(-.42f, 1.68f, -1.25f), -25f),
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
let side = 4.65; let span = 10.6; let h = 1.92; let d = .36; let width = 2.25
for (i in 0..1) {
  let sign = i * 2 - 1
  translate(sign * side,0,-.65) { rotate(0,-sign * 90,0) {
    stack {
      material(.22,.26,.36)
      wall(span,h,d,windowCols = 5,door = true)
      material(.49,.38,.43)
      box(span,.17,width)
      material(.28,.36,.46)
      wall(span,h,d,windowCols = 8)
      material(.33,.35,.42)
      box(span + .10,.19,width)
    }
    material(.34,.44,.51)
    translate(0,.10,.45) { box(span,.20,1.64) }
    for (s in -1..1) {
      // Each luminous sign is bolted to its own header plate.
      material(.12,.18,.23)
      translate(s * 3.05,2.14,.24) { box(1.75,.53,.19) }
      material(.15 + i * .78,.74 - i * .51,.98,.94)
      translate(s * 3.05,2.26,.35) { box(1.59,.11,.05) }
      translate(s * 3.05,2.02,.35) { box(1.10,.07,.05) }
    }
    material(.44,.44,.49)
    mirror("x") { translate(span * .493,1.97,0) { box(.2,3.94,width) } }
  } }
}
material(.18,.21,.29)
translate(0,.025,-.80) { box(6.4,.05,11.7) }
material(.63,.53,.43)
for (j in 0..8) { translate(0,.052,4.35 - j * 1.16) { box(.075,.004,.48) } }
"""

    private const val SKYBRIDGE = """
let pier = 3.62; let h = 2.8; let beam = .29
stack {
  material(.32,.27,.42)
  mirror("x") { translate(pier,0,0) { pillar(.25,h) } }
  material(.34,.29,.45)
  box(7.85,beam,1.16)
  material(.49,.54,.64)
  translate(0,0,.51) { wall(7.80,.52,.12,windowCols = 12) }
}
material(.16,.87,.98,.96)
translate(0,h + beam - .12,.62) { box(7.82,.065,.10) }
material(.91,.21,.69,.93)
translate(0,h + beam - .25,-.62) { box(7.72,.055,.10) }
"""

    private const val HILL = """
let w = 2.65; let h = 2.40; let d = 6.4; let steps = 10; let front = 3.2
material(.61,.47,.37)
rotate(0,180,0) { stairs(w,h,d,steps) }
material(.60,.45,.33)
translate(0,h / 2,-4.62) { box(4.0,h,2.86) }
mirror("x") {
  for (i in 0..<steps) {
    let top = h * (i + 1) / steps
    let z = front - (i + .5) * d / steps
    material(.47,.32,.25)
    translate(w * .53,top / 2,z) { box(.29,top,d / steps + .01) }
    translate(w * .53,top + .34,z) { box(.10,.68,.10) }
  }
  material(.42,.28,.22)
  tube([[w * .53,.92,2.88],[w * .53,3.08,-2.88]],.060,12)
  translate(w * .56,0,3.7) {
    stack {
      material(.51,.34,.25)
      pillar(.095,1.45)
      material(.99,.53,.21,.93)
      sphere(.15,16)
    }
  }
}
material(.44,.36,.28)
translate(-3.72,.52,-2.8) { box(2.1,1.04,5.65) }
translate(-4.65,1.08,-3.17) { wall(.27,1.65,4.9) }
"""

    private const val CAFE = """
let facade = 3.15; let h = 2.60; let depth = 3.4
material(.68,.47,.31)
translate(0,0,0) { arch(facade,h,.45,.47) }
mirror("x") {
  translate(1.53,0,-depth / 2) { rotate(0,90,0) { wall(depth,h,.27,windowCols = 2) } }
}
translate(0,0,-depth) { wall(facade,h,.25,windowCols = 2) }
material(.54,.26,.20)
translate(0,h,-depth / 2) { gable_roof(facade,.88,depth) }
material(.86,.65,.43)
translate(0,.09,-depth / 2) { box(facade,.18,depth + 1.5) }
material(.46,.24,.18)
translate(0,2.18,.37) { box(1.65,.28,.39) }
material(1,.58,.24,.92)
translate(0,2.19,.58) { box(1.30,.045,.06) }
translate(-1.26,2.15,.27) { lantern(.13,.29,.12) }
translate(1.26,2.15,.27) { lantern(.13,.29,.12) }
"""
}
