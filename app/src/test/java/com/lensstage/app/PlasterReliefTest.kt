package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.render.PlasterRelief
import org.junit.Assert.*
import org.junit.Test

class PlasterReliefTest {
    @Test fun arbitraryMeshUsesOneContinuousWashAcrossMaterialGroups() {
        val mesh = CodeCadEngine.compileToModel("测量仪", """
            stack {
              material(.7,.6,.5); cylinder(.8,.4)
              material(.3,.4,.5); box(.6,1.4,.6)
              material(.6,.6,.6); sphere(.42,16)
            }
        """.trimIndent()).first
        val subject = PlasterRelief(mesh, BuildRole.HERO)
        val shell = PlasterRelief(mesh, BuildRole.SHELL)
        assertTrue(mesh.parts.size >= 3)
        assertTrue(subject.coordinate(.4f, 0f) < subject.coordinate(1.7f, 0f))
        assertTrue(subject.coordinate(.4f, 0f) > shell.coordinate(.4f, 0f))
        assertTrue(subject.coordinate(.4f, -1f) < subject.coordinate(.4f, 1f))
        for (part in mesh.parts) for (i in 1 until part.positions.size step 3) {
            assertTrue(subject.coordinate(part.positions[i], part.normals[i]) in 0f..1f)
        }
    }

    @Test fun washIsMonotonicNeutralAndPreservesHighlights() {
        val pixels = PlasterRelief.ramp()
        assertEquals(PlasterRelief.WIDTH, pixels.size)
        assertEquals(-1, pixels.last())
        for ((a, b) in pixels.asList().zipWithNext()) {
            assertTrue((a and 255) < (b and 255))
            assertEquals((a and 255) * 0x010101, a and 0xffffff)
        }
    }
}
