package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.render.*
import org.junit.Assert.*
import org.junit.Test

class ActorContactTest {
    private val actor = stock(1, Asset.REACH, V3())

    private fun contact(prop: Prop, floor: Prop, sole: V3 = V3()) = footContact(
        prop, sole, listOf(prop, floor), mapOf(floor.id to (floor.model as Model.CodeMesh).contactSurfaces()), studioDeck
    )

    @Test fun soleAnchorsCoverAllStockActorsAndOnlyPlantedFeet() {
        assertEquals(Asset.entries.filter { it.family == Family.ACTOR }.toSet(), actorSoles.keys)
        assertEquals(1, actorSoles.getValue(Asset.SPRINT).size)
        assertEquals(4, actorSoles.getValue(Asset.BACK_TO_BACK).size)
        assertEquals(2, actorSoles.getValue(Asset.REACH).size)
    }

    @Test fun customPlatformFollowsBothTransformsAndDoesNotFollowAnAirborneFoot() {
        val model = CodeCadEngine.compileToModel("platform", "box(2,.05,1)").first
        val platform = Prop(71, model, V3(1f, 0f, 2f), V3(y = 90f), scale = 2f)
        val standing = actor.copy(position = V3(1f, .1f, 2f), rotation = V3(y = 90f), scale = 2f)
        assertEquals(.0025f, contact(standing, platform)!!.lift, .0001f)
        assertEquals(.10f, contact(standing, platform, V3(z = .4f))!!.radius, .0001f)
        assertNull(contact(standing, platform, V3(z = .6f)))
        assertNull(contact(standing, platform.copy(position = V3(-2f, 0f, 2f))))
        assertNull(contact(standing.copy(rotation = V3(x = 20f)), platform))
    }

    @Test fun raisedRoadAndIndividualTreadsUseActualMeshHeights() {
        val road = Prop(21, CodeCadEngine.compileToModel("road", "box(4,.05,9)").first, V3())
        assertEquals(.055f, contact(actor, road)!!.lift, .0001f)
        val stairs = Prop(22, CodeCadEngine.compileToModel("steps", "rotate(0,180,0) { stairs(3,2,4,4) }").first, V3())
        val onSecond = actor.copy(position = V3(0f, 1f, .5f))
        assertEquals(.32f, contact(onSecond, stairs)!!.radius, .0001f)
        assertEquals(.12f, contact(onSecond, stairs, V3(z = .38f))!!.radius, .0001f)
        assertNull(contact(onSecond, stairs, V3(z = .49f)))
        assertNull(contact(onSecond, stairs, V3(z = .7f)))
    }

    @Test fun bothPerformersHaveTwoSupportedFeetOnSunStairs() {
        val props = com.lensstage.app.ai.OfflineFilmSets.build(Style.SUN).props
        val stairs = props.first()
        val cast = props.filter { it.actorAsset in listOf(Asset.REACH, Asset.STANDOFF) }
        assertEquals(2, cast.size)
        for (performer in cast) for (foot in actorSoles.getValue(performer.actorAsset!!)) {
            val mark = contact(performer, stairs, foot)
            assertNotNull("$performer at $foot", mark)
            assertEquals(.005f, mark!!.lift, .001f)
        }
    }

    @Test fun stepAdjustmentWorksWithRotatedGeneratedStairsAndSkipsHighSurfaces() {
        val stairs = Prop(22, CodeCadEngine.compileToModel("steps", "stairs(3,1,4,4)").first, V3(), V3(y=90f))
        val map = mapOf(stairs.id to (stairs.model as Model.CodeMesh).contactSurfaces())
        val mark = stock(11, Asset.STANDOFF, V3(-1.1f, 0f, 0f), 90f)
        val grounded = settleActor(mark, listOf(stairs), map)
        assertEquals(.25f, grounded.position.y, .001f)
        assertTrue(grounded.position.x < mark.position.x)
        for (foot in actorSoles.getValue(Asset.STANDOFF)) assertNotNull(contact(grounded, stairs, foot))
        assertEquals(mark, settleActor(mark, listOf(stairs.copy(position = V3(y=3f))), map))
    }
}
