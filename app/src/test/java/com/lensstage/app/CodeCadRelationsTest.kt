package com.lensstage.app

import com.lensstage.app.domain.*
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class CodeCadRelationsTest {
    private fun reject(script: String, hint: String) {
        val error = assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("\n$script") }
        assertEquals(error.message, 2, error.line)
        assertTrue(error.message, error.message.orEmpty().contains(hint))
    }

    @Test fun beamKeepsItsSectionAndExtendsOnlyAlongItsAxis() {
        val vertical = CodeCadEngine.compile("beam([0,0,0],[0,2,0],.4,.2,overlap=.05)")
        val bounds = vertical.emissionBounds.single()
        // The compiler grounds the completed mesh after extending both ends.
        assertEquals(0f, bounds.min.y, 1e-5f)
        assertEquals(2.10f, bounds.max.y, 1e-5f)
        assertEquals(.2f, bounds.max.x, 1e-5f)
        assertEquals(.1f, bounds.max.z, 1e-5f)
        val slope = MeshPrimitives.beam(V3(), V3(2f,3f,6f), .2f, .4f, 0f)
        val p = slope.positions
        for (i in p.indices step 3) {
            val along = (2*p[i] + 3*p[i+1] + 6*p[i+2]) / 7f
            assertEquals(if (along < 3) 0f else 7f, along, 1e-5f)
            val x = p[i] - along*2/7
            val y = p[i+1] - along*3/7
            val z = p[i+2] - along*6/7
            assertEquals(.05f, x*x + y*y + z*z, 1e-5f)
            val n = slope.normals
            assertEquals(1f, sqrt(n[i]*n[i] + n[i+1]*n[i+1] + n[i+2]*n[i+2]), 1e-5f)
        }
    }

    @Test fun alongUsesLocalCoordinatesAndRestoresOuterIndexAndBrush() {
        val report = CodeCadEngine.compile("""
            let idx = 7
            rotate(0,90,0) {
              along(3, start=[-1,0,0], end=[1,0,0]) {
                material(.2*idx,.3,.4)
                box(.2,.2,.2)
                translate(0,.2,0) { box(.1,.2,.1) }
              }
            }
            box(idx,.1,.1)
        """)
        assertEquals(listOf(1f,1f,0f,0f,-1f,-1f), report.emissionBounds.take(6).map { it.center.z })
        assertEquals(3.5f, report.emissionBounds.last().max.x, 1e-5f)
        assertTrue(report.parts.any { it.color == null })
        assertEquals(3, report.parts.mapNotNull { it.color }.distinct().size)
    }

    @Test fun customStairRailsShareEndpointsWithSlopingPostArray() {
        val script = """
            let steps = 8; let h = 2; let run = 4; let rail = .82
            stairs(2,h,run,steps)
            mirror("x") {
              let z = run/2-run/(2*steps)
              let a = [.91,h/steps,-z]; let b = [.91,h,z]
              along(steps,a,b) { translate(0,rail/2,0) { box(.072,rail,.072) } }
              translate(0,rail,0) { beam(a,b,.12,.094,overlap=.05) }
            }
        """
        val report = CodeCadEngine.compile(script)
        assertEquals(19, report.emissionBounds.size)
        for (i in 0..7) {
            val post = report.emissionBounds[i+1]
            assertEquals((i+1)*.25f, post.min.y, 1e-5f)
            assertEquals(-1.75f+i*.5f, post.center.z, 1e-5f)
        }
        assertEquals(report.parts, CodeCadEngine.compile(script).parts)
    }

    @Test fun invalidSegmentsGiveSourceLinesAndRespectBudgets() {
        reject("beam([0,0],[1,2,3],1,1)", "坐标")
        reject("beam([0,0,0],[0,0,0],1,1)", "start")
        reject("beam([0,0,0],[24,0,0],1,1,.1)", "24")
        reject("beam([0,0,0],[1,0,0],1,1,-.1)", "overlap")
        reject("along(1,[0,0,0],[1,0,0]){ box(1,1,1) }", "count")
        reject("along(2.5,[0,0,0],[1,0,0]){ box(1,1,1) }", "整数")
        reject("along(3,[0,0,0],[1,0,0])", "代码块")
        reject("along(64,[0,0,0],[1,0,0]) { sphere(.1,48) }", "超限")
        reject("along(64,[0,0,0],[1,0,0]) { for (j in 0..700) { let x=1 } }", "步数")
    }

    @Test fun panelCutsBothFacesAndReturnsOnlySolidCollisionCells() {
        val report = CodeCadEngine.compile("panel(5,3,.2,openings=[[-1,-0,1,2],[1,1,1.5,.9]])")
        fun solid(x: Float, y: Float) = report.emissionBounds.any {
            x in it.min.x..it.max.x && y in it.min.y..it.max.y
        }
        assertFalse(solid(-1f, 0f))
        assertFalse(solid(-1f, 1.9f))
        assertFalse(solid(1f, 1.1f))
        assertTrue(solid(1f, .8f))
        assertTrue(solid(-1f, 2.1f))
        assertTrue(solid(1f, 2.1f))
        // Surface area counts both faces, outside perimeter and reveals. Hidden internal
        // partitions, missing jambs or zero-area triangles would fail these checks.
        var area = 0f
        for (part in report.parts) {
            val p = part.positions
            fun edge(a: Int, b: Int) = V3(p[b]-p[a], p[b+1]-p[a+1], p[b+2]-p[a+2])
            for (i in part.indices.indices step 3) {
                val a = part.indices[i]*3
                val u = edge(a, part.indices[i+1]*3)
                val v = edge(a, part.indices[i+2]*3)
                val n = part.normals
                val twice = (u.y*v.z - u.z*v.y)*n[a] + (u.z*v.x - u.x*v.z)*n[a+1] + (u.x*v.y - u.y*v.x)*n[a+2]
                assertTrue(twice > 0f)
                area += twice/2
            }
        }
        assertEquals(2*(15f-2f-1.35f) + .2f*(16f+4f+4.8f), area, 1e-4f)
    }

    @Test fun panelCanFrameAnAsymmetricStackWithCustomRepeatedAttachments() {
        val script = """
            let slots = []
            for (i in 0..2) { slots = append(slots, [0,.4+i*.6,1.7,.28]) }
            stack(overlap=.01) {
              box(2.6,.15,.8)
              panel(2.2,2.4,.2,slots)
              along(4,[-.9,0,0],[.9,0,0]) { cylinder(.08,.2) }
              beam([-1.2,0,0],[1.2,0,0],.28,.16)
            }
        """
        val report = CodeCadEngine.compile(script)
        assertEquals(2.88f, report.emissionBounds.maxOf { it.max.y }, 1e-5f)
        assertEquals(report.parts, CodeCadEngine.compile(script).parts)
    }

    @Test fun panelRejectsAmbiguousCutsAndChargesTheCallerBudget() {
        reject("panel(4,3,.1,[])", "1..16")
        reject("panel(4,3,.1,[[1,2,3]])", "中心x")
        reject("panel(4,3,.1,[[1.5,0,1,2]])", "留边")
        reject("panel(4,3,.1,[[0,1,1,2]])", "留边")
        reject("panel(4,3,.1,[[0,-.1,1,2]])", "留边")
        reject("panel(4,3,.1,[[0,0,1,2],[.5,1,.5,1]])", "重叠")
        reject("panel(4,3,.1,[[0,0,1,2],[1,1,1,1]])", "接触")
        assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileToModel("budget", "panel(4,3,.1,[[0,0,1,2]])", MeshBudget(24,12))
        }
    }
}
