package com.lensstage.app

import com.lensstage.app.ai.DirectorLayout
import com.lensstage.app.ai.decodeDirectorGraph
import com.lensstage.app.ai.stageLighting
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.propBounds
import com.lensstage.app.domain.studioDeck
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectorLayoutSolverTest {
    @Test
    fun nearAnchorPlacesSeatedActorFacingTableWithCleanGapAndZeroClip() {
        val plan = """{
            "beat":"在桌前等候","room":[8,3.5,7],"focus":"guest",
            "nodes":[
                {"id":"table","name":"咖啡桌","kind":"table","at":[0,0,0],"size":[1.2,0.75,0.8]},
                {"id":"guest","name":"客人","kind":"actor","pose":"SEATED","near":"table","side":"front","gap":0.10,"at":[0,0,2]}
            ]
        }"""
        val layout = DirectorLayout(decodeDirectorGraph(JSONObject(plan), Style.SUN))
        val arranged = layout.arrangeActors(layout.snapshots())
        val tableB = propBounds(arranged[0])
        val guestB = propBounds(arranged[1])
        assertTrue("Actor should be in front of table (+Z)", guestB.min.z >= tableB.max.z - 0.01f)
        assertEquals(0.10f, guestB.min.z - tableB.max.z, 0.12f)
        assertTrue(abs(guestB.center.x - tableB.center.x) < 0.25f)
        assertTrue(abs(abs(arranged[1].rotation.y) - 180f) < 10f)
    }

    @Test
    fun overlappingNonActorPropsAreSeparatedAndTabletopSiblingsClampedInside() {
        val plan = """{
            "beat":"咖啡桌摆件","room":[8,3.5,7],"focus":"table",
            "nodes":[
                {"id":"table","name":"咖啡桌","kind":"table","at":[0,0,0],"size":[1.2,0.75,0.8]},
                {"id":"cupA","name":"咖啡杯A","kind":"block","on":"table","at":[0.9,0,0.0],"size":[0.14,0.12,0.14]},
                {"id":"cupB","name":"咖啡杯B","kind":"block","on":"table","at":[0.9,0,0.0],"size":[0.14,0.12,0.14]},
                {"id":"crate","name":"木箱","kind":"block","at":[0.1,0,0.0],"size":[0.5,0.5,0.5]}
            ]
        }"""
        val props = DirectorLayout(decodeDirectorGraph(JSONObject(plan), Style.SUN)).snapshots()
        val tb = propBounds(props[0])
        val cA = propBounds(props[1])
        val cB = propBounds(props[2])
        val crate = propBounds(props[3])
        // Cups clamped strictly onto tabletop and separated from each other
        assertTrue(cA.min.x >= tb.min.x && cA.max.x <= tb.max.x)
        assertTrue(cB.min.x >= tb.min.x && cB.max.x <= tb.max.x)
        assertFalse(cA.overlaps(cB, -0.005f))
        // Loose crate pushed clear of table
        val ox = minOf(crate.max.x, tb.max.x) - maxOf(crate.min.x, tb.min.x)
        val oz = minOf(crate.max.z, tb.max.z) - maxOf(crate.min.z, tb.min.z)
        assertTrue("Crate still deeply overlaps table: $ox x $oz", ox <= 0.02f || oz <= 0.02f)
    }

    @Test
    fun customWallCabinetResnapsFlushAndUnderAllowsActorUnderCanopy() {
        val plan = """{
            "beat":"书架与棚下角色","room":[6,3.2,6],"focus":"shelf",
            "nodes":[
                {"id":"shelf","name":"壁柜","kind":"mesh","wall":"back","at":[0,0,-3],"size":[1.5,2.0,0.5]},
                {"id":"kiosk","name":"早点棚","kind":"mesh","at":[1.5,0,0.5],"size":[2.2,2.4,2.0]},
                {"id":"vendor","name":"摊主","kind":"actor","pose":"STANDOFF","under":"kiosk","at":[1.5,0,0.5]}
            ]
        }"""
        val layout = DirectorLayout(decodeDirectorGraph(JSONObject(plan), Style.SUN))
        val thickCabinet = CodeCadEngine.compileToModel("壁柜", "box(1.4, 1.9, 0.8)").first
        val canopy = CodeCadEngine.compileToModel(
            "早点棚",
            """
            translate(-0.9, 1.15, -0.8) { box(0.12, 2.3, 0.12) }
            translate(0.9, 1.15, -0.8) { box(0.12, 2.3, 0.12) }
            translate(0, 2.35, 0) { box(2.0, 0.12, 1.8) }
            """.trimIndent(),
        ).first
        layout.install(0, thickCabinet)
        layout.install(1, canopy)
        val placed = layout.arrangeActors(layout.snapshots())
        val shelfB = propBounds(placed[0])
        val backWallInteriorZ = studioDeck.center.z - 6f / 2f + 0.07f
        assertEquals(backWallInteriorZ + 0.02f, shelfB.min.z, 0.03f)
        val vendor = placed[2]
        assertEquals(1.5f, vendor.position.x, 0.25f)
        assertEquals(0.5f, vendor.position.z, 0.25f)
    }

    @Test
    fun indoorLightingStaysWithinRoomWallsAndCeilingAndUsesWindowLight() {
        val room = V3(6f, 3.2f, 5f)
        val windowMesh = CodeCadEngine.compileToModel("窗", "box(1.2, 1.2, 0.14)").first
        val winProp = Prop(0, windowMesh, V3(3f, 1.0f, studioDeck.center.z), V3(y = -90f))
        val lights = stageLighting(emptyList(), Style.SUN, V3(0f, 1.0f, studioDeck.center.z), room, listOf(winProp))
        assertEquals(3, lights.size)
        for (light in lights.drop(1)) {
            assertTrue("X=${light.position.x} out of room", light.position.x in -3.0f..3.0f)
            assertTrue("Y=${light.position.y} above ceiling", light.position.y <= room.y)
        }
        // Key light aligned outside/at window when window exists
        assertTrue(lights[0].position.x > 2.5f)
    }
}
