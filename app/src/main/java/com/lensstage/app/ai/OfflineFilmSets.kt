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
                    stock(0, Asset.STANDOFF, V3(-1.45f, 0f, .30f), -38f)
                        .copy(actorAppearance = "Adult in dark rainwear"),
                    stock(0, Asset.GLANCE, V3(1.65f, 0f, -.50f), 150f)
                        .copy(actorAppearance = "Adult woman in a navy trench coat with an amber collar"),
                    stock(0, Asset.KNEEL, V3(-2.40f, 0f, -3.70f), 30f)
                        .copy(actorAppearance = "Small distant adult in dark rainwear"),
                ),
                Camera.aimed(V3(-.9f, 2.35f, 7.95f), V3(0f, 1.35f, -1.6f))
            )
            Style.NEON -> Scene(
                listOf(mesh("双侧霓虹街楼", STREET), mesh("跨街光轨天桥", SKYBRIDGE, V3(0f, 0f, -2.70f))),
                listOf(
                    stock(0, Asset.REACH, V3(-1.65f, .05f, .85f), 42f)
                        .copy(actorAppearance = "Adult man in a green knit shirt"),
                    stock(0, Asset.GLANCE, V3(1.62f, .05f, -.52f), 152f)
                        .copy(actorAppearance = "Adult woman wearing a scarlet dress"),
                    stock(0, Asset.STANDOFF, V3(.45f, .05f, -4.75f), 35f)
                        .copy(actorAppearance = "Distant adult in understated 1990s street clothes"),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, .05f, 3.30f), 0f),
                    stock(0, Asset.STREETLAMP, V3(2.7f, .05f, .55f), 180f),
                    stock(0, Asset.STREETLAMP, V3(-2.7f, .05f, -4.5f), 0f)
                ),
                Camera.aimed(V3(.6f, 1.8f, 7.75f), V3(0f, 1.65f, -3.6f))
            )
            Style.SUN -> Scene(
                listOf(mesh("山城叠石台阶与护栏", HILL), mesh("拱门咖啡馆", CAFE, V3(2.9f, 0f, -2.3f))),
                listOf(
                    stock(0, Asset.REACH, V3(-.20f, .72f, 1.695f), 174f)
                        .copy(actorAppearance = "Auburn-haired adult female courier wearing a blue scarf and an orange satchel"),
                    stock(0, Asset.STANDOFF, V3(-.42f, 1.68f, -.96f), -25f)
                        .copy(actorAppearance = "Adult traveler in casual sunlit linen"),
                    stock(0, Asset.SEATED, V3(3.85f, 0f, 1.15f), -90f)
                        .copy(actorAppearance = "Seated adult patron in casual summer attire"),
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

    private val COURTYARD = StageShells.rainGallery()
    private val STREET = StageShells.neonShopfronts()
    private val SKYBRIDGE = StageShells.neonBridge()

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
