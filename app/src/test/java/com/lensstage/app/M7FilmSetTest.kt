package com.lensstage.app

import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class M7FilmSetTest {
    @Test fun threeOfflineFilmSetsContainBudgetedArchitectureAndFitTheTable() {
        assertEquals(14f, studioSurfaces.first().size.x, 0f)
        assertEquals(12f, studioSurfaces.first().size.z, 0f)
        val openingScale = tableScale(openingSet, tableDeck(openingSet, false))
        val titles = mutableSetOf<String>()
        for (style in Style.entries) {
            val scene = OfflineFilmSets.build(style)
            val models = scene.props.mapNotNull { it.model as? Model.CodeMesh }
            assertEquals(2, models.size)
            assertEquals(3, scene.props.count { it.lamp != null && it.position.y in 2.5f..5.5f })
            assertTrue(scene.props.count { (it.model as? Model.Stock)?.asset?.family == Family.ACTOR } >= 2)
            assertTrue(scene.props.map { it.id }.distinct().size == scene.props.size)
            for (model in models) {
                assertTrue(titles.add(model.title))
                assertEquals(model.parts, CodeCadEngine.compile(model.code).parts)
            }
            val parts = models.flatMap { it.parts }
            assertTrue(parts.sumOf { it.positions.size / 3 } in 1..CodeCadEngine.MAX_VERTICES)
            assertTrue(parts.sumOf { it.indices.size / 3 } in 1..CodeCadEngine.MAX_TRIANGLES)
            val deck = tableDeck(scene.props, true)
            val scale = tableScale(scene.props, deck)
            assertTrue(scale in .038f..openingScale)
            assertTrue(deck.size.x * scale <= 1.12f && deck.size.z * scale <= 1.12f)
            val backs = deck.center.z - deck.size.z / 2f
            val front = deck.center.z + deck.size.z / 2f
            for (prop in scene.props.filter { it.lamp == null }) {
                val bounds = propBounds(prop)
                assertTrue(prop.label, bounds.min.x >= -7f && bounds.max.x <= 7f)
                assertTrue(prop.label, bounds.min.z >= backs && bounds.max.z <= front)
            }
        }
    }

    @Test fun hybridBlueprintKeepsValidMeshAndLocallyReplacesBrokenRegion() = runBlocking {
        val result = SceneBlueprintClient().decodeFullSet("""
            {
              "code_sets": [
                {"name":"门楼", "position":[-3,0,-3], "code":"stack { pillar(.24,2); gable_roof(1.2,.5,1) }"},
                {"name":"侧廊", "position":[3,0,-2], "code":"wall(2,2,.3); translate(4,3,0){ cone(.3,.6) }",
                 "fallback":{"name":"侧廊备用","root":{"type":"archway","size":[2,2.4,0.4]}}}
              ],
              "props":[{"asset":"GLANCE","position":[2,0,1]},{"asset":"REACH","position":[15,0,0]}],
              "lights":[
                {"asset":"AMBER","gel":"WARM","intensity":22000,"position":[4,4,0]},
                {"asset":"CYAN","position":[-5,5,-5]},
                {"asset":"SOFT","position":[0,1,0]}
              ],
              "camera_preset":{"position":[0,2,8],"target":[0,1,-2],"focal":50}
            }
        """.trimIndent(), Style.RAIN)
        assertEquals(1, result.props.count { it.model is Model.CodeMesh })
        assertEquals(listOf("侧廊备用"), result.props.mapNotNull { (it.model as? Model.Blueprint)?.title })
        assertEquals(2, result.props.count { it.lamp != null })
        assertTrue(result.props.any { it.model == Model.Stock(Asset.GLANCE) })
        assertFalse(result.props.any { it.model == Model.Stock(Asset.REACH) })
        assertEquals(50, result.camera?.focal)
        assertTrue(result.camera!!.camera.pitch < 0f)
    }

    @Test fun replacementClearsTheOpeningSetAndAppendSelectsACollisionFreeProp() {
        val store = LensStageStore
        store.resetSet()
        try {
            val scene = OfflineFilmSets.build(Style.SUN)
            store.applyBlueprint(scene.props, "山城", scene.style, scene.camera)
            val applied = store.state.value
            assertEquals(scene.props.size, applied.props.size)
            assertTrue(applied.props.none { it.id in openingSet.map(Prop::id) })
            assertEquals(scene.camera?.camera, applied.camera)
            val model = CodeCadEngine.compileToModel("拍摄道具", "box(1,1,1)").first
            store.add(model)
            val added = checkNotNull(store.state.value.subject)
            assertEquals(model, added.model)
            val bounds = propBounds(added)
            assertTrue(applied.props.filter { it.lamp == null }.flatMap(::propCollisionBounds).none { bounds.overlaps(it, .12f) })
            assertEquals(applied.props, store.state.value.props.dropLast(1))
        } finally {
            store.resetSet()
        }
    }

    @Test fun cameraPresetsFrameTheCastWithinTheNewRoamingRange() {
        val props = OfflineFilmSets.build(Style.NEON).props
        val setups = CameraPreset.entries.map { it.setup(props) }
        assertEquals(listOf(24, 50, 85, 24), setups.map { it.focal })
        assertTrue(setups.first().camera.position.z > 5f)
        assertTrue(setups.last().camera.pitch > 0f)
        assertTrue(setups.all { it.camera.position == it.camera.bounded().position })
    }
}
