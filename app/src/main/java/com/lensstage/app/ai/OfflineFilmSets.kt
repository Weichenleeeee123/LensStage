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
let side = 4.70; let span = 9.1; let h = 2.2; let bays = 6; let d = 0.32
mirror("x") {
  translate(side,0,-1.0) { rotate(0,90,0) {
    stack {
      material(.60,.62,.56)
      wall(span,h,d,windowCols = bays)
      material(.13,.22,.25)
      gable_roof(span,.38,.96)
    }
    let bay = span / bays
    material(.40,.18,.10)
    for (i in 0..<bays) {
      let x = -span / 2 + (i + .5) * bay
      for (j in -2..2) { translate(x + j * .14,h * .55,0) { box(.043,h * .42,.075) } }
      translate(x,h * .55,0) { box(bay * .67,.05,.09) }
    }
  } }
}
translate(0,0,-5.72) {
  stack {
    material(.48,.54,.51)
    wall(9.6,2.5,.34,windowCols = 6,door = true)
    material(.15,.24,.27)
    gable_roof(9.6,.44,.89)
  }
}
// Shallow reflecting basin, zig-zag stone crossing and parapet caps.
material(.07,.20,.25)
translate(.03,.028,1.55) { box(5.14,.056,3.7) }
for (i in 0..9) {
  let z = 3.62 - i * .48
  let x = .62 * sin(i * .43) - .35
  let rise = .17 + .19 * sin(PI * i / 9)
  material(.48 + (i % 2) * .10,.52,.54)
  translate(x,rise / 2,z) { box(1.00,rise,.56) }
}
mirror("x") {
  material(.25,.34,.34)
  translate(2.67,.21,3.55) { cylinder(.65,.55,.42,8) }
  material(.25,.43,.30)
  translate(2.67,.47,3.55) { sphere(.47,16) }
  material(.66,.30,.11,.88)
  translate(4.50,2.04,2.8) { lantern(.14,.34,.15) }
  translate(4.50,2.04,-3.5) { lantern(.14,.34,.15) }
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
