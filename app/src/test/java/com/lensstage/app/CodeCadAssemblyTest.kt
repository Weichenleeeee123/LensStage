package com.lensstage.app

import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class CodeCadAssemblyTest {
    private fun compile(script: String): CompileReport {
        val (model, report) = CodeCadEngine.compileGeneratedToModel("装配", script)
        assertEquals(report.parts, CodeCadEngine.compile(model.code).parts)
        return report
    }

    @Test fun framePivotsMeetNestedChildrenAfterRotation() {
        val report = compile("""
            let front = [1,.5,0]
            let rear = offset(front,-2,0,0)
            beam(front,rear,.09,.12)
            for (axle in [front,rear]) {
              at(axle,pivot=[0,0,.25],rotation=[0,90,0]) {
                beam([0,0,-.25],[0,0,.25],.08,.08)
                at([0,0,.25]) { sphere(.14,10) }
              }
            }
        """)
        val b = report.emissionBounds
        assertEquals(.5f, b[1].min.x, 1e-5f)
        assertEquals(1f, b[1].max.x, 1e-5f)
        assertEquals(1f, b[2].center.x, 1e-5f)
        assertEquals(-1f, b[4].center.x, 1e-5f)
    }

    @Test fun pathsMeasureArcLengthAfterScalingAndDoNotDuplicateTheSeam() {
        val open = compile("""
            scale(2,1,1) {
              path(5, [[0,0,0],[1,0,0],[1,0,2]], follow=true) { box(.12,.12,.36) }
            }
        """).emissionBounds
        assertEquals(listOf(0f,1f,2f,2f,2f), open.map { it.center.x })
        assertEquals(listOf(0f,0f,0f,1f,2f), open.map { it.center.z })
        assertEquals(.72f, open.first().max.x - open.first().min.x, 1e-5f)
        assertEquals(.36f, open.last().max.z - open.last().min.z, 1e-5f)
        val closed = compile("""
            path(4, [[0,0,0],[2,0,0],[2,0,2],[0,0,2],[0,0,0]], closed=true) { box(.2,.2,.2) }
        """).emissionBounds
        assertEquals(4, closed.map { it.center }.distinct().size)
        assertEquals(2f, closed.last().center.z, 1e-5f)
    }

    @Test fun wheelSuspendsLevelCabinsFromRotatingRim() {
        val b = compile("""
            let hub = [0,2.2,0]
            beam([0,0,0],hub,.12,.12)
            at(hub,rotation=[90,0,0]) {
              torus(1.5,.055,32)
              radial(8,1.5) {
                beam([0,0,0],[-1.5,0,0],.05,.05)
                hang([0,0,0],.17,.012) {
                  box(.29,.24,.33)
                  translate(0,.14,0) { box(.34,.05,.38) }
                }
              }
            }
        """).emissionBounds
        assertEquals(34, b.size)
        for (i in 0..7) {
            val cord = b[3 + i*4]
            val cabin = b[4 + i*4]
            val roof = b[5 + i*4]
            assertEquals(.17f, cord.max.y-cord.min.y, 1e-5f)
            assertEquals(.29f, cabin.max.x-cabin.min.x, 1e-5f)
            assertEquals(.24f, cabin.max.y-cabin.min.y, 1e-5f)
            assertEquals(cord.center.x, roof.center.x, 1e-5f)
            assertEquals(cord.min.y, roof.max.y, 1e-5f)
        }
    }

    @Test fun spiralHandrailUsesOnePolylineForTubeAndBalusters() {
        val report = compile("""
            let rail = []
            for (i in 0..32) {
              let a = i*PI/16
              rail = append(rail,[cos(a),.8+i/16,sin(a)])
            }
            tube(rail,.05,8)
            path(17,rail) { beam([0,0,0],[0,-.8,0],.04,.04) }
        """)
        assertEquals(18, report.emissionBounds.size)
        assertEquals(2.8f, report.emissionBounds.last().max.y, 1e-5f)
    }

    @Test fun sweptVehicleBodyIsClosedAndWoundOutwardAlongAnArbitraryAxis() {
        val shape = """
            let sections = []
            for (s in [[-2,.28,.26],[0,.91,.83],[1.2,.78,.7],[2.5,.5,.42]]) {
              let x = s[0]; let w = s[1]; let h = s[2]
              sections = append(sections,[[x,0,-w],[x,0,w],[x,h,.7*w],[x,h,-.7*w]])
            }
            loft(sections)
        """
        val report = compile(shape)
        assertEquals(28, report.triangleCount)
        val mesh = report.parts.single()
        val p = mesh.positions
        fun vertex(i: Int) = V3(p[i*3], p[i*3+1], p[i*3+2])
        val edges = mutableMapOf<Pair<V3,V3>, Int>()
        for (i in mesh.indices.indices step 3) {
            for (j in 0..2) {
                val edge = vertex(mesh.indices[i+j]) to vertex(mesh.indices[i+(j+1)%3])
                edges[edge] = (edges[edge] ?: 0) + 1
            }
        }
        for ((edge, uses) in edges) {
            assertEquals(1, uses)
            assertEquals(1, edges[edge.second to edge.first])
        }
        val n = mesh.normals
        assertEquals(-1f, n.first(), 1e-5f)
        assertEquals(1f, n[n.size-3], 1e-5f)
        assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileGeneratedToModel("车壳", shape, MeshBudget(30,20))
        }
    }

    @Test fun loftTriangulatesConcaveProfilesAndRejectsMisalignedContours() {
        val ring = "[[0,0,0],[1,0,0],[1,1,0],[0,1,0]]"
        val concave = compile("""
            loft([[[0,0,0],[2,0,0],[1,1,0],[2,2,0],[0,2,0]],
                  [[0,0,1],[2,0,1],[1,1,1],[2,2,1],[0,2,1]]])
        """)
        assertEquals(16, concave.triangleCount)
        for ((bad, hint) in listOf(
            ring to "重合",
            "[[0,0,1],[1,0,1],[0,1,1]]" to "顶点数",
            "[[0,0,1],[1,0,1],[1,1,1],[0,1,1.2]]" to "平行",
            "[[0,0,1],[0,1,1],[1,1,1],[1,0,1]]" to "绕序",
            "[[0,0,1],[2,0,1],[0,1,1],[1,1,1]]" to "自交",
            "[[1,1,1],[0,1,1],[0,0,1],[1,0,1]]" to "折叠"
        )) {
            val error = assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("\nloft([$ring,$bad])") }
            assertEquals(error.message, 2, error.line)
            assertTrue(error.message, error.message.orEmpty().contains(hint))
        }
    }

    @Test fun assemblyErrorsAreLocalAndBudgetsStillApply() {
        for ((code, hint) in listOf(
            "path(2,[[0,0,0],[0,0,0]]) { box(1,1,1) }" to "相邻点",
            "path(4,[[0,0,0],[1,0,0]],closed=true) { box(1,1,1) }" to "闭合",
            "path(2.4,[[0,0,0],[1,0,0]]) { box(1,1,1) }" to "整数",
            "path(65,[[0,0,0],[1,0,0]]) { box(1,1,1) }" to "count",
            "at([1,2,3],rotation=[3601,0,0]) { sphere(1) }" to "角度",
            "hang([0,1,0],.2) { }" to "实体",
            "at(offset([1,2,3],50,0,0)) { sphere(.4) }" to "过大",
            "path(64,[[0,0,0],[1,0,0]]) { sphere(.1,48) }" to "超限"
        )) {
            val error = assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("\n$code") }
            assertEquals(error.message, 2, error.line)
            assertTrue(error.message, error.message.orEmpty().contains(hint))
        }
    }
}
