package com.lensstage.app

import com.lensstage.app.ai.SetNode
import com.lensstage.app.ai.basicSetModel
import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class DirectorGeometryTest {
    private fun node(kind: String, size: V3, count: Int = 5) = SetNode(
        key = "part", name = "测试物件", kind = kind, at = V3(3f, 1f, -2f), size = size, yaw = 50f,
        brief = "", pose = null, copyOf = null, on = null, wall = null, role = BuildRole.DRESSING,
        count = count, tint = V3(-1f, .00001f, 1.2f)
    )

    @Test fun everyBasicShapeFitsTheSpecifiedLocalEnvelopeAndBudget() {
        val sizes = listOf(V3(.04f,.04f,.04f), V3(1.46f,2.24f,.36f), V3(13f,7.8f,11f), V3(.04f,7.8f,.04f))
        for (kind in listOf("block", "column", "table", "shelf", "panel", "door", "window")) {
            for (size in sizes) {
                val model = basicSetModel(node(kind, size, 12))
                val label = "$kind $size"
                val bounds = propBounds(Prop(0, model, V3()))
                assertEquals(label, -size.x/2, bounds.min.x, .0001f)
                assertEquals(label, size.x/2, bounds.max.x, .0001f)
                assertEquals(label, 0f, bounds.min.y, .0001f)
                assertEquals(label, size.y, bounds.max.y, .0001f)
                assertEquals(label, -size.z/2, bounds.min.z, .0001f)
                assertEquals(label, size.z/2, bounds.max.z, .0001f)
                assertTrue(label, model.parts.sumOf { it.positions.size / 3 } in 1..1000)
                assertTrue(label, model.parts.all { it.indices.isNotEmpty() && it.positions.all(Float::isFinite) })
            }
        }
    }

    @Test fun actualTrianglesLeaveDoorAndWindowOpenButPanelAndPostsOpaque() {
        fun ray(kind: String, x: Float, y: Float): Boolean {
            val model = basicSetModel(node(kind, V3(1f,2f,.15f)))
            return SightProp(Prop(0, model, V3())).blocks(V3(x,y,1f), V3(x,y,-1f))
        }
        for (kind in listOf("door", "window")) {
            assertFalse(ray(kind, 0f, 1f))
            assertTrue(ray(kind, .47f, 1f))
            assertTrue(ray(kind, .1f, 1.97f))
        }
        assertFalse(ray("door", 0f, .03f))
        assertTrue(ray("window", 0f, .03f))
        assertTrue(ray("panel", 0f, 1f))
    }

    @Test fun tableHasFourLegsAndShelfCountTracksTheRequestedOpenings() {
        val table = basicSetModel(node("table", V3(1.5f,.8f,.9f)))
        assertEquals(4, table.emissionBounds.count { it.min.y < .01f })
        for (count in listOf(1, 6, 12)) {
            val shelf = basicSetModel(node("shelf", V3(2f,2f,.4f), count))
            val boards = shelf.emissionBounds.filter { it.max.y - it.min.y < .1f && it.max.z - it.min.z > .2f }
            assertEquals(count + 1, boards.size)
        }
    }
}
