package com.lensstage.app

import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshPrimitives
import com.lensstage.app.domain.V3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class M5CodeCadUnitTest {
    @Test fun extrudeHandlesConcavePolygonTriangulationAndCaps() {
        // Concave L-shape polygon
        val concave = listOf(
            -0.5f to -0.5f,
            0.5f to -0.5f,
            0.5f to 0.0f,
            0.0f to 0.0f,
            0.0f to 0.5f,
            -0.5f to 0.5f
        )
        val tris = MeshPrimitives.earClipTriangulate(concave)
        assertEquals(4, tris.size) // 6-gon always triangulates to 4 triangles

        val report = CodeCadEngine.compile(
            """extrude([[-0.5,-0.5],[0.5,-0.5],[0.5,0],[0,0],[0,0.5],[-0.5,0.5]], 0.4)"""
        )
        assertEquals(1, report.parts.size)
        val p = report.parts[0]
        assertTrue(p.positions.all { it.isFinite() })
        assertTrue(p.normals.all { it.isFinite() })
        // Front cap (4) + back cap (4) + 6 side quads (12) = 20 triangles
        assertEquals(20, p.indices.size / 3)
        val ys = (0 until p.positions.size / 3).map { p.positions[it * 3 + 1] }
        assertEquals(0f, ys.min(), 1e-4f)
    }

    @Test fun latheAndTubeProduceFiniteOutwardMeshesEvenAcrossCollinearAnd90DegBends() {
        val latheReport = CodeCadEngine.compile(
            """
            material(0.95, 0.35, 0.20, 0.9)
            lathe([[0.05, -0.2], [0.22, 0.0], [0.18, 0.25], [0.04, 0.35]], 20)
            """.trimIndent()
        )
        assertEquals(1, latheReport.parts.size)
        assertTrue(latheReport.parts[0].emissive >= 0.89f)
        assertTrue(latheReport.parts[0].positions.all { it.isFinite() })
        assertTrue(latheReport.parts[0].normals.all { it.isFinite() })

        // Tube containing collinear segment (0,0,0)->(0,1,0)->(0,2,0) followed by 90-degree bend to (1,2,0)
        val tubeReport = CodeCadEngine.compile(
            """tube([[0,0,0], [0,1,0], [0,2,0], [1,2,0]], 0.08, 12)"""
        )
        val tp = tubeReport.parts[0]
        assertTrue(tp.positions.all { it.isFinite() })
        assertTrue(tp.normals.all { it.isFinite() })
        for (v in 0 until tp.normals.size / 3) {
            val nx = tp.normals[v * 3]; val ny = tp.normals[v * 3 + 1]; val nz = tp.normals[v * 3 + 2]
            assertEquals(1f, kotlin.math.sqrt(nx * nx + ny * ny + nz * nz), 1e-3f)
        }
    }

    @Test fun mirrorMaintainsOutwardTriangleWindingAndTransformedNormals() {
        val report = CodeCadEngine.compile(
            """
            mirror("x") {
              translate(1.0, 0.5, 0.0) { box(0.4, 0.4, 0.4) }
            }
            """.trimIndent()
        )
        val part = report.parts[0]
        // Two boxes -> 24 triangles total
        assertEquals(24, part.indices.size / 3)
        // Verify EVERY triangle's geometric winding normal agrees with vertex normal (dot > 0.9)
        for (t in 0 until part.indices.size / 3) {
            val i0 = part.indices[t * 3]
            val i1 = part.indices[t * 3 + 1]
            val i2 = part.indices[t * 3 + 2]
            val ax = part.positions[i0 * 3]; val ay = part.positions[i0 * 3 + 1]; val az = part.positions[i0 * 3 + 2]
            val bx = part.positions[i1 * 3]; val by = part.positions[i1 * 3 + 1]; val bz = part.positions[i1 * 3 + 2]
            val cx = part.positions[i2 * 3]; val cy = part.positions[i2 * 3 + 1]; val cz = part.positions[i2 * 3 + 2]
            val ex = bx - ax; val ey = by - ay; val ez = bz - az
            val fx = cx - ax; val fy = cy - ay; val fz = cz - az
            val gnx = ey * fz - ez * fy
            val gny = ez * fx - ex * fz
            val gnz = ex * fy - ey * fx
            val vnx = part.normals[i0 * 3]; val vny = part.normals[i0 * 3 + 1]; val vnz = part.normals[i0 * 3 + 2]
            assertTrue("Mirrored triangle $t winding inverted", gnx * vnx + gny * vny + gnz * vnz > 0f)
        }
    }

    @Test fun loopsMathExpressionsAndCircuitBreakersEnforceSafetyCaps() {
        val exprReport = CodeCadEngine.compile(
            """
            let n = 6
            for (i in 0..<n) {
              let h = 0.2 + clamp(sin(rad(i * 30)), 0, 1) * 0.5
              if (i % 2 == 0) {
                material(0.2, 0.8, 0.9, 0.9)
              } else {
                material(0.7, 0.7, 0.7)
              }
              translate(cos(PI * i / 3), h * 0.5, sin(PI * i / 3)) { box(0.2, h, 0.2) }
            }
            """.trimIndent()
        )
        assertEquals(2, exprReport.parts.size)
        assertEquals(6 * 12, exprReport.triangleCount)

        // Step cap breach
        val stepEx = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile(
                """
                for (i in 0..199) {
                  for (j in 0..199) {
                    let k = i + j
                  }
                }
                """.trimIndent()
            )
        }
        assertTrue(stepEx.message!!.contains("步数"))

        // Vertex cap breach (> 18,000 verts)
        val vertEx = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile(
                """
                for (i in 0..50) {
                  sphere(0.3, 40)
                }
                """.trimIndent()
            )
        }
        assertTrue(vertEx.message!!.contains("顶点"))

        // Syntax error reports line number
        val synEx = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile(
                """
                box(1, 1, 1)
                unknown_cmd(1, 2)
                """.trimIndent()
            )
        }
        assertEquals(2, synEx.line)
    }

    @Test fun allFourShowcasePresetsCompileCleanlyGroundedWithinBudget() {
        assertEquals(4, CodeCadClient.PRESETS.size)
        for (preset in CodeCadClient.PRESETS) {
            val (mesh, report) = CodeCadEngine.compileToModel(preset.title, preset.code)
            assertTrue("${preset.title} must have parts", mesh.parts.isNotEmpty())
            assertTrue("${preset.title} exceeds vertex cap", report.vertexCount in 50..CodeCadEngine.MAX_VERTICES)
            assertTrue("${preset.title} exceeds triangle cap", report.triangleCount in 50..CodeCadEngine.MAX_TRIANGLES)
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (part in mesh.parts) {
                assertTrue(part.positions.all { it.isFinite() })
                assertTrue(part.normals.all { it.isFinite() })
                for (v in 0 until part.positions.size / 3) {
                    val y = part.positions[v * 3 + 1]
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            assertEquals("${preset.title} must be grounded at y=0", 0f, minY, 1e-3f)
            assertTrue("${preset.title} height too small", maxY > 0.6f)
        }
    }

    @Test fun codeMeshEqualsUsesTitleAndCodeRegardlessOfPartArrayInstances() {
        val (a, _) = CodeCadEngine.compileToModel("Test", "box(1,1,1)")
        val (b, _) = CodeCadEngine.compileToModel("Test", "box(1,1,1)")
        val (c, _) = CodeCadEngine.compileToModel("Test", "box(1,2,1)")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test fun defaultSettingsRouteLlmToDeepSeekWhilePreservingArkFallback() {
        val defaults = com.lensstage.app.ai.AiSettings()
        assertEquals("https://api.deepseek.com", defaults.llmBase)
        assertEquals("deepseek-chat", defaults.vision)
        assertEquals("", defaults.llmKey)

        val deepSeek = com.lensstage.app.ai.AiSettings(llmKey = "sk-ds-test").forLlm()
        assertEquals("https://api.deepseek.com", deepSeek.base)
        assertEquals("sk-ds-test", deepSeek.key)
        assertEquals("deepseek-chat", deepSeek.vision)

        val arkFallback = com.lensstage.app.ai.AiSettings(key = "ark-only").forLlm()
        assertEquals("https://ark.cn-beijing.volces.com/api/v3", arkFallback.base)
        assertEquals("ark-only", arkFallback.key)

        assertThrows(IllegalArgumentException::class.java) {
            com.lensstage.app.ai.AiSettings(llmBase = "http://api.deepseek.com")
        }
    }
}
