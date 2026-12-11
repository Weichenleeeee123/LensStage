package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.domain.*
import com.lensstage.app.render.StudioTextures
import com.lensstage.app.render.plasterTint
import com.lensstage.app.render.setSurfaceMaterial
import com.lensstage.app.render.StudioBeam
import com.lensstage.app.render.spotlightHousing
import com.lensstage.app.render.practicalTint
import com.lensstage.app.render.studioAtmosphere
import com.lensstage.app.render.surfaceFinish
import com.lensstage.app.state.LensStageStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class M9PolishTest {
    @Test fun setPropsUseSharedMattePlasterAndRestrainedPracticalColors() {
        val color = V3(.08f, .63f, .97f)
        val plaster = setSurfaceMaterial(.5f, color, 0f)
        assertEquals(plasterTint(color), plaster.tint)
        assertEquals(.81f, requireNotNull(plaster.finish).roughness, 0f)
        assertEquals(0f, plaster.finish.metallic, 0f)
        assertEquals(plasterTint(V3(.5f, .5f, .5f)), setSurfaceMaterial(.5f, null, 0f).tint)
        val practical = setSurfaceMaterial(.5f, color, .6f)
        assertTrue(practical.finish == null)
        assertTrue(practical.tint.z > practical.tint.x)
        assertTrue(practical.tint.z - practical.tint.x < .4f)
    }
    private val pavilion = Prop(10, CodeCadEngine.compileToModel("双檐古亭", "pillar(.55,2.25)").first,
        V3(0f, 0f, -1.8f), buildRole = BuildRole.HERO)
    private val actor = stock(11, Asset.GLANCE, V3(-1.8f, 0f, .7f))
    private val light = stock(12, Asset.AMBER, V3(1f, 3.6f, 2.9f))
    private val streetlamp = stock(13, Asset.STREETLAMP, V3(-3f, 0f, 2.5f))
    private val cast = listOf(pavilion, actor, light, streetlamp)

    @Test fun materialFinishSeparatesGlazedTileLacquerAndStone() {
        val tile = surfaceFinish(.12f, .22f, .28f)
        val lacquer = surfaceFinish(.68f, .16f, .12f)
        val stone = surfaceFinish(.78f, .72f, .65f)
        assertEquals(.36f, tile.roughness, 0f)
        assertEquals(.24f, tile.metallic, 0f)
        assertEquals(.34f, lacquer.roughness, 0f)
        assertEquals(.06f, lacquer.metallic, 0f)
        assertEquals(.84f, stone.roughness, 0f)
        assertEquals(0f, stone.metallic, 0f)
        assertTrue(listOf(tile, lacquer, stone, surfaceFinish(0f, 0f, 0f))
            .all { it.roughness in 0f..1f && it.metallic in 0f..1f })
    }

    @Test fun proceduralMapsHaveStyleSpecificRoughnessAndPanoramas() {
        fun roughness(style: Style) = StudioTextures.floor(style).roughness.map { (it and 255) / 255f }
        val wet = roughness(Style.RAIN)
        val asphalt = roughness(Style.NEON)
        val dry = roughness(Style.SUN)
        assertEquals(512 * 512, wet.size)
        assertTrue(wet.min() in .15f.. .24f && wet.max() in .58f.. .73f)
        assertTrue(asphalt.min() in .21f.. .40f && asphalt.max() in .62f.. .75f)
        assertTrue(dry.min() >= .65f && dry.max() <= .89f && dry.min() > wet.min())
        val panorama = StudioTextures.sky(Style.SUN)
        assertEquals(1024 * 512, panorama.size)
        assertNotEquals(panorama[100], panorama[256 * 1024 + 100])
    }

    @Test fun filmSetRemapsPaintToPlasterButRetainsSoftPracticalLightColor() {
        for (rgb in listOf(V3(), V3(1f, 0f, 0f), V3(0f, 1f, 0f), V3(.6f, .3f, 1f), V3(1f, 1f, 1f))) {
            val plaster = plasterTint(rgb)
            assertTrue(plaster.z in .55f.. .87f)
            assertTrue(plaster.x - plaster.z < .02f)
        }
        assertTrue(plasterTint(V3(.9f, .9f, .9f)).x > plasterTint(V3(.1f, .1f, .1f)).x)
        val amber = practicalTint(V3(1f, .44f, .10f), .7f)
        assertTrue(amber.x > amber.y && amber.y > amber.z && amber.z > .45f)
    }

    @Test fun atmosphereUsesDistinctWeatherAndFadesOffTheStage() {
        val rain = studioAtmosphere(Style.RAIN)
        val neon = studioAtmosphere(Style.NEON)
        val sun = studioAtmosphere(Style.SUN)
        assertTrue(rain.particlesPerSecond > 3f * neon.particlesPerSecond)
        assertTrue(rain.particleVelocity.y < -4f && sun.particleVelocity.y > 0f)
        assertTrue(sun.fill.lux > rain.fill.lux)
        assertEquals(3, listOf(rain.horizon, neon.horizon, sun.horizon).distinct().size)
        assertEquals(0f, StudioTextures.groundHaze(.1f), 0f)
        assertTrue(StudioTextures.groundHaze(.6f) > StudioTextures.groundHaze(.4f))
        assertTrue(StudioTextures.groundHaze(.9f) > .9f)
        assertTrue(StudioTextures.beamFalloff(.2f) > StudioTextures.beamFalloff(.7f))
        assertEquals(0f, StudioTextures.beamFalloff(0f), 0f)
        assertEquals(0f, StudioTextures.beamFalloff(1f), 0f)
    }

    @Test fun lightBeamUsesOneQuadWithSoftEdgesAndAnAxialFade() {
        val beam = StudioBeam.mesh()
        assertEquals(4, beam.positions.size)
        assertEquals(listOf(0, 1, 2, 0, 2, 3), beam.indices)
        assertTrue(beam.positions.all { it.y == 0f })
        assertEquals(beam.positions[0].x, beam.positions[3].x, 0f)
        assertEquals(beam.positions[1].x, beam.positions[2].x, 0f)
        assertEquals(0f, StudioBeam.facing(V3(0f, 4f, -2.4f), 6f).roll, .001f)
        assertEquals(-90f, StudioBeam.facing(V3(4f, 0f, -2.4f), 6f).roll, .001f)
        assertEquals(90f, StudioBeam.facing(V3(-4f, 0f, -2.4f), 6f).roll, .001f)
        assertEquals(0f, StudioBeam.facing(V3(z = 5f), 6f).opacity, .001f)
        assertEquals(0f, StudioBeam.facing(V3(z = -10f), 6f).opacity, .001f)
        assertTrue(StudioBeam.facing(V3(1.6f, 0f, 5f), 6f).opacity in 0.01f..0.99f)
        assertEquals(1f, StudioBeam.facing(V3(4f, 0f, -2.4f), 6f).opacity, .001f)
        val pixels = StudioBeam.texture()
        val width = StudioBeam.TEXTURE_WIDTH
        assertTrue(pixels.take(width).all { it ushr 24 == 0 })
        assertTrue(pixels.takeLast(width).all { it ushr 24 == 0 })
        val row = StudioBeam.TEXTURE_HEIGHT / 3
        val halfRow = pixels.sliceArray(row * width until row * width + width / 2).map { it ushr 24 }
        assertEquals(0, halfRow.first())
        assertTrue(halfRow.last() > 200)
        assertTrue(halfRow.zipWithNext().all { (left, right) -> right - left in 0..24 })
        for (line in pixels.toList().chunked(width)) assertEquals(line, line.reversed())
        assertTrue(StudioBeam.length(4.8f, -55f) > 6f)
        assertTrue(spotlightHousing.tint.z < .1f)
        assertEquals(0f, requireNotNull(spotlightHousing.finish).metallic, 0f)
    }

    @Test fun routesNewScenesAndSolvesCommonEditsWithoutReplacingProps() {
        assertEquals(SceneIntent.Rebuild, SceneEdit.intent("建一条赛博霓虹长街", cast, 10))
        assertEquals(SceneIntent.Rebuild, SceneEdit.intent("换一个落日山城咖啡巷", cast, 10))
        assertEquals(SceneIntent.AskOnline, SceneEdit.intent("给古亭多加一圈灯笼", cast, 10))
        assertEquals(Gel.COOL, (SceneEdit.intent("换一个冷蓝灯光", cast, 10) as SceneIntent.Patch).value.lightGel)
        val style = (SceneEdit.intent("换成暖阳风格", cast, 10) as SceneIntent.Patch).value
        assertEquals(Style.SUN, style.style)
        val patch = (SceneEdit.intent("把灯调暗并换冷蓝，并把古亭往后挪0.8米再放大", cast, 11) as SceneIntent.Patch).value
        val after = patch.apply(cast)
        assertTrue(after.zip(cast).all { (new, old) -> new.id == old.id && new.model === old.model })
        assertSame(actor, after[1])
        assertSame(streetlamp, after[3])
        assertEquals(-2.6f, after[0].position.z, .0001f)
        assertEquals(1.15f, after[0].scale, .0001f)
        assertEquals(light.lamp!!.intensity * .75f, after[2].lamp!!.intensity, 0f)
        assertEquals(Gel.COOL, after[2].lamp!!.gel)
        val remove = (SceneEdit.intent("删掉路灯", cast, 10) as SceneIntent.Patch).value
        assertEquals(listOf(10, 11, 12), remove.apply(cast).map(Prop::id))
    }

    @Test fun onlinePatchReceivesACompactSceneAndUpdatesOnlyAddressedObjects() = runBlocking {
        val planner = SceneBlueprintClient(object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("chat/completions", route)
                val input = JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
                val scene = input.getJSONObject("scene")
                assertEquals(10, scene.getInt("hero_id"))
                assertEquals(3, scene.getJSONArray("props").length())
                assertEquals(12, scene.getJSONArray("lights").getJSONObject(0).getInt("id"))
                assertFalse(scene.toString().contains(pavilion.label + "脚本"))
                val text = """{
                  "scene_patch":{"action":"patch","style":"NEON","light_scale":0.65,"light_gel":"COOL",
                    "prop_updates":[{"id":10,"delta_pos":[0,0,-0.8],"scale_mul":1.15,"delta_yaw":15},{"id":999,"delta_yaw":60}],
                    "remove_ids":[13],"add_props":[{"asset":"REACH","position":[2,0,1],"yaw":-30}],
                    "refine_hero":"加红灯笼"}
                }"""
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", text))
                ))
            }
            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        })
        val patch = (planner.planPatch(AiSettings(key = "mock"), "灯光换冷色，给古亭多加灯笼", Style.RAIN, cast)
            as SceneIntent.Patch).value
        val after = patch.apply(cast)
        assertSame(actor, after.single { it.id == 11 })
        assertFalse(after.any { it.id == 13 || it.id == 999 })
        assertEquals(Asset.REACH, (after.single { it.id == 14 }.model as Model.Stock).asset)
        assertEquals("加红灯笼", patch.refineHero)
        assertEquals(Style.NEON, patch.style)
        assertEquals(15f, after.first().rotation.y, 0f)
        assertEquals(SceneIntent.Rebuild, planner.decodeScenePatch("""{"action":"rebuild"}"""))
    }

    @Test fun storeRejectsAStalePatchAndReplaysConstructionOnlyForTheRefinedHero() {
        val store = LensStageStore
        store.resetSet()
        try {
            store.applyBlueprint(cast, "测试庭院", Style.RAIN)
            val original = store.state.value
            val hero = sceneHero(original.props)!!
            val change = ScenePatch(updates = listOf(PropUpdate(hero.id, V3(z = -.4f))))
            assertTrue(store.applyScenePatch(original, change))
            val moved = store.state.value
            assertEquals(original.buildGeneration, moved.buildGeneration)
            assertNull(moved.construction)
            assertEquals(setOf(hero.id), moved.adjustment!!.before.keys)
            assertFalse(store.applyScenePatch(original, change))
            val refined = CodeCadEngine.compileToModel("加高古亭", "pillar(.55,2.54)").first
            assertTrue(store.applyScenePatch(moved, ScenePatch(), hero.id to refined))
            val after = store.state.value
            assertEquals(setOf(hero.id), after.construction!!.ids)
            assertEquals(original.buildGeneration + 1, after.buildGeneration)
            assertEquals(moved.props.map(Prop::id), after.props.map(Prop::id))
        } finally {
            store.resetSet()
        }
    }

    @Test fun vrBoundsUseTheWholeFootprintAndSeparateTheLightHeightFromGroundedProps() {
        val low = boundStageProp(light.copy(position = V3(-999f, -4f, 9f)), ground = true)
        val high = boundStageProp(light.copy(position = V3(99f, 12f, -99f)), ground = true)
        assertEquals(1.8f, low.position.y, 0f)
        assertEquals(6f, high.position.y, 0f)
        assertTrue(insideStageDeck(low))
        assertTrue(insideStageDeck(high))
        val wide = pavilion.copy(model = CodeCadEngine.compileToModel("长台", "translate(3,0,1) { box(6,1,3) }").first,
            position = V3(90f, 3f, -90f), rotation = V3(y = 51f), scale = 2.4f)
        val landed = boundStageProp(wide, ground = true)
        assertEquals(0f, landed.position.y, 0f)
        assertTrue(insideStageDeck(landed))
        val filter = GestureDeltaFilter()
        val proposed = listOf(V3(.4f, .2f), V3(-.15f, .3f), V3(.35f, -.5f))
        val total = proposed.map(filter::push).reduce(V3::plus) + filter.drain()
        assertEquals(.60f, total.x, .00001f)
        assertEquals(0f, total.y, .00001f)
    }
}
